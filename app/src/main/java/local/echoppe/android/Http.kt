package local.echoppe.android

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** An answer that is an error. [until] says when GitHub answers again, in milliseconds, if it had too many questions. */
class HttpException(val status: Int, val until: Long? = null) : IOException("HTTP $status")

/** What arrived is not what was announced: a broken download, or someone else's file. */
class WrongFileException(message: String) : IOException(message)

/** Fetches texts and files. */
internal class Http(val client: OkHttpClient = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()) {

    /** Hands over the answer, unless it is an error. Stops, also in the middle, when the caller does. */
    suspend fun <T> get(url: String, headers: Map<String, String> = emptyMap(), method: String = "GET", read: suspend (Response) -> T): T {
        val request = try {
            Request.Builder().url(url).method(method, null).header("User-Agent", AGENT).apply { for ((name, value) in headers) header(name, value) }.build()
        } catch (e: IllegalArgumentException) { // an address or header that cannot be
            throw IOException(e.message, e)
        }
        val call = client.newCall(request)
        return coroutineScope {
            val watch = launch(Dispatchers.Default, CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    call.cancel()
                }
            }
            try {
                withContext(Dispatchers.IO) {
                    call.execute().use { answer ->
                        if (answer.isSuccessful || answer.code == 304) read(answer) else throw HttpException(answer.code, answer.limit())
                    }
                }
            } catch (e: IOException) {
                ensureActive() // closed from here, which is no error
                throw e
            } finally {
                watch.cancel()
            }
        }
    }

    suspend fun text(url: String, headers: Map<String, String> = emptyMap(), limit: Long = 20L shl 20): String = get(url, headers) { answer ->
        val source = answer.body.source()
        if (source.request(limit + 1)) throw IOException("Too long an answer")
        answer.body.string()
    }

    /**
     * Fetches a file, and only keeps it when it has the [sha256] that was announced, if one was. [onProgress] gets the bytes so far
     * and all of them, 0 if unknown. Nothing longer than [limit] is read. Answers with the hash, and the ETag of the answer.
     */
    suspend fun file(url: String, to: File, headers: Map<String, String> = emptyMap(), sha256: String = "", size: Long = 0, limit: Long = Long.MAX_VALUE, onProgress: (Long, Long) -> Unit = { _, _ -> }): Fetched {
        try {
            return get(url, headers) { answer ->
                if (answer.code == 304) return@get Fetched("", null, changed = false)
                val all = answer.body.contentLength().takeIf { it > 0 } ?: size
                val digest = MessageDigest.getInstance("SHA-256")
                var done = 0L
                to.parentFile?.mkdirs()
                DigestOutputStream(to.outputStream(), digest).use { out ->
                    answer.body.byteStream().use { input ->
                        val buffer = ByteArray(1 shl 16)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            out.write(buffer, 0, count)
                            done += count
                            // No honest server sends more than it said, and the disk is not endless.
                            if (done > limit || sha256.isNotEmpty() && size > 0 && done > size) throw WrongFileException("Longer than announced")
                            onProgress(done, all)
                        }
                    }
                }
                val hash = digest.digest().hex()
                if (sha256.isNotEmpty() && !hash.equals(sha256, ignoreCase = true)) throw WrongFileException("SHA-256 is $hash")
                Fetched(hash, answer.header("ETag"))
            }
        } catch (e: Exception) {
            to.delete()
            throw e
        }
    }

    class Fetched(val sha256: String, val etag: String?, val changed: Boolean = true)

    private fun Response.limit(): Long? =
        if ((code == 403 || code == 429) && header("X-RateLimit-Remaining") == "0") header("X-RateLimit-Reset")?.toLongOrNull()?.times(1000) else null

    private companion object {
        const val AGENT = "Echoppe"
    }
}

internal fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

package local.echoppe.android

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import local.echoppe.core.Entry
import local.echoppe.core.OldIndex
import local.echoppe.core.Repo
import local.echoppe.core.RepoFile
import local.echoppe.core.RepoInfo
import local.echoppe.core.RepoLink
import local.echoppe.core.forUser
import local.echoppe.core.json
import okhttp3.Credentials
import java.io.File
import java.io.IOException
import java.util.UUID

/** Keeps the [Catalogue] in line with the F-Droid repositories. Nothing unsigned gets in, and nothing older than what is there. */
internal class Repositories(
    private val http: Http, private val catalogue: Catalogue, private val folder: File,
    private val decrypt: (String) -> String?, private val languages: () -> List<String>, private val now: () -> Long = System::currentTimeMillis,
) {
    private val updating = Mutex()

    /** An address that is no repository, or that shows another signature than the link says. */
    class NoRepositoryException(cause: Throwable?) : IOException(cause)

    /** What is found behind a link, before the user decides. */
    class Found(val repo: Repo, val description: String, val apps: Int?, /** The link itself said whose signature to expect. */ val vouched: Boolean)

    fun headers(repo: Repo): Map<String, String> {
        val password = repo.secret.takeIf { it.isNotEmpty() }?.let(decrypt) ?: return emptyMap()
        return mapOf("Authorization" to Credentials.basic(repo.user, password, Charsets.UTF_8))
    }

    /** Looks what is behind [link]. The answer has the fingerprint of whoever signed it. */
    suspend fun look(link: RepoLink, encrypt: (String) -> String): Found {
        val secret = link.password.takeIf { it.isNotEmpty() }?.let(encrypt).orEmpty()
        var last: IOException? = null
        for (address in link.candidates) {
            try {
                val repo = Repo("", address, user = link.user, secret = secret)
                val (index, _) = index(repo, link.fingerprint, null) ?: continue
                return when (index) {
                    is Index.New -> {
                        val named = repo.copy(fingerprint = index.fingerprint, name = address.substringAfter("://").substringBefore('/'))
                        Found(named, "", null, link.fingerprint != null)
                    }
                    is Index.Old -> {
                        val info = parse { json.decodeFromJsonElement(RepoInfo.serializer(), index.content.repo) }
                        Found(repo.copy(fingerprint = index.fingerprint, name = info.name.forUser(languages()).orEmpty()), info.description.forUser(languages()).orEmpty(), index.content.apps.size, link.fingerprint != null)
                    }
                }
            } catch (e: SignedJar.BadSignatureException) {
                throw e // it is one, but not the one that was meant
            } catch (e: IOException) {
                last = e
            }
        }
        throw if (last is HttpException || last == null) NoRepositoryException(last) else last
    }

    private sealed interface Index {
        val fingerprint: String

        class New(val entry: Entry, override val fingerprint: String) : Index
        class Old(val content: OldIndex.Converted, override val fingerprint: String) : Index
    }

    /** What the repository says it has now, and the ETag. Null when that is what [etag] stands for. */
    private suspend fun index(repo: Repo, fingerprint: String?, etag: String?): Pair<Index, String?>? {
        val file = File(folder, "${UUID.randomUUID()}.jar")
        val headers = headers(repo) + if (etag != null) mapOf("If-None-Match" to etag) else emptyMap()
        try {
            try {
                val got = http.file("${repo.address}/entry.jar", file, headers, limit = ENTRY)
                if (!got.changed) return null
                val read = SignedJar.read(file, "entry.json", fingerprint, ENTRY)
                return Index.New(parse { json.decodeFromString<Entry>(read.text) }, read.fingerprint) to got.etag
            } catch (e: HttpException) {
                if (e.status != 404) throw e
            }
            val got = http.file("${repo.address}/index-v1.jar", file, headers, limit = OLD)
            if (!got.changed) return null
            val read = SignedJar.read(file, "index-v1.json", fingerprint, OLD, strong = false)
            return Index.Old(parse { OldIndex.convert(read.text) }, read.fingerprint) to got.etag
        } finally {
            file.delete()
        }
    }

    private inline fun <T> parse(read: () -> T): T = try {
        read()
    } catch (e: SerializationException) {
        throw IOException(e)
    } catch (e: RuntimeException) { // a part that is missing, or something else than it should be
        throw IOException(e)
    }

    /** Fetches what is new in [repo]. True when something was. */
    suspend fun update(repo: Repo): Boolean = updating.withLock {
        withContext(Dispatchers.IO) {
            val state = catalogue.state(repo.fingerprint)
            val languages = languages()
            // With other languages, the texts have to come again, though the index is the same.
            val same = state.timestamp > 0 && state.languages == languages.joinToString(",")
            val (index, etag) = index(repo, repo.fingerprint, state.etag.takeIf { same }) ?: run {
                catalogue.checked(repo.fingerprint, now(), null)
                return@withContext false
            }
            val timestamp = when (index) {
                is Index.New -> index.entry.timestamp
                is Index.Old -> index.content.timestamp
            }
            // Someone in between could hold back updates by sending an old index, which is signed as well.
            if (timestamp < state.timestamp) throw WrongFileException("Older than what is here")
            if (same && timestamp == state.timestamp) {
                catalogue.checked(repo.fingerprint, now(), etag)
                return@withContext false
            }
            when (index) {
                is Index.Old -> catalogue.write(repo.fingerprint, false, languages, timestamp, etag, now()) { onRepo, onApp ->
                    onRepo(index.content.repo)
                    index.content.apps.forEach(onApp)
                }
                is Index.New -> {
                    val change = index.entry.diffs[state.timestamp.toString()].takeIf { same }
                    val file = change ?: index.entry.index
                    val local = File(folder, "${UUID.randomUUID()}.json")
                    try {
                        if (file.sha256.isEmpty()) throw WrongFileException("No hash")
                        fetch(repo, file, local, state.info)
                        catalogue.read(repo.fingerprint, local, change != null, languages, timestamp, etag, now())
                    } finally {
                        local.delete()
                    }
                }
            }
            true
        }
    }

    /** Fetches a file of a repository, from a mirror when the repository itself does not answer. */
    suspend fun fetch(repo: Repo, file: RepoFile, to: File, info: RepoInfo = catalogue.state(repo.fingerprint).info, onProgress: (Long, Long) -> Unit = { _, _ -> }) {
        val addresses = (listOf(repo.address) + info.mirrors.map { it.url.trimEnd('/') }.filter { it.startsWith("https://") && ".onion" !in it }).distinct().take(4)
        var first: IOException? = null
        for (address in addresses) {
            try {
                // Only the repository itself gets to know the password.
                http.file(address + file.name.encoded(), to, if (address == repo.address) headers(repo) else emptyMap(), file.sha256, file.size, onProgress = onProgress)
                return
            } catch (e: IOException) {
                if (first == null) first = e
            }
        }
        throw first!!
    }

    private companion object {
        /** What entry.jar and the old index may measure, packed and unpacked. Their signature is only known at the end. */
        const val ENTRY = 1L shl 20
        const val OLD = 64L shl 20
    }
}

/** The path of a file in a repository, as an address wants it. */
internal fun String.encoded(): String = (if (startsWith("/")) this else "/$this").split('/').joinToString("/") { java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20") }

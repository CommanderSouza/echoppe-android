package local.echoppe.android

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import local.echoppe.core.Installed
import local.echoppe.core.Refusal
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID

/** How an app gets onto the phone. The user picks [Dialog] when Shizuku does not run; the store never does so itself. */
enum class Way { Shizuku, Dialog }

/** What a source hands over: files, and what has to be true of them. */
internal class Parcel(
    /** Null when only the file can tell, as for a new link. */
    val packageName: String?,
    /** What the source says who signed it; empty when it does not say. */
    val signers: Set<String> = emptySet(),
    val code: Long? = null,
    /** The app itself first. */
    val parts: List<Part>,
) {
    /** [load] fetches the file and checks its SHA-256 if one is known; [sha1] is checked after that. */
    class Part(val size: Long, val sha1: String = "", val load: suspend (File, (Long, Long) -> Unit) -> Unit)
}

class RefusedException(val refusal: Refusal) : IOException(refusal.name)

/** Android or Shizuku did not take the app; the message is theirs. */
class InstallException(message: String) : IOException(message)

/** The user closed Android's dialog. */
class DismissedException : IOException()

/** Fetches, checks and installs. Nothing gets past [check], whichever way it takes. */
internal class Installer(private val context: Context, private val phone: Phone, private val shizuku: ShizukuAccess) {
    private val folder = File(context.cacheDir, "apks")

    /** Left behind when the store was closed in the middle. */
    fun clean() {
        folder.deleteRecursively()
    }

    suspend fun <T> fetched(parcel: Parcel, onProgress: (Long, Long) -> Unit, use: suspend (List<File>) -> T): T {
        val own = File(folder, UUID.randomUUID().toString())
        try {
            own.mkdirs()
            val all = parcel.parts.sumOf { it.size }
            var before = 0L
            return use(parcel.parts.mapIndexed { i, part ->
                val file = File(own, "$i.apk")
                part.load(file) { done, size -> onProgress(before + done, maxOf(all, before + size)) }
                before += file.length()
                if (part.sha1.isNotEmpty() && !sha1(file).equals(part.sha1, ignoreCase = true)) throw WrongFileException("Not the announced SHA-1")
                file
            })
        } finally {
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { own.deleteRecursively() }
        }
    }

    private suspend fun sha1(file: File) = withContext(Dispatchers.IO) {
        val digest = MessageDigest.getInstance("SHA-1")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) input.read(buffer).let { if (it < 0) null else digest.update(buffer, 0, it) } ?: break
        }
        digest.digest().hex()
    }

    /** What the files are. Throws when they are not what they should be, or could not take the place of the installed app. */
    suspend fun check(parcel: Parcel, files: List<File>): Installed = withContext(Dispatchers.IO) {
        val apk = phone.file(files.first())
        Refusal.of(apk, apk?.let { phone.app(it.name) }, parcel.packageName, parcel.signers, parcel.code)?.let { throw RefusedException(it) }
        apk!!
    }

    suspend fun install(files: List<File>, way: Way) {
        when (way) {
            Way.Shizuku -> {
                val opened = files.map { ParcelFileDescriptor.open(it, ParcelFileDescriptor.MODE_READ_ONLY) }
                try {
                    shizuku.use { install(opened.toTypedArray(), files.map { it.length() }.toLongArray()) }?.let { throw InstallException(it) }
                } finally {
                    opened.forEach { it.close() }
                }
            }
            Way.Dialog -> withDialog(files)
        }
    }

    suspend fun remove(packageName: String) {
        shizuku.use { remove(packageName) }?.let { throw InstallException(it) }
    }

    private suspend fun withDialog(files: List<File>) {
        val installer = context.packageManager.packageInstaller
        val action = "${context.packageName}.INSTALLED.${UUID.randomUUID()}"
        val answer = CompletableDeferred<Intent>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, 0) != PackageInstaller.STATUS_PENDING_USER_ACTION) {
                    answer.complete(intent)
                    return
                }
                // Android's own dialog
                val dialog = intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java) ?: return
                try {
                    context.startActivity(dialog.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (_: RuntimeException) {
                    answer.complete(intent.putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE))
                }
            }
        }
        context.registerReceiver(receiver, IntentFilter(action), Context.RECEIVER_NOT_EXPORTED)
        var session = -1
        try {
            session = withContext(Dispatchers.IO) {
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                    setInstallReason(PackageManager.INSTALL_REASON_USER)
                    setSize(files.sumOf { it.length() })
                }
                installer.createSession(params).also { id ->
                    session = id
                    installer.openSession(id).use { open ->
                        files.forEachIndexed { i, file ->
                            open.openWrite("part$i.apk", 0, file.length()).use { out ->
                                file.inputStream().use { it.copyTo(out, 1 shl 16) }
                                open.fsync(out)
                            }
                        }
                        // It has to be mutable: Android puts the answer into it
                        val back = PendingIntent.getBroadcast(context, id, Intent(action).setPackage(context.packageName), PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                        open.commit(back.intentSender)
                    }
                }
            }
            val result = answer.await()
            when (result.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                PackageInstaller.STATUS_SUCCESS -> Unit
                PackageInstaller.STATUS_FAILURE_ABORTED -> throw DismissedException()
                else -> throw InstallException(result.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty())
            }
        } finally {
            context.unregisterReceiver(receiver)
            if (!answer.isCompleted && session >= 0) try { installer.abandonSession(session) } catch (_: RuntimeException) { }
        }
    }
}

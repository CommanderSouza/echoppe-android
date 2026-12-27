package local.echoppe.android

import android.content.Context
import android.os.ParcelFileDescriptor
import android.os.Process
import androidx.annotation.Keep
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/**
 * Runs in a process of its own that Shizuku starts with the rights of adb, and that only this app can reach. It can put an
 * app on the phone and take one away; whether an app is the right one was checked before ([Installer]).
 */
@Keep
class Helper(context: Context) : IHelper.Stub() {
    private val store = context.packageName
    private val user = (Process.myUid() / 100_000).toString()

    override fun destroy(): Unit = exitProcess(0)

    override fun install(files: Array<ParcelFileDescriptor>, sizes: LongArray): String? {
        try {
            // The store's own name, so that Android and the store know later who installed it
            val (code, answer) = output("pm", "install-create", "-r", "--user", user, "-i", store, "-S", sizes.sum().toString())
            val session = Regex("\\[(\\d+)]").find(answer)?.groupValues?.get(1)
            if (code != 0 || session == null) return complaint(answer).ifEmpty { "pm: $code" }
            files.forEachIndexed { i, file ->
                ParcelFileDescriptor.AutoCloseInputStream(file).use { input ->
                    run("pm", "install-write", "-S", sizes[i].toString(), session, "part$i.apk", "-", input = input)
                }?.let { problem ->
                    run("pm", "install-abandon", session)
                    return problem
                }
            }
            return run("pm", "install-commit", session)
        } finally {
            files.forEach { it.close() }
        }
    }

    override fun remove(packageName: String): String? =
        if (packageName.matches(Regex("[A-Za-z0-9_.]+"))) run("pm", "uninstall", "--user", user, packageName) else "Not a name: $packageName"

    private fun run(vararg command: String, input: InputStream? = null): String? {
        val (code, text) = output(*command, input = input)
        // Older versions of pm say that it failed, and end as if it had not
        return if (code == 0 && !text.startsWith("Failure")) null else complaint(text).ifEmpty { "${command[0]}: $code" }
    }

    internal companion object {
        /** What a command answers to [input]. One that hangs is ended after [seconds]. */
        fun output(vararg command: String, input: InputStream? = null, seconds: Long = 600): Pair<Int, String> {
            val process = ProcessBuilder(*command).redirectErrorStream(true).start()
            thread(isDaemon = true) { if (!process.waitFor(seconds, TimeUnit.SECONDS)) process.destroyForcibly() }
            try {
                process.outputStream.use { input?.copyTo(it, 1 shl 16) }
            } catch (_: IOException) { // it stopped listening, and says why
            }
            val text = try {
                process.inputStream.bufferedReader().readText()
            } catch (_: IOException) { // ended while it was read
                ""
            }
            return process.waitFor() to text
        }

        /** The line of an answer that says what went wrong, without what stands around it. */
        fun complaint(answer: String): String {
            val lines = answer.trim().lines()
            val line = if (lines.first().startsWith("Exception occurred")) lines.getOrElse(1) { "" }.substringAfter("Exception: ") else lines.first()
            return Regex("^Failure \\[(.*)]$").find(line)?.groupValues?.get(1) ?: line
        }
    }
}

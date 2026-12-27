package local.echoppe.android

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import android.util.Base64
import local.echoppe.core.Device
import local.echoppe.core.Installed
import java.io.File
import java.security.MessageDigest
import java.util.Locale

/** What the store has to know about this phone and the apps on it. */
internal class Phone(private val context: Context) {
    private val packages: PackageManager = context.packageManager

    val device by lazy {
        Device(Build.VERSION.SDK_INT, Build.SUPPORTED_ABIS.toList(), packages.systemAvailableFeatures.orEmpty().mapNotNull { it.name }.toSet())
    }

    /** The languages of the user, best first, as tags. */
    val languages: List<String> get() = context.resources.configuration.locales.let { list -> (0 until list.size()).map { list[it].toLanguageTag() } }

    val locale: Locale get() = context.resources.configuration.locales[0]

    /** What the user installed or updated. This store is among them. */
    fun apps(): List<Installed> = packages.getInstalledPackages(FLAGS).filterNot { it.applicationInfo?.isSystem == true }.mapNotNull(::read)

    fun app(name: String): Installed? = try {
        read(packages.getPackageInfo(name, FLAGS))
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    private fun read(info: PackageInfo): Installed? {
        val app = info.applicationInfo ?: return null
        if (app.flags and ApplicationInfo.FLAG_INSTALLED == 0) return null
        return Installed(
            info.packageName, app.loadLabel(packages).toString(), info.versionName.orEmpty(), info.longVersionCode, signers(info),
            installer(info.packageName), system = app.isSystem,
        )
    }

    private val ApplicationInfo.isSystem get() = flags and ApplicationInfo.FLAG_SYSTEM != 0 && flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP == 0

    private fun installer(name: String): String? = try {
        packages.getInstallSourceInfo(name).installingPackageName
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    /** What an APK is; null when it is none. */
    fun file(apk: File): Installed? {
        val info = packages.getPackageArchiveInfo(apk.path, FLAGS) ?: return null
        info.applicationInfo?.let {
            it.sourceDir = apk.path
            it.publicSourceDir = apk.path
        }
        return Installed(info.packageName, info.applicationInfo?.loadLabel(packages)?.toString() ?: info.packageName, info.versionName.orEmpty(), info.longVersionCode, signers(info))
    }

    /** With those that the app was signed with before: Android lets it go from one to the next. */
    private fun signers(info: PackageInfo): Set<String> {
        val signatures: Array<out Signature?>? = info.signingInfo?.let { if (it.hasMultipleSigners()) it.apkContentsSigners else it.signingCertificateHistory }
        return signatures.orEmpty().filterNotNull().map { MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).hex() }.toSet()
    }

    /** How Play asks for the signature of the installed app, to answer with files that fit it. */
    fun playSigner(name: String): String? = try {
        packages.getPackageInfo(name, FLAGS).signingInfo?.apkContentsSigners?.firstOrNull()
            ?.let { Base64.encodeToString(MessageDigest.getInstance("SHA-1").digest(it.toByteArray()), Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP) }
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    private companion object {
        const val FLAGS = PackageManager.GET_SIGNING_CERTIFICATES
    }
}

package local.echoppe.core

import kotlinx.serialization.Serializable
import local.echoppe.core.Versions.News

/** What one source has for an app and this phone. */
data class Offer(
    val origin: Origin,
    /** Empty when the source does not name it. */
    val version: String,
    /** Links do not say it before the file is here. */
    val code: Long? = null,
    val size: Long = 0,
    val time: Long = 0,
    /** Next to the installed app; Yes also when there is none. */
    val news: News = News.Yes,
    /** Signed by the same developer as the installed app. Null when only the file can tell. */
    val same: Boolean? = null,
    /** What it costs; empty for all that the store can bring. */
    val price: String = "",
) {
    /** Can take the place of the installed app, as far as is known, and is worth it. */
    val isUpdate get() = news != News.No && same != false && price.isEmpty()
}

/** What was found at a link, and what was installed from it. */
@Serializable
data class LinkState(
    val release: Release? = null, val checked: Long = 0, val known: Versions.Known? = null,
    /** Why the last look found nothing, for the user. */
    val problem: String = "",
)

/** Puts what the sources have next to what is on the phone. */
object Offers {
    fun of(repo: Repo, app: RepoApp, installed: Installed?, device: Device, beta: Boolean): Offer? {
        val mine = installed?.let { app.best(device, it.signers, beta) }
        val best = mine ?: app.best(device, null, beta) ?: app.sorted.firstOrNull { it.fits(device) && (beta || it.releaseChannels.isEmpty()) } ?: return null
        return Offer(
            Origin(Kind.Repo, repo.fingerprint), best.manifest.versionName, best.manifest.versionCode, best.file.size, best.added,
            if (installed == null || best.manifest.versionCode > installed.code) News.Yes else News.No, if (installed == null) null else mine != null,
        )
    }

    fun of(link: LinkApp, state: LinkState?, installed: Installed?): Offer? {
        val release = state?.release ?: return null
        val news = when {
            installed == null -> News.Yes
            // What the server says is a sign for the file, and no version that could be compared
            link.site == Site.File -> if (state.known?.code != installed.code) News.Unknown else if (state.known.release == release.version) News.No else News.Yes
            else -> Versions.news(release.version, installed, state.known)
        }
        return Offer(Origin(Kind.Link, link.url), if (link.site == Site.File) "" else release.version, null, release.files.singleOrNull()?.size ?: 0, release.time, news)
    }

    fun of(app: PlayApp, installed: Installed?) = Offer(
        Origin.Play, app.version, app.code, app.size, 0, if (installed == null || app.code > installed.code) News.Yes else News.No,
        if (installed == null || app.signers.isEmpty()) null else installed.signers.any { it in app.signers },
        if (app.free) "" else app.price.ifEmpty { "money" },
    )

    /**
     * Where an app gets its updates from: what the user chose, or else where it plainly came from. Null when that cannot be
     * told; the store then only asks, and never picks another developer's app of the same name.
     */
    fun origin(installed: Installed, settings: Settings, repos: Map<String, RepoApp>): Origin? {
        val chosen = settings.origins[installed.name]
        if (chosen != null) return chosen.takeIf { settings.has(it) }
        settings.links.firstOrNull { it.packageName == installed.name }?.let { return Origin(Kind.Link, it.url) }
        val repo = settings.repos.firstOrNull { it.enabled && repos[it.fingerprint]?.versions?.values.orEmpty().any { version -> version.signedBy(installed.signers) } }?.let { Origin(Kind.Repo, it.fingerprint) }
        return when (installed.installer) {
            in Installers.fdroid -> repo
            in Installers.play -> Origin.Play.takeIf { settings.play }
            in Installers.obtainium -> null
            // By hand or with adb. The signature shows that it is the same app.
            else -> repo
        }
    }

    private fun Settings.has(origin: Origin) = when (origin.kind) {
        Kind.Repo -> repos.any { it.fingerprint == origin.key && it.enabled }
        Kind.Link -> links.any { it.url == origin.key }
        Kind.Play -> play
    }
}

/** Why an APK is not installed, though Android might take it. */
enum class Refusal {
    NoApp, OtherApp,

    /** Not the signature of the installed app. */
    OtherSigner,

    /** Not the signature that the source announced. */
    NotAnnounced, Older;

    companion object {
        /** [apk] against the [installed] app and what the source said: the package, the signatures and the version. Null when all is well. */
        fun of(apk: Installed?, installed: Installed?, name: String?, signers: Set<String>, code: Long?): Refusal? = when {
            apk == null || apk.signers.isEmpty() -> NoApp
            name != null && apk.name != name -> OtherApp
            signers.isNotEmpty() && apk.signers.none { it in signers } -> NotAnnounced
            installed != null && apk.signers.none { it in installed.signers } -> OtherSigner
            code != null && apk.code != code -> NotAnnounced
            installed != null && apk.code < installed.code -> Older
            else -> null
        }
    }
}

/** Who installs apps on a phone, by package. */
object Installers {
    val fdroid = setOf(
        "org.fdroid.fdroid", "org.fdroid.basic", "org.fdroid.fdroid.privileged", "com.looker.droidify", "com.machiav3lli.fdroid", "nya.kitsunyan.foxydroid", "eu.bubu1.fdroidclassic",
    )
    val play = setOf("com.android.vending", "com.aurora.store", "com.aurora.store.nightly")
    val obtainium = setOf("dev.imranr.obtainium", "dev.imranr.obtainium.fdroid")
}

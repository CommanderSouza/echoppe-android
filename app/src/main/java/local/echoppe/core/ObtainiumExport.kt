package local.echoppe.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Reads what Obtainium writes with "Export", so that nothing has to be typed again. */
object ObtainiumExport {
    enum class Reason {
        /** A site that the store does not know. */
        Site,

        /** Obtainium only watched it, and never installed it. */
        Watched,

        /** An address that leads nowhere the store understands. */
        Address,
    }

    data class Left(val name: String, val url: String, val reason: Reason)

    /** An app that Obtainium takes from an F-Droid repository. */
    data class FromRepo(val packageName: String, val address: String)

    class Imported(
        val links: List<LinkApp>,
        /** What Obtainium installed last, by link: a release as the site calls it. */
        val releases: Map<String, String>,
        val fromRepos: List<FromRepo>,
        val left: List<Left>,
    )

    /** Null when [text] is no export of Obtainium. */
    fun read(text: String): Imported? {
        val root = try { json.parseToJsonElement(text) } catch (_: Exception) { return null }
        // Old exports are only the list.
        val apps = ((if (root is JsonObject) root["apps"] else root) as? JsonArray)?.filterIsInstance<JsonObject>() ?: return null
        if (apps.isNotEmpty() && apps.none { "url" in it }) return null
        val links = mutableListOf<LinkApp>()
        val releases = mutableMapOf<String, String>()
        val fromRepos = mutableListOf<FromRepo>()
        val left = mutableListOf<Left>()
        for (app in apps) {
            val url = app.text("url")
            val settings = app["additionalSettings"].let { if (it is JsonPrimitive) runCatching { json.parseToJsonElement(it.content) }.getOrNull() else it } as? JsonObject ?: JsonObject(emptyMap())
            val name = settings.text("appName").ifEmpty { app.text("name") }.ifEmpty { url }
            // Obtainium makes a number or a hash of its own up until it knows the package.
            val packageName = app.text("id").takeIf { '.' in it }.orEmpty()
            val repo = repository(url, app.text("overrideSource"))
            if (repo != null) {
                val id = packageName.ifEmpty { url.trimEnd('/').substringAfterLast('/') }
                fromRepos += FromRepo(id, repo)
                continue
            }
            if (settings.isOn("trackOnly")) {
                left += Left(name, url, Reason.Watched)
                continue
            }
            val site = site(url, app.text("overrideSource"))
            val project = site?.let { LinkApp.project(url, it) }
            if (site == null || project == null) {
                left += Left(name, url, if (site == null && LinkApp.uri(url) != null) Reason.Site else Reason.Address)
                continue
            }
            links += LinkApp(
                project, site, packageName, name, settings.text("appAuthor").ifEmpty { app.text("author") }, early = settings.isOn("includePrereleases"),
                titles = pattern(settings, "filterReleaseTitlesByRegEx", "invertReleaseTitlesFilter"),
                files = pattern(settings, "apkFilterRegEx", "invertAPKFilter").ifEmpty { if (site == Site.Page) settings.text("customLinkFilterRegex") else "" },
                steps = (settings["intermediateLink"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().map { it.text("customLinkFilterRegex") }.filter { it.isNotEmpty() },
                pick = when {
                    settings.isOn("reverseSort") -> Pick.First
                    settings.isOn("skipSort") -> Pick.Last
                    else -> Pick.Version
                },
                version = if (site == Site.Page) settings.text("versionExtractionRegEx") else "",
            )
            app.text("installedVersion").takeIf { it.isNotEmpty() }?.let { releases[project] = it }
        }
        return Imported(links.distinctBy { it.url }, releases, fromRepos.distinct(), left)
    }

    /** The repository behind an address of F-Droid's or IzzyOnDroid's site, or one that was given as such. */
    private fun repository(url: String, source: String): String? {
        val host = LinkSources.site(url)
        return when {
            host == "f-droid.org" -> "https://f-droid.org/repo"
            host == "apt.izzysoft.de" || host == "android.izzysoft.de" -> "https://apt.izzysoft.de/fdroid/repo"
            source == "FDroidRepo" || url.substringBefore('?').trimEnd('/').endsWith("/fdroid/repo") -> RepoLink.parse(url)?.address
            else -> null
        }
    }

    /**
     * Sites that hand out other people's apps, some of them changed, are not taken for pages of their own: who made such a
     * file cannot be told.
     */
    private val HANDED_ON = listOf(
        "apkmirror.com", "apkpure.", "aptoide.com", "uptodown.com", "apk4free", "liteapks", "farsroid", "rockmods", "coolapk.com", "neutroncode.com", "apps.qq.com",
        "sj.qq.com", "vivo.com", "huawei.com", "rustore.ru", "galaxystore.samsung.com", "apps.samsung.com", "itch.io",
    )

    fun isHandedOn(url: String) = LinkSources.site(url).let { host -> HANDED_ON.any { it in host } }

    private fun site(url: String, source: String): Site? {
        if (LinkApp.uri(url) == null) return null
        if (isHandedOn(url)) return null
        return when (source) {
            "GitHub" -> Site.GitHub.takeIf { LinkSources.site(url) == "github.com" }
            "GitLab" -> Site.GitLab
            "Codeberg" -> Site.Forgejo
            "SourceHut" -> Site.SourceHut
            "DirectAPKLink" -> Site.File
            "HTML" -> Site.Page
            "", "null" -> LinkApp.siteOf(url) ?: Site.Page
            else -> null
        }
    }

    /** A pattern, turned around where Obtainium does so with a switch. */
    private fun pattern(settings: JsonObject, key: String, invert: String): String {
        val text = settings.text(key)
        return if (text.isNotEmpty() && settings.isOn(invert)) "^(?!.*(?:$text)).*$" else text
    }

    private fun JsonObject.text(key: String): String = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()

    private fun JsonObject.isOn(key: String): Boolean = this[key].isTrue()

    private fun JsonElement?.isTrue() = (this as? JsonPrimitive)?.contentOrNull == "true"
}

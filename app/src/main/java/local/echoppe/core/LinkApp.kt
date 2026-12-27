package local.echoppe.core

import kotlinx.serialization.Serializable
import java.net.URI

enum class Site {
    GitHub, GitLab,

    /** Codeberg, Disroot and every other Forgejo or Gitea. */
    Forgejo, SourceHut,

    /** Any page with links to APK files. */
    Page,

    /** The address of the APK itself, always the same. */
    File,
}

/** Which of several links on a page is the newest. */
enum class Pick { Version, First, Last }

/** An app that is followed by a link. */
@Serializable
data class LinkApp(
    /** Without anything after the project, so that it says which app this is. */
    val url: String,
    val site: Site,
    /** Empty until the first download tells. */
    val packageName: String = "",
    val name: String = "",
    val author: String = "",
    val summary: String = "",
    val early: Boolean = false,
    /** Only releases whose title this pattern finds something in. */
    val titles: String = "",
    /** The same for the names of files. */
    val files: String = "",
    /** The [Files.shape] of the file the user picked among several. */
    val chosen: String = "",
    /** On a page: patterns of links to go through first, one after the other. */
    val steps: List<String> = emptyList(),
    val pick: Pick = Pick.Version,
    /** On a page: where in the address of the file its version is, as the first group or all of the pattern. */
    val version: String = "",
) {
    val host get() = url.substringAfter("://").substringBefore('/')
    val label get() = name.ifEmpty { url.trimEnd('/').substringAfterLast('/') }

    companion object {
        private val GITHUB = setOf("github.com", "www.github.com")
        private val GITLAB = setOf("gitlab.com", "www.gitlab.com", "salsa.debian.org", "gitlab.gnome.org", "invent.kde.org", "framagit.org", "0xacab.org")
        private val FORGEJO = setOf("codeberg.org", "www.codeberg.org", "git.disroot.org", "gitea.com", "notabug.org", "git.gay")

        /** What kind of site it is, when the address alone says so. Null when the server has to be asked. */
        fun siteOf(url: String): Site? {
            val uri = uri(url) ?: return null
            val path = uri.path.orEmpty()
            return when {
                path.endsWith(".apk", ignoreCase = true) && !path.contains("/releases/download/") -> Site.File
                uri.host in GITHUB -> Site.GitHub
                uri.host in GITLAB -> Site.GitLab
                uri.host in FORGEJO -> Site.Forgejo
                uri.host == "git.sr.ht" || uri.host == "sr.ht" -> Site.SourceHut
                else -> null
            }
        }

        /** The address of the project a link leads into, or null when it leads to none. */
        fun project(url: String, site: Site): String? {
            val uri = uri(url) ?: return null
            val parts = uri.path.orEmpty().split('/').filter { it.isNotEmpty() }
            val port = if (uri.port > 0) ":${uri.port}" else ""
            val host = uri.host.removePrefix("www.").let { if (it == "sr.ht") "git.sr.ht" else it } + port
            return when (site) {
                Site.GitHub, Site.Forgejo, Site.SourceHut -> if (parts.size < 2) null else "https://$host/${parts[0]}/${parts[1].removeSuffix(".git")}"
                // Projects may be in groups within groups; "-" starts what belongs to one.
                Site.GitLab -> parts.takeWhile { it != "-" }.let { if (it.size < 2) null else "https://$host/" + it.joinToString("/").removeSuffix(".git") }
                Site.Page, Site.File -> "https" + url.trim().substringBefore('#').dropWhile { it != ':' }
            }
        }

        fun uri(url: String): URI? = try {
            URI(url.trim()).takeIf { (it.scheme.equals("https", true) || it.scheme.equals("http", true)) && it.host != null }
        } catch (_: Exception) {
            null
        }
    }
}

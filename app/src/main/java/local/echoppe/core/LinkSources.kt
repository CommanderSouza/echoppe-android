package local.echoppe.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter

/** Reads what the sites answer. What to look for on each of them was learnt from Obtainium's sources. */
object LinkSources {
    /** A release of GitHub, Forgejo or Gitea. */
    @Serializable
    private data class GitRelease(
        @SerialName("tag_name") val tag: String = "", val name: String? = null, val body: String? = null, val draft: Boolean = false,
        val prerelease: Boolean = false, @SerialName("published_at") val published: String? = null, val assets: List<Asset> = emptyList(),
    ) {
        /** [digest] is "sha256:…", on GitHub and for files since 2025. */
        @Serializable
        data class Asset(val name: String = "", @SerialName("browser_download_url") val url: String = "", val size: Long = 0, val digest: String? = null)
    }

    @Serializable
    private data class GitLabRelease(
        @SerialName("tag_name") val tag: String = "", val name: String? = null, val description: String? = null,
        @SerialName("released_at") val released: String? = null, @SerialName("upcoming_release") val upcoming: Boolean = false, val assets: Assets = Assets(),
    ) {
        @Serializable
        data class Assets(val links: List<Link> = emptyList())

        @Serializable
        data class Link(val name: String = "", val url: String = "", @SerialName("direct_asset_url") val direct: String? = null)
    }

    /** What a project says about itself. */
    @Serializable
    data class Project(val name: String = "", val description: String? = null, val id: Long = 0)

    /** Where to ask for the releases of [app]. */
    fun releases(app: LinkApp): String {
        val path = app.url.substringAfter("://").substringAfter('/')
        return when (app.site) {
            Site.GitHub -> "https://api.github.com/repos/$path/releases?per_page=30"
            Site.Forgejo -> "https://${app.host}/api/v1/repos/$path/releases?limit=30"
            Site.GitLab -> "https://${app.host}/api/v4/projects/${URLEncoder.encode(path, "UTF-8")}/releases?per_page=30"
            Site.SourceHut -> "${app.url}/refs/rss.xml"
            Site.Page, Site.File -> app.url
        }
    }

    /** Where to ask for its name and description; null where there is nothing to ask. */
    fun project(app: LinkApp): String? {
        val path = app.url.substringAfter("://").substringAfter('/')
        return when (app.site) {
            Site.GitHub -> "https://api.github.com/repos/$path"
            Site.Forgejo -> "https://${app.host}/api/v1/repos/$path"
            Site.GitLab -> "https://${app.host}/api/v4/projects/${URLEncoder.encode(path, "UTF-8")}"
            else -> null
        }
    }

    fun readProject(answer: String): Project = json.decodeFromString(answer)

    /** The releases of GitHub and Forgejo, as they come: newest first. */
    fun git(answer: String): List<Release> = json.decodeFromString<List<GitRelease>>(answer).filterNot { it.draft }.map { release ->
        Release(
            release.tag.ifEmpty { release.name.orEmpty() },
            release.assets.map { ReleaseFile(it.name, it.url, it.size, it.digest?.removePrefix("sha256:")?.takeIf { hash -> hash.length == 64 }.orEmpty()) },
            time(release.published), release.body.orEmpty(), release.name.orEmpty(), release.prerelease,
        )
    }

    /** [project] is the number of the project, for files that were only put into the text. */
    fun gitLab(answer: String, host: String, project: Long): List<Release> = json.decodeFromString<List<GitLabRelease>>(answer).filterNot { it.upcoming }.map { release ->
        val links = release.assets.links.map { link ->
            // Who names a link often leaves the ending out.
            val url = link.direct ?: link.url
            ReleaseFile(if (link.name.endsWith(".apk", true)) link.name else fileName(url).takeIf { it.endsWith(".apk", true) } ?: link.name, url)
        }
        val uploads = Regex("\\]\\((/uploads/[^)]+\\.apk)\\)", RegexOption.IGNORE_CASE).findAll(release.description.orEmpty())
            .map { ReleaseFile(fileName(it.groupValues[1]), "https://$host/-/project/$project${it.groupValues[1]}") }
        Release(release.tag, (links + uploads).distinctBy { it.url }, time(release.released), release.description.orEmpty(), release.name.orEmpty())
    }

    /** SourceHut only says which versions there are; the files are on the page of each. */
    fun sourceHut(answer: String): List<Pair<String, String>> = Jsoup.parse(answer, "", Parser.xmlParser()).select("item").mapNotNull { item ->
        val version = item.selectFirst("title")?.text().orEmpty()
        val page = item.selectFirst("guid")?.text().orEmpty()
        if (version.isEmpty() || !page.startsWith("http")) null else version to page
    }

    /** Every link of a page, whole. */
    fun links(page: String, address: String): List<String> =
        Jsoup.parse(page, address).select("a[href]").map { it.absUrl("href") }.filter { it.startsWith("http") }.distinct()

    /** The page to go on to from this one, for [LinkApp.steps]. */
    fun step(links: List<String>, pattern: String, pick: Pick): String? = regex(pattern).let { rule -> newest(links.filter { rule.containsMatchIn(it) }, pick) }

    /** What a page has to offer: all files of its newest version. */
    fun page(links: List<String>, app: LinkApp): Release? {
        val rule = app.files.takeIf { it.isNotBlank() }?.let(::regex)
        val files = links.filter { fileName(it).endsWith(".apk", true) && (rule == null || rule.containsMatchIn(it)) }
        val newest = newest(files, app.pick) ?: return null
        val version = version(newest, app.version)
        return Release(version, files.filter { version(it, app.version) == version }.map { ReleaseFile(fileName(it), it) })
    }

    private fun newest(links: List<String>, pick: Pick): String? = when (pick) {
        Pick.First -> links.firstOrNull()
        Pick.Last -> links.lastOrNull()
        Pick.Version -> links.reduceOrNull { best, next -> if ((Versions.compare(fileOrPath(next), fileOrPath(best)) ?: 0) > 0) next else best }
    }

    private fun fileOrPath(link: String) = fileName(link).ifEmpty { link.trimEnd('/').substringAfterLast('/') }

    /** The version in the address of a file, or the address itself: then a new address is a new version. */
    internal fun version(link: String, pattern: String): String {
        val plain = decode(link)
        if (pattern.isNotBlank()) regex(pattern).find(plain)?.let { match -> return match.groupValues.drop(1).firstOrNull { it.isNotEmpty() } ?: match.value }
        val found = Regex("\\d+(?:\\.\\d+)+(?:[-_]?(?:alpha|beta|rc)[-._]?\\d*)?", RegexOption.IGNORE_CASE)
        return found.find(fileName(link))?.value ?: found.findAll(plain.substringAfter("://").substringAfter('/')).lastOrNull()?.value ?: plain.substringAfter("://")
    }

    fun fileName(url: String): String = decode(url.substringBefore('?').substringBefore('#').substringAfterLast('/'))

    private fun decode(text: String) = try { URLDecoder.decode(text.replace("+", "%2B"), "UTF-8") } catch (_: IllegalArgumentException) { text }

    /** The newest release that the rules of [app] let through and that has a file for the phone, or else has files at all. */
    fun newest(releases: List<Release>, app: LinkApp, abis: List<String>): Release? {
        val titles = app.titles.takeIf { it.isNotBlank() }?.let(::regex)
        return releases.firstOrNull { release ->
            (app.early || !release.early) && (titles == null || titles.containsMatchIn(release.title.ifBlank { release.version })) &&
                Files.choose(release.files, abis, app.files, app.chosen) != Choice.None
        }
    }

    private fun time(text: String?): Long = try {
        text?.let { OffsetDateTime.parse(it, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant().toEpochMilli() } ?: 0
    } catch (_: Exception) {
        0
    }

    /** The part of an address that says whose it is, to compare sites. */
    fun site(url: String): String = try { URI(url).host?.lowercase()?.removePrefix("www.").orEmpty() } catch (_: Exception) { "" }
}

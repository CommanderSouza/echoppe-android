package local.echoppe.android

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import local.echoppe.core.Files
import local.echoppe.core.Choice
import local.echoppe.core.LinkApp
import local.echoppe.core.LinkSources
import local.echoppe.core.ObtainiumExport
import local.echoppe.core.Release
import local.echoppe.core.ReleaseFile
import local.echoppe.core.Site
import local.echoppe.core.json
import java.io.IOException
import java.net.URLEncoder

/** Asks the sites of [LinkApp]s. [token] is the user's own for GitHub, which answers more questions with one. */
internal class Links(private val http: Http, private val abis: List<String>, private val api: String = "https://api.github.com", private val token: () -> String?) {

    /** An address that the store cannot follow. [handedOn] says that the site hands out other people's apps. */
    class NoAppException(val handedOn: Boolean = false) : IOException()

    /** What to follow behind an address, with what the site says about it. */
    suspend fun look(url: String): LinkApp {
        val address = if ("://" in url) url.trim() else "https://${url.trim()}"
        if (LinkApp.uri(address) == null) throw NoAppException()
        if (ObtainiumExport.isHandedOn(address)) throw NoAppException(handedOn = true)
        val site = LinkApp.siteOf(address) ?: probe(address)
        return describe(LinkApp(LinkApp.project(address, site) ?: throw NoAppException(), site))
    }

    /** Many projects have a Forgejo or GitLab of their own, which looks like any other site from outside. */
    private suspend fun probe(address: String): Site {
        val forge = LinkApp.project(address, Site.Forgejo) ?: return Site.Page
        val host = forge.substringAfter("://").substringBefore('/')
        if (answers("https://$host/api/v1/version") { it is JsonObject && it["version"] is JsonPrimitive }) return Site.Forgejo
        val path = LinkApp.project(address, Site.GitLab)!!.substringAfter("://").substringAfter('/')
        if (answers("https://$host/api/v4/projects/${URLEncoder.encode(path, "UTF-8")}") { it is JsonObject && "path_with_namespace" in it }) return Site.GitLab
        return Site.Page
    }

    private suspend fun answers(url: String, fits: (Any) -> Boolean): Boolean = try {
        fits(json.parseToJsonElement(http.text(url, limit = 1 shl 20)))
    } catch (_: IOException) {
        false
    } catch (_: IllegalArgumentException) { // no JSON
        false
    }

    /** With the name and description that the site has. */
    private suspend fun describe(app: LinkApp): LinkApp {
        val url = LinkSources.project(app) ?: return app
        val project = read { LinkSources.readProject(ask(url)) }
        return app.copy(name = project.name, author = app.url.trimEnd('/').substringBeforeLast('/').substringAfterLast('/'), summary = project.description.orEmpty())
    }

    /** The newest release with a file for this phone. Null when there is none. */
    suspend fun newest(app: LinkApp): Release? = when (app.site) {
        Site.GitHub, Site.Forgejo -> read { LinkSources.newest(LinkSources.git(ask(LinkSources.releases(app))), app, abis) }
        Site.GitLab -> {
            val project = read { LinkSources.readProject(ask(LinkSources.project(app)!!)).id }
            read { LinkSources.newest(LinkSources.gitLab(ask(LinkSources.releases(app)), app.host, project), app, abis) }
        }
        // The files are only on the page of a version, so some of the newest are looked through.
        Site.SourceHut -> LinkSources.sourceHut(ask(LinkSources.releases(app))).take(5).firstNotNullOfOrNull { (version, page) ->
            val files = LinkSources.links(ask(page), page).map { ReleaseFile(LinkSources.fileName(it), it) }
            Release(version, files).takeIf { Files.choose(files, abis, app.files, app.chosen) != Choice.None }
        }
        Site.Page -> {
            var address = app.url
            for (step in app.steps) address = LinkSources.step(LinkSources.links(ask(address), address), step, app.pick) ?: throw NoAppException()
            LinkSources.page(LinkSources.links(ask(address), address), app)
        }
        Site.File -> http.get(app.url, method = "HEAD") { answer ->
            // Nothing says which version it is, but servers say when the file is another one.
            val sign = answer.header("ETag")?.trim('"') ?: answer.header("Last-Modified") ?: answer.header("Content-Length") ?: throw NoAppException()
            Release(sign, listOf(ReleaseFile(LinkSources.fileName(app.url), app.url, answer.header("Content-Length")?.toLongOrNull() ?: 0)), answer.headers.getDate("Last-Modified")?.time ?: 0)
        }
    }?.let { it.copy(files = it.files.filter { file -> file.name.endsWith(".apk", true) }.map { file -> file.copy(url = file.url.replaceFirst(Regex("^http://", RegexOption.IGNORE_CASE), "https://")) }, notes = it.notes.take(6000)) }

    private suspend fun ask(url: String): String {
        if (!url.startsWith("$GITHUB/")) return http.text(url) // with the slash: api.github.com.example.org is someone else
        val headers = mapOf("Accept" to "application/vnd.github+json") + token()?.let { mapOf("Authorization" to "Bearer $it") }.orEmpty()
        return http.text(api + url.removePrefix(GITHUB), headers)
    }

    private inline fun <T> read(parse: () -> T): T = try {
        parse()
    } catch (e: IllegalArgumentException) { // not the JSON that was expected
        throw IOException(e)
    }

    private companion object {
        const val GITHUB = "https://api.github.com"
    }
}

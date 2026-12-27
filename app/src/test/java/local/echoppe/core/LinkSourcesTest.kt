package local.echoppe.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkSourcesTest {
    private val phone = listOf("arm64-v8a")

    private fun app(url: String, site: Site = LinkApp.siteOf(url)!!) = LinkApp(LinkApp.project(url, site)!!, site)

    @Test
    fun knowsTheSite() {
        assertEquals("https://github.com/CommanderSouza/escale", app("https://www.github.com/CommanderSouza/escale/releases/tag/v1?x=1").url)
        assertEquals("https://gitlab.com/group/sub/project", app("https://gitlab.com/group/sub/project/-/releases").url)
        assertEquals("https://git.disroot.org/me/app", app("https://git.disroot.org/me/app.git").url)
        assertEquals("https://git.sr.ht/~me/app", app("https://sr.ht/~me/app/refs").url)
        assertEquals(Site.File, LinkApp.siteOf("https://example.org/latest/app.apk"))
        assertEquals(Site.GitHub, LinkApp.siteOf("https://github.com/me/app/releases/download/v1/app.apk"))
        assertNull(LinkApp.siteOf("https://example.org/downloads"))
        assertNull(LinkApp.project("https://github.com/me", Site.GitHub))
        assertNull(LinkApp.uri("not a link"))
    }

    @Test
    fun asksInTheRightPlace() {
        assertEquals("https://api.github.com/repos/me/app/releases?per_page=30", LinkSources.releases(app("https://github.com/me/app")))
        assertEquals("https://codeberg.org/api/v1/repos/me/app/releases?limit=30", LinkSources.releases(app("https://codeberg.org/me/app")))
        assertEquals("https://gitlab.com/api/v4/projects/a%2Fb%2Fc/releases?per_page=30", LinkSources.releases(app("https://gitlab.com/a/b/c")))
    }

    private val github = """[
        {"tag_name":"v2.0-beta","name":"2.0 beta","draft":false,"prerelease":true,"published_at":"2026-12-24T09:58:21Z","body":"Try it","assets":[{"name":"app.apk","size":5,"digest":null,"browser_download_url":"https://github.com/me/app/releases/download/v2.0-beta/app.apk"}]},
        {"tag_name":"v3.0","name":"unfinished","draft":true,"prerelease":false,"published_at":null,"assets":[]},
        {"tag_name":"v1.9","name":"Desktop 1.9","draft":false,"prerelease":false,"published_at":"2026-12-20T09:58:21Z","body":null,"assets":[{"name":"app.exe","size":5,"browser_download_url":"https://github.com/me/app/releases/download/v1.9/app.exe"}]},
        {"tag_name":"v1.8","name":"","draft":false,"prerelease":false,"published_at":"2026-12-01T00:00:00Z","body":"* Faster","author":{"login":"me"},"assets":[{"name":"app.apk","size":19,"digest":"sha256:3bf0d6abfeae2f401707b6d966be743bf0eee49c2561b9ba39073711f628937a","browser_download_url":"https://github.com/me/app/releases/download/v1.8/app.apk"}]}
    ]"""

    @Test
    fun gitHub() {
        val releases = LinkSources.git(github)
        val app = app("https://github.com/me/app")
        assertEquals(listOf("v2.0-beta", "v1.9", "v1.8"), releases.map { it.version })
        val stable = LinkSources.newest(releases, app, phone)!!
        assertEquals("v1.8", stable.version)
        assertEquals("* Faster", stable.notes)
        assertEquals(1796083200000, stable.time)
        assertEquals(ReleaseFile("app.apk", "https://github.com/me/app/releases/download/v1.8/app.apk", 19, "3bf0d6abfeae2f401707b6d966be743bf0eee49c2561b9ba39073711f628937a"), stable.files.single())
        assertEquals("v2.0-beta", LinkSources.newest(releases, app.copy(early = true), phone)!!.version)
        assertNull(LinkSources.newest(releases, app.copy(titles = "^Desktop"), phone))
        assertNull(LinkSources.newest(releases, app.copy(files = "foss"), phone))
    }

    @Test
    fun gitLab() {
        val releases = LinkSources.gitLab(
            """[{"tag_name":"4.8.4","name":"4.8.4","description":"[old.apk](/uploads/abc/AuroraStore-4.8.4.apk) and more","released_at":"2026-12-10T10:00:00.000Z","upcoming_release":false,
               "assets":{"count":5,"sources":[],"links":[{"id":1,"name":"Vanilla","url":"https://gitlab.com/x/-/package_files/1/download","direct_asset_url":"https://gitlab.com/x/-/releases/4.8.4/downloads/Aurora-vanilla.apk","link_type":"package"},
               {"id":2,"name":"Notes","url":"https://example.org/notes","link_type":"other"}]}}]""", "gitlab.com", 77,
        )
        assertEquals(
            listOf("Aurora-vanilla.apk" to "https://gitlab.com/x/-/releases/4.8.4/downloads/Aurora-vanilla.apk", "Notes" to "https://example.org/notes", "AuroraStore-4.8.4.apk" to "https://gitlab.com/-/project/77/uploads/abc/AuroraStore-4.8.4.apk"),
            releases.single().files.map { it.name to it.url },
        )
        assertTrue(releases.single().time > 0)
    }

    @Test
    fun sourceHut() {
        val feed = """<?xml version="1.0"?><rss version="2.0"><channel><title>refs</title><item><title>1.2.0</title><link>https://git.sr.ht/~me/app/refs/1.2.0</link><guid>https://git.sr.ht/~me/app/refs/1.2.0</guid></item></channel></rss>"""
        assertEquals(listOf("1.2.0" to "https://git.sr.ht/~me/app/refs/1.2.0"), LinkSources.sourceHut(feed))
    }

    @Test
    fun aPage() {
        val html = """<p><a href="files/app-1.9.0.apk">1.9</a><a href="/files/app-1.10.0-arm64-v8a.apk?dl=1">1.10</a><a href="/files/app-1.10.0-x86_64.apk">x86</a><a href="mailto:me">me</a><a>none</a><a href="files/other-9.apk">other</a>"""
        val links = LinkSources.links(html, "https://example.org/downloads/")
        val app = LinkApp("https://example.org/downloads/", Site.Page, files = "app-")
        val release = LinkSources.page(links, app)!!
        assertEquals("1.10.0", release.version)
        assertEquals(Choice.One(ReleaseFile("app-1.10.0-arm64-v8a.apk", "https://example.org/files/app-1.10.0-arm64-v8a.apk?dl=1")), Files.choose(release.files, phone))
        assertEquals("1.9.0", LinkSources.page(links, app.copy(pick = Pick.First))!!.version)
        assertNull(LinkSources.page(links, app.copy(files = "nothing")))
        assertEquals("https://example.org/v2/", LinkSources.step(listOf("https://example.org/about", "https://example.org/v1/", "https://example.org/v2/"), "/v\\d+/$", Pick.Version))
    }

    @Test
    fun theVersionInAnAddress() {
        assertEquals("7.31.2", LinkSources.version("https://updates.example.org/android/Example-Android-website-prod-universal-release-7.31.2.apk", ""))
        assertEquals("2.4", LinkSources.version("https://example.org/v2.4/app.apk", ""))
        assertEquals("99", LinkSources.version("https://example.org/build_99/app.apk", "build_(\\d+)"))
        assertEquals("example.org/app.apk", LinkSources.version("https://example.org/app.apk", ""))
    }
}

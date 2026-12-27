package local.echoppe.core

import local.echoppe.core.Versions.News
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OffersTest {
    private val phone = Device(36, listOf("arm64-v8a"))
    private val repo = Repo("f1", "https://one.example/repo")
    private val other = Repo("f2", "https://two.example/repo")
    private fun app(vararg versions: Pair<Long, String>) = RepoApp(Metadata(), versions.associate { (code, signer) ->
        "h$code" to RepoVersion(file = RepoFile("/$code.apk"), manifest = Manifest("1.$code", code, Manifest.Sdk(21, 35), signer = Manifest.Signer(listOf(signer))))
    })
    private fun installed(code: Long = 2, signer: String = "me", installer: String? = null) = Installed("org.a", "A", "1.$code", code, setOf(signer), installer)

    @Test
    fun onlyTheSameDeveloperCanUpdate() {
        val offer = Offers.of(repo, app(3L to "someone", 2L to "me"), installed(), phone, false)!!
        assertEquals(2, offer.code)
        assertFalse(offer.isUpdate)
        val foreign = Offers.of(repo, app(3L to "someone"), installed(), phone, false)!!
        assertEquals(false, foreign.same)
        assertFalse(foreign.isUpdate)
        assertTrue(Offers.of(repo, app(3L to "me"), installed(), phone, false)!!.isUpdate)
        assertEquals(3, Offers.of(repo, app(3L to "someone"), null, phone, false)!!.code)
    }

    @Test
    fun followsWhereAnAppPlainlyCameFrom() {
        val settings = Settings(repos = listOf(repo, other), play = true)
        val both = mapOf("f1" to app(3L to "fdroid"), "f2" to app(3L to "me"))
        assertEquals(Origin(Kind.Repo, "f2"), Offers.origin(installed(installer = "org.fdroid.fdroid"), settings, both))
        assertEquals(Origin(Kind.Repo, "f2"), Offers.origin(installed(), settings, both))
        assertEquals(Origin.Play, Offers.origin(installed(installer = "com.aurora.store"), settings, both))
        assertNull(Offers.origin(installed(installer = "com.aurora.store"), settings.copy(play = false), both), "Never another source instead")
        assertNull(Offers.origin(installed(installer = "dev.imranr.obtainium"), settings, both))
        assertNull(Offers.origin(installed(signer = "nobody"), settings, both))
        val link = LinkApp("https://github.com/me/a", Site.GitHub, "org.a")
        assertEquals(Origin(Kind.Link, link.url), Offers.origin(installed(installer = "dev.imranr.obtainium"), settings.copy(links = listOf(link)), both))
        val chosen = settings.copy(origins = mapOf("org.a" to Origin(Kind.Repo, "f1")))
        assertEquals(Origin(Kind.Repo, "f1"), Offers.origin(installed(), chosen, both))
        assertNull(Offers.origin(installed(), chosen.copy(repos = listOf(repo.copy(enabled = false), other)), both), "A source that is off is not replaced")
    }

    @Test
    fun play() {
        val app = PlayApp("org.a", "A", version = "2", code = 3, signers = setOf("me"))
        assertTrue(Offers.of(app, installed()).isUpdate)
        assertFalse(Offers.of(app.copy(signers = setOf("other")), installed()).isUpdate)
        assertFalse(Offers.of(app.copy(free = false), installed()).isUpdate, "Bought apps need the account that bought them")
        assertNull(Offers.of(app.copy(signers = emptySet()), installed()).same)
    }

    @Test
    fun links() {
        val link = LinkApp("https://github.com/me/a", Site.GitHub, "org.a")
        fun news(version: String, known: Versions.Known? = null) = Offers.of(link, LinkState(Release(version, emptyList()), known = known), installed())!!.news
        assertEquals(News.Yes, news("v1.3"))
        assertEquals(News.No, news("v1.2"))
        assertEquals(News.Unknown, news("spring"))
        assertEquals(News.No, news("spring", Versions.Known("spring", 2)))
        assertEquals(News.Yes, news("summer", Versions.Known("spring", 2)))
        val file = LinkApp("https://example.org/a.apk", Site.File, "org.a")
        val state = LinkState(Release("etag-9", emptyList()))
        assertEquals(News.Unknown, Offers.of(file, state, installed())!!.news)
        assertEquals("", Offers.of(file, state, installed())!!.version)
        assertEquals(News.No, Offers.of(file, state.copy(known = Versions.Known("etag-9", 2)), installed())!!.news)
        assertEquals(News.Yes, Offers.of(file, state.copy(known = Versions.Known("etag-8", 2)), installed())!!.news)
    }

    @Test
    fun refusals() {
        val here = installed(5)
        fun check(apk: Installed?, name: String? = "org.a", signers: Set<String> = emptySet(), code: Long? = null, before: Installed? = here) = Refusal.of(apk, before, name, signers, code)
        assertNull(check(installed(6)))
        assertNull(check(installed(5)))
        assertNull(check(installed(1, "new"), name = null, before = null))
        assertEquals(Refusal.NoApp, check(null))
        assertEquals(Refusal.NoApp, check(installed(6).copy(signers = emptySet())))
        assertEquals(Refusal.OtherApp, check(installed(6), name = "org.b"))
        assertEquals(Refusal.OtherSigner, check(installed(6, "thief")))
        assertEquals(Refusal.NotAnnounced, check(installed(6, "thief"), signers = setOf("me"), before = null))
        assertEquals(Refusal.NotAnnounced, check(installed(6), code = 7))
        assertEquals(Refusal.Older, check(installed(4)))
    }
}

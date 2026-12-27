package local.echoppe.core

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AskedTest {
    @Test
    fun apps() {
        for (link in listOf(
            "market://details?id=org.example.app&referrer=x", "https://play.google.com/store/apps/details?hl=pt&id=org.example.app", "https://f-droid.org/packages/org.example.app/",
            "https://f-droid.org/pt_BR/packages/org.example.app", "https://apt.izzysoft.de/packages/org.example.app/", "https://apt.izzysoft.de/fdroid/index/apk/org.example.app", "market://search?q=pname:org.example.app",
            "Example\nhttps://f-droid.org/packages/org.example.app/",
        )) assertEquals(Asked.App("org.example.app"), Asked.parse(link), link)
    }

    @Test
    fun theRest() {
        assertEquals(Asked.Search("notes app"), Asked.parse("market://search?q=notes%20app"))
        assertEquals(Asked.Repository(RepoLink("https://example.org/fdroid/repo", "ab".repeat(32))), Asked.parse("fdroidrepos://example.org/fdroid/repo?fingerprint=${"ab".repeat(32)}"))
        assertEquals(Asked.Repository(RepoLink("https://example.org/fdroid/repo")), Asked.parse("https://example.org/fdroid/repo"))
        assertEquals(Asked.Link("https://github.com/me/app"), Asked.parse("Look at this: https://github.com/me/app."))
        assertEquals(Asked.Link("https://github.com/me/app"), Asked.parse("obtainium://add/https://github.com/me/app"))
        assertNull(Asked.parse("just words"))
        assertNull(Asked.parse("https://play.google.com/store/apps/dev?id=5"))
        assertNull(Asked.parse("intent://x"))
    }
}

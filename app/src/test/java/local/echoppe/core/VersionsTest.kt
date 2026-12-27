package local.echoppe.core

import local.echoppe.core.Versions.News
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VersionsTest {
    private fun newer(a: String, b: String) {
        assertTrue("$a > $b", Versions.compare(a, b)!! > 0)
        assertTrue("$b < $a", Versions.compare(b, a)!! < 0)
    }

    @Test
    fun orders() {
        newer("1.10.0", "1.9.3")
        newer("v2.0", "1.99")
        newer("1.7.6", "1.7.6-beta.2")
        newer("1.7.6-beta.10", "1.7.6-beta.2")
        newer("2.0-rc1", "2.0-beta3")
        newer("2026.12.01", "2026.11.30")
        newer("app-2-v1.4.0", "app-2-v1.3.9")
    }

    @Test
    fun equals() {
        assertEquals(0, Versions.compare("v1.2", "1.2.0"))
        assertEquals(0, Versions.compare("release-0.24.0", "0.24.0"))
        assertEquals(0, Versions.compare("nightly", "nightly"))
        // What follows a finished version says nothing about its order
        assertEquals(0, Versions.compare("1.2.0-foss", "1.2.0"))
        assertEquals(0, Versions.compare("1.2.0+45", "1.2.0"))
    }

    @Test
    fun doesNotGuess() {
        assertNull(Versions.compare("latest", "1.2"))
        assertNull(Versions.compare("2026-12-01", "1.4.2"))
        assertNull(Versions.compare("20261201", "1.4.2"))
    }

    private val app = Installed("org.example", "Example", "1.4.2", 42)

    @Test
    fun news() {
        assertEquals(News.Yes, Versions.news("v1.5", app, null))
        assertEquals(News.No, Versions.news("v1.4.2", app, null))
        assertEquals(News.No, Versions.news("v1.4.1", app, null))
        assertEquals(News.Unknown, Versions.news("nightly-3", app.copy(version = "dev"), null))
    }

    @Test
    fun whatWasInstalledFromHereIsKnown() {
        // The version of the app does not have to look like that of the release
        val known = Versions.Known("build-17", 42)
        assertEquals(News.No, Versions.news("build-17", app, known))
        assertEquals(News.Yes, Versions.news("build-18", app, known))
        assertEquals(News.No, Versions.news("build-16", app, known)) // the newest was taken back
        // Another app store has updated it since
        assertEquals(News.No, Versions.news("1.4.2", app.copy(code = 43), Versions.Known("1.4.0", 42)))
    }
}

package local.echoppe.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RepoLinkTest {
    private val print = "3bf0d6abfeae2f401707b6d966be743bf0eee49c2561b9ba39073711f628937a"

    @Test
    fun everyWayToShareOne() {
        val izzy = RepoLink("https://apt.izzysoft.de/fdroid/repo", print)
        for (link in listOf(
            "https://apt.izzysoft.de/fdroid/repo?fingerprint=${print.uppercase()}",
            "fdroidrepos://apt.izzysoft.de/fdroid/repo/?fingerprint=$print",
            "FDROIDREPOS://APT.IZZYSOFT.DE/fdroid/repo?FINGERPRINT=$print",
            "https://fdroid.link/#https://apt.izzysoft.de/fdroid/repo?fingerprint=$print",
            "https://fdroid.link#https%3A%2F%2Fapt.izzysoft.de%2Ffdroid%2Frepo%3Ffingerprint%3D$print",
            "apt.izzysoft.de/fdroid/repo/index-v1.jar?fingerprint=$print",
        )) assertEquals(link, izzy, RepoLink.parse(link))
    }

    @Test
    fun theRest() {
        assertEquals(RepoLink("https://192.168.1.2:8080/fdroid/repo", null), RepoLink.parse("fdroidrepo://192.168.1.2:8080/fdroid/repo"))
        assertEquals(RepoLink("https://example.org/repo", null, "me", "p@ss"), RepoLink.parse("https://me:p%40ss@example.org/repo"))
        assertEquals(listOf("https://example.org/fdroid/repo", "https://example.org/repo", "https://example.org"), RepoLink.parse("example.org")!!.candidates)
        assertEquals(listOf("https://example.org/fdroid/repo"), RepoLink.parse("https://example.org/fdroid/repo")!!.candidates)
    }

    @Test
    fun whatIsNone() {
        for (text in listOf("", "firefox", "two words.org", "ftp://example.org/repo", "https://")) assertNull(text, RepoLink.parse(text))
        assertNull(RepoLink.parse("https://example.org/repo?fingerprint=1234")!!.fingerprint)
    }

    @Test
    fun fingerprints() {
        assertEquals(print, RepoLink.fingerprint(print.uppercase().chunked(2).joinToString(":")))
        assertEquals(print, RepoLink.fingerprint(print.chunked(4).joinToString(" ")))
        assertNull(RepoLink.fingerprint(print.drop(1)))
    }
}

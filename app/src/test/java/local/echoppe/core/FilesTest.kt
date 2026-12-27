package local.echoppe.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FilesTest {
    private val phone = listOf("arm64-v8a", "armeabi-v7a", "armeabi")

    private fun files(vararg names: String) = names.map { ReleaseFile(it, "https://example.org/$it") }

    private fun chosen(vararg names: String, filter: String = "", before: String = "") = when (val choice = Files.choose(files(*names), phone, filter, before)) {
        is Choice.One -> choice.file.name
        is Choice.Several -> choice.files.joinToString("|") { it.name }
        Choice.None -> null
    }

    @Test
    fun theOnlyOne() {
        assertEquals("app-1.2.apk", chosen("app-1.2.apk", "app-1.2.apk.sha256", "source.zip", "app-1.2.aab"))
        assertEquals(null, chosen("source.zip"))
    }

    @Test
    fun forTheProcessor() {
        assertEquals("app-arm64-v8a-release.apk", chosen("app-arm64-v8a-release.apk", "app-armeabi-v7a-release.apk", "app-x86_64-release.apk", "app-universal-release.apk"))
        assertEquals("app_aarch64.apk", chosen("app_aarch64.apk", "app_arm.apk", "app_x86.apk"))
        assertEquals("app-armeabi-v7a.apk", chosen("app-armeabi-v7a.apk", "app-x86.apk", "app-x86_64.apk"))
        assertEquals("app.apk", chosen("app.apk", "app-x86_64.apk"))
        assertEquals(null, chosen("app-x86_64.apk", "app-x86.apk"))
        assertEquals("harmony.apk", chosen("harmony.apk")) // no processor in there
    }

    @Test
    fun leavesOutWhatIsForDevelopers() {
        assertEquals("app-release.apk", chosen("app-release.apk", "app-debug.apk"))
        assertEquals("app-debug.apk", chosen("app-debug.apk"))
    }

    @Test
    fun asksWhenNamesDoNotTell() {
        assertEquals("app-foss.apk|app-play.apk", chosen("app-foss.apk", "app-play.apk"))
        assertEquals("app-foss.apk", chosen("app-foss.apk", "app-play.apk", filter = "foss"))
        assertEquals("app-play.apk", chosen("app-foss.apk", "app-play.apk", filter = "^(?!.*(?:foss)).*$"))
    }

    @Test
    fun remembersTheKindOfFile() {
        val before = Files.shape("app-foss-1.2.apk")
        assertEquals("app-foss-1.10.3.apk", chosen("app-foss-1.10.3.apk", "app-play-1.10.3.apk", before = before))
        assertEquals("app-a.apk|app-b.apk", chosen("app-a.apk", "app-b.apk", before = before)) // they are called something else now
        assertNotEquals(Files.shape("app-arm64-v8a-1.0.apk"), Files.shape("app-armeabi-v7a-1.0.apk"))
        assertTrue(Files.shape("app-arm64-v8a-1.0.apk") == Files.shape("app-arm64-v8a-2.13.apk"))
    }

    @Test
    fun aBrokenPatternIsText() = assertEquals("app[1.apk", chosen("app[1.apk", "other.apk", filter = "app["))
}

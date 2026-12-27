package local.echoppe.android

import com.aurora.gplayapi.device.DeviceRegistry
import com.aurora.gplayapi.net.HttpEngine
import com.aurora.gplayapi.net.HttpResponse
import com.aurora.gplayapi.session.AnonymousSession
import com.aurora.gplayapi.session.PlaySessions
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** With answers of Google that Aurora's library recorded. Google itself is never asked here. */
class PlayTest {
    private val asked = mutableListOf<String>()
    private var forgotten = 0

    private fun play(code: Int = 200, answer: (String) -> String) = Play(
        HttpEngine { request ->
            asked += request.url + "?" + request.query.entries.joinToString("&")
            HttpResponse(if (code != 200 && forgotten == 0) code else 200, javaClass.getResourceAsStream("/play/${answer(request.url)}.pb")!!.readBytes())
        },
        PlaySessions { AnonymousSession(DeviceRegistry.default, Locale.US, gsfId = "1", deviceConfigToken = "a", checkinConsistencyToken = "b") }, { Locale.US },
    ) { forgotten++ }

    @Test
    fun readsAnApp() = runBlocking {
        val app = play { "getitems-spotify" }.details("com.spotify.music")!!
        assertEquals("com.spotify.music", app.packageName)
        assertEquals("Spotify AB", app.developer)
        assertTrue(app.code > 0 && app.version.isNotEmpty() && app.free && app.available)
        assertTrue(app.icon!!.startsWith("https://") && app.screenshots.isNotEmpty() && app.description.isNotEmpty())
        assertTrue(app.signers.isNotEmpty() && app.signers.all { it.length == 64 }, app.signers.toString())
    }

    @Test
    fun buysNothing() = runBlocking {
        val play = play { "getitems-spotify" }
        val paid = play.details("com.spotify.music")!!.copy(free = false, price = "$1")
        asked.clear()
        assertTrue(assertFailsWith<PlayRefusedException> { play.files(paid, null) }.paid)
        assertEquals(emptyList(), asked, "Not even a try")
    }

    @Test
    fun getsAllParts() = runBlocking {
        val play = play { if ("delivery" in it) "delivery-split" else "getitems-spotify" }
        val files = play.files(play.details("com.spotify.music")!!, "hash")
        assertTrue("ch=hash" in asked.last(), asked.last())
        assertEquals(1, files.count { it.type == com.aurora.gplayapi.model.AppFile.Type.BASE })
        assertTrue(files.size > 1)
        assertTrue(files.all { it.url.startsWith("https://") && it.size > 0 && (it.sha256.length == 64 || it.sha1.length == 40) }, files.toString())
    }

    @Test
    fun checksInAnewWhenGoogleForgot() = runBlocking {
        assertEquals("com.spotify.music", play(401) { "getitems-spotify" }.details("com.spotify.music")?.packageName)
        assertEquals(1, forgotten)
    }
}

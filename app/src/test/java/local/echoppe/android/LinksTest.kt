package local.echoppe.android

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import local.echoppe.core.LinkApp
import local.echoppe.core.Site
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LinksTest {
    private class Answer(val status: Int, val text: String, val headers: Map<String, String> = emptyMap())

    private val answers = mutableMapOf<String, Answer>()
    private val tokens = mutableListOf<String?>()
    private lateinit var server: HttpServer
    private val address get() = "http://127.0.0.1:${server.address.port}"
    private val links get() = Links(Http(), listOf("arm64-v8a"), address) { "secret" }

    @Before
    fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { call ->
                tokens += call.requestHeaders.getFirst("Authorization")
                val answer = answers[call.requestURI.path] ?: Answer(404, "")
                answer.headers.forEach(call.responseHeaders::add)
                val head = call.requestMethod == "HEAD"
                call.sendResponseHeaders(answer.status, if (head || answer.text.isEmpty()) -1 else answer.text.toByteArray().size.toLong())
                if (!head) call.responseBody.write(answer.text.toByteArray())
                call.close()
            }
            start()
        }
    }

    @After
    fun stop() = server.stop(0)

    @Test
    fun gitHub() = runBlocking {
        answers["/repos/me/app"] = Answer(200, """{"id":1,"name":"app","description":"An app"}""")
        answers["/repos/me/app/releases"] = Answer(200, """[{"tag_name":"v2-beta","prerelease":true,"assets":[{"name":"app.apk","browser_download_url":"https://x/b.apk"}]},
            {"tag_name":"v1.1","assets":[{"name":"source.zip","browser_download_url":"https://x/s.zip"}]},
            {"tag_name":"v1","published_at":"2026-01-02T03:04:05Z","body":"News","assets":[{"name":"app-arm64-v8a.apk","browser_download_url":"https://x/a.apk","size":3,"digest":"sha256:${"a".repeat(64)}"},{"name":"app.aab","browser_download_url":"https://x/a.aab"}]}]""")
        val app = links.look("github.com/me/app/releases/latest")
        assertEquals(LinkApp("https://github.com/me/app", Site.GitHub, name = "app", author = "me", summary = "An app"), app)
        val release = links.newest(app)!!
        assertEquals("v1", release.version)
        assertEquals("a".repeat(64), release.files.single().sha256)
        assertEquals("v2-beta", links.newest(app.copy(early = true))?.version)
        assertTrue(tokens.all { it == "Bearer secret" })
    }

    @Test
    fun gitHubSaysWhenItHadEnough() = runBlocking {
        answers["/repos/me/app/releases"] = Answer(403, "{}", mapOf("X-RateLimit-Remaining" to "0", "X-RateLimit-Reset" to "1000"))
        val error = assertFailsWith<HttpException> { links.newest(LinkApp("https://github.com/me/app", Site.GitHub)) }
        assertEquals(1_000_000, error.until)
    }

    @Test
    fun aPageInSteps() = runBlocking {
        answers["/downloads"] = Answer(200, """<a href="/v1.9/">old</a> <a href="/v1.10/">new</a> <a href="/about">about</a>""")
        answers["/v1.10/"] = Answer(200, """<a href="app-1.10-arm64.apk?x=1">A</a><a href="app-1.10-x86.apk">B</a><a href="app-1.9-arm64.apk">C</a>""")
        val release = links.newest(LinkApp("$address/downloads", Site.Page, steps = listOf("/v[0-9.]+/$")))!!
        assertEquals("1.10", release.version)
        assertEquals(listOf("app-1.10-arm64.apk", "app-1.10-x86.apk"), release.files.map { it.name })
        assertTrue(release.files.all { it.url.startsWith("https://") }, "Also when the page says http")
        assertTrue(tokens.all { it == null }, "Only GitHub gets its token")
        assertFailsWith<Links.NoAppException> { links.newest(LinkApp("$address/downloads", Site.Page, steps = listOf("nothing"))) }
        assertNull(links.newest(LinkApp("$address/downloads", Site.Page)))
    }

    @Test
    fun gitHubsTokenGoesToNobodyElse() = runBlocking {
        val seen = mutableListOf<Pair<String, String?>>()
        val http = Http(OkHttpClient.Builder().addInterceptor { chain ->
            seen += chain.request().url.host to chain.request().header("Authorization")
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK").body("".toResponseBody()).build()
        }.build())
        val links = Links(http, listOf("arm64-v8a")) { "secret" }
        links.newest(LinkApp("https://api.github.com.example.org/apps", Site.Page))
        links.newest(LinkApp("https://api.github.com@example.org/apps", Site.Page))
        assertEquals(listOf<Pair<String, String?>>("api.github.com.example.org" to null, "example.org" to null), seen)
    }

    @Test
    fun aFileThatIsAlwaysTheSameAddress() = runBlocking {
        answers["/app.apk"] = Answer(200, "x", mapOf("ETag" to "\"one\"", "Last-Modified" to "Fri, 02 Jan 2026 03:04:05 GMT"))
        val release = links.newest(LinkApp("$address/app.apk", Site.File))!!
        assertEquals("one", release.version)
        assertEquals(1767323045000, release.time)
    }

    @Test
    fun leavesOutSitesThatHandOutOthersApps() = runBlocking {
        assertTrue(assertFailsWith<Links.NoAppException> { links.look("https://www.apkmirror.com/apk/x") }.handedOn)
        assertTrue(assertFailsWith<Links.NoAppException> { links.look("https://WWW.APKMirror.com/apk/x") }.handedOn)
        assertFailsWith<Links.NoAppException> { links.look("https://github.com/me") }
        Unit
    }
}

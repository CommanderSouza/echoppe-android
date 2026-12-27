package local.echoppe.android

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import local.echoppe.core.Device
import local.echoppe.core.Repo
import local.echoppe.core.RepoFile
import local.echoppe.core.RepoLink
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.security.KeyStore
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A repository on this computer, signed with a key made for these tests. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RepositoriesTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val files = mutableMapOf<String, ByteArray>()
    private val asked = mutableListOf<String>()
    private lateinit var server: HttpServer
    private lateinit var address: String
    private lateinit var catalogue: Catalogue
    private lateinit var repositories: Repositories
    private var languages = listOf("pt-BR", "en-US")
    private val keys = KeyStore.getInstance("PKCS12").apply { load(RepositoriesTest::class.java.getResourceAsStream("/repo.p12"), "escale".toCharArray()) }
    private val fingerprint = fingerprint("repo")

    @Before
    fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { call ->
                val path = call.requestURI.path
                asked += path
                val answer = files[path]
                val etag = answer?.let { "\"${sha256(it)}\"" }
                when {
                    answer == null -> call.sendResponseHeaders(404, -1)
                    call.requestHeaders.getFirst("If-None-Match") == etag -> call.sendResponseHeaders(304, -1)
                    else -> {
                        call.responseHeaders.add("ETag", etag)
                        call.sendResponseHeaders(200, answer.size.toLong())
                        call.responseBody.write(answer)
                    }
                }
                call.close()
            }
            start()
        }
        address = "http://127.0.0.1:${server.address.port}/fdroid/repo"
        catalogue = Catalogue(context, null)
        repositories = Repositories(Http(), catalogue, context.cacheDir, { it }, { languages })
    }

    @After
    fun stop() {
        server.stop(0)
        catalogue.close()
    }

    private fun fingerprint(alias: String) = sha256(keys.getCertificate(alias).encoded)

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).hex()

    /** Signs with Java's own tool: its library does not work inside Robolectric. */
    private fun signed(entry: String, text: String, alias: String = "repo", hash: String = "SHA-256"): ByteArray {
        val jar = File.createTempFile("index", ".jar")
        ZipOutputStream(jar.outputStream()).use { it.putNextEntry(ZipEntry(entry)); it.write(text.toByteArray()) }
        val store = File.createTempFile("repo", ".p12").apply { writeBytes(RepositoriesTest::class.java.getResourceAsStream("/repo.p12")!!.readBytes()) }
        val tool = File(System.getProperty("java.home"), "bin/jarsigner").path
        val signing = ProcessBuilder(tool, "-keystore", store.path, "-storepass", "escale", "-digestalg", hash, jar.path, alias).redirectErrorStream(true).start()
        val answer = signing.inputStream.bufferedReader().readText()
        check(signing.waitFor() == 0) { answer }
        return jar.readBytes().also { jar.delete(); store.delete() }
    }

    private fun version(code: Int, signer: String = "aa", channel: String? = null) =
        """{"added":1,"file":{"name":"/org.a_$code.apk","sha256":"${"0".repeat(64)}","size":5},"src":{"name":"/x"},"manifest":{"versionName":"1.$code","versionCode":$code,"usesSdk":{"minSdkVersion":21,"targetSdkVersion":35},"signer":{"sha256":["$signer"]}}${if (channel == null) "" else ""","releaseChannels":["$channel"]"""}}"""

    private fun app(name: String, versions: String) =
        """{"metadata":{"name":{"en-US":"$name","de":"$name (de)"},"summary":{"en-US":"Reads things","pt-BR":"Lê coisas"},"added":1,"lastUpdated":2,"preferredSigner":"aa"},"versions":{$versions}}"""

    private fun put(timestamp: Long, index: String, diffs: Map<Long, String> = emptyMap(), alias: String = "repo") {
        fun file(name: String, text: String): String {
            files["/fdroid/repo$name"] = text.toByteArray()
            return """{"name":"$name","sha256":"${sha256(text.toByteArray())}","size":${text.toByteArray().size}}"""
        }
        val changes = diffs.entries.joinToString(",") { (from, text) -> """"$from":${file("/diff/$from.json", text)}""" }
        files["/fdroid/repo/entry.jar"] = signed("entry.json", """{"timestamp":$timestamp,"version":20002,"index":${file("/index-v2.json", index)},"diffs":{$changes}}""", alias)
    }

    private val repo get() = Repo(fingerprint, address)
    private val first = """{"repo":{"name":{"en-US":"Test"}},"packages":{"org.a":${app("Reader", """"h1":${version(1)}""")},"org.b":${app("Other", """"h2":${version(2)}""")}}}"""

    @Test
    fun readsSearchesAndTrims() = runBlocking {
        put(100, first)
        assertTrue(repositories.update(repo))
        val found = catalogue.search("LE coisas", listOf(fingerprint))
        assertEquals(setOf("org.a", "org.b"), found.map { it.packageName }.toSet())
        assertEquals("Lê coisas", found.first().summary)
        assertEquals(listOf("org.a"), catalogue.search("read org.a", listOf(fingerprint)).map { it.packageName })
        assertEquals(emptyList(), catalogue.search("100%", listOf(fingerprint)))
        assertNull(catalogue.app("org.a", listOf(fingerprint)).getValue(fingerprint).metadata.name["de"])
        assertEquals("Test", catalogue.state(fingerprint).info.name["en-US"])
        assertFalse(repositories.update(repo), "Nothing new, so nothing is read")
    }

    @Test
    fun appliesAChange() = runBlocking {
        put(100, first)
        repositories.update(repo)
        asked.clear()
        put(200, "unused", mapOf(100L to """{"packages":{"org.b":null,"org.a":{"versions":{"h3":${version(3)}}}}}"""))
        assertTrue(repositories.update(repo))
        assertFalse("/fdroid/repo/index-v2.json" in asked)
        val app = catalogue.app("org.a", listOf(fingerprint)).getValue(fingerprint)
        assertEquals(listOf(3L, 1L), app.sorted.map { it.manifest.versionCode })
        assertEquals(1, catalogue.state(fingerprint).apps)
    }

    @Test
    fun readsAllAgainInAnotherLanguage() = runBlocking {
        put(100, first)
        repositories.update(repo)
        languages = listOf("de")
        assertTrue(repositories.update(repo))
        assertEquals("Reader (de)", catalogue.search("reader", listOf(fingerprint)).single().name)
    }

    @Test
    fun refusesWhatIsNotSignedAsExpected() = runBlocking {
        put(100, first, alias = "other")
        assertFailsWith<SignedJar.BadSignatureException> { repositories.update(repo) }
        assertEquals(0, catalogue.state(fingerprint).apps)
    }

    @Test
    fun refusesAWeakHash() = runBlocking {
        files["/fdroid/repo/entry.jar"] = signed("entry.json", """{"timestamp":1,"index":{"name":"/index-v2.json"}}""", hash = "SHA-1")
        assertFailsWith<SignedJar.BadSignatureException> { repositories.update(repo) }
        Unit
    }

    @Test
    fun refusesAnIndexThatIsNotTheAnnouncedOne() = runBlocking {
        put(100, first)
        files["/fdroid/repo/index-v2.json"] = first.replace("Reader", "Malware").toByteArray()
        assertFailsWith<WrongFileException> { repositories.update(repo) }
        assertEquals(0, catalogue.state(fingerprint).apps)
    }

    @Test
    fun refusesAnOlderIndex() = runBlocking {
        put(200, first)
        repositories.update(repo)
        put(100, first)
        assertFailsWith<WrongFileException> { repositories.update(repo) }
        assertEquals(200, catalogue.state(fingerprint).timestamp)
    }

    @Test
    fun looksBehindALink() = runBlocking {
        put(100, first)
        val site = address.removeSuffix("/fdroid/repo")
        val found = repositories.look(RepoLink(site)) { it }
        assertEquals(address, found.repo.address)
        assertEquals(fingerprint, found.repo.fingerprint)
        assertFalse(found.vouched)
        assertFailsWith<SignedJar.BadSignatureException> { repositories.look(RepoLink(site, fingerprint("other"))) { it } }
        assertFailsWith<Repositories.NoRepositoryException> { repositories.look(RepoLink("$site/nothing")) { it } }
        Unit
    }

    @Test
    fun readsTheOldIndex() = runBlocking {
        val hash = "b".repeat(64)
        files["/fdroid/repo/index-v1.jar"] = signed(
            "index-v1.json",
            """{"repo":{"timestamp":5,"version":20,"name":"Small one","mirrors":["https://m.example/repo"]},
            "apps":[{"packageName":"org.c","suggestedVersionCode":"7","name":"Plain","license":"MIT","added":3,"lastUpdated":4,"localized":{"pt-BR":{"summary":"Resumo","icon":"i.png","phoneScreenshots":["1.png"],"whatsNew":"Novo"}}}],
            "packages":{"org.c":[{"versionCode":7,"versionName":"0.7","apkName":"c_7.apk","hash":"$hash","hashType":"sha256","size":9,"minSdkVersion":"21","targetSdkVersion":35,"signer":"cc","uses-permission":[["android.permission.INTERNET",null]]},
            {"versionCode":6,"apkName":"c_6.apk","hash":"00","hashType":"md5"}]}}""",
        )
        assertTrue(repositories.update(repo))
        val app = catalogue.app("org.c", listOf(fingerprint)).getValue(fingerprint)
        val version = app.best(Device(36, listOf("arm64-v8a")))!!
        assertEquals(RepoFile("/c_7.apk", hash, 9), version.file)
        assertEquals("Novo", version.whatsNew["pt-BR"])
        assertEquals("/org.c/pt-BR/i.png", app.metadata.icon["pt-BR"]?.name)
        assertEquals("/org.c/pt-BR/phoneScreenshots/1.png", app.metadata.screenshots["phone"]?.get("pt-BR")?.single()?.name)
        assertEquals("android.permission.INTERNET", version.manifest.usesPermission.single().name)
        assertEquals("Plain", catalogue.latest(listOf(fingerprint)).single().name)
    }

    @Test
    fun aRepositoryThatDescribesItselfWronglyGetsNotIn() = runBlocking {
        put(100, """{"repo":{"name":"no map"},"packages":{}}""")
        assertFailsWith<IOException> { repositories.update(repo) }
        assertEquals(0, catalogue.state(fingerprint).timestamp)
        files.clear()
        files["/fdroid/repo/index-v1.jar"] = signed("index-v1.json", """{"repo":{"timestamp":5,"name":["no text"]}}""")
        assertFailsWith<IOException> { repositories.look(RepoLink(address)) { it } }
        Unit
    }

    @Test
    fun readsNoEndlessIndex() = runBlocking {
        files["/fdroid/repo/entry.jar"] = ByteArray(2 shl 20)
        assertFailsWith<WrongFileException> { repositories.update(repo) }
        files["/fdroid/repo/entry.jar"] = signed("entry.json", " ".repeat(2 shl 20))
        assertFailsWith<WrongFileException> { repositories.update(repo) }
        Unit
    }

    @Test
    fun picksTheVersionForThePhone() = runBlocking {
        put(100, """{"packages":{"org.a":${app("Reader", """"h1":${version(1)},"h2":${version(2, "bb")},"h3":${version(3, channel = "Beta")}""")}}}""")
        repositories.update(repo)
        val app = catalogue.app("org.a", listOf(fingerprint)).getValue(fingerprint)
        val phone = Device(36, listOf("arm64-v8a"))
        assertEquals(1, app.best(phone)?.manifest?.versionCode)
        assertEquals(3, app.best(phone, beta = true)?.manifest?.versionCode)
        assertEquals(2, app.best(phone, setOf("bb"))?.manifest?.versionCode)
        assertNull(app.best(phone, setOf("dd")))
        assertNull(app.best(Device(20, emptyList())))
    }

    @Test
    fun readsARepositoryOfToday() {
        val jar = File.createTempFile("entry", ".jar").apply { writeBytes(RepositoriesTest::class.java.getResourceAsStream("/guardianproject_entry.jar")!!.readBytes()) }
        assertEquals("b7c2eefd8dac7806af67dfcd92eb18126bc08312a7f2d6f3862e46013c7a6135", SignedJar.read(jar, "entry.json", null).fingerprint)
    }
}

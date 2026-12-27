package local.echoppe.android

import android.content.Context
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import local.echoppe.core.Installed
import local.echoppe.core.Kind
import local.echoppe.core.KnownRepos
import local.echoppe.core.LinkApp
import local.echoppe.core.LinkState
import local.echoppe.core.Manifest
import local.echoppe.core.Metadata
import local.echoppe.core.Offer
import local.echoppe.core.Origin
import local.echoppe.core.PlayApp
import local.echoppe.core.Release
import local.echoppe.core.ReleaseFile
import local.echoppe.core.RepoApp
import local.echoppe.core.RepoFile
import local.echoppe.core.RepoVersion
import local.echoppe.core.Settings
import local.echoppe.core.Site
import local.echoppe.core.Versions
import local.escale.theme.EscaleTheme
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The main screens with made-up apps, drawn on the JVM in light and dark and with Escale's square and round corners.
 * `gradle :app:recordRoborazziDebug` redraws src/test/screenshots.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w400dp-h800dp-xhdpi")
class ScreensTest(private val dark: Boolean, private val corner: Int) {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val name = (if (dark) "dark" else "light") + "_r$corner"

    @Before
    fun setUp() {
        if (dark) RuntimeEnvironment.setQualifiers("+night")
        SampleTheme.use(context, corner)
        Store.init(context)
    }

    private fun shoot(file: String, prepare: Nav.() -> Unit = {}, content: @Composable () -> Unit) = captureRoboImage("src/test/screenshots/${file}_$name.png") {
        EscaleTheme {
            val scope = rememberCoroutineScope()
            val nav = remember { Nav(scope, SnackbarHostState()).apply(prepare) }
            CompositionLocalProvider(LocalNav provides nav) { content() }
        }
    }

    private val fdroid = Origin(Kind.Repo, KnownRepos.fdroid.fingerprint)
    private val izzy = Origin(Kind.Repo, KnownRepos.all[1].fingerprint)
    private val link = LinkApp("https://github.com/example/carnet", Site.GitHub, "org.carnet", "Carnet", "example", "Notes in Markdown")
    private fun app(id: String, name: String, version: String, code: Long = 10) = Installed("org.$id", name, version, code, setOf("aa"))
    private val installed = listOf(app("atlas", "Atlas Maps", "4.2.0"), app("carnet", "Carnet", "1.8"), app("radio", "Radio", "2.0"), app("mystery", "Mystery", "0.3"))
    private val state = State(
        Settings(repos = KnownRepos.all.take(2), links = listOf(link), play = true, welcomed = true),
        Found(mapOf(link.url to LinkState(Release("v1.9.1", listOf(ReleaseFile("carnet.apk", "https://x/carnet.apk", 5_300_000)), 1_766_000_000_000, "## New\n- Faster search\n- [Docs](https://example.org)"), 1)), emptyMap(), 1_767_000_000_000, mapOf(izzy.key to "The server cannot be reached")),
        installed.associateBy { it.name }, mapOf("org.atlas" to fdroid, "org.carnet" to Origin(Kind.Link, link.url), "org.radio" to Origin.Play),
        listOf(
            Update(installed[0], Offer(fdroid, "4.3.1", 12, 48_000_000, 1_766_500_000_000)), Update(installed[1], Offer(Origin(Kind.Link, link.url), "v1.9.1", null, 5_300_000)),
            Update(installed[2], Offer(Origin.Play, "2.1", 12, 9_000_000)),
        ),
        mapOf("org.atlas" to Work.Loading(20_000_000, 48_000_000)), mapOf("org.radio" to reason(RefusedException(local.echoppe.core.Refusal.OtherSigner))),
        mapOf(KnownRepos.fdroid.fingerprint to RepoState(1, checked = System.currentTimeMillis() - 7_200_000, apps = 4123)), access = Access.Ready, loaded = true,
    )

    @Test fun updates() = shoot("updates") { MainList(state, null, emptyList()) }

    @Test fun updatesWithoutShizuku() = shoot("updates_none", { view = 0 }) { MainList(state.copy(updates = emptyList(), found = state.found.copy(silent = emptyMap()), access = Access.NotRunning), null, emptyList()) }

    @Test fun installedApps() = shoot("installed", { view = 1 }) { MainList(state, null, emptyList()) }

    @Test fun search() = shoot("search", { query = "maps" }) {
        MainList(state, Results(listOf(
            Hit("org.atlas", "org.atlas", "Atlas Maps", "Maps without a connection", null, listOf(fdroid, Origin.Play)), Hit("org.trails", "org.trails", "Trails", "Hiking maps and tracks", null, listOf(izzy)),
            Hit("com.transit", "com.transit", "Transit", "Example Inc.", null, listOf(Origin.Play)),
        ), false), emptyList()) // a bar that runs would never let the picture be taken
    }

    @Test fun app() {
        fun version(name: String, code: Long, signer: String) = RepoVersion(1_766_500_000_000, RepoFile("/a_$code.apk", size = 48_000_000), Manifest(name, code, Manifest.Sdk(26, 36), signer = Manifest.Signer(listOf(signer)), usesPermission = listOf(Manifest.Named("android.permission.INTERNET"))), whatsNew = mapOf("en-US" to "• Offline routes\n• Smaller downloads"))
        val app = RepoApp(
            Metadata(mapOf("en-US" to "Atlas Maps"), mapOf("en-US" to "Maps without a connection"), mapOf("en-US" to "Shows maps, finds places and plans routes, all on the phone.\n\nIt keeps no account and no history. More at https://atlas.example."), webSite = "https://atlas.example", sourceCode = "https://codeberg.org/example/atlas", license = "GPL-3.0-or-later", authorName = "Example"),
            mapOf("a" to version("4.3.1", 12, "aa"), "b" to version("4.2.0", 10, "aa"), "c" to version("4.1.0", 9, "aa")),
        )
        val about = About("org.atlas", "org.atlas", mapOf(KnownRepos.fdroid to app), play = PlayApp("org.atlas", "Atlas", version = "4.4", code = 13, size = 61_000_000, signers = setOf("bb")))
        val now = state.copy(works = emptyMap())
        shoot("app") { AppPage(now, about, Store.offers(about, now)) }
    }

    @Test fun linkApp() = shoot("app_link") { state.copy(works = emptyMap()).let { now -> About("org.carnet", "org.carnet", link = link).let { AppPage(now, it, Store.offers(it, now)) } } }

    @Test fun sources() = shoot("sources") { SourcesScreen(state) }

    @Test fun repository() = shoot("repository") { RepositoryScreen(state, KnownRepos.fdroid.fingerprint) }

    @Test fun settings() = shoot("settings") { SettingsScreen(state) }

    @Test fun welcome() = shoot("welcome") { Welcome(state.copy(settings = Settings(), access = Access.NotAllowed)) }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0} corner={1}")
        fun cases() = listOf(arrayOf<Any>(false, 0), arrayOf<Any>(false, 24), arrayOf<Any>(true, 0), arrayOf<Any>(true, 24))
    }
}

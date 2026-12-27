package local.echoppe.android

import android.app.SearchManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import local.echoppe.core.Asked
import local.escale.theme.EscaleTheme

class MainActivity : ComponentActivity() {
    /** What other apps asked for, until the store has dealt with it. */
    private val asked = mutableStateListOf<Asked?>()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        Store.init(this)
        if (savedInstanceState == null) read(intent)
        setContent { EscaleTheme { Root(asked) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        read(intent)
    }

    private fun read(intent: Intent) {
        val query = intent.getStringExtra(SearchManager.QUERY)
        when (intent.action) {
            Intent.ACTION_VIEW -> asked += intent.dataString?.let(Asked::parse) ?: return Store.say("The store does not know this kind of link")
            Intent.ACTION_SEND -> asked += intent.getStringExtra(Intent.EXTRA_TEXT)?.let(Asked::parse) ?: return Store.say("There is no link in this that the store knows")
            Intent.ACTION_SEARCH -> if (query != null) asked += Asked.Search(query)
            Intent.ACTION_SHOW_APP_INFO -> intent.getStringExtra(Intent.EXTRA_PACKAGE_NAME)?.let { asked += Asked.App(it) }
            ACTION_UPDATES -> asked += null
        }
    }

    override fun onStart() {
        super.onStart()
        Store.open = true
        Store.shizuku.refresh()
        Store.checkIfOld()
        News.clear(this)
    }

    override fun onStop() {
        super.onStop()
        Store.open = false
    }

    companion object {
        /** Opens the list of updates. */
        const val ACTION_UPDATES = "local.echoppe.action.UPDATES"
    }
}

sealed interface Screen {
    data class App(val key: String) : Screen
    data object Sources : Screen
    data class Repository(val fingerprint: String) : Screen
    data class Rules(val url: String) : Screen
    data object Settings : Screen
}

/** Where the screens go, and how they tell what happened. */
class Nav(private val scope: CoroutineScope, val snack: SnackbarHostState) {
    val stack: SnapshotStateList<Screen> = mutableStateListOf()

    /** Sources that wait for the user's word, one dialog after the other. */
    val adding: SnapshotStateList<Asked> = mutableStateListOf()

    /** What the main screen shows. */
    var query by mutableStateOf("")
    var view by mutableIntStateOf(0)

    fun go(screen: Screen) {
        if (stack.lastOrNull() != screen) stack += screen
    }

    fun back() {
        stack.removeLastOrNull()
    }

    fun say(text: String) {
        scope.launch {
            snack.currentSnackbarData?.dismiss()
            snack.showSnackbar(text)
        }
    }

    /** Runs something that may fail, and tells when it did. */
    fun run(block: suspend () -> Unit) {
        scope.launch {
            try {
                block()
            } catch (e: java.io.IOException) {
                say(reason(e))
            }
        }
    }

    /** Null stands for the list of updates. */
    fun open(asked: Asked?) {
        when (asked) {
            is Asked.App -> go(Screen.App(asked.packageName))
            is Asked.Search -> {
                stack.clear()
                query = asked.query
            }
            is Asked.Repository, is Asked.Link -> adding += asked
            null -> {
                stack.clear()
                query = ""
                view = 0
            }
        }
    }
}

val LocalNav = staticCompositionLocalOf<Nav> { error("No navigation") }

@Composable
private fun Root(asked: SnapshotStateList<Asked?>) {
    val state by Store.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val nav = remember { Nav(scope, SnackbarHostState()) }
    LaunchedEffect(Unit) { Store.said.collect(nav::say) }
    LaunchedEffect(asked.size) { while (asked.isNotEmpty()) nav.open(asked.removeAt(0)) }

    Surface(Modifier.fillMaxSize(), color = ScreenColor) {
        CompositionLocalProvider(LocalNav provides nav) {
            if (!state.loaded) return@CompositionLocalProvider
            // The list stays underneath, where it was scrolled to
            if (state.settings.welcomed) MainScreen(state) else Welcome(state)
            val top = nav.stack.lastOrNull()
            if (top != null) Box(Modifier.fillMaxSize()) {
                BackHandler { nav.back() }
                when (top) {
                    is Screen.App -> AppScreen(state, top.key)
                    is Screen.Repository -> RepositoryScreen(state, top.fingerprint)
                    is Screen.Rules -> RulesScreen(state, top.url)
                    Screen.Sources -> SourcesScreen(state)
                    Screen.Settings -> SettingsScreen(state)
                }
            }
            Adding(state)
            state.ask?.let { AskFile(it) }
        }
    }
}

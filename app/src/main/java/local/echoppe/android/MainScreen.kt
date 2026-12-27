package local.echoppe.android

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import local.echoppe.core.Asked
import local.echoppe.core.Versions

/** What a search has found so far. */
class Results(val hits: List<Hit>, val more: Boolean)

@Composable
fun MainScreen(state: State) {
    val nav = LocalNav.current
    var results by remember { mutableStateOf<Results?>(null) }
    var latest by remember { mutableStateOf<List<Hit>>(emptyList()) }
    LaunchedEffect(nav.query, state.settings.repos, state.settings.play) {
        if (nav.query.isBlank()) return@LaunchedEffect Unit.also { results = null }
        delay(250) // while typing
        Store.search(nav.query.trim()).collect { (hits, more) -> results = Results(hits, more) }
    }
    LaunchedEffect(state.repos, nav.view) { if (nav.view == 2) latest = Store.latest() }
    BackHandler(nav.stack.isEmpty() && nav.query.isNotEmpty()) { nav.query = "" }
    MainList(state, results, latest)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainList(state: State, results: Results?, latest: List<Hit>) {
    val nav = LocalNav.current
    val list = rememberLazyListState()
    val install = rememberInstall(state)
    LaunchedEffect(nav.view, nav.query) { list.scrollToItem(0) }
    Scaffold(
        containerColor = ScreenColor,
        topBar = {
            Column(Modifier.statusBarsPadding().padding(horizontal = 12.dp)) {
                SearchBar(nav.query, { nav.query = it })
                if (nav.query.isBlank()) Choices(listOf(if (state.updates.isEmpty()) "Updates" else "Updates (${state.updates.size})", "Installed", "New"), nav.view, Modifier.padding(bottom = 8.dp)) { nav.view = it }
            }
        },
        snackbarHost = { SnackbarHost(nav.snack) },
    ) { padding ->
        PullToRefreshBox(state.checking, Store::checkNow, Modifier.padding(top = padding.calculateTopPadding()).fillMaxSize()) {
            LazyColumn(
                Modifier.fillMaxSize(), list, PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = padding.calculateBottomPadding() + 24.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (nav.query.isNotBlank()) results(state, results, nav, install) else {
                    if (state.access != Access.Ready) item {
                        val context = LocalContext.current
                        Banner(state.access.text, R.drawable.sym_warning, Modifier.padding(bottom = 8.dp)) { openShizuku(context, state.access) }
                    }
                    when (nav.view) {
                        0 -> updates(state, nav, install)
                        1 -> installed(state, nav)
                        else -> hits(latest, state, nav, install) { Empty(R.drawable.sym_new_releases, "What the repositories got last shows here, once they were read.") { Act("Look now", R.drawable.sym_refresh, enabled = !state.checking, onClick = Store::checkNow) } }
                    }
                }
            }
        }
    }
}

private fun LazyListScope.updates(state: State, nav: Nav, install: Install) {
    val silent = state.silent.keys.map { source ->
        state.settings.repos.firstOrNull { it.fingerprint == source }?.name ?: state.settings.links.firstOrNull { it.url == source }?.label ?: "Google Play"
    }
    if (silent.isNotEmpty()) item {
        Banner(if (silent.size == 1) "${silent.single()} did not answer: ${state.silent.values.single()}" else "${silent.size} sources did not answer: ${silent.joinToString(", ")}", R.drawable.sym_error, Modifier.padding(bottom = 8.dp), bad = true) { nav.go(Screen.Sources) }
    }
    if (state.updates.isEmpty()) {
        item {
            Empty(R.drawable.sym_check_circle, if (state.found.checked == 0L) "The sources were not asked yet." else "${if (silent.isEmpty()) "Everything is up to date." else "The sources that answered have no updates."} Last looked ${ago(state.found.checked)}.") {
                Act(if (state.checking) "Looking" else "Look now", R.drawable.sym_refresh, enabled = !state.checking, onClick = Store::checkNow)
            }
        }
        return
    }
    item { Act("Update all", R.drawable.sym_download, Modifier.fillMaxWidth().padding(bottom = 8.dp), main = true, enabled = state.updates.any { it.installed.name !in state.works }) { install { way -> Store.updateAll(way) } } }
    itemsIndexed(state.updates, key = { _, update -> update.installed.name }) { i, update ->
        val app = update.installed
        val from = app.version
        val to = update.offer.version.ifEmpty { if (update.offer.time > 0) day(update.offer.time) else "another file" }
        val versions = if (update.offer.news == Versions.News.Unknown) "$from, there $to" else "$from → $to"
        AppRow(state, Hit(app.name, app.name, app.label, versions, null, listOf(update.offer.origin)), i, state.updates.size, nav) {
            SmallAct("Update") { install { way -> Store.install(app.name, update.offer.origin, way) } }
        }
    }
}

private fun LazyListScope.installed(state: State, nav: Nav) {
    val (known, unknown) = state.installed.values.sortedBy { it.label.lowercase() }.partition { it.name in state.origins }
    itemsIndexed(known, key = { _, app -> app.name }) { i, app -> AppRow(state, Store.hit(app, state), i, known.size, nav) }
    if (unknown.isNotEmpty()) item {
        Column(Modifier.padding(start = 16.dp, top = 16.dp, bottom = 6.dp, end = 16.dp)) {
            Text("Without a source", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.secondary)
            Text("The store cannot tell where these came from, so it does not update them. Open one to choose.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    itemsIndexed(unknown, key = { _, app -> app.name }) { i, app -> AppRow(state, Store.hit(app, state), i, unknown.size, nav) }
}

private fun LazyListScope.hits(hits: List<Hit>, state: State, nav: Nav, install: Install, empty: @Composable () -> Unit) {
    if (hits.isEmpty()) item { empty() }
    itemsIndexed(hits, key = { _, hit -> hit.key }) { i, hit ->
        AppRow(state, hit, i, hits.size, nav) {
            // With several sources, the user decides on the app's page
            val here = hit.packageName in state.installed
            if (!here && hit.origins.size == 1) SymButton(R.drawable.sym_download, "Install ${hit.name}") { install { way -> Store.install(hit.key, hit.origins.single(), way) } }
            if (here) Sym(R.drawable.sym_check, "On the phone", Modifier.padding(end = 4.dp), MaterialTheme.colorScheme.primary)
        }
    }
}

private fun LazyListScope.results(state: State, results: Results?, nav: Nav, install: Install) {
    // An address instead of a word: that is something to add
    val query = nav.query.trim()
    val asked = Asked.parse(query) ?: if (Regex("[\\w-]+(\\.[\\w-]+)+/\\S+").matches(query)) Asked.parse("https://$query") else null
    if (asked != null && asked !is Asked.Search) {
        item { Section { row { Line("Open this address", query, R.drawable.sym_link) { nav.open(asked) } } } }
        return
    }
    if (results == null) return
    if (results.more) item { LinearProgressIndicator(Modifier.fillMaxWidth().padding(bottom = 8.dp)) }
    state.silent[State.PLAY]?.takeIf { state.settings.play }?.let { problem -> item { Banner("Google Play did not answer: $problem", R.drawable.sym_error, Modifier.padding(bottom = 8.dp), bad = true) } }
    hits(results.hits, state, nav, install) {
        if (!results.more) Empty(R.drawable.sym_search, if (state.settings.play) "No source has an app like this." else "No repository has an app like this. Google Play is off and was not asked.") { Act("Sources", R.drawable.sym_storefront) { nav.go(Screen.Sources) } }
    }
}

/** An app in a list, with how far it is while it comes. */
@Composable
fun AppRow(state: State, hit: Hit, index: Int, count: Int, nav: Nav, end: @Composable RowScope.() -> Unit = {}) = Surface(
    Modifier.fillMaxWidth(), shape = groupShape(index, count), color = MaterialTheme.colorScheme.surfaceBright,
) {
    Column(Modifier.clickable { nav.go(Screen.App(hit.key)) }) {
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = 16.dp, end = 12.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            AppIcon(hit.packageName, hit.picture, hit.packageName in state.installed)
            Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                Text(hit.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (hit.summary.isNotEmpty()) Text(hit.summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (hit.origins.isNotEmpty()) Text(hit.origins.joinToString(", ") { state.name(it) }, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            val work = state.works[hit.key]
            if (work == null) end() else Working(work, 28) { Store.cancel(hit.key) }
        }
        state.failures[hit.key]?.let { Text(it, Modifier.padding(start = 72.dp, end = 16.dp, bottom = 12.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
    }
}

/** A ring that fills; a tap stops it, as long as Android has not taken over. */
@Composable
fun Working(work: Work, size: Int, onCancel: () -> Unit) = Box(Modifier.size(48.dp).clickable(work != Work.Installing, onClick = onCancel), Alignment.Center) {
    if (work is Work.Loading && work.all > 0) CircularProgressIndicator({ (work.done.toFloat() / work.all).coerceIn(0f, 1f) }, Modifier.size(size.dp), strokeWidth = 3.dp)
    else CircularProgressIndicator(Modifier.size(size.dp), strokeWidth = 3.dp)
    if (work != Work.Installing) Sym(R.drawable.sym_close, "Stop", Modifier.size(16.dp))
}

@Composable
private fun SearchBar(query: String, onQuery: (String) -> Unit) {
    val nav = LocalNav.current
    val focus = LocalFocusManager.current
    var open by remember { mutableStateOf(false) }
    Surface(Modifier.fillMaxWidth().padding(vertical = 8.dp).height(48.dp), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Sym(R.drawable.sym_search, null, Modifier.padding(horizontal = 12.dp).size(24.dp), MaterialTheme.colorScheme.onSurfaceVariant)
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                val style = MaterialTheme.typography.bodyLarge
                if (query.isEmpty()) Text("Search apps or paste a link", style = style, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                BasicTextField(
                    query, onQuery, Modifier.fillMaxWidth(), singleLine = true, textStyle = style.copy(color = MaterialTheme.colorScheme.onSurface), cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                )
            }
            if (query.isNotEmpty()) SymButton(R.drawable.sym_close, "Clear") { onQuery("") }
            Box(Modifier.padding(end = 4.dp)) {
                SymButton(R.drawable.sym_more_vert, "More") { open = true }
                DropdownMenu(open, { open = false }, shape = MaterialTheme.shapes.medium) {
                    DropdownMenuItem({ Text("Look for updates") }, { open = false; Store.checkNow() }, leadingIcon = { Sym(R.drawable.sym_refresh) })
                    DropdownMenuItem({ Text("Sources") }, { open = false; nav.go(Screen.Sources) }, leadingIcon = { Sym(R.drawable.sym_storefront) })
                    DropdownMenuItem({ Text("Settings") }, { open = false; nav.go(Screen.Settings) }, leadingIcon = { Sym(R.drawable.sym_settings) })
                }
            }
        }
    }
}

typealias Install = (block: (Way) -> Unit) -> Unit

val Access.text get() = when (this) {
    Access.NotInstalled -> "Shizuku is not on this phone. The store installs through it."
    Access.NotRunning -> "Shizuku is not running. The store installs through it."
    Access.NotAllowed -> "The store may not use Shizuku yet. It installs through it."
    Access.Ready -> "The store installs through Shizuku."
}

/** Asks for the store to be let in, or opens the app that has to be started first. */
fun openShizuku(context: Context, access: Access) {
    if (access == Access.NotAllowed && Store.shizuku.request()) return
    Store.shizuku.manager()?.let(context.packageManager::getLaunchIntentForPackage)?.let(context::startActivity)
}

/**
 * Goes ahead through Shizuku. When it is not ready, it says so, and the user may start it or take Android's own dialog for
 * this one time; nothing changes over by itself.
 */
@Composable
fun rememberInstall(state: State): Install {
    var waiting by remember { mutableStateOf<((Way) -> Unit)?>(null) }
    val context = LocalContext.current
    waiting?.let { block ->
        AlertDialog(
            { waiting = null },
            title = { Text("Install without Shizuku?") },
            text = { Text("${state.access.text}\n\nAndroid's own dialog works without it, and asks at every app. It may first want you to allow installing from this store.") },
            confirmButton = {
                if (state.access != Access.NotInstalled) TextButton({ waiting = null; openShizuku(context, state.access) }) { Text(if (state.access == Access.NotAllowed) "Allow Shizuku" else "Open Shizuku") }
                else TextButton({ waiting = null }) { Text("Cancel") }
            },
            dismissButton = { TextButton({ waiting = null; block(Way.Dialog) }) { Text("Android's dialog") } },
        )
    }
    return { block -> if (state.access == Access.Ready) block(Way.Shizuku) else waiting = block }
}

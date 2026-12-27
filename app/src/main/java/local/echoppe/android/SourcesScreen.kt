package local.echoppe.android

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import local.echoppe.core.Asked
import local.echoppe.core.KnownRepos
import local.echoppe.core.LinkApp
import local.echoppe.core.ObtainiumExport
import local.echoppe.core.Pick
import local.echoppe.core.Repo
import local.echoppe.core.RepoLink
import local.echoppe.core.Site
import local.echoppe.core.forUser
import java.io.IOException

private const val PLAY = "Free apps, without an account. The store asks Google as a nameless phone: Google sees its address and model, and which apps you look at. The way in is not an official one, so it can stop working at any time."

private suspend fun read(context: Context, uri: Uri) = withContext(Dispatchers.IO) {
    context.contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() } ?: throw IOException()
}

/** Asks for an export, and tells what became of it. */
@Composable
private fun rememberImport(): () -> Unit {
    val nav = LocalNav.current
    val context = LocalContext.current
    var done by remember { mutableStateOf<Store.Imported?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) nav.run { done = Store.import(read(context, uri)) ?: return@run nav.say("This file is no export of Obtainium or of this store") }
    }
    done?.let { ImportDone(it) { done = null } }
    return { pick.launch(arrayOf("application/json", "text/*", "application/octet-stream")) }
}

@Composable
fun ImportDone(done: Store.Imported, onDismiss: () -> Unit) {
    val nav = LocalNav.current
    AlertDialog(
        onDismiss,
        title = { Text(if (done.links == 1) "1 link added" else "${done.links} links added") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (done.repos.isNotEmpty()) Text("Some of the apps come from repositories that are not here yet:\n${done.repos.joinToString("\n") { "• ${it.substringAfter("://")}" }}", Modifier.padding(bottom = 12.dp))
                for ((why, left) in done.left.groupBy { it.reason }) {
                    val text = when (why) {
                        ObtainiumExport.Reason.Site -> "Left out, as the store does not take apps from there:"
                        ObtainiumExport.Reason.Watched -> "Left out, as Obtainium only watched them:"
                        ObtainiumExport.Reason.Address -> "Left out, as the address leads nowhere the store understands:"
                    }
                    Text("$text\n${left.joinToString("\n") { "• ${it.name} (${it.url.substringAfter("://").substringBefore('/')})" }}", Modifier.padding(bottom = 12.dp))
                }
                if (done.repos.isEmpty() && done.left.isEmpty()) Text("Everything was taken over.")
            }
        },
        confirmButton = { TextButton({ onDismiss(); nav.adding += done.repos.mapNotNull { address -> RepoLink.parse(address)?.let { link -> Asked.Repository(link.copy(fingerprint = KnownRepos.all.firstOrNull { it.address == link.address }?.fingerprint)) } } }) { Text(if (done.repos.isEmpty()) "Done" else "Add them") } },
        dismissButton = if (done.repos.isEmpty()) null else ({ TextButton(onDismiss) { Text("Not now") } }),
    )
}

@Composable
fun SourcesScreen(state: State) {
    val nav = LocalNav.current
    val context = LocalContext.current
    val import = rememberImport()
    var adding by remember { mutableStateOf(false) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) nav.run {
            withContext(Dispatchers.IO) { (context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException()).use { it.write(Store.export().toByteArray()) } }
            nav.say("The sources were saved")
        }
    }
    Page("Sources", { SymButton(R.drawable.sym_add, "Add a source") { adding = true } }) {
        if (state.checking) LinearProgressIndicator(Modifier.fillMaxWidth())
        Repositories(state)
        Section("Google Play") { row { SwitchLine("Google Play", PLAY, state.settings.play, R.drawable.sym_shield, onChange = Store::usePlay) } }
        if (state.settings.links.isNotEmpty()) Section("Links") {
            for (link in state.settings.links.sortedBy { it.label.lowercase() }) row {
                val found = state.found.links[link.url]
                val problem = state.silent[link.url] ?: found?.problem?.ifEmpty { null }
                Line(link.label, problem ?: joined(link.url.substringAfter("://"), found?.release?.version?.takeIf { link.site != Site.File }), R.drawable.sym_link, wrong = problem != null, onClick = { nav.go(Screen.App(link.packageName.ifEmpty { link.url })) })
            }
        }
        Section("Lists") {
            row { Line("Import", "What Obtainium or this store exported", R.drawable.sym_file_open, onClick = import) }
            row { Line("Export", "Repositories, links and choices, without passwords", R.drawable.sym_ios_share, onClick = { export.launch("store.json") }) }
        }
    }
    if (adding) AddDialog { adding = false }
}

@Composable
private fun Repositories(state: State) {
    val nav = LocalNav.current
    Section("F-Droid repositories") {
        for (repo in state.settings.repos) row {
            val known = state.repos[repo.fingerprint]
            val problem = state.silent[repo.fingerprint]
            val detail = when {
                !repo.enabled -> "Off"
                problem != null -> problem
                known == null || known.checked == 0L -> "Not read yet"
                else -> "${known.apps} apps · ${ago(known.checked)}"
            }
            Line(repo.name.ifEmpty { repo.address.substringAfter("://") }, detail, wrong = problem != null && repo.enabled, onClick = { nav.go(Screen.Repository(repo.fingerprint)) }) {
                Switch(repo.enabled, { on ->
                    Store.change { settings -> settings.copy(repos = settings.repos.map { if (it.fingerprint == repo.fingerprint) it.copy(enabled = on) else it }) }
                    if (on) Store.checkNow()
                })
            }
        }
        for (repo in KnownRepos.all.filter { one -> state.settings.repos.none { it.fingerprint == one.fingerprint } }) row {
            Line(repo.name, repo.address.substringAfter("://")) { SymButton(R.drawable.sym_add, "Add ${repo.name}") { Store.add(repo) } }
        }
    }
}

/** Takes an address of any kind. */
@Composable
private fun AddDialog(onDismiss: () -> Unit) {
    val nav = LocalNav.current
    var text by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    fun add() {
        val asked = Asked.parse(text) ?: Asked.parse("https://${text.trim()}").takeIf { '.' in text }
        if (asked == null || asked is Asked.Search) wrong = true else {
            onDismiss()
            nav.open(asked)
        }
    }
    AlertDialog(
        onDismiss,
        title = { Text("Add a source") },
        text = { Entry(text, { text = it; wrong = false }, "Address", Modifier.focusRequester(focus), action = ImeAction.Done, error = "The store does not know this kind of address".takeIf { wrong }, support = "A repository, a project on GitHub, GitLab, Codeberg or another Git site, a page with APK files, or an APK", onDone = ::add) },
        confirmButton = { TextButton(::add, enabled = text.isNotBlank()) { Text("Look") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
    LaunchedEffect(Unit) { focus.requestFocus() }
}

/** Looks behind every address that was asked for, one after the other, and adds what the user says yes to. */
@Composable
fun Adding(state: State) {
    val nav = LocalNav.current
    val asked = nav.adding.firstOrNull() ?: return
    var repo by remember(asked) { mutableStateOf<Repositories.Found?>(null) }
    var link by remember(asked) { mutableStateOf<LinkApp?>(null) }
    fun done() {
        nav.adding.removeAt(0)
    }
    LaunchedEffect(asked) {
        try {
            when (asked) {
                is Asked.Repository -> repo = Store.look(asked.link)
                is Asked.Link -> link = Store.lookLink(asked.url)
                else -> done()
            }
        } catch (e: IOException) {
            nav.say(reason(e))
            done()
        }
    }
    val found = repo
    val app = link
    when {
        found != null -> RepositoryDialog(found, state.settings.repos.firstOrNull { it.fingerprint == found.repo.fingerprint }, ::done)
        app != null -> AlertDialog(
            ::done,
            title = { Text("Follow ${app.label}?") },
            text = { Text(joined(app.url.substringAfter("://"), app.summary.ifEmpty { null }) + "\n\nThe store takes the newest release from there. Nobody but its author has looked at it.") },
            confirmButton = {
                TextButton({
                    done()
                    nav.go(Screen.App(app.url))
                    nav.run { Store.add(app) }
                }) { Text("Follow") }
            },
            dismissButton = { TextButton(::done) { Text("Cancel") } },
        )
        else -> AlertDialog(::done, title = { Text("Looking") }, text = { LinearProgressIndicator(Modifier.fillMaxWidth()) }, confirmButton = {}, dismissButton = { TextButton(::done) { Text("Cancel") } })
    }
}

/** [known] is the same repository when it is here already: then its address changes, which a link must not do unseen. */
@Composable
internal fun RepositoryDialog(found: Repositories.Found, known: Repo?, onDone: () -> Unit) = AlertDialog(
    onDone,
    title = { Text(if (known == null) "Add ${found.repo.name}?" else "Change ${known.name}?") },
    text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            if (known != null) Text("This repository is already here, at ${known.address.substringAfter("://")}. The store would ask this address from now on, with the login of the link if it has one:", Modifier.padding(bottom = 12.dp))
            Text(joined(found.repo.address.substringAfter("://"), found.apps?.let { "$it apps" }))
            if (found.description.isNotEmpty()) Text(found.description, Modifier.padding(top = 12.dp), maxLines = 6)
            Text(if (found.vouched) "It is signed as the link said:" else "The link did not say who signs this repository. Compare this with the fingerprint on its own site:", Modifier.padding(top = 12.dp))
            Fingerprint(found.repo.fingerprint)
        }
    },
    confirmButton = { TextButton({ onDone(); Store.add(if (known == null) found.repo else found.repo.copy(name = known.name)) }) { Text(if (known == null) "Add" else "Change") } },
    dismissButton = { TextButton(onDone) { Text("Cancel") } },
)

@Composable
private fun Fingerprint(text: String, modifier: Modifier = Modifier) =
    Text(text.uppercase().chunked(4).chunked(4).joinToString("\n") { it.joinToString(" ") }, modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace)

@Composable
fun RepositoryScreen(state: State, fingerprint: String) {
    val nav = LocalNav.current
    val repo = state.settings.repos.firstOrNull { it.fingerprint == fingerprint } ?: return LaunchedEffect(Unit) { nav.back() }
    val known = state.repos[fingerprint] ?: RepoState()
    var removing by remember { mutableStateOf(false) }
    var login by remember { mutableStateOf(false) }
    val place = state.settings.repos.indexOf(repo)
    Page(repo.name.ifEmpty { "Repository" }, { SymButton(R.drawable.sym_delete, "Remove") { removing = true } }) {
        known.info.description.forUser(Store.phone.languages)?.let { Text(it.trim(), Modifier.padding(horizontal = 28.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium) }
        Section {
            row { Line("Address", repo.address, R.drawable.sym_language) }
            row { Line("Apps", if (known.checked == 0L) "Not read yet" else "${known.apps}, last asked ${ago(known.checked)}", R.drawable.sym_package_2) }
            if (known.info.mirrors.isNotEmpty()) row { Line("Mirrors", known.info.mirrors.joinToString("\n") { it.url.substringAfter("://") }, R.drawable.sym_lan) }
            row { Line("Login", if (repo.user.isEmpty()) "None" else repo.user, R.drawable.sym_key, onClick = { login = true }) }
            row {
                Line("Preferred", if (place == 0) "This one comes first when several have an app" else "Comes after ${state.settings.repos[place - 1].name}", R.drawable.sym_swap_horiz) {
                    if (place > 0) SmallAct("Move up") { Store.change { settings -> settings.copy(repos = settings.repos.toMutableList().apply { add(place - 1, removeAt(place)) }) } }
                }
            }
        }
        Section("Fingerprint") { row { Fingerprint(repo.fingerprint, Modifier.padding(start = 20.dp, end = 20.dp, bottom = 16.dp)) } }
    }
    if (removing) Confirm("Remove ${repo.name}?", "Apps from it stay on the phone, but get no more updates from there.", "Remove", { removing = false }) { nav.back(); Store.remove(repo) }
    if (login) LoginDialog(repo) { login = false }
}

@Composable
private fun LoginDialog(repo: Repo, onDismiss: () -> Unit) {
    var user by remember { mutableStateOf(repo.user) }
    var password by remember { mutableStateOf("") }
    AlertDialog(
        onDismiss,
        title = { Text("Login for ${repo.name}") },
        text = {
            Column {
                Entry(user, { user = it }, "User name", Modifier.padding(bottom = 8.dp))
                Entry(password, { password = it }, "Password", secret = true, action = ImeAction.Done)
            }
        },
        confirmButton = { TextButton({ onDismiss(); Store.add(repo.copy(user = user.trim(), secret = if (password.isEmpty()) "" else Secrets.encrypt(password))) }) { Text("Save") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}

/** What to take from a link, for the projects that need telling. */
@Composable
fun RulesScreen(state: State, url: String) {
    val nav = LocalNav.current
    val link = state.settings.links.firstOrNull { it.url == url } ?: return LaunchedEffect(Unit) { nav.back() }
    var draft by remember { mutableStateOf(link) }
    var steps by remember { mutableStateOf(link.steps.joinToString(" ")) }
    val page = link.site == Site.Page
    Page(link.label, { SymButton(R.drawable.sym_check, "Save") { Store.edit(draft.copy(steps = steps.split(' ').filter { it.isNotBlank() })); nav.back() } }) {
        Section {
            if (!page && link.site != Site.File) row { SwitchLine("Early versions", "Take what the project marks as not finished", draft.early, R.drawable.sym_science) { draft = draft.copy(early = it) } }
            if (link.chosen.isNotEmpty()) row { Line("Chosen file", link.chosen, R.drawable.sym_package_2) { if (draft.chosen.isNotEmpty()) SmallAct("Ask again") { draft = draft.copy(chosen = "") } } }
            if (page) row {
                var open by remember { mutableStateOf(false) }
                Box {
                    Line("Newest", draft.pick.text, R.drawable.sym_history, onClick = { open = true })
                    DropdownMenu(open, { open = false }, shape = MaterialTheme.shapes.medium) { for (pick in Pick.entries) DropdownMenuItem({ Text(pick.text) }, { open = false; draft = draft.copy(pick = pick) }) }
                }
            }
        }
        Column(Modifier.padding(horizontal = 24.dp, vertical = 8.dp)) {
            if (!page && link.site != Site.File) Entry(draft.titles, { draft = draft.copy(titles = it) }, "Only releases with", Modifier.padding(bottom = 12.dp), mono = true, support = "A word or pattern in the title")
            if (link.site != Site.File) Entry(draft.files, { draft = draft.copy(files = it) }, "Only files with", Modifier.padding(bottom = 12.dp), mono = true, support = if (page) "A word or pattern in the address of the APK" else "A word or pattern in the name of the APK")
            if (page) {
                Entry(steps, { steps = it }, "Links to go through first", Modifier.padding(bottom = 12.dp), mono = true, support = "Patterns with spaces between them, for files that are one page further")
                Entry(draft.version, { draft = draft.copy(version = it) }, "Version", mono = true, action = ImeAction.Done, support = "A pattern that finds the version in the address of the APK")
            }
        }
    }
}

private val Pick.text get() = when (this) {
    Pick.Version -> "The highest version"
    Pick.First -> "The first link on the page"
    Pick.Last -> "The last link on the page"
}

/** A release with several files that would all do. */
@Composable
fun AskFile(ask: Ask) = AlertDialog(
    { ask.answer(null) },
    title = { Text("Which file of ${ask.link.label}?") },
    text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text("Version ${ask.release.version} has several for this phone. The store remembers your choice.", Modifier.padding(bottom = 8.dp))
            for (file in ask.files) Line(file.name, if (file.size > 0) size(file.size) else null, onClick = { ask.answer(file) })
        }
    },
    confirmButton = {}, dismissButton = { TextButton({ ask.answer(null) }) { Text("Cancel") } },
)

/** The first page: which sources there will be. */
@Composable
fun Welcome(state: State) {
    val import = rememberImport()
    val context = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    Page("Store", onBack = null) {
        Text("One place for apps from F-Droid repositories, Google Play and the projects themselves. Choose where it may look; all of this can be changed later.", Modifier.padding(horizontal = 28.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyLarge)
        Repositories(state)
        Section("Google Play") { row { SwitchLine("Google Play", PLAY, state.settings.play, R.drawable.sym_shield, onChange = Store::usePlay) } }
        Section("Your links") { row { Line("Import from Obtainium", if (state.settings.links.isEmpty()) "Its settings have an export for this" else "${state.settings.links.size} links are here", R.drawable.sym_file_open, onClick = import) } }
        Section("Installing") { row { Line("Shizuku", state.access.text, if (state.access == Access.Ready) R.drawable.sym_check_circle else R.drawable.sym_warning, onClick = { openShizuku(context, state.access) }.takeIf { state.access == Access.NotAllowed || state.access == Access.NotRunning }) } }
        Act("Open the store", null, Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp), main = true) {
            Store.change { it.copy(welcomed = true) }
            CheckJob.schedule(context, state.settings)
            Store.checkNow()
            if (!News.allowed(context)) ask.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

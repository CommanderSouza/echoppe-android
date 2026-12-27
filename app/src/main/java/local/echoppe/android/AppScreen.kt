package local.echoppe.android

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import local.echoppe.core.Installed
import local.echoppe.core.Kind
import local.echoppe.core.Offer
import local.echoppe.core.Origin
import local.echoppe.core.RepoVersion
import local.echoppe.core.Settings
import local.echoppe.core.Site
import local.echoppe.core.Versions
import local.echoppe.core.forUser

@Composable
fun AppScreen(state: State, key: String) {
    val link = state.settings.links.firstOrNull { it.url == key || it.packageName == key }
    val about by produceState<About?>(null, key, link, state.settings.repos, state.repos, state.settings.play) { Store.about(key).collect { value = it } }
    about?.let { AppPage(state, it, remember(it, state) { Store.offers(it, state) }) } ?: Page("") { LinearProgressIndicator(Modifier.fillMaxWidth()) }
}

/** What the page shows of an app: the words of the chosen source, or else of the first that has any. */
private class Words(val name: String, val by: String, val summary: String, val text: AnnotatedString?, val news: AnnotatedString?, val icon: Picture?, val shots: List<Picture>, val facts: List<Triple<Int, String, String>>)

private fun words(state: State, about: About, origin: Origin?): Words {
    val languages = Store.phone.languages
    val repo = about.repos.entries.firstOrNull { it.key.fingerprint == origin?.key } ?: about.repos.entries.firstOrNull()
    val play = about.play
    val link = about.link
    val release = link?.let { state.found.links[it.url]?.release }
    val installed = about.packageName?.let(state.installed::get)
    return when {
        origin?.kind == Kind.Play && play != null || repo == null && play != null && (link == null || origin?.kind != Kind.Link) -> Words(
            play!!.name, play.developer, play.summary, play.description.ifEmpty { null }?.let(Rich::html), play.changes.ifEmpty { null }?.let(Rich::html), play.icon?.let { Picture(it) }, play.screenshots.map { Picture(it) },
            listOfNotNull(
                play.updated.ifEmpty { null }?.let { Triple(R.drawable.sym_schedule, "Updated", it) },
                joined(play.rating.ifEmpty { null }?.let { "$it of 5" }, play.downloads.ifEmpty { null }?.let { "$it downloads" }).ifEmpty { null }?.let { Triple(R.drawable.sym_favorite, "On Google Play", it) },
                if (play.ads) Triple(R.drawable.sym_visibility, "Shows ads", "As its developer says") else null,
            ),
        )
        repo != null && origin?.kind != Kind.Link -> {
            val (from, app) = repo
            val data = app.metadata
            val best = app.best(Store.phone.device, installed?.signers) ?: app.sorted.firstOrNull()
            val features = best?.antiFeatures.orEmpty().keys.map { state.repos[from.fingerprint]?.info?.antiFeatures?.get(it)?.name?.forUser(languages) ?: it }
            Words(
                data.name.forUser(languages) ?: about.key, data.authorName.orEmpty(), data.summary.forUser(languages).orEmpty(), data.description.forUser(languages)?.let(Rich::plain), best?.whatsNew?.forUser(languages)?.let(Rich::plain),
                data.icon.forUser(languages)?.let { Store.picture(from, it.name) }, (data.screenshots["phone"] ?: data.screenshots.values.firstOrNull())?.forUser(languages).orEmpty().map { Store.picture(from, it.name) },
                listOfNotNull(data.license?.let { Triple(R.drawable.sym_verified_user, "License", it) }, features.ifEmpty { null }?.let { Triple(R.drawable.sym_warning, "Good to know", it.joinToString(", ")) }),
            )
        }
        link != null -> Words(link.label, link.author, link.summary, null, release?.notes?.ifEmpty { null }?.let(Rich::markdown), null, emptyList(), emptyList())
        else -> Words(installed?.label ?: about.key, "", "", null, null, null, emptyList(), emptyList())
    }
}

/** Addresses that go with the app, by what they are. */
private fun addresses(about: About): List<Triple<Int, String, String>> = buildList {
    about.link?.let { add(Triple(R.drawable.sym_link, "Followed link", it.url)) }
    about.repos.values.firstOrNull()?.metadata?.run {
        webSite?.let { add(Triple(R.drawable.sym_language, "Website", it)) }
        sourceCode?.let { add(Triple(R.drawable.sym_code, "Source code", it)) }
        issueTracker?.let { add(Triple(R.drawable.sym_bug_report, "Issues", it)) }
        changelog?.let { add(Triple(R.drawable.sym_history, "Changelog", it)) }
    }
    about.play?.website?.takeIf { it.startsWith("http") }?.let { site -> if (none { it.third == site }) add(Triple(R.drawable.sym_language, "Website", site)) }
}

@Composable
fun AppPage(state: State, about: About, offers: List<Offer>) {
    val nav = LocalNav.current
    val context = LocalContext.current
    val install = rememberInstall(state)
    val installed = about.packageName?.let(state.installed::get)
    val followed = about.packageName?.let(state.origins::get)
    // Only for an app that is not here yet; for the others the choice is kept
    var picked by remember(about.key) { mutableStateOf<Origin?>(null) }
    val chosen = if (installed != null) followed else picked ?: offers.firstOrNull()?.origin
    val offer = offers.firstOrNull { it.origin == chosen }
    val words = remember(state.repos, state.found, about, chosen, installed) { words(state, about, chosen) }
    val work = state.works[about.key] ?: about.packageName?.let(state.works::get)
    var removing by remember { mutableStateOf(false) }

    fun open(url: String) = try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    } catch (_: android.content.ActivityNotFoundException) {
        nav.say("No app opens this address")
    }

    Page("", { Menu(state, about, installed, offer, { removing = true }) }) {
        Row(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            AppIcon(about.packageName, words.icon ?: about.play?.icon?.let { Picture(it) }, installed != null, 64.dp)
            Column(Modifier.padding(start = 16.dp)) {
                Text(words.name, style = MaterialTheme.typography.headlineSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(words.by.ifEmpty { about.packageName.orEmpty() }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (words.summary.isNotEmpty()) Text(words.summary, Modifier.padding(start = 24.dp, end = 24.dp, bottom = 16.dp), style = MaterialTheme.typography.bodyLarge)
        Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            val weight = Modifier.weight(1f)
            when {
                work != null -> {
                    Text(
                        when (work) {
                            Work.Waiting -> "Waiting"
                            is Work.Loading -> if (work.all > 0) "${size(work.done)} of ${size(work.all)}" else size(work.done)
                            Work.Installing -> "Installing"
                        },
                        weight.padding(start = 12.dp), style = MaterialTheme.typography.bodyLarge,
                    )
                    Working(work, 32) { Store.cancel(about.key) }
                }
                installed == null -> Act("Install", R.drawable.sym_download, weight, main = true, enabled = offer != null && offer.price.isEmpty()) { install { way -> Store.install(about.key, offer!!.origin, way) } }
                else -> {
                    if (offer != null && offer.isUpdate) Act("Update", R.drawable.sym_download, weight, main = true) { install { way -> Store.install(installed.name, offer.origin, way) } }
                    val start = remember(installed) { context.packageManager.getLaunchIntentForPackage(installed.name) }
                    if (start != null && installed.name != context.packageName) Act("Open", R.drawable.sym_open_in_new, weight, main = offer?.isUpdate != true) { context.startActivity(start) }
                    Act("Uninstall", R.drawable.sym_delete, weight) { removing = true }
                }
            }
        }
        (state.failures[about.key] ?: about.packageName?.let(state.failures::get))?.let { Banner(it, R.drawable.sym_error, Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp), bad = true) }

        val here = installed?.let { "Version ${it.version} is on the phone" }
        Section(if (installed == null) "Install from" else "Updates come from") {
            for (one in offers) row { OfferLine(state, one, installed, one.origin == chosen) { if (installed == null) picked = one.origin else Store.follow(installed.name, one.origin) } }
            about.link?.let { link ->
                val found = state.found.links[link.url]
                if (offers.none { it.origin.kind == Kind.Link }) row { Line(state.name(Origin(Kind.Link, link.url)), state.silent[link.url] ?: found?.problem?.ifEmpty { null } ?: "Not asked yet", R.drawable.sym_error, wrong = true) }
            }
            if (about.waiting && about.play == null) row { Line("Google Play", "Being asked", R.drawable.sym_schedule) }
            about.problem?.let { row { Line("Google Play", it, R.drawable.sym_error, wrong = true) } }
            if (offers.isEmpty() && about.link == null && !about.waiting && about.problem == null) row {
                Line("No source has this app", if (state.settings.play) null else "Google Play is off and was not asked", R.drawable.sym_block)
            }
            if (installed != null && followed == null && offers.isNotEmpty()) row { Line("Choose one", "Until then the store does not update this app.", R.drawable.sym_warning) }
            here?.let { row { Line(it, state.settings.ignored[installed.name]?.let { left -> if (left == Settings.ALL) "Its updates are ignored" else "One update is ignored" }, R.drawable.sym_android) } }
        }

        if (words.shots.isNotEmpty()) LazyRow(Modifier.padding(vertical = 10.dp), contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { items(words.shots) { Shot(it) } }
        words.news?.takeIf { it.isNotEmpty() }?.let { Long("What is new", it, 6) }
        words.text?.takeIf { it.isNotEmpty() }?.let { Long("About", it, 8) }
        val permissions = permissions(about, chosen)
        Section("Details") {
            for ((icon, title, detail) in words.facts) row { Line(title, detail, icon) }
            for ((icon, title, url) in addresses(about)) row { Line(title, url, icon, onClick = { open(url) }) }
            if (permissions.isNotEmpty()) row {
                var shown by remember { mutableStateOf(false) }
                Line(if (permissions.size == 1) "1 permission" else "${permissions.size} permissions", if (shown) permissions.joinToString("\n") else null, R.drawable.sym_shield, onClick = { shown = !shown }) { Sym(R.drawable.sym_expand_more, if (shown) "Less" else "More") }
            }
            about.packageName?.let { row { Line("Package", it, R.drawable.sym_package_2) } }
            about.link?.let { link -> row { Line("Rules for this link", "Early versions, which files, which page", R.drawable.sym_tune, onClick = { nav.go(Screen.Rules(link.url)) }) } }
        }
        about.repos.entries.firstOrNull { it.key.fingerprint == chosen?.key }?.let { (repo, app) ->
            Section("Versions") {
                for (version in app.sorted.take(12)) row {
                    val manifest = version.manifest
                    val can = version.fits(Store.phone.device) && (installed == null || version.signedBy(installed.signers) && manifest.versionCode >= installed.code)
                    val why = when {
                        !version.fits(Store.phone.device) -> "Not for this phone"
                        installed == null -> null
                        manifest.versionCode == installed.code -> "On the phone"
                        !version.signedBy(installed.signers) -> "Signed by someone else"
                        manifest.versionCode < installed.code -> "Older"
                        else -> null
                    }
                    Line(manifest.versionName, joined(day(version.added), size(version.file.size), version.releaseChannels.joinToString(", "), why)) {
                        if (can && work == null) SymButton(R.drawable.sym_download, "Install ${manifest.versionName}") { install { way -> Store.install(about.key, Origin(Kind.Repo, repo.fingerprint), way, version) } }
                    }
                }
            }
        }
    }
    if (removing && installed != null) {
        if (state.access == Access.Ready) Confirm("Uninstall ${installed.label}?", "What it keeps on this phone goes with it.", "Uninstall", { removing = false }) { Store.remove(installed.name) }
        // Android asks by itself
        else LaunchedEffect(Unit) {
            removing = false
            context.startActivity(Intent(Intent.ACTION_DELETE, Uri.fromParts("package", installed.name, null)))
        }
    }
}

/** What one source has, and whether it could take over an app that is here. */
@Composable
private fun OfferLine(state: State, offer: Offer, installed: Installed?, chosen: Boolean, onPick: () -> Unit) {
    val foreign = installed != null && offer.same == false
    val news = when {
        offer.price.isNotEmpty() -> "Costs ${offer.price}. The store has no account to buy it with, nor to update it."
        foreign -> "Signed by someone else than the app on the phone, so it cannot update it"
        installed == null -> null
        offer.news == Versions.News.Yes -> "Newer"
        offer.news == Versions.News.Unknown -> "May be newer; the file will tell"
        offer.code == null || offer.code == installed.code -> "The same as on the phone"
        else -> "Older than on the phone"
    }
    Line(
        state.name(offer.origin), joined(offer.version, if (offer.size > 0) size(offer.size) else null, if (offer.time > 0) day(offer.time) else null, news), enabled = !foreign || chosen, wrong = foreign && chosen,
        start = { RadioButton(chosen, null, Modifier.width(24.dp), enabled = !foreign || chosen) }, onClick = onPick,
    )
}

@Composable
private fun Menu(state: State, about: About, installed: Installed?, offer: Offer?, onRemove: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    val name = about.packageName
    val nav = LocalNav.current
    val hasBetas = about.repos.values.any { app -> app.versions.values.any { it.releaseChannels.isNotEmpty() } }
    val entries = buildList<Triple<Int, String, () -> Unit>> {
        if (name != null && hasBetas) {
            val on = name in state.settings.betas
            add(Triple(R.drawable.sym_science, if (on) "No beta versions" else "Beta versions too") { Store.change { it.copy(betas = if (on) it.betas - name else it.betas + name) } })
        }
        if (installed != null) {
            if (installed.name in state.settings.ignored) add(Triple(R.drawable.sym_notifications, "Stop ignoring updates") { Store.change { it.copy(ignored = it.ignored - installed.name) } })
            else {
                if (offer != null && offer.isUpdate) add(Triple(R.drawable.sym_block, "Ignore this update") { Store.change { it.copy(ignored = it.ignored + (installed.name to offer.sign)) } })
                add(Triple(R.drawable.sym_block, "Ignore all updates") { Store.change { it.copy(ignored = it.ignored + (installed.name to Settings.ALL)) } })
            }
        }
        about.link?.let { link -> add(Triple(R.drawable.sym_close, "Stop following this link") { Store.remove(link); if (installed == null) nav.back() }) }
        if (installed != null) add(Triple(R.drawable.sym_delete, "Uninstall", onRemove))
    }
    if (entries.isNotEmpty()) Box {
        SymButton(R.drawable.sym_more_vert, "More") { open = true }
        DropdownMenu(open, { open = false }, shape = MaterialTheme.shapes.medium) {
            for ((icon, text, act) in entries) DropdownMenuItem({ Text(text) }, { open = false; act() }, leadingIcon = { Sym(icon) })
        }
    }
}

private fun permissions(about: About, origin: Origin?): List<String> {
    val names = if (origin?.kind == Kind.Play) about.play?.permissions.orEmpty() else {
        val best: RepoVersion? = (about.repos.entries.firstOrNull { it.key.fingerprint == origin?.key } ?: about.repos.entries.firstOrNull())?.value?.sorted?.firstOrNull()
        best?.manifest?.run { usesPermission + usesPermissionSdk23 }?.map { it.name }.orEmpty()
    }
    return names.map { it.removePrefix("android.permission.") }.distinct().sorted()
}

@Composable
private fun Shot(picture: Picture) {
    val context = LocalContext.current
    var image by remember(picture.url) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(picture.url) { image = Pictures.load(context, picture, 1200) }
    val shown = image
    val shape = MaterialTheme.shapes.medium
    if (shown == null) Box(Modifier.width(160.dp).height(320.dp).clip(shape).background(MaterialTheme.colorScheme.surfaceContainerHigh))
    else Image(shown, null, Modifier.height(320.dp).clip(shape), contentScale = ContentScale.FillHeight)
}

/** A long text, of which a tap shows the rest. */
@Composable
private fun Long(title: String, text: AnnotatedString, lines: Int) = Section(title) {
    row {
        var whole by remember { mutableStateOf(false) }
        var more by remember { mutableStateOf(false) }
        Column(Modifier.clickable(more || whole) { whole = !whole }.fillMaxWidth().padding(16.dp).animateContentSize()) {
            Text(text, style = MaterialTheme.typography.bodyMedium, maxLines = if (whole) Int.MAX_VALUE else lines, overflow = TextOverflow.Ellipsis, onTextLayout = { if (!whole) more = it.hasVisualOverflow })
            if (more || whole) Text(if (whole) "Less" else "More", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
    }
}

package local.echoppe.android

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.util.AtomicFile
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import local.echoppe.core.Choice
import local.echoppe.core.Files
import local.echoppe.core.Installed
import local.echoppe.core.Kind
import local.echoppe.core.KnownRepos
import local.echoppe.core.LinkApp
import local.echoppe.core.LinkState
import local.echoppe.core.ObtainiumExport
import local.echoppe.core.Offer
import local.echoppe.core.Offers
import local.echoppe.core.Origin
import local.echoppe.core.PlayApp
import local.echoppe.core.Release
import local.echoppe.core.ReleaseFile
import local.echoppe.core.Repo
import local.echoppe.core.RepoApp
import local.echoppe.core.RepoLink
import local.echoppe.core.RepoVersion
import local.echoppe.core.Settings
import local.echoppe.core.Versions
import local.echoppe.core.forUser
import local.echoppe.core.json
import local.escale.integration.EscaleProvider
import java.io.File
import java.io.IOException

/** What the sources said last. It can all be asked again, but then the store would open empty. */
@Serializable
data class Found(
    val links: Map<String, LinkState> = emptyMap(), val play: Map<String, PlayApp> = emptyMap(), val checked: Long = 0,
    /** Sources that did not answer the last time, and why: fingerprints, links and [State.PLAY]. */
    val silent: Map<String, String> = emptyMap(),
)

/** A newer version of an installed app, from the source it is followed at. */
data class Update(val installed: Installed, val offer: Offer)

/** How far an app is on its way to the phone. */
sealed interface Work {
    data object Waiting : Work
    data class Loading(val done: Long, val all: Long) : Work
    data object Installing : Work
}

/** A release has several files for this phone, and only the user knows which. */
class Ask(val link: LinkApp, val release: Release, val files: List<ReleaseFile>, val answer: (ReleaseFile?) -> Unit)

data class State(
    val settings: Settings = Settings(),
    val found: Found = Found(),
    val installed: Map<String, Installed> = emptyMap(),
    /** Where each installed app is followed, as far as is known. */
    val origins: Map<String, Origin> = emptyMap(),
    val updates: List<Update> = emptyList(),
    /** By package, or by link while the package is not known. */
    val works: Map<String, Work> = emptyMap(),
    /** Why an app did not get onto the phone, by the same. */
    val failures: Map<String, String> = emptyMap(),
    val repos: Map<String, RepoState> = emptyMap(),
    val checking: Boolean = false,
    val access: Access = Access.NotInstalled,
    val ask: Ask? = null,
    /** The phone and the catalogue were read. */
    val loaded: Boolean = false,
) {
    /** The same, without sources that are gone or off. */
    val silent get() = found.silent.filterKeys { key -> if (key == PLAY) settings.play else settings.repos.any { it.fingerprint == key && it.enabled } || settings.links.any { it.url == key } }

    fun name(origin: Origin): String = when (origin.kind) {
        Kind.Repo -> settings.repos.firstOrNull { it.fingerprint == origin.key }?.let { it.name.ifEmpty { it.address.substringAfter("://").substringBefore('/') } } ?: "Unknown repository"
        Kind.Link -> origin.key.substringAfter("://").substringBefore('/').removePrefix("www.").let { SITES[it] ?: it }
        Kind.Play -> "Google Play"
    }

    companion object {
        const val PLAY = "play"
        private val SITES = mapOf("github.com" to "GitHub", "gitlab.com" to "GitLab", "codeberg.org" to "Codeberg", "git.sr.ht" to "SourceHut", "git.disroot.org" to "Disroot")
    }
}

/** An app in a list: found, installed or both. */
data class Hit(val key: String, val packageName: String?, val name: String, val summary: String, val picture: Picture?, val origins: List<Origin>)

/** Everything the sources know about one app. */
data class About(
    val key: String,
    val packageName: String?,
    val repos: Map<Repo, RepoApp> = emptyMap(),
    val link: LinkApp? = null,
    val play: PlayApp? = null,
    /** Play is still being asked. */
    val waiting: Boolean = false,
    /** Why Play did not answer. */
    val problem: String? = null,
)

/** The whole store: its settings, what the sources have, what is on the phone, and everything that changes them. */
object Store {
    private lateinit var app: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    private val _said = MutableSharedFlow<String>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Short news for whoever has the store open. */
    val said: SharedFlow<String> = _said

    private lateinit var http: Http
    private lateinit var catalogue: Catalogue
    private lateinit var repositories: Repositories
    private lateinit var links: Links
    private lateinit var play: Play
    private lateinit var installer: Installer
    internal lateinit var phone: Phone private set
    internal lateinit var shizuku: ShizukuAccess private set

    private val ready = CompletableDeferred<Unit>()

    @Synchronized
    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        http = Http()
        phone = Phone(app)
        catalogue = Catalogue(app)
        repositories = Repositories(http, catalogue, app.cacheDir, Secrets::decrypt, { phone.languages })
        links = Links(http, phone.device.abis) { state.value.settings.token.takeIf { it.isNotEmpty() }?.let(Secrets::decrypt) }
        play = Play.on(app, http) { phone.locale }
        shizuku = ShizukuAccess(app)
        installer = Installer(app, phone, shizuku)
        scope.launch { shizuku.state.collect { access -> _state.update { it.copy(access = access) } } }
        scope.launch(Dispatchers.IO) {
            installer.clean()
            _state.update { it.copy(settings = read(SETTINGS) ?: Settings(), found = read(FOUND) ?: Found()) }
            state.value.settings.let { if (it.welcomed) CheckJob.scheduleIfMissing(app, it) }
            phoneChanged()
            for (change in changes) weigh()
        }
        app.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                scope.launch(Dispatchers.IO) { phoneChanged(intent.data?.schemeSpecificPart) }
            }
        }, IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        })
    }

    // ---- Keeping ----

    private const val SETTINGS = "settings.json"
    private const val FOUND = "found.json"
    private val writing = Mutex()

    private inline fun <reified T> read(name: String): T? = try {
        json.decodeFromString<T>(AtomicFile(File(app.filesDir, name)).readFully().decodeToString())
    } catch (_: IOException) { // none yet
        null
    } catch (e: IllegalArgumentException) {
        Log.e("Store", "$name cannot be read", e)
        null
    }

    private suspend inline fun <reified T> write(name: String, crossinline value: () -> T) = writing.withLock {
        withContext(Dispatchers.IO) {
            val file = AtomicFile(File(app.filesDir, name))
            val out = file.startWrite()
            try {
                out.write(json.encodeToString(value()).toByteArray())
                file.finishWrite(out)
            } catch (e: IOException) {
                file.failWrite(out)
                Log.e("Store", "$name cannot be kept", e)
            }
        }
    }

    /** Every decision of the user goes through here. */
    fun change(edit: (Settings) -> Settings) {
        val before = state.value.settings
        _state.update { it.copy(settings = edit(it.settings)) }
        val after = state.value.settings
        if (before.hours != after.hours || before.unmetered != after.unmetered) CheckJob.schedule(app, after)
        scope.launch {
            write(SETTINGS) { state.value.settings }
            changes.trySend(Unit)
        }
    }

    private suspend fun found(edit: (Found) -> Found) {
        _state.update { it.copy(found = edit(it.found)) }
        write(FOUND) { state.value.found }
        changes.trySend(Unit)
    }

    // ---- What is on the phone, and what is newer ----

    private val changes = Channel<Unit>(Channel.CONFLATED)

    /** Reads one app again, or all of them. */
    private fun phoneChanged(packageName: String? = null) {
        if (packageName == null) {
            val apps = phone.apps().associateBy { it.name }
            _state.update { it.copy(installed = apps) }
        } else {
            val one = phone.app(packageName)?.takeUnless { it.system }
            _state.update { it.copy(installed = if (one == null) it.installed - packageName else it.installed + (packageName to one)) }
        }
        changes.trySend(Unit)
    }

    /** Works out where every app is followed and what is newer there. One at a time, or an older answer could come last. */
    @Synchronized
    private fun weigh() {
        val now = state.value
        val repos = now.settings.repos.filter { it.enabled }
        val known = catalogue.apps(now.installed.keys, repos.map { it.fingerprint })
        val origins = now.installed.values.mapNotNull { app -> Offers.origin(app, now.settings, known[app.name].orEmpty())?.let { app.name to it } }.toMap()
        val updates = origins.mapNotNull { (name, origin) ->
            val installed = now.installed.getValue(name)
            offer(now, origin, installed, known[name].orEmpty())?.takeIf { it.isUpdate && !now.settings.ignores(name, it.sign) }?.let { Update(installed, it) }
        }.sortedBy { it.installed.label.lowercase() }
        val states = now.settings.repos.associate { it.fingerprint to catalogue.state(it.fingerprint) }
        _state.update { it.copy(origins = origins, updates = updates, repos = states, loaded = true) }
        ready.complete(Unit)
        val news = now.settings.welcomed to updates.map { it.installed.name to it.offer.version }
        if (news != told) EscaleProvider.changed(app)
        told = news
    }

    /** What Escale's widget was last told of. */
    private var told: Pair<Boolean, List<Pair<String, String>>>? = null

    private fun offer(now: State, origin: Origin, installed: Installed, repos: Map<String, RepoApp>): Offer? = when (origin.kind) {
        Kind.Repo -> repos[origin.key]?.let { app -> Offers.of(now.settings.repos.first { it.fingerprint == origin.key }, app, installed, phone.device, installed.name in now.settings.betas) }
        Kind.Link -> now.settings.links.firstOrNull { it.url == origin.key }?.let { Offers.of(it, now.found.links[it.url], installed) }
        Kind.Play -> now.found.play[installed.name]?.let { Offers.of(it, installed) }
    }

    /** Everything that the sources have for one app. */
    fun offers(about: About, now: State): List<Offer> {
        val installed = about.packageName?.let(now.installed::get)
        val beta = about.packageName in now.settings.betas
        return about.repos.mapNotNull { (repo, app) -> Offers.of(repo, app, installed, phone.device, beta) } +
            listOfNotNull(about.link?.let { Offers.of(it, now.found.links[it.url], installed) }, about.play?.let { Offers.of(it, installed) })
    }

    // ---- Asking the sources ----

    private val checks = Mutex()

    /** Asks every source what is new. A second call waits for the first and then does nothing more. */
    suspend fun check() {
        ready.await()
        val started = System.currentTimeMillis()
        checks.withLock {
            if (state.value.found.checked >= started) return
            _state.update { it.copy(checking = true) }
            try {
                coroutineScope {
                    val now = state.value
                    launch { for (repo in now.settings.repos.filter { it.enabled }) refresh(repo) }
                    val few = Semaphore(4)
                    launch { now.settings.links.map { link -> async { few.withPermit { refresh(link) } } }.awaitAll() }
                    if (now.settings.play) launch {
                        val wanted = now.installed.values.filter { Offers.origin(it, now.settings, emptyMap()) == Origin.Play }.map { it.name }
                        if (wanted.isNotEmpty()) telling(State.PLAY) {
                            val apps = play.details(wanted).associate { it.packageName to it.brief() }
                            found { it.copy(play = apps) }
                        }
                    }
                }
                found { it.copy(checked = System.currentTimeMillis()) }
                withContext(Dispatchers.IO) { weigh() } // whoever waited for this wants the list
            } finally {
                _state.update { it.copy(checking = false) }
            }
        }
    }

    fun checkNow() {
        scope.launch { check() }
    }

    /** Asks when nobody has for some hours, as after a phone that was off. With "Only on Wi-Fi", not on a network that costs. */
    fun checkIfOld() {
        scope.launch {
            ready.await()
            val settings = state.value.settings
            if (!settings.welcomed || settings.hours <= 0 || System.currentTimeMillis() - state.value.found.checked <= settings.hours * 3_600_000L) return@launch
            if (settings.unmetered && app.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered) return@launch
            check()
        }
    }

    private suspend fun refresh(repo: Repo) = telling(repo.fingerprint) {
        if (repositories.update(repo)) changes.trySend(Unit)
        // Now that it can be read, the repository says what it is called
        val name = catalogue.state(repo.fingerprint).info.name.forUser(phone.languages)
        if (name != null && name != repo.name) change { it.copy(repos = it.repos.map { one -> if (one.fingerprint == repo.fingerprint) one.copy(name = name) else one }) }
        else changes.trySend(Unit)
    }

    private suspend fun refresh(link: LinkApp) = telling(link.url) {
        val release = links.newest(link)
        found { it.with(link.url) { state -> state.copy(release = release, checked = System.currentTimeMillis(), problem = if (release == null) "No release has an APK for this phone" else "") } }
    }

    private fun Found.with(url: String, edit: (LinkState) -> LinkState) = copy(links = links + (url to edit(links[url] ?: LinkState())))

    /** Remembers why a source did not answer, until it does. */
    private suspend fun telling(source: String, ask: suspend () -> Unit) {
        try {
            ask()
            if (source in state.value.found.silent) found { it.copy(silent = it.silent - source) }
        } catch (e: IOException) {
            Log.w("Store", "$source did not answer", e)
            found { it.copy(silent = it.silent + (source to reason(e))) }
        }
    }

    /** What an update list needs; the page of an app asks again for the rest. */
    private fun PlayApp.brief() = copy(description = "", screenshots = emptyList(), changes = "", permissions = emptyList())

    // ---- Finding ----

    /** Apps for [query], first from what is here and then with those of Play. The flag says whether more will come. */
    fun search(query: String): Flow<Pair<List<Hit>, Boolean>> = flow {
        val now = state.value
        val repos = now.settings.repos.filter { it.enabled }
        val hits = LinkedHashMap<String, Hit>()
        fun add(hit: Hit) {
            val old = hits[hit.key]
            hits[hit.key] = if (old == null) hit else old.copy(origins = (old.origins + hit.origins).distinct(), picture = old.picture ?: hit.picture, summary = old.summary.ifEmpty { hit.summary })
        }
        fun sorted() = hits.values.sortedWith(compareBy({ Ranking.of(query, it.name, it.packageName, it.summary) }, { it.name.length }))
        val order = repos.mapIndexed { i, repo -> repo.fingerprint to i }.toMap()
        for (row in catalogue.search(query, order.keys.toList()).sortedBy { order[it.repo] }) add(hit(row, repos))
        for (link in now.settings.links) {
            val words = Catalogue.plain(query).split(' ').filter { it.isNotEmpty() }
            val text = Catalogue.plain("${link.label} ${link.summary} ${link.url} ${link.packageName}")
            if (words.all { it in text }) add(hit(link))
        }
        for (one in now.installed.values) if (one.name !in hits && query.isNotBlank() && Catalogue.plain(query).trim() in Catalogue.plain(one.label)) add(hit(one, now))
        emit(sorted() to now.settings.play)
        if (!now.settings.play) return@flow
        try {
            for (found in play.search(query)) add(Hit(found.packageName, found.packageName, found.name, found.developer.ifEmpty { found.summary }, found.icon?.let { Picture(it) }, listOf(Origin.Play)))
            if (State.PLAY in state.value.found.silent) found { it.copy(silent = it.silent - State.PLAY) }
        } catch (e: IOException) {
            found { it.copy(silent = it.silent + (State.PLAY to reason(e))) }
        }
        emit(sorted() to false)
    }.flowOn(Dispatchers.IO)

    /** What the repositories got last. */
    suspend fun latest(): List<Hit> = withContext(Dispatchers.IO) {
        val repos = state.value.settings.repos.filter { it.enabled }
        catalogue.latest(repos.map { it.fingerprint }).map { hit(it, repos) }.distinctBy { it.key }
    }

    private fun hit(row: RepoRow, repos: List<Repo>): Hit {
        val repo = repos.first { it.fingerprint == row.repo }
        return Hit(row.packageName, row.packageName, row.name, row.summary, row.icon?.let { picture(repo, it) }, listOf(Origin(Kind.Repo, row.repo)))
    }

    fun hit(link: LinkApp): Hit = Hit(link.packageName.ifEmpty { link.url }, link.packageName.ifEmpty { null }, link.label, link.summary.ifEmpty { link.author }, null, listOf(Origin(Kind.Link, link.url)))

    fun hit(app: Installed, now: State): Hit = Hit(app.name, app.name, app.label, app.version, null, listOfNotNull(now.origins[app.name]))

    fun picture(repo: Repo, file: String) = Picture(repo.address + file.encoded(), repositories.headers(repo))

    /** The app behind a key: a package, or a link while its package is not known. First from what is here, then with Play. */
    fun about(key: String): Flow<About> = flow {
        val now = state.value
        val link = now.settings.links.firstOrNull { it.url == key || it.packageName.isNotEmpty() && it.packageName == key }
        val packageName = if ("://" in key) link?.packageName?.ifEmpty { null } else key
        val repos = now.settings.repos.filter { it.enabled }
        val inRepos = packageName?.let { catalogue.app(it, repos.map { repo -> repo.fingerprint }) }.orEmpty()
        val about = About(key, packageName, repos.filter { it.fingerprint in inRepos }.associateWith { inRepos.getValue(it.fingerprint) }, link)
        if (!now.settings.play || packageName == null) return@flow emit(about)
        emit(about.copy(play = now.found.play[packageName], waiting = true))
        try {
            emit(about.copy(play = play.details(packageName)))
        } catch (e: IOException) {
            emit(about.copy(play = now.found.play[packageName], problem = reason(e)))
        }
    }.flowOn(Dispatchers.IO)

    // ---- Installing ----

    private val works = mutableMapOf<String, Job>()
    private val loading = Semaphore(3)
    private val installing = Mutex()

    /** Installs or updates an app from [origin]: its newest version there, or [version] of a repository. */
    fun install(key: String, origin: Origin, way: Way, version: RepoVersion? = null): Job = synchronized(works) {
        works[key]?.takeIf { it.isActive } ?: scope.launch {
            try {
                _state.update { it.copy(works = it.works + (key to Work.Waiting), failures = it.failures - key) }
                bring(key, origin, way, version)
            } catch (_: DismissedException) {
            } catch (e: IOException) {
                Log.w("Store", "$key was not installed", e)
                _state.update { it.copy(failures = it.failures + (key to reason(e))) }
            } finally {
                _state.update { it.copy(works = it.works - key) }
            }
        }.also { works[key] = it }
    }

    fun cancel(key: String) = synchronized(works) { works[key]?.cancel() }

    /** Installs [updates], this store itself last, as it closes for that. They stop when the caller does. */
    suspend fun update(updates: List<Update>, way: Way) {
        val (own, others) = updates.partition { it.installed.name == app.packageName }
        try {
            others.map { install(it.installed.name, it.offer.origin, way) }.joinAll()
            own.forEach { install(it.installed.name, it.offer.origin, way).join() }
        } catch (e: CancellationException) {
            updates.forEach { cancel(it.installed.name) }
            throw e
        }
    }

    fun updateAll(way: Way) {
        scope.launch { update(state.value.updates, way) }
    }

    private suspend fun bring(key: String, origin: Origin, way: Way, version: RepoVersion?) {
        val packageName = key.takeIf { "://" !in it }
        val installed = packageName?.let(phone::app)
        val link = if (origin.kind == Kind.Link) state.value.settings.links.firstOrNull { it.url == origin.key } ?: return else null
        val release = link?.let { state.value.found.links[it.url]?.release ?: links.newest(it) ?: throw InstallException("There is no release with an APK for this phone") }
        val parcel = when (origin.kind) {
            Kind.Repo -> fromRepo(packageName!!, origin.key, version, installed)
            Kind.Play -> fromPlay(packageName!!, installed)
            Kind.Link -> fromLink(link!!, release!!, way) ?: return
        }
        loading.withPermit {
            var shown = 0L
            installer.fetched(parcel, { done, all ->
                // Not at every piece that arrives
                if (done - shown > 200_000 || done == all) {
                    shown = done
                    _state.update { it.copy(works = it.works + (key to Work.Loading(done, all))) }
                }
            }) { files ->
                _state.update { it.copy(works = it.works + (key to Work.Installing)) }
                val apk = installer.check(parcel, files)
                val before = phone.app(apk.name)
                // A version that could not be told apart by its name, and is the one that is here
                val same = link != null && before?.code == apk.code && state.value.found.links[link.url]?.known?.code != apk.code
                if (!same) installing.withLock { installer.install(files, way) }
                settle(apk, origin, link, release)
                if (same) _said.tryEmit("${apk.label} was up to date")
            }
        }
    }

    /** Remembers where an app came from now, and which release it is. */
    private suspend fun settle(apk: Installed, origin: Origin, link: LinkApp?, release: Release?) {
        if (link != null && release != null) found { it.with(link.url) { state -> state.copy(known = Versions.Known(release.version, apk.code)) } }
        change { settings ->
            settings.copy(
                origins = settings.origins + (apk.name to origin),
                links = settings.links.map { if (it.url == link?.url) it.copy(packageName = apk.name, name = apk.label) else it },
            )
        }
        phoneChanged(apk.name)
    }

    private fun fromRepo(packageName: String, fingerprint: String, version: RepoVersion?, installed: Installed?): Parcel {
        val repo = state.value.settings.repos.first { it.fingerprint == fingerprint }
        val offered = catalogue.app(packageName, listOf(fingerprint))[fingerprint] ?: throw InstallException("${repo.name} no longer has this app")
        val beta = packageName in state.value.settings.betas
        val chosen = version ?: offered.best(phone.device, installed?.signers, beta) ?: offered.best(phone.device, null, beta) ?: throw InstallException("${repo.name} has no version for this phone")
        if (chosen.file.sha256.length != 64) throw WrongFileException("No hash")
        return Parcel(packageName, chosen.manifest.signer?.sha256.orEmpty().toSet(), chosen.manifest.versionCode, listOf(Parcel.Part(chosen.file.size) { file, onProgress ->
            repositories.fetch(repo, chosen.file, file, onProgress = onProgress)
        }))
    }

    private suspend fun fromPlay(packageName: String, installed: Installed?): Parcel {
        val offered = play.details(packageName) ?: throw InstallException("Play does not have this app here")
        if (offered.library) throw InstallException("It needs a shared library that only the Play Store can install")
        val files = play.files(offered, installed?.let { phone.playSigner(it.name) })
        if (files.isEmpty()) throw InstallException("Play has no files for this phone")
        return Parcel(packageName, offered.signers, offered.code, files.sortedBy { it.type != com.aurora.gplayapi.model.AppFile.Type.BASE }.map { file ->
            if (file.sha256.isEmpty() && file.sha1.isEmpty()) throw WrongFileException("No hash")
            Parcel.Part(file.size, file.sha1) { to, onProgress -> http.file(file.url, to, sha256 = file.sha256, size = file.size, onProgress = onProgress) }
        })
    }

    /** Null when the user has to pick a file first and did not. */
    private suspend fun fromLink(link: LinkApp, release: Release, way: Way): Parcel? {
        val file = when (val choice = Files.choose(release.files, phone.device.abis, link.files, link.chosen)) {
            Choice.None -> throw InstallException("The release has no APK for this phone")
            is Choice.One -> choice.file
            is Choice.Several -> pick(link, release, choice.files) ?: return null
        }
        return Parcel(link.packageName.ifEmpty { null }, parts = listOf(Parcel.Part(file.size) { to, onProgress ->
            http.file(file.url, to, sha256 = file.sha256, size = file.size, onProgress = onProgress)
        }))
    }

    /** Asks which file it is, and keeps the answer for the next releases. */
    private suspend fun pick(link: LinkApp, release: Release, files: List<ReleaseFile>): ReleaseFile? {
        if (!open) throw InstallException("Choose which file fits this phone")
        val answer = CompletableDeferred<ReleaseFile?>()
        asking.withLock {
            _state.update { it.copy(ask = Ask(link, release, files) { file -> answer.complete(file) }) }
            try {
                answer.await()
            } finally {
                _state.update { it.copy(ask = null) }
            }
        }
        val file = answer.await() ?: return null
        change { settings -> settings.copy(links = settings.links.map { if (it.url == link.url) it.copy(chosen = Files.shape(file.name)) else it }) }
        return file
    }

    private val asking = Mutex()

    /** Somebody is looking at the store and can answer. */
    @Volatile var open = false

    fun remove(packageName: String) {
        scope.launch {
            try {
                installer.remove(packageName)
                phoneChanged(packageName)
            } catch (e: IOException) {
                _said.tryEmit(reason(e))
            }
        }
    }

    // ---- Sources ----

    internal suspend fun look(link: RepoLink): Repositories.Found = repositories.look(link, Secrets::encrypt)

    /** Adds a repository, or takes over the address and login of one that is here. */
    fun add(repo: Repo) {
        change { settings ->
            val old = settings.repos.any { it.fingerprint == repo.fingerprint }
            settings.copy(repos = if (old) settings.repos.map { if (it.fingerprint == repo.fingerprint) repo else it } else settings.repos + repo)
        }
        scope.launch { refresh(repo) }
    }

    fun remove(repo: Repo) {
        change { it.copy(repos = it.repos.filterNot { one -> one.fingerprint == repo.fingerprint }, origins = it.origins.filterValues { origin -> origin != Origin(Kind.Repo, repo.fingerprint) }) }
        scope.launch(Dispatchers.IO) {
            catalogue.remove(repo.fingerprint)
            changes.trySend(Unit)
        }
    }

    suspend fun lookLink(url: String): LinkApp = links.look(url)

    /** Follows a link. */
    suspend fun add(link: LinkApp) {
        change { settings -> settings.copy(links = settings.links.filterNot { it.url == link.url } + link) }
        refresh(link)
    }

    /** Takes over changed rules for a link, and looks again with them. */
    fun edit(link: LinkApp) {
        change { settings -> settings.copy(links = settings.links.map { if (it.url == link.url) link else it }) }
        scope.launch { refresh(link) }
    }

    fun remove(link: LinkApp) {
        change { it.copy(links = it.links.filterNot { one -> one.url == link.url }, origins = it.origins.filterValues { origin -> origin != Origin(Kind.Link, link.url) }) }
        scope.launch { found { it.copy(links = it.links - link.url) } }
    }

    fun usePlay(on: Boolean) {
        change { it.copy(play = on) }
        if (on && state.value.settings.welcomed) checkNow()
    }

    fun follow(packageName: String, origin: Origin) = change { it.copy(origins = it.origins + (packageName to origin)) }

    /** What an import did. */
    class Imported(val links: Int, /** Addresses of repositories that are not here yet. */ val repos: List<String>, val left: List<ObtainiumExport.Left>)

    /** Takes over an export of Obtainium or of this store. Null when it is neither. */
    suspend fun import(text: String): Imported? {
        ready.await()
        own(text)?.let { new ->
            change { old ->
                old.copy(
                    repos = old.repos + new.repos.filter { one -> old.repos.none { it.fingerprint == one.fingerprint } },
                    links = old.links + new.links.filter { one -> old.links.none { it.url == one.url } },
                    origins = new.origins + old.origins, ignored = new.ignored + old.ignored, betas = new.betas + old.betas, play = old.play || new.play,
                )
            }
            checkNow()
            return Imported(new.links.size, emptyList(), emptyList())
        }
        val read = ObtainiumExport.read(text) ?: return null
        val now = state.value
        val new = read.links.filter { link -> now.settings.links.none { it.url == link.url } }
        val byAddress = (now.settings.repos + KnownRepos.all).associateBy { it.address }
        val here = now.settings.repos.map { it.address }.toSet()
        // What Obtainium installed last is what is on the phone, as far as anyone knows
        found { old ->
            new.fold(old) { found, link ->
                val app = now.installed[link.packageName]
                val release = read.releases[link.url]
                if (app == null || release == null) found else found.with(link.url) { it.copy(known = Versions.Known(release, app.code)) }
            }
        }
        change { settings ->
            settings.copy(
                links = settings.links + new,
                origins = new.filter { it.packageName.isNotEmpty() }.associate { it.packageName to Origin(Kind.Link, it.url) } +
                    read.fromRepos.mapNotNull { one -> byAddress[one.address]?.let { one.packageName to Origin(Kind.Repo, it.fingerprint) } } + settings.origins,
            )
        }
        checkNow()
        return Imported(new.size, read.fromRepos.map { it.address }.distinct().filterNot { it in here }, read.left)
    }

    private fun own(text: String): Settings? = if (!text.contains(MARK)) null else try {
        json.decodeFromString<Export>(text).store
    } catch (_: IllegalArgumentException) {
        null
    }

    private const val MARK = "\"store\""

    @Serializable
    private class Export(val store: Settings)

    /** The sources and choices, without what is secret, for another phone. */
    fun export(): String = json.encodeToString(Export(state.value.settings.let { it.copy(token = "", repos = it.repos.map { repo -> repo.copy(user = "", secret = "") }) }))

    fun setToken(token: String) = change { it.copy(token = if (token.isBlank()) "" else Secrets.encrypt(token.trim())) }

    fun say(text: String) {
        _said.tryEmit(text)
    }
}

/** What an ignored version is known by: links have no number, and some no name either. */
val Offer.sign get() = code?.toString() ?: version.ifEmpty { time.toString() }

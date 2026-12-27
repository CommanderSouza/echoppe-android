package local.echoppe.android

import android.content.Context
import com.aurora.gplayapi.PlayClient
import com.aurora.gplayapi.PlayException
import com.aurora.gplayapi.android.NativeDeviceProperties
import com.aurora.gplayapi.device.DeviceProfile
import com.aurora.gplayapi.device.DeviceRegistry
import com.aurora.gplayapi.engine.OkHttpEngine
import com.aurora.gplayapi.model.App
import com.aurora.gplayapi.model.AppFile
import com.aurora.gplayapi.model.Restriction
import com.aurora.gplayapi.net.HttpEngine
import com.aurora.gplayapi.session.DefaultPlaySessions
import com.aurora.gplayapi.session.PlaySessions
import com.aurora.gplayapi.web.WebPlayClient
import local.echoppe.core.PlayApp
import java.io.IOException
import java.util.Base64
import java.util.Locale

/** Play does not hand out this app here: it costs something, or is not for this phone or country. */
class PlayRefusedException(val paid: Boolean, message: String) : IOException(message)

/**
 * The Play Store without its app and without an account, through Aurora Store's library. The phone checks in with Google as
 * a new, nameless device; Google sees its model and address, and which apps are asked for.
 */
internal class Play(engine: HttpEngine, sessions: PlaySessions, locale: () -> Locale, private val forget: suspend () -> Unit = {}) {
    private val client = PlayClient(engine, sessions)
    private val web = WebPlayClient(engine, locale)

    /** Only the website searches without an account. It does not know versions; [details] does. */
    suspend fun search(query: String): List<PlayApp> = ask { web.search.results(query).clusters.flatMap { it.apps }.filter { it.displayName.isNotEmpty() }.map(::read) }

    suspend fun details(packageName: String): PlayApp? = details(listOf(packageName)).firstOrNull()

    /** Those that Play has, in any order. */
    suspend fun details(packageNames: List<String>): List<PlayApp> = packageNames.chunked(50).flatMap { some -> ask { client.apps.details(some).map(::read) } }

    /** The files of a version. [signer] is the SHA-1 of the installed app's certificate, by which Play finds files that fit it. */
    suspend fun files(app: PlayApp, signer: String?): List<AppFile> {
        if (!app.free) throw PlayRefusedException(paid = true, app.price)
        val files = ask { client.delivery.resolve(packageName = app.packageName, versionCode = app.code, offerType = app.offer, certificateHash = signer) }
        if (files.any { it.type == AppFile.Type.OBB }) throw PlayRefusedException(paid = false, "OBB")
        return files.filter { it.type == AppFile.Type.BASE || it.type == AppFile.Type.SPLIT }
    }

    /** Checks in anew once when Google has forgotten this nameless device. */
    private suspend fun <T> ask(question: suspend () -> T): T = try {
        try {
            question()
        } catch (_: PlayException.Unauthorized) {
            forget()
            question()
        }
    } catch (e: PlayException.AppNotPurchased) {
        throw PlayRefusedException(paid = true, e.toString())
    } catch (e: PlayException.AppNotSupported) {
        throw PlayRefusedException(paid = false, e.toString())
    } catch (e: PlayException) {
        throw IOException(e.toString(), e)
    } catch (e: IOException) {
        throw e
    } catch (e: IllegalStateException) { // an answer that the library did not expect
        if (e is kotlin.coroutines.cancellation.CancellationException) throw e
        throw IOException(e)
    } catch (e: IllegalArgumentException) {
        throw IOException(e)
    }

    companion object {
        fun on(context: Context, http: Http, locale: () -> Locale): Play {
            val engine = OkHttpEngine(http.client)
            val sessions = DefaultPlaySessions(engine, profile(context), locale)
            return Play(engine, sessions, locale) { sessions.invalidateAnonymous() }
        }

        /** Read once: it asks the graphics chip what it can do. */
        private fun profile(context: Context): () -> DeviceProfile {
            val profile by lazy {
                try {
                    DeviceRegistry.parse("native", NativeDeviceProperties.read(context))
                } catch (_: IllegalArgumentException) { // a phone that does not say all that Play wants to know
                    DeviceRegistry.default
                }
            }
            return { profile }
        }

        internal fun read(app: App) = PlayApp(
            app.packageName, app.displayName, app.developerName, app.shortDescription.ifEmpty { app.summary }, app.description, app.iconArtwork.url.ifEmpty { null },
            app.screenshots.map { it.url }.filter { it.isNotEmpty() }, app.changes, app.versionName, app.versionCode, app.updateDownloadSize.takeIf { it > 0 } ?: app.size, app.updatedOn,
            app.rating.average.takeIf { it > 0 }?.let { "%.1f".format(it) }.orEmpty(), app.downloadString, app.isFree, app.price, app.containsAds, app.developerWebsite, app.permissions,
            app.certificateSetList.mapNotNull { hex(it.sha256) }.toSet(), app.restriction == Restriction.AVAILABLE,
            library = app.dependencies.dependentLibraries.isNotEmpty(), offer = app.offerType.takeIf { it > 0 } ?: 1,
        )

        /** Play writes hashes in Base64. */
        private fun hex(hash: String): String? = try {
            Base64.getUrlDecoder().decode(hash.trimEnd('=')).takeIf { it.size == 32 }?.hex()
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}

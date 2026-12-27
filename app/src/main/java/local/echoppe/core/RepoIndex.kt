package local.echoppe.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

internal val json = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
    explicitNulls = false
}

// The parts of F-Droid's index, version 2, that the store uses. See https://f-droid.org/docs/All_our_APIs/

/** What entry.jar says: which index there is now, and how to get there from older ones. */
@Serializable
data class Entry(val timestamp: Long, val index: RepoFile, val diffs: Map<String, RepoFile> = emptyMap())

@Serializable
data class RepoFile(val name: String, val sha256: String = "", val size: Long = 0)

@Serializable
data class RepoInfo(
    val name: Map<String, String> = emptyMap(),
    val description: Map<String, String> = emptyMap(),
    val mirrors: List<Mirror> = emptyList(),
    val antiFeatures: Map<String, Named> = emptyMap(),
    val categories: Map<String, Named> = emptyMap(),
) {
    @Serializable
    data class Mirror(val url: String)

    @Serializable
    data class Named(val name: Map<String, String> = emptyMap(), val description: Map<String, String> = emptyMap())
}

@Serializable
data class RepoApp(val metadata: Metadata, val versions: Map<String, RepoVersion> = emptyMap()) {

    /** Newest first. */
    val sorted by lazy { versions.values.sortedByDescending { it.manifest.versionCode } }

    /**
     * The newest version for this phone, or null. Only one that can replace the installed app when there is one
     * ([signers]), and otherwise only from the developer the repository prefers.
     */
    fun best(device: Device, signers: Set<String>? = null, beta: Boolean = false): RepoVersion? {
        val wanted = signers ?: metadata.preferredSigner?.let(::setOf)
        return sorted.firstOrNull { it.fits(device) && (beta || it.releaseChannels.isEmpty()) && (wanted == null || it.signedBy(wanted)) }
    }
}

@Serializable
data class Metadata(
    val name: Map<String, String> = emptyMap(),
    val summary: Map<String, String> = emptyMap(),
    val description: Map<String, String> = emptyMap(),
    val added: Long = 0,
    val lastUpdated: Long = 0,
    val webSite: String? = null,
    val sourceCode: String? = null,
    val issueTracker: String? = null,
    val changelog: String? = null,
    val license: String? = null,
    val preferredSigner: String? = null,
    val categories: List<String> = emptyList(),
    val authorName: String? = null,
    val donate: List<String> = emptyList(),
    val icon: Map<String, RepoFile> = emptyMap(),
    val screenshots: Map<String, Map<String, List<RepoFile>>> = emptyMap(),
)

@Serializable
data class RepoVersion(
    val added: Long = 0,
    val file: RepoFile,
    val manifest: Manifest,
    val releaseChannels: List<String> = emptyList(),
    val antiFeatures: Map<String, Map<String, String>> = emptyMap(),
    val whatsNew: Map<String, String> = emptyMap(),
) {
    fun fits(device: Device): Boolean {
        val sdk = manifest.usesSdk
        return device.sdk >= (sdk?.minSdkVersion ?: 0) && device.sdk <= (manifest.maxSdkVersion ?: Int.MAX_VALUE) &&
            (sdk?.targetSdkVersion ?: 1) >= device.lowestTarget &&
            (manifest.nativecode.isEmpty() || manifest.nativecode.any { it in device.abis }) &&
            manifest.features.all { it.name in device.features }
    }

    /** Android could only take several signers together, which no repository describes well enough. */
    fun signedBy(signers: Set<String>) = manifest.signer.let { it != null && !it.hasMultipleSigners && it.sha256.any(signers::contains) }
}

@Serializable
data class Manifest(
    val versionName: String = "",
    val versionCode: Long = 0,
    val usesSdk: Sdk? = null,
    val maxSdkVersion: Int? = null,
    val signer: Signer? = null,
    val usesPermission: List<Named> = emptyList(),
    val usesPermissionSdk23: List<Named> = emptyList(),
    val nativecode: List<String> = emptyList(),
    val features: List<Named> = emptyList(),
) {
    @Serializable
    data class Sdk(val minSdkVersion: Int = 1, val targetSdkVersion: Int = 1)

    @Serializable
    data class Signer(val sha256: List<String> = emptyList(), val hasMultipleSigners: Boolean = false)

    @Serializable
    data class Named(val name: String)
}

/** The text or file for the user: the first of [languages] (tags such as pt-BR) there is one for, or English. */
fun <T> Map<String, T>.forUser(languages: List<String>): T? {
    for (tag in languages) {
        get(tag)?.let { return it }
        val language = tag.substringBefore('-')
        get(language)?.let { return it }
        entries.firstOrNull { it.key.isLanguage(language) }?.let { return it.value }
    }
    return get("en-US") ?: get("en") ?: values.firstOrNull()
}

private fun String.isLanguage(language: String) = startsWith(language) && (length == language.length || this[language.length] in "-_")

/** Puts a [change] on top of [this], as RFC 7396 has it: null takes away, objects go into each other, all else replaces. */
fun JsonElement?.patched(change: JsonElement): JsonElement {
    if (change !is JsonObject) return change
    val result = (this as? JsonObject).orEmpty().toMutableMap()
    for ((key, value) in change) if (value is JsonNull) result.remove(key) else result[key] = result[key].patched(value)
    return JsonObject(result)
}

/**
 * An app of the index without the languages the user does not read, which are most of it. English stays, as what there is
 * for most apps; without either, everything stays.
 */
fun trimmed(app: JsonObject, languages: List<String>): JsonObject {
    fun JsonElement.some(): JsonElement {
        if (this !is JsonObject) return this
        val kept = filterKeys { key -> key.isLanguage("en") || languages.any { key.isLanguage(it.substringBefore('-')) } }
        return if (kept.isEmpty()) this else JsonObject(kept)
    }

    fun JsonObject.with(vararg names: String, change: (JsonElement) -> JsonElement) =
        JsonObject(mapValues { (key, value) -> if (key in names) change(value) else value })

    fun JsonElement.each(change: (JsonElement) -> JsonElement) = if (this is JsonObject) JsonObject(mapValues { change(it.value) }) else this
    return app.with("metadata") { metadata ->
        (metadata as? JsonObject ?: return@with metadata)
            .minus(listOf("featureGraphic", "promoGraphic", "tvBanner", "video", "bitcoin", "litecoin", "flattrID")).let(::JsonObject)
            .with("name", "summary", "description", "icon") { it.some() }
            .with("screenshots") { shots -> shots.each { it.some() } }
    }.with("versions") { versions ->
        versions.each { version ->
            (version as? JsonObject)?.minus("src")?.let(::JsonObject)
                ?.with("whatsNew") { it.some() }?.with("antiFeatures") { features -> features.each { it.some() } } ?: version
        }
    }
}

/** The older index, version 1, which small repositories still use, as if it were the new one. */
object OldIndex {
    class Converted(val timestamp: Long, val repo: JsonObject, val apps: Map<String, JsonObject>)

    fun convert(text: String): Converted {
        val root = json.parseToJsonElement(text) as JsonObject
        val repo = root["repo"] as JsonObject
        val versions = (root["packages"] as? JsonObject).orEmpty()
        return Converted(
            timestamp = (repo["timestamp"] as JsonPrimitive).content.toLong(),
            repo = buildJsonObject {
                put("name", english(repo["name"]))
                put("description", english(repo["description"]))
                put("mirrors", JsonArray((repo["mirrors"] as? JsonArray).orEmpty().map { JsonObject(mapOf("url" to it)) }))
            },
            apps = (root["apps"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().mapNotNull { app ->
                val name = app.text("packageName") ?: return@mapNotNull null
                name to app(name, app, (versions[name] as? JsonArray).orEmpty().filterIsInstance<JsonObject>())
            }.toMap(),
        )
    }

    private fun english(text: JsonElement?) = JsonObject(if (text == null || text is JsonNull) emptyMap() else mapOf("en-US" to text))

    private fun file(name: String) = JsonObject(mapOf("name" to JsonPrimitive(name)))

    private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull

    private fun app(name: String, app: JsonObject, versions: List<JsonObject>): JsonObject {
        val localized = (app["localized"] as? JsonObject).orEmpty().mapNotNull { (tag, value) -> (value as? JsonObject)?.let { tag to it } }.toMap()
        fun texts(key: String): JsonObject {
            val own = localized.mapNotNull { (tag, value) -> value[key]?.takeUnless { it is JsonNull }?.let { tag to it } }.toMap()
            return if (own.isEmpty()) english(app[key]) else JsonObject(own)
        }

        // The oldest one says since when the app is there, and "what's new" is only kept for the suggested one.
        val suggested = app.text("suggestedVersionCode")
        return buildJsonObject {
            put("metadata", buildJsonObject {
                for (key in listOf("name", "summary", "description")) put(key, texts(key))
                for (key in listOf("added", "lastUpdated", "webSite", "sourceCode", "issueTracker", "changelog", "license", "authorName", "categories")) {
                    app[key]?.takeUnless { it is JsonNull }?.let { put(key, it) }
                }
                app.text("donate")?.let { put("donate", JsonArray(listOf(JsonPrimitive(it)))) }
                val icons = localized.mapNotNull { (tag, value) -> value.text("icon")?.let { tag to file("/$name/$tag/$it") } }.toMap()
                put("icon", JsonObject(icons.ifEmpty { app.text("icon")?.let { mapOf("en-US" to file("/icons-640/$it")) }.orEmpty() }))
                put("screenshots", buildJsonObject {
                    put("phone", JsonObject(localized.mapNotNull { (tag, value) ->
                        (value["phoneScreenshots"] as? JsonArray)?.let { shots ->
                            tag to JsonArray(shots.filterIsInstance<JsonPrimitive>().map { file("/$name/$tag/phoneScreenshots/${it.content}") })
                        }
                    }.toMap()))
                })
            })
            put("versions", JsonObject(versions.mapNotNull { version ->
                val hash = version.text("hash")?.takeIf { version.text("hashType").let { type -> type == null || type.equals("sha256", ignoreCase = true) } }
                val file = version.text("apkName")
                if (hash == null || file == null) null else hash to version(version, file, hash, app["antiFeatures"], if (version.text("versionCode") == suggested) texts("whatsNew") else null)
            }.toMap()))
        }
    }

    private fun version(version: JsonObject, file: String, hash: String, antiFeatures: JsonElement?, whatsNew: JsonObject?) = buildJsonObject {
        version["added"]?.let { put("added", it) }
        put("file", buildJsonObject {
            put("name", "/$file")
            put("sha256", hash)
            version["size"]?.let { put("size", it) }
        })
        put("antiFeatures", JsonObject(((version["antiFeatures"] ?: antiFeatures) as? JsonArray).orEmpty().filterIsInstance<JsonPrimitive>().associate { it.content to JsonObject(emptyMap()) }))
        whatsNew?.let { put("whatsNew", it) }
        put("manifest", buildJsonObject {
            for (key in listOf("versionName", "versionCode", "maxSdkVersion", "nativecode")) version[key]?.takeUnless { it is JsonNull }?.let { put(key, it) }
            put("usesSdk", buildJsonObject {
                val lowest = version.text("minSdkVersion")?.toIntOrNull() ?: 1
                put("minSdkVersion", lowest)
                put("targetSdkVersion", version.text("targetSdkVersion")?.toIntOrNull() ?: lowest)
            })
            version.text("signer")?.let { put("signer", buildJsonObject { put("sha256", JsonArray(listOf(JsonPrimitive(it)))) }) }
            put("usesPermission", named(version["uses-permission"]))
            put("usesPermissionSdk23", named(version["uses-permission-sdk-23"]))
            put("features", named(version["features"]))
        })
    }

    /** Each is a name, or a list that starts with one. */
    private fun named(list: JsonElement?) = buildJsonArray {
        for (one in (list as? JsonArray).orEmpty()) {
            val name = (if (one is JsonArray) one.firstOrNull() else one) as? JsonPrimitive ?: continue
            add(JsonObject(mapOf("name" to name)))
        }
    }
}

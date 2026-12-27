package local.echoppe.android

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.JsonReader
import android.util.JsonToken
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import local.echoppe.core.RepoApp
import local.echoppe.core.RepoInfo
import local.echoppe.core.forUser
import local.echoppe.core.json
import local.echoppe.core.patched
import local.echoppe.core.trimmed
import java.io.File
import java.io.IOException
import java.text.Normalizer

/** An app of a repository, as a list shows it. */
data class RepoRow(
    val repo: String, val packageName: String, val name: String, val summary: String,
    /** Below the address of the repository. */
    val icon: String?, val added: Long, val updated: Long,
)

/** How a repository is. */
data class RepoState(
    /** Of the index that is here; 0 when there is none yet. */
    val timestamp: Long = 0,
    val etag: String? = null,
    /** When it was last asked, successfully. */
    val checked: Long = 0,
    /** The languages its texts are here in. */
    val languages: String = "",
    val info: RepoInfo = RepoInfo(),
    val apps: Int = 0,
)

/**
 * What the F-Droid repositories have, on disk. Everything in it can be fetched again. An app is kept as the JSON of the
 * index, so that a later change to it, which is JSON too, can be put on top.
 */
internal class Catalogue(context: Context, name: String? = "store.db") : SQLiteOpenHelper(context, name, null, 1) {
    init {
        setWriteAheadLoggingEnabled(true) // searching goes on while an index is read
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE repo (id TEXT PRIMARY KEY, timestamp INTEGER NOT NULL, etag TEXT, checked INTEGER NOT NULL, languages TEXT NOT NULL, json TEXT NOT NULL)")
        db.execSQL(
            "CREATE TABLE app (repo TEXT NOT NULL, package TEXT NOT NULL, name TEXT NOT NULL, summary TEXT NOT NULL, icon TEXT, added INTEGER NOT NULL, " +
                "updated INTEGER NOT NULL, words TEXT NOT NULL, json TEXT NOT NULL, PRIMARY KEY (repo, package))"
        )
        db.execSQL("CREATE INDEX app_package ON app (package)")
        db.execSQL("CREATE INDEX app_updated ON app (updated)")
    }

    override fun onUpgrade(db: SQLiteDatabase, from: Int, to: Int) {
        db.execSQL("DROP TABLE IF EXISTS repo")
        db.execSQL("DROP TABLE IF EXISTS app")
        onCreate(db)
    }

    override fun onDowngrade(db: SQLiteDatabase, from: Int, to: Int) = onUpgrade(db, from, to)

    fun state(repo: String): RepoState = readableDatabase.rawQuery(
        "SELECT timestamp, etag, checked, languages, json, (SELECT COUNT(*) FROM app WHERE app.repo = repo.id) FROM repo WHERE id = ?", arrayOf(repo),
    ).use {
        if (it.moveToFirst()) RepoState(it.getLong(0), it.getString(1), it.getLong(2), it.getString(3), json.decodeFromString(it.getString(4)), it.getInt(5)) else RepoState()
    }

    fun checked(repo: String, at: Long, etag: String?) {
        writableDatabase.update("repo", ContentValues().apply { put("checked", at); etag?.let { put("etag", it) } }, "id = ?", arrayOf(repo))
    }

    fun remove(repo: String) {
        val db = writableDatabase
        db.delete("app", "repo = ?", arrayOf(repo))
        db.delete("repo", "id = ?", arrayOf(repo))
    }

    /** Takes over an index, or with [diff] a change to the one that is here. All of it or nothing. */
    fun read(repo: String, file: File, diff: Boolean, languages: List<String>, timestamp: Long, etag: String?, now: Long) = write(repo, diff, languages, timestamp, etag, now) { onRepo, onApp ->
        JsonReader(file.bufferedReader()).use { reader ->
            try {
                reader.beginObject()
                while (reader.hasNext()) when (reader.nextName()) {
                    "repo" -> onRepo(reader.element())
                    "packages" -> {
                        reader.beginObject()
                        while (reader.hasNext()) onApp(reader.nextName(), reader.element())
                        reader.endObject()
                    }
                    else -> reader.skipValue()
                }
                reader.endObject()
            } catch (e: IllegalStateException) { // not what it should be
                throw IOException(e)
            }
        }
    }

    fun write(
        repo: String, diff: Boolean, languages: List<String>, timestamp: Long, etag: String?, now: Long,
        feed: (onRepo: (JsonElement) -> Unit, onApp: (String, JsonElement) -> Unit) -> Unit,
    ) {
        val db = writableDatabase
        db.beginTransactionNonExclusive()
        try {
            var info: JsonElement = if (diff) db.text("SELECT json FROM repo WHERE id = ?", repo)?.let(json::parseToJsonElement) ?: JsonObject(emptyMap()) else JsonObject(emptyMap())
            if (!diff) db.delete("app", "repo = ?", arrayOf(repo))
            feed({ info = info.patched(it) }) { name, change ->
                if (change is JsonNull) db.delete("app", "repo = ? AND package = ?", arrayOf(repo, name)) else {
                    val old = if (diff) db.text("SELECT json FROM app WHERE repo = ? AND package = ?", repo, name)?.let(json::parseToJsonElement) else null
                    val whole = old.patched(change)
                    if (whole is JsonObject) db.put(repo, name, trimmed(whole, languages), languages)
                }
            }
            // Read again at every start, so what cannot be read must not get in
            try { json.decodeFromJsonElement(RepoInfo.serializer(), info) } catch (e: IllegalArgumentException) { throw IOException(e) }
            db.insertWithOnConflict("repo", null, ContentValues().apply {
                put("id", repo)
                put("timestamp", timestamp)
                put("etag", etag)
                put("checked", now)
                put("languages", languages.joinToString(","))
                put("json", info.toString())
            }, SQLiteDatabase.CONFLICT_REPLACE)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun SQLiteDatabase.put(repo: String, packageName: String, app: JsonObject, languages: List<String>) {
        // One app that makes no sense must not keep the others away.
        val metadata = try { json.decodeFromJsonElement(RepoApp.serializer(), app).metadata } catch (_: IllegalArgumentException) { return }
        val name = metadata.name.forUser(languages) ?: packageName
        val summary = metadata.summary.forUser(languages).orEmpty()
        insertWithOnConflict("app", null, ContentValues().apply {
            put("repo", repo)
            put("package", packageName)
            put("name", name)
            put("summary", summary)
            put("icon", metadata.icon.forUser(languages)?.name)
            put("added", metadata.added)
            put("updated", metadata.lastUpdated)
            // The English name too, by which others may know the app
            put("words", plain(listOfNotNull(name, metadata.name["en-US"], summary, packageName).distinct().joinToString("\n")))
            put("json", app.toString())
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun SQLiteDatabase.text(sql: String, vararg arguments: String): String? = rawQuery(sql, arguments).use { if (it.moveToFirst()) it.getString(0) else null }

    /** Apps with every word of [query] in their name, summary or package. The best come first when they are [Ranking]-ed. */
    fun search(query: String, repos: List<String>): List<RepoRow> {
        val words = plain(query).split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty() || repos.isEmpty()) return emptyList()
        val where = words.joinToString(" AND ") { "words LIKE ? ESCAPE '\\'" }
        return rows("$where AND repo IN (${repos.marks()})", words.map { "%${it.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")}%" } + repos)
    }

    /** What changed last in the repositories. */
    fun latest(repos: List<String>, limit: Int = 60): List<RepoRow> = if (repos.isEmpty()) emptyList() else rows("repo IN (${repos.marks()}) ORDER BY updated DESC LIMIT $limit", repos)

    private fun rows(where: String, arguments: List<String>) =
        readableDatabase.rawQuery("SELECT repo, package, name, summary, icon, added, updated FROM app WHERE $where", arguments.toTypedArray()).use { it.map { RepoRow(getString(0), getString(1), getString(2), getString(3), getString(4), getLong(5), getLong(6)) } }

    /** An app in all of [repos] that have it, by repository. */
    fun app(packageName: String, repos: List<String>): Map<String, RepoApp> = apps(listOf(packageName), repos)[packageName].orEmpty()

    /** By package, then by repository. */
    fun apps(packageNames: Collection<String>, repos: List<String>): Map<String, Map<String, RepoApp>> {
        val found = mutableMapOf<String, MutableMap<String, RepoApp>>()
        if (repos.isNotEmpty()) for (some in packageNames.chunked(200)) {
            readableDatabase.rawQuery("SELECT package, repo, json FROM app WHERE package IN (${some.marks()}) AND repo IN (${repos.marks()})", (some + repos).toTypedArray()).use {
                while (it.moveToNext()) found.getOrPut(it.getString(0)) { mutableMapOf() }[it.getString(1)] = json.decodeFromString(it.getString(2))
            }
        }
        return found
    }

    private fun Collection<String>.marks() = joinToString(",") { "?" }

    private inline fun <T> Cursor.map(read: Cursor.() -> T): List<T> = buildList(count) { while (moveToNext()) add(read()) }

    companion object {
        /** Without capitals and accents, to be found however it is typed. */
        fun plain(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "").lowercase()
    }
}

/** The next value, whatever it is. */
private fun JsonReader.element(): JsonElement = when (peek()) {
    JsonToken.BEGIN_OBJECT -> {
        val values = LinkedHashMap<String, JsonElement>()
        beginObject()
        while (hasNext()) values[nextName()] = element()
        endObject()
        JsonObject(values)
    }
    JsonToken.BEGIN_ARRAY -> {
        val values = ArrayList<JsonElement>()
        beginArray()
        while (hasNext()) values += element()
        endArray()
        JsonArray(values)
    }
    JsonToken.BOOLEAN -> JsonPrimitive(nextBoolean())
    JsonToken.NUMBER -> nextString().let { text -> JsonPrimitive(text.toLongOrNull() ?: text.toDouble()) }
    JsonToken.NULL -> {
        nextNull()
        JsonNull
    }
    else -> JsonPrimitive(nextString())
}

/** How well a name fits what was searched; lower is better. */
internal object Ranking {
    fun of(query: String, name: String, packageName: String?, summary: String = ""): Int {
        val wanted = Catalogue.plain(query).trim()
        val plain = Catalogue.plain(name)
        return when {
            plain == wanted || packageName.equals(query.trim(), ignoreCase = true) -> 0
            plain.startsWith(wanted) -> 1
            plain.split(' ', '-', '.', ':').any { it.startsWith(wanted) } -> 2
            wanted in plain -> 3
            wanted.split(' ').all { it in plain } -> 4
            packageName?.contains(wanted, ignoreCase = true) == true -> 5
            wanted in Catalogue.plain(summary) -> 6
            else -> 7
        }
    }
}

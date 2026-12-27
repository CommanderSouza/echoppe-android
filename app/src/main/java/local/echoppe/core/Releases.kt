package local.echoppe.core

import kotlinx.serialization.Serializable

/** What a link has to offer: a version and its files. */
@Serializable
data class Release(
    val version: String,
    val files: List<ReleaseFile>,
    /** When it came out, in milliseconds; 0 when unknown. */
    val time: Long = 0,
    /** What is new, as Markdown. */
    val notes: String = "",
    val title: String = "",
    val early: Boolean = false,
)

@Serializable
data class ReleaseFile(val name: String, val url: String, val size: Long = 0, val sha256: String = "")

/** How many files are left after everything that can be told from their names. */
sealed interface Choice {
    data class One(val file: ReleaseFile) : Choice

    /** Only the user can tell. */
    data class Several(val files: List<ReleaseFile>) : Choice
    data object None : Choice
}

object Files {
    /** By what file names call them. */
    private val ABIS = mapOf(
        "arm64-v8a" to Regex("arm64|aarch64|armv8|(?<![a-z])v8a"),
        "armeabi-v7a" to Regex("armeabi|armv7|arm-v7|arm32|armhf|(?<![a-z])v7a|(?<![a-z0-9])arm(?![a-z0-9])"),
        "x86_64" to Regex("x86[-_]?64|(?<![a-z0-9])x64|amd64"),
        "x86" to Regex("x86(?![-_]?64)|i[36]86"),
    )

    private fun abis(name: String) = name.lowercase().let { lower -> ABIS.filterValues { it.containsMatchIn(lower) }.keys }

    /** What a file is called, whatever the version: the numbers taken out, but not those that name a processor. */
    fun shape(name: String): String {
        val lower = name.lowercase()
        val kept = ABIS.values.flatMap { regex -> regex.findAll(lower).map { it.range } }
        return Regex("\\d+(?:[._]\\d+)*").replace(lower) { match -> if (kept.any { match.range.first in it || match.range.last in it }) match.value else "#" }
    }

    /**
     * The file for a phone with these processors ([abis], best first). [filter] is the user's own rule, and [chosen] the
     * [shape] of the file that was picked by hand before.
     */
    fun choose(files: List<ReleaseFile>, abis: List<String>, filter: String = "", chosen: String = ""): Choice {
        val rule = filter.takeIf { it.isNotBlank() }?.let(::regex)
        val apks = files.filter { it.name.endsWith(".apk", ignoreCase = true) && (rule == null || rule.containsMatchIn(it.name)) }
        if (chosen.isNotEmpty()) apks.filter { shape(it.name) == chosen }.singleOrNull()?.let { return Choice.One(it) }
        val byAbi = apks.groupBy { abis(it.name) }
        val fitting = abis.firstNotNullOfOrNull { abi -> byAbi.filterKeys { it == setOf(abi) }.values.firstOrNull() }
            // Named after no processor, or after several
            ?: byAbi.filterKeys { names -> names.isEmpty() || names.any { it in abis } }.values.flatten()
        val finished = fitting.filterNot { Regex("(?<![a-z])(debug|unsigned|test)(?![a-z])", RegexOption.IGNORE_CASE).containsMatchIn(it.name) }.ifEmpty { fitting }
        return when {
            finished.isEmpty() -> Choice.None
            finished.size == 1 -> Choice.One(finished.single())
            else -> finished.filter { "universal" in it.name.lowercase() }.singleOrNull()?.let { Choice.One(it) } ?: Choice.Several(finished)
        }
    }
}

/** A user's pattern; one that is none is taken as plain text. */
internal fun regex(text: String): Regex = try {
    Regex(text, RegexOption.IGNORE_CASE)
} catch (_: IllegalArgumentException) {
    Regex(Regex.escape(text), RegexOption.IGNORE_CASE)
}

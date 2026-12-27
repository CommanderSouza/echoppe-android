package local.echoppe.core

import kotlinx.serialization.Serializable

/** Compares the names of versions, which every project writes in its own way. */
object Versions {
    private val NUMBERS = Regex("\\d+(?:[._]\\d+)*")
    private val EARLY = Regex("(alpha|beta|rc|pre|preview|dev|nightly|canary|snapshot|a|b)[-._]?(\\d*)", RegexOption.IGNORE_CASE)

    private class Parts(val numbers: List<Long>, val early: String?, val count: Long)

    private fun parts(name: String): Parts? {
        // The longest run of numbers: "app-2-v1.4.0" is 1.4.0
        val match = NUMBERS.findAll(name).maxByOrNull { it.value.count { c -> !c.isDigit() } } ?: return null
        val numbers = match.value.split('.', '_').map { it.toLongOrNull() ?: return null }
        val early = EARLY.find(name, match.range.last + 1)?.takeIf { name.substring(match.range.last + 1, it.range.first).all { c -> c in "-._+ " } }
        return Parts(numbers.dropLastWhile { it == 0L }, early?.groupValues?.get(1)?.lowercase(), early?.groupValues?.get(2)?.toLongOrNull() ?: 0)
    }

    /** Less than 0 when [a] is older than [b]; null when they cannot be compared, as a date and a number. */
    fun compare(a: String, b: String): Int? {
        if (a.trim().removePrefix("v") == b.trim().removePrefix("v")) return 0
        val left = parts(a) ?: return null
        val right = parts(b) ?: return null
        if (left.isDate != right.isDate) return null
        for (i in 0 until maxOf(left.numbers.size, right.numbers.size)) {
            val order = left.numbers.getOrElse(i) { 0 }.compareTo(right.numbers.getOrElse(i) { 0 })
            if (order != 0) return order
        }
        return when {
            left.early == right.early -> left.count.compareTo(right.count)
            left.early == null -> 1
            right.early == null -> -1
            else -> left.early.first().compareTo(right.early.first())
        }
    }

    private val Parts.isDate get() = numbers.firstOrNull().let { it != null && (it in 1990..2100 || it in 19900101..21001231) }

    /** Whether a release is news for the phone. */
    enum class News { No, Yes, Unknown }

    /** The release that was installed from here, and the version code the app had then. */
    @Serializable
    data class Known(val release: String, val code: Long)

    /**
     * [release] is what the source calls its newest version. What was installed from here says it for sure, as long as nothing else
     * replaced the app since.
     */
    fun news(release: String, installed: Installed, known: Known?): News {
        if (known != null && known.code == installed.code) return if (known.release == release) News.No else {
            val order = compare(release, known.release)
            if (order != null && order < 0) News.No else News.Yes
        }
        val order = compare(release, installed.version) ?: return News.Unknown
        return if (order > 0) News.Yes else News.No
    }
}

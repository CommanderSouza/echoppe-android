package local.echoppe.android

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.fromHtml
import androidx.compose.ui.text.style.TextDecoration

/** Turns what the sources write into text with links. Play has HTML, F-Droid plain text with some of it, and Git sites Markdown. */
object Rich {
    private val links = TextLinkStyles(SpanStyle(textDecoration = TextDecoration.Underline))

    fun html(text: String) = AnnotatedString.fromHtml(text.trim(), links)

    /** Lines count here, other than in HTML. */
    fun plain(text: String) = html(linked(text.trim()).replace("\n", "<br>"))

    fun markdown(text: String): AnnotatedString {
        val lines = text.trim().replace(Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL), "").replace(Regex("</?(details|summary|div|p|br|img|picture|source|table|tr|td)[^>]*>"), "").lines().map { raw ->
            var line = raw.trimEnd().replace("&", "&amp;").replace("<", "&lt;")
            val heading = Regex("^\\s*#{1,6}\\s+(.*?)#*$").find(line)
            if (heading != null) line = "<b>${heading.groupValues[1].trim()}</b>"
            line.replace(Regex("^(\\s*)[-*+]\\s+(\\[[ xX]]\\s+)?"), "$1• ")
                .replace(Regex("!\\[[^]]*]\\([^)]*\\)"), "")
                .replace(Regex("\\[([^]]+)]\\((https?://[^)\\s]+)[^)]*\\)"), "<a href=\"$2\">$1</a>")
                .replace(Regex("(\\*\\*|__)(.+?)\\1"), "<b>$2</b>").replace(Regex("`([^`]+)`"), "$1")
        }
        return html(linked(lines.joinToString("<br>")).replace(Regex("(<br>\\s*){3,}"), "<br><br>"))
    }

    /** Addresses that stand in the text become links, those in a tag already are. */
    private fun linked(text: String) = Regex("(?<![\"'>=/\\w])https?://[^\\s<>\"')]+[^\\s<>\"').,;:!?]").replace(text) { "<a href=\"${it.value}\">${it.value}</a>" }
}

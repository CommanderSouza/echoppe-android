package local.echoppe.core

import java.net.URLDecoder

/** What another app, a link or shared text asks the store for. */
sealed interface Asked {
    data class App(val packageName: String) : Asked
    data class Search(val query: String) : Asked
    data class Repository(val link: RepoLink) : Asked
    data class Link(val url: String) : Asked

    companion object {
        private val PACKAGE = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+")
        private val ADDRESS = Regex("[a-z]+://\\S+", RegexOption.IGNORE_CASE)

        /** Reads an address, or the first one in a text that was shared. Null when there is none that means something here. */
        fun parse(text: String): Asked? {
            val url = ADDRESS.find(text)?.value?.trimEnd('.', ',', ')', '>') ?: return null
            val scheme = url.substringBefore("://").lowercase()
            val rest = url.substringAfter("://")
            val host = rest.substringBefore('/').substringBefore('?').lowercase().removePrefix("www.")
            val path = rest.substringBefore('?').substringBefore('#').split('/').drop(1).filter { it.isNotEmpty() }
            return when {
                scheme == "fdroidrepo" || scheme == "fdroidrepos" || host == "fdroid.link" -> RepoLink.parse(url)?.let(::Repository)
                scheme == "obtainium" -> if (host == "add") rest.substringAfter('/').let(::decode).let { Link(if ("://" in it) it else "https://$it") } else null
                scheme == "market" && host == "details" || host == "play.google.com" && path == listOf("store", "apps", "details") -> parameter(url, "id")?.takeIf(PACKAGE::matches)?.let(::App)
                scheme == "market" && host == "search" || host == "play.google.com" && path == listOf("store", "search") -> parameter(url, "q")?.let(::query)
                host == "play.google.com" -> null
                host == "f-droid.org" || host == "apt.izzysoft.de" || host == "android.izzysoft.de" -> {
                    // f-droid.org has the language first, and apt.izzysoft.de its own folder
                    val name = path.getOrNull(path.indexOf("packages").takeIf { it >= 0 }?.plus(1) ?: path.indexOf("apk").takeIf { it >= 0 }?.plus(1) ?: -1)
                    if (name != null && PACKAGE.matches(name)) App(name) else if ("repo" in path) RepoLink.parse(url)?.let(::Repository) else null
                }
                scheme != "https" && scheme != "http" -> null
                "fingerprint=" in url.lowercase() || path.lastOrNull() == "repo" && "fdroid" in path -> RepoLink.parse(url)?.let(::Repository)
                else -> Link(url)
            }
        }

        /** "pname:" is how other apps ask for exactly one. */
        private fun query(text: String): Asked {
            val name = text.trim().removePrefix("pname:")
            return if (name != text.trim() && PACKAGE.matches(name)) App(name) else Search(text.removePrefix("pub:").trim('"', ' '))
        }

        private fun parameter(url: String, name: String) =
            url.substringAfter('?', "").substringBefore('#').split('&').firstOrNull { it.startsWith("$name=") }?.substringAfter('=')?.let(::decode)?.takeIf { it.isNotEmpty() }

        private fun decode(text: String) = try { URLDecoder.decode(text, "UTF-8") } catch (_: IllegalArgumentException) { text }
    }
}

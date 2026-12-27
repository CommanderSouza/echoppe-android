package local.echoppe.core

import java.net.URI
import java.net.URLDecoder

/** The address of an F-Droid repository, as people share it. */
data class RepoLink(val address: String, val fingerprint: String? = null, val user: String = "", val password: String = "") {

    /** Where the repository may be, most likely first: people also give the site above it. */
    val candidates: List<String> get() = when {
        address.endsWith("/repo") || address.endsWith("/archive") -> listOf(address)
        address.endsWith("/fdroid") -> listOf("$address/repo", address)
        else -> listOf("$address/fdroid/repo", "$address/repo", address)
    }

    companion object {
        private val HEX = Regex("[0-9a-f]{64}")
        private val INDEX = Regex("/(index|entry|index-v\\d)\\.(jar|xml|json)$")

        /** Understands fdroidrepos://, fdroid.link, plain addresses and those without a scheme. Always asks over https. Null for anything else. */
        fun parse(text: String): RepoLink? {
            var link = text.trim()
            if (link.isEmpty() || link.any { it.isWhitespace() }) return null
            Regex("^https?://fdroid\\.link/?#(.+)", RegexOption.IGNORE_CASE).find(link)?.let {
                val inner = it.groupValues[1]
                link = if ("://" in inner) inner else decode(inner)
            }
            link = when {
                link.startsWith("fdroidrepos://", ignoreCase = true) -> "https" + link.substring(11)
                link.startsWith("fdroidrepo://", ignoreCase = true) -> "https" + link.substring(10)
                "://" !in link -> "https://$link"
                else -> link
            }
            val uri = try { URI(link) } catch (_: Exception) { return null }
            val scheme = uri.scheme?.lowercase() ?: return null
            val host = uri.host?.lowercase() ?: return null
            if (scheme != "https" && scheme != "http" || '.' !in host) return null
            val fingerprint = uri.rawQuery.orEmpty().split('&').firstOrNull { it.startsWith("fingerprint=", ignoreCase = true) }
                ?.substringAfter('=')?.let(::decode)?.let(::fingerprint)
            val port = if (uri.port > 0) ":${uri.port}" else ""
            val path = uri.rawPath.orEmpty().replace(INDEX, "").trimEnd('/')
            val login = uri.rawUserInfo.orEmpty()
            return RepoLink("https://$host$port$path", fingerprint, decode(login.substringBefore(':')), decode(login.substringAfter(':', "")))
        }

        /** A fingerprint as typed or copied, with spaces or colons. Null when it is none. */
        fun fingerprint(text: String) = text.filterNot { it == ':' || it.isWhitespace() }.lowercase().takeIf { it.matches(HEX) }

        private fun decode(text: String) = try { URLDecoder.decode(text, "UTF-8") } catch (_: IllegalArgumentException) { text }
    }
}

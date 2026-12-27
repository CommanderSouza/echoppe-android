package local.echoppe.core

import kotlinx.serialization.Serializable

enum class Kind {
    /** An F-Droid repository; the key is its fingerprint. */
    Repo,

    /** A link the user added; the key is its address. */
    Link,

    /** The Play Store; no key. */
    Play,
}

/** Where an app comes from. */
@Serializable
data class Origin(val kind: Kind, val key: String = "") {
    companion object {
        val Play = Origin(Kind.Play)
    }
}

/** What the phone can run. */
data class Device(val sdk: Int, val abis: List<String>, val features: Set<String> = emptySet()) {
    /** Android refuses apps made for a version older than this. */
    val lowestTarget get() = if (sdk == 34) 23 else 24
}

/** An app on the phone. */
data class Installed(
    val name: String,
    val label: String,
    val version: String,
    val code: Long,
    /** SHA-256 of its signing certificates, earlier ones included, in lower-case hex. */
    val signers: Set<String> = emptySet(),
    /** The package that installed it, if Android knows. */
    val installer: String? = null,
    /** Came with the phone and was never updated. */
    val system: Boolean = false,
)

/** Everything the user decided about the store. */
@Serializable
data class Settings(
    /** In order of preference. */
    val repos: List<Repo> = listOf(KnownRepos.fdroid),
    val links: List<LinkApp> = emptyList(),
    val play: Boolean = false,
    /** Which source an installed app is followed at, by package. */
    val origins: Map<String, Origin> = emptyMap(),
    /** Versions not to be offered, by package or link. [ALL] stands for every one. */
    val ignored: Map<String, String> = emptyMap(),
    /** Apps whose beta versions are welcome. */
    val betas: Set<String> = emptySet(),
    /** How often to look for updates; 0 for never. */
    val hours: Int = 12,
    /** Look for updates, and install them, only on a network that costs nothing. */
    val unmetered: Boolean = true,
    /** Install updates without being asked, where Android allows that. */
    val automatic: Boolean = false,
    /** For GitHub, encrypted. */
    val token: String = "",
    /** The page that explains the sources was seen. */
    val welcomed: Boolean = false,
) {
    fun ignores(key: String, version: String) = ignored[key].let { it == ALL || it == version }

    companion object {
        const val ALL = "*"
    }
}

/** An F-Droid repository. */
@Serializable
data class Repo(
    val fingerprint: String,
    val address: String,
    val name: String = "",
    val enabled: Boolean = true,
    val user: String = "",
    /** The password, encrypted. */
    val secret: String = "",
)

/** Repositories that can be added with a tap. The fingerprints are those that the F-Droid app ships. */
object KnownRepos {
    val fdroid = Repo("43238d512c1e5eb2d6569f4a3afbf5523418b82e0a3ed1552770abb9a9c9ccab", "https://f-droid.org/repo", "F-Droid")
    val all = listOf(
        fdroid,
        Repo("3bf0d6abfeae2f401707b6d966be743bf0eee49c2561b9ba39073711f628937a", "https://apt.izzysoft.de/fdroid/repo", "IzzyOnDroid"),
        Repo("9bd06727e62796c0130eb6dab39b73157451582cbd138e86c468acc395d14165", "https://microg.org/fdroid/repo", "microG"),
        Repo("b7c2eefd8dac7806af67dfcd92eb18126bc08312a7f2d6f3862e46013c7a6135", "https://guardianproject.info/fdroid/repo", "Guardian Project"),
        Repo("e2402c78f9b97c6c89e97db914a2751fda1d02fe2039cc0897a462bdb57e7501", "https://archive.newpipe.net/fdroid/repo", "NewPipe"),
        Repo("1fb874bee7276d28ecb2c9b06e8a122ec4bcb4008161436ce474c257cbf49bd6", "https://briarproject.org/fdroid/repo", "Briar"),
    )
}

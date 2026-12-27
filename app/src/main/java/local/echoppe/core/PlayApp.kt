package local.echoppe.core

import kotlinx.serialization.Serializable

/** An app of the Play Store. */
@Serializable
data class PlayApp(
    val packageName: String,
    val name: String,
    val developer: String = "",
    val summary: String = "",
    /** HTML, as [changes]. */
    val description: String = "",
    val icon: String? = null,
    val screenshots: List<String> = emptyList(),
    val changes: String = "",
    val version: String = "",
    val code: Long = 0,
    val size: Long = 0,
    /** In Play's own words. */
    val updated: String = "",
    val rating: String = "",
    val downloads: String = "",
    val free: Boolean = true,
    val price: String = "",
    val ads: Boolean = false,
    val website: String = "",
    val permissions: List<String> = emptyList(),
    /** SHA-256 in lower-case hex; empty when Play did not say. */
    val signers: Set<String> = emptySet(),
    val available: Boolean = true,
    /** Needs a library that is a package of its own, as Chrome does. */
    val library: Boolean = false,
    val offer: Int = 1,
)

package local.echoppe.android

import android.content.Context
import android.os.Bundle
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import local.escale.integration.EscaleProvider

/**
 * What Escale can ask the store: `updates`, with a `limit`. The answer has how many there are (`count`), and the first of
 * them by `packages`, `names` and `versions`. `ready` is false until the user chose the sources.
 */
class ShareWithEscale : EscaleProvider() {
    override fun answer(context: Context, method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method != "updates") return null
        Store.init(context)
        val state = runBlocking { withTimeoutOrNull(4000) { Store.state.first { it.loaded } } } ?: return null
        val some = state.updates.take(extras?.getInt("limit", 10) ?: 10)
        return Bundle().apply {
            putBoolean("ready", state.settings.welcomed)
            putInt("count", state.updates.size)
            putStringArray("packages", some.map { it.installed.name }.toTypedArray())
            putStringArray("names", some.map { it.installed.label }.toTypedArray())
            putStringArray("versions", some.map { it.offer.version }.toTypedArray())
        }
    }
}

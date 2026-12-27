package local.echoppe.android

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.drawable.AdaptiveIconDrawable
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.createBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Cache
import java.io.File
import java.io.IOException

/** A picture on the net, and what its server wants to hear. */
data class Picture(val url: String, val headers: Map<String, String> = emptyMap())

/** Icons and screenshots. What was fetched once stays on the phone for a while, 64 MB of it at most. */
internal object Pictures {
    private val kept = object : LruCache<String, ImageBitmap>(24 shl 20) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
    }
    private val few = Semaphore(6)
    private var http: Http? = null

    private fun http(context: Context) = http ?: Http().let { plain ->
        Http(plain.client.newBuilder().cache(Cache(File(context.cacheDir, "pictures"), 64L shl 20)).build())
    }.also { http = it }

    fun cached(key: String): ImageBitmap? = kept[key]

    /** No more pixels than [size] on the longer side, more or less. Null when there is none to be had. */
    suspend fun load(context: Context, picture: Picture, size: Int): ImageBitmap? = kept["${picture.url}@$size"] ?: few.withPermit {
        try {
            val bytes = http(context.applicationContext).get(picture.url, picture.headers) { answer ->
                if (answer.body.source().request(LIMIT + 1)) throw IOException("Too large") else answer.body.bytes()
            }
            withContext(Dispatchers.Default) {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                var sample = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= size) sample *= 2
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
            }?.also { kept.put("${picture.url}@$size", it) }
        } catch (_: IOException) {
            null
        }
    }

    /** The icon of an installed app. One that can take any shape fills its square, to get Escale's corners where it is shown. */
    suspend fun installed(context: Context, packageName: String, size: Int): ImageBitmap? = kept["$packageName@$size"] ?: withContext(Dispatchers.IO) {
        try {
            val icon = context.packageManager.getApplicationIcon(packageName)
            val bitmap = createBitmap(size, size)
            val canvas = Canvas(bitmap)
            // Android shows the middle two thirds of such an icon
            val beyond = if (icon is AdaptiveIconDrawable) size / 4 else 0
            for (layer in if (icon is AdaptiveIconDrawable) listOfNotNull(icon.background, icon.foreground) else listOf(icon)) {
                layer.setBounds(-beyond, -beyond, size + beyond, size + beyond)
                layer.draw(canvas)
            }
            bitmap.asImageBitmap().also { kept.put("$packageName@$size", it) }
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
    }

    private const val LIMIT = 12L shl 20
}

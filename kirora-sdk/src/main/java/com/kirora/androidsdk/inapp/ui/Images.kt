package com.kirora.androidsdk.inapp.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.util.LruCache
import com.kirora.androidsdk.utils.KiroraLogger
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Cache
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/**
 * Loads a message's images: HTTPS only, at most 1 MB a file (format 6.5, 18), without cookies or
 * Kirora's credentials, kept in memory while the app runs so a message drawn again loads at once,
 * and in the app's cache folder for as long as the server allows.
 */
internal object InAppImages {
    private const val MAX_BYTES = 1L shl 20
    private const val DISK_BYTES = 10L shl 20

    /** Where downloads are cached; asked for off the main thread. Null keeps them in memory only. */
    @Volatile var directory: (() -> File)? = null

    /** Its own client: none of Kirora's headers, no cookies, and no redirect away from HTTPS. */
    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .cookieJar(CookieJar.NO_COOKIES)
            .followSslRedirects(false)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .cache(directory?.let { Cache(it(), DISK_BYTES) })
            .build()
    }

    private val cache = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    fun cached(url: String, maxPx: Int): Bitmap? = cache.get("$maxPx|$url")

    /** One download shared by all who ask for the same image meanwhile, such as an icon on every row. */
    private class Shared(val image: Deferred<Bitmap?>) {
        var waiting = 0
    }

    private val loading = HashMap<String, Shared>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * The image at [url], decoded no larger than [maxPx] a side; null when it can't be loaded. The
     * download stops once no one waits for it, as for a row scrolled past.
     */
    suspend fun load(url: String, maxPx: Int): Bitmap? {
        cached(url, maxPx)?.let { return it }
        if (!url.startsWith("https://", ignoreCase = true)) return null
        val key = "$maxPx|$url"
        val shared = synchronized(loading) {
            loading.getOrPut(key) {
                Shared(scope.async {
                    try {
                        download(url)?.let { decode(it, maxPx) }?.also { cache.put(key, it) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // An address that isn't one, say: the message shows without it.
                        KiroraLogger.w("An in-app image could not be loaded", e)
                        null
                    }
                })
            }.also { it.waiting++ }
        }
        try {
            return shared.image.await()
        } finally {
            synchronized(loading) {
                if (--shared.waiting == 0) {
                    if (loading[key] === shared) loading.remove(key)
                    shared.image.cancel()
                }
            }
        }
    }

    /** The file's bytes, or null when it fails or is over 1 MB. Cancelled with its coroutine. */
    private suspend fun download(url: String): ByteArray? = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(Request.Builder().url(url).build())
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                KiroraLogger.d("An in-app image could not be loaded (${e.message})")
                continuation.resume(null)
            }

            override fun onResponse(call: Call, response: Response) {
                val bytes = try {
                    read(response, MAX_BYTES)?.second
                } catch (e: IOException) {
                    KiroraLogger.d("An in-app image could not be loaded (${e.message})")
                    null
                }
                continuation.resume(bytes)
            }
        })
    }

    /**
     * The file's type and bytes, or null when the request fails or the file is over [max] bytes.
     * Checked while reading too: a response without a declared length could be any size.
     */
    fun fetchAtMost(url: String, max: Long): Pair<MediaType?, ByteArray>? =
        read(client.newCall(Request.Builder().url(url).build()).execute(), max)

    private fun read(response: Response, max: Long): Pair<MediaType?, ByteArray>? = response.use {
        val body = response.body
        if (!response.isSuccessful || body.contentLength() > max) return null
        val source = body.source()
        if (source.request(max + 1)) return null
        body.contentType() to source.readByteArray()
    }

    private fun decode(bytes: ByteArray, maxPx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        // Read at a half, a quarter… while that's still sharp enough, then scaled to fit exactly:
        // Android refuses to draw a bitmap over 100 MB.
        var sample = 1
        while (longest / sample > maxPx * 3 / 2) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
            inSampleSize = sample
            if (longest / sample > maxPx) {
                inScaled = true
                inDensity = longest / sample
                inTargetDensity = maxPx
            }
        })?.let { upright(it, bytes) }?.apply { density = Bitmap.DENSITY_NONE }
    }

    /** [decoded] turned the way the camera was held, as its file says and browsers draw it. */
    private fun upright(decoded: Bitmap, bytes: ByteArray): Bitmap {
        val orientation = try {
            ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        } catch (_: Exception) {
            // Not a kind of file that says.
            ExifInterface.ORIENTATION_NORMAL
        }
        val turn = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> turn.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> turn.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> turn.setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> turn.apply { setRotate(90f); postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_90 -> turn.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> turn.apply { setRotate(-90f); postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_270 -> turn.setRotate(-90f)
            else -> return decoded
        }
        return Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, turn, true)
    }
}

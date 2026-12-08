package dev.liteluncher.platform

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.util.Base64
import android.util.LruCache
import androidx.core.graphics.drawable.toBitmap
import dev.liteluncher.data.BackupIcon
import kotlinx.coroutines.Dispatchers
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import kotlin.math.roundToInt

/** Shared by every icon surface; decoding never holds the cache lock. */
internal class IconBitmapLoader(private val context: Context) {
    val dispatcher = Dispatchers.IO.limitedParallelism(2)
    private val lock = Any()
    private var generation = 0L
    private val loading = mutableMapOf<Any, FutureTask<Bitmap?>>()
    private val bitmaps = object : LruCache<Any, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: Any, value: Bitmap): Int =
            value.byteCount + ((key as? BackupIcon)?.bitmap?.length ?: 0) * 2
    }
    private data class CustomIcon(val uri: String)

    fun cached(key: Any): Bitmap? = bitmaps.get(key)

    fun load(key: Any, decode: () -> Bitmap?): Bitmap? {
        cached(key)?.let { return it }
        val task = synchronized(lock) {
            cached(key)?.let { return it }
            loading.getOrPut(key) {
                val revision = generation
                FutureTask {
                    val bitmap = decode()?.apply { prepareToDraw() }
                    synchronized(lock) {
                        if (bitmap != null && revision == generation) bitmaps.put(key, bitmap)
                    }
                    bitmap
                }
            }
        }
        return try {
            task.run()
            task.get()
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            null
        } catch (failure: ExecutionException) {
            null
        } finally {
            synchronized(lock) {
                if (task.isDone && loading[key] === task) loading.remove(key)
            }
        }
    }

    fun cachedCustom(uri: String): Bitmap? = cached(CustomIcon(uri))

    fun custom(uri: String): Bitmap? {
        if (!uri.startsWith("content://") && !uri.startsWith("android.resource://")) return null
        return load(CustomIcon(uri)) {
            runCatching { decodeIconUri(context, Uri.parse(uri)) }.getOrNull()
        }
    }

    fun backup(icon: BackupIcon): Bitmap? = load(icon) {
        val bitmap = if (icon.bitmap.isNotEmpty()) {
            runCatching {
                val bytes = Base64.decode(icon.bitmap, Base64.DEFAULT)
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                require(bounds.outWidth in 1..4096 && bounds.outHeight in 1..4096)
                val sample = iconSampleSize(bounds.outWidth, bounds.outHeight)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            }.getOrNull()
        } else null
        bitmap ?: runCatching {
            if (icon.packageName.isNotBlank() && icon.resourceName.isNotBlank()) {
                val resources = context.packageManager.getResourcesForApplication(icon.packageName)
                val type = icon.resourceName.substringBeforeLast('/', "drawable").substringAfter(':')
                val name = icon.resourceName.substringAfterLast('/')
                val id = resources.getIdentifier(name, type, icon.packageName).takeIf { it != 0 }
                    ?: resources.getIdentifier(name, "mipmap", icon.packageName)
                if (id == 0) null else resources.getDrawable(id, null).toBitmap(168, 168)
            } else null
        }.getOrNull()
    }

    /** Leave masking to the launcher so the device's icon mask is not baked in first. */
    fun adaptive(drawable: Drawable): Bitmap {
        val size = 168
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        if (drawable is AdaptiveIconDrawable) {
            val inset = (size * AdaptiveIconDrawable.getExtraInsetFraction()).toInt()
            listOf(drawable.background, drawable.foreground).forEach { layer ->
                layer?.apply {
                    setBounds(-inset, -inset, size + inset, size + inset)
                    draw(canvas)
                }
            }
        } else {
            canvas.drawColor(Color.WHITE)
            val inset = (size * .12f).toInt()
            drawable.setBounds(inset, inset, size - inset, size - inset)
            drawable.draw(canvas)
        }
        return bitmap
    }

    fun clear() {
        synchronized(lock) {
            generation++
            loading.clear()
            bitmaps.evictAll()
        }
    }
}

private const val ICON_MAX_EDGE = 256

private fun iconSampleSize(width: Int, height: Int): Int {
    var sample = 1
    while (maxOf(width, height) > ICON_MAX_EDGE.toLong() * sample) sample *= 2
    return sample
}

internal fun decodeIconUri(context: Context, uri: Uri): Bitmap? {
    val resolver = context.contentResolver
    if (uri.scheme != "content" && uri.scheme != "android.resource") return null
    val bitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        runCatching {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
                val width = info.size.width
                val height = info.size.height
                val scale = ICON_MAX_EDGE.toFloat() / maxOf(width, height)
                decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE)
                if (scale < 1f) {
                    decoder.setTargetSize((width * scale).roundToInt().coerceAtLeast(1), (height * scale).roundToInt().coerceAtLeast(1))
                }
            }
        }.getOrNull()
    } else {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth > 0 && bounds.outHeight > 0) {
            resolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply {
                    inSampleSize = iconSampleSize(bounds.outWidth, bounds.outHeight)
                })
            }
        } else null
    }
    if (bitmap != null || uri.scheme != "android.resource") return bitmap
    val pkg = uri.authority ?: return null
    val resources = context.packageManager.getResourcesForApplication(pkg)
    val path = uri.pathSegments
    val id = when (path.size) {
        1 -> path[0].toIntOrNull() ?: 0
        2 -> resources.getIdentifier(path[1], path[0], pkg)
        else -> 0
    }
    if (id == 0) return null
    val drawable = resources.getDrawable(id, null)
    val width = drawable.intrinsicWidth.takeIf { it > 0 } ?: ICON_MAX_EDGE
    val height = drawable.intrinsicHeight.takeIf { it > 0 } ?: ICON_MAX_EDGE
    val scale = ICON_MAX_EDGE.toFloat() / maxOf(width, height)
    return Bitmap.createBitmap((width * scale).roundToInt().coerceAtLeast(1),
        (height * scale).roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888).also {
        drawable.setBounds(0, 0, it.width, it.height)
        drawable.draw(Canvas(it))
    }
}

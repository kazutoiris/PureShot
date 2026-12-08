package io.kazutoiris.pure.shot.ui.settings

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.os.Trace
import android.util.LruCache
import androidx.compose.runtime.Stable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.coroutineContext

/**
 * App icon repository for the settings lists.
 *
 * Icons are rasterized at their display size and kept in a byte-budgeted LRU instead of a fixed
 * entry count. Requests for the same `(package, size)` share one in-flight load, and loading is
 * limited to a small number of parallel `PackageManager` calls so a fast fling cannot queue dozens
 * of Binder round-trips at once. Failed lookups are remembered for a short time so rows do not
 * retry a broken package on every visit.
 *
 * [peek] is synchronous and safe on the main thread; it is what lets a row re-enter composition
 * with its icon already visible instead of flashing the loading placeholder.
 */
@Stable
@OptIn(ExperimentalCoroutinesApi::class)
class AppIconLoader(context: Context) : AppIconStore {

    private val packageManager = (context.applicationContext ?: context).packageManager

    private val foregroundScope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO.limitedParallelism(MAX_CONCURRENT_LOADS),
    )
    private val prefetchScope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO.limitedParallelism(1),
    )

    private val entryCount = AtomicInteger()

    private val cache = object : LruCache<IconKey, ImageBitmap>(cacheBudgetBytes()) {
        override fun sizeOf(key: IconKey, value: ImageBitmap): Int =
            value.width * value.height * BYTES_PER_PIXEL

        override fun entryRemoved(
            evicted: Boolean,
            key: IconKey,
            oldValue: ImageBitmap,
            newValue: ImageBitmap?,
        ) {
            entryCount.decrementAndGet()
        }
    }

    private val inFlight = ConcurrentHashMap<IconKey, Deferred<ImageBitmap?>>()
    private val failures = LruCache<IconKey, Long>(MAX_FAILED_ICONS)
    private var prefetchJob: Job? = null

    override fun peek(packageName: String, sizePx: Int): ImageBitmap? =
        cache.get(IconKey(packageName, sizePx))

    override suspend fun load(packageName: String, sizePx: Int): ImageBitmap? {
        val key = IconKey(packageName, sizePx)
        cache.get(key)?.let { return it }
        if (isFailed(key)) {
            return null
        }
        return try {
            deferredFor(key, foregroundScope).await()
        } catch (cancellation: CancellationException) {
            // Distinguish "the row left composition" (rethrow) from "the loader was closed"
            // (the shared deferred was cancelled, so report a miss).
            coroutineContext.ensureActive()
            null
        } catch (_: Throwable) {
            null
        }
    }

    override fun prefetch(packageNames: List<String>, sizePx: Int) {
        prefetchJob?.cancel()
        if (packageNames.isEmpty()) {
            prefetchJob = null
            return
        }
        prefetchJob = prefetchScope.launch {
            for (packageName in packageNames) {
                ensureActive()
                val key = IconKey(packageName, sizePx)
                if (cache.get(key) != null || isFailed(key) || inFlight.containsKey(key)) {
                    continue
                }
                try {
                    deferredFor(key, prefetchScope).await()
                } catch (_: CancellationException) {
                    // A newer prefetch window replaced this batch. The shared load keeps running
                    // for any row that is actually waiting on it.
                    if (!isActive) {
                        return@launch
                    }
                } catch (_: Throwable) {
                    // loadBitmap records failures; keep warming the rest of the window.
                }
            }
        }
    }

    /** Drops cached icons and failure markers but keeps the loader usable. */
    fun clear() {
        prefetchJob?.cancel()
        prefetchJob = null
        cache.evictAll()
        failures.evictAll()
    }

    /** Cancels background work and releases every cached bitmap. */
    fun close() {
        prefetchJob?.cancel()
        prefetchJob = null
        prefetchScope.cancel()
        foregroundScope.cancel()
        inFlight.clear()
        cache.evictAll()
        failures.evictAll()
    }

    private fun deferredFor(key: IconKey, scope: CoroutineScope): Deferred<ImageBitmap?> {
        inFlight[key]?.let { return it }
        val created = scope.async(start = CoroutineStart.LAZY) { loadBitmap(key) }
        val existing = inFlight.putIfAbsent(key, created)
        if (existing != null) {
            created.cancel()
            return existing
        }
        created.invokeOnCompletion { inFlight.remove(key, created) }
        created.start()
        return created
    }

    private fun loadBitmap(key: IconKey): ImageBitmap? {
        cache.get(key)?.let { return it }
        Trace.beginSection("AppIconLoader.load")
        try {
            val drawable = runCatching {
                packageManager.getApplicationIcon(key.packageName)
            }.getOrNull()
            if (drawable == null) {
                recordFailure(key)
                return null
            }
            val bitmap = runCatching { drawable.toImageBitmap(key.sizePx) }.getOrNull()
            if (bitmap == null) {
                recordFailure(key)
                return null
            }
            putIcon(key, bitmap)
            return bitmap
        } finally {
            Trace.endSection()
        }
    }

    private fun putIcon(key: IconKey, bitmap: ImageBitmap) {
        // Increment before put: LruCache may evict the new entry immediately when it is larger
        // than the whole budget, and entryRemoved already accounts for that case.
        entryCount.incrementAndGet()
        cache.put(key, bitmap)
        if (entryCount.get() > MAX_CACHED_ICONS) {
            val eldest = cache.snapshot().keys.firstOrNull() ?: return
            cache.remove(eldest)
        }
    }

    private fun isFailed(key: IconKey): Boolean {
        val failedAt = failures.get(key) ?: return false
        if (SystemClock.elapsedRealtime() - failedAt < FAILURE_TTL_MS) {
            return true
        }
        failures.remove(key)
        return false
    }

    private fun recordFailure(key: IconKey) {
        failures.put(key, SystemClock.elapsedRealtime())
    }

    private fun Drawable.toImageBitmap(sizePx: Int): ImageBitmap {
        val safeSize = sizePx.coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(safeSize, safeSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        setBounds(0, 0, safeSize, safeSize)
        draw(canvas)
        return bitmap.asImageBitmap()
    }

    private data class IconKey(val packageName: String, val sizePx: Int)

    private companion object {
        const val BYTES_PER_PIXEL = 4
        const val MAX_CONCURRENT_LOADS = 2
        const val MAX_CACHED_ICONS = 512
        const val MAX_FAILED_ICONS = 128
        const val FAILURE_TTL_MS = 60_000L
        const val MIN_CACHE_BYTES = 8L * 1024 * 1024
        const val MAX_CACHE_BYTES = 24L * 1024 * 1024

        fun cacheBudgetBytes(): Int {
            val budget = Runtime.getRuntime().maxMemory() / 8
            return budget.coerceIn(MIN_CACHE_BYTES, MAX_CACHE_BYTES).toInt()
        }
    }
}

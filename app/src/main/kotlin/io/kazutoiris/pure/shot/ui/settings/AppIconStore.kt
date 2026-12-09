package io.kazutoiris.pure.shot.ui.settings

import androidx.compose.runtime.Stable
import androidx.compose.ui.graphics.ImageBitmap

/**
 * Read access to app icons for the settings lists.
 *
 * The store is intentionally split into a synchronous [peek] and an asynchronous [load]:
 * composition can render a cached icon without ever showing the loading placeholder, while misses
 * fall back to the loader. Implementations must be safe to call from the main thread and from
 * background work.
 */
@Stable
interface AppIconStore {

    /** Returns the cached icon for [packageName] at [sizePx], or `null` when it is not cached. */
    fun peek(packageName: String, sizePx: Int): ImageBitmap?

    /** Loads the icon, sharing an in-flight request with any other caller for the same key. */
    suspend fun load(packageName: String, sizePx: Int): ImageBitmap?

    /** Warms the cache for packages that are about to scroll into view. */
    fun prefetch(packageNames: List<String>, sizePx: Int) = Unit
}

/** No-op store used by previews and by callers that do not need real icons. */
@Stable
object NoOpAppIconStore : AppIconStore {

    override fun peek(packageName: String, sizePx: Int): ImageBitmap? = null

    override suspend fun load(packageName: String, sizePx: Int): ImageBitmap? = null
}

package io.kazutoiris.pure.shot.ui.settings

import android.content.Context

/**
 * Source of the installed-application catalog.
 *
 * The interface keeps the UI layer independent from the `PackageManager`-backed implementation.
 */
interface AppCatalog {
    suspend fun loadApps(): List<AppEntry>
}

/** Creates the real `PackageManager`-backed catalog. */
object AppCatalogProvider {

    fun create(context: Context): AppCatalog = AppCatalogRepository(context)
}

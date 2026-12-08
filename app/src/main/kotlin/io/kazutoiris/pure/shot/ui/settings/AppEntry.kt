package io.kazutoiris.pure.shot.ui.settings

import androidx.compose.runtime.Immutable
import java.util.Locale

/**
 * One installed application in the picker. Contains no Android types so filtering stays testable
 * on the JVM.
 *
 * [searchLabel] and [searchPackage] are lower-cased once at construction so typing in the search
 * box does not allocate a new lowercase string for every app on every keystroke.
 */
@Immutable
data class AppEntry(
    val packageName: String,
    val label: String,
    val isSystem: Boolean,
    val isUpdatedSystem: Boolean,
    val hasLauncher: Boolean,
    val enabled: Boolean,
    /**
     * Whether the package declares an application-level icon (`android:icon` / `android:roundIcon`).
     * Activity-level icons are not included, so an app whose launcher activity overrides the icon is
     * treated as icon-less here.
     */
    val hasIcon: Boolean = true,
) {
    /** Matches {@code (flags & (FLAG_SYSTEM | FLAG_UPDATED_SYSTEM_APP)) == 0}. */
    val isUserInstalled: Boolean
        get() = !isSystem && !isUpdatedSystem

    val searchLabel: String = label.lowercase(Locale.ROOT)

    val searchPackage: String = packageName.lowercase(Locale.ROOT)
}

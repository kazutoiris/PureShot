package io.kazutoiris.pure.shot.ui.settings

import java.text.Collator
import java.util.Locale

/**
 * Pure visibility/search/sort pipeline for the app picker.
 *
 * [sort] is the expensive step (a `Collator` comparison over every app), so callers cache its
 * result and only re-run [filter] when the query or visibility level changes. The visibility level
 * is applied before the search query, so searching can never reveal apps that the current level
 * hides. Labels are compared with the platform collator; the package name is the stable tie-breaker.
 */
object AppListFilter {

    /** Convenience one-shot pipeline; prefer [sort] + [filter] for repeated queries. */
    fun apply(
        apps: List<AppEntry>,
        level: AppListVisibility,
        query: String,
        excludedPackages: Set<String> = emptySet(),
    ): List<AppEntry> = filter(sort(apps, excludedPackages), level, query)

    /** Sorts by label (collator) and package name, dropping [excludedPackages]. */
    fun sort(
        apps: List<AppEntry>,
        excludedPackages: Set<String> = emptySet(),
    ): List<AppEntry> {
        val collator = Collator.getInstance()
        val comparator = Comparator<AppEntry> { left, right ->
            val byLabel = collator.compare(left.label, right.label)
            if (byLabel != 0) byLabel else left.packageName.compareTo(right.packageName)
        }
        return apps.asSequence()
            .filter { it.packageName !in excludedPackages }
            .sortedWith(comparator)
            .toList()
    }

    /** Filters an already sorted catalog without re-sorting it. */
    fun filter(
        sortedApps: List<AppEntry>,
        level: AppListVisibility,
        query: String,
    ): List<AppEntry> {
        val needle = query.trim().lowercase(Locale.ROOT)
        if (level == AppListVisibility.ALL && needle.isEmpty()) {
            return sortedApps
        }
        return sortedApps.filter { app ->
            isVisible(app, level) && (needle.isEmpty() || matches(app, needle))
        }
    }

    private fun isVisible(app: AppEntry, level: AppListVisibility): Boolean = when (level) {
        AppListVisibility.LAUNCHER -> app.enabled && app.hasLauncher
        AppListVisibility.USER_INSTALLED -> app.enabled && app.isUserInstalled
        // Disabled apps stay listed here (with a marker in the UI), so settings can be prepared
        // before the app is enabled again.
        AppListVisibility.ALL -> true
    }

    private fun matches(app: AppEntry, lowercaseNeedle: String): Boolean =
        app.searchLabel.contains(lowercaseNeedle) ||
            app.searchPackage.contains(lowercaseNeedle)
}

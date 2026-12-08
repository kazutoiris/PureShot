package io.kazutoiris.pure.shot.ui.settings

import java.util.Locale

/**
 * Display-name fallbacks for installed apps.
 *
 * Some packages report a blank label, or their package name as the label, from PackageManager
 * (headless packages, work profiles, partially installed packages). The app list shows a stable
 * name derived from the package name instead of leaving the row blank or duplicating the package
 * name on the title line.
 */
internal object AppDisplayName {

    /** Uses [rawLabel] when it carries information, otherwise derives a name from the package. */
    fun resolve(packageName: String, rawLabel: String?): String {
        val label = rawLabel?.trim().orEmpty()
        if (label.isNotEmpty() && label != packageName) {
            return label
        }
        return displayIdentifier(packageName)
    }

    /** Last package segment, e.g. `com.foo.somename` -> `somename`. */
    fun identifierName(packageName: String): String {
        val trimmed = packageName.trim().trimEnd('.')
        return trimmed.substringAfterLast('.').ifEmpty { trimmed }
    }

    /** [identifierName] with its first character title-cased, e.g. `somename` -> `Somename`. */
    fun displayIdentifier(packageName: String): String =
        identifierName(packageName).replaceFirstChar { character ->
            // Locale.ROOT keeps the Turkish dotted/dotless i out of the result.
            if (character.isLowerCase()) character.titlecase(Locale.ROOT) else character.toString()
        }

    /** First letter or digit of the identifier name for generated icons; `?` when there is none. */
    fun initial(packageName: String): String {
        val first = identifierName(packageName).firstOrNull { it.isLetterOrDigit() } ?: return "?"
        return first.uppercaseChar().toString()
    }
}

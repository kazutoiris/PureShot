package io.kazutoiris.pure.shot.hook

/**
 * Tri-state per-app override: follow the global setting, or force a value.
 */
enum class Override(val key: String) {
    INHERIT("inherit"),
    ON("on"),
    OFF("off");

    companion object {
        @JvmStatic
        fun fromKey(key: String?): Override? {
            if (key == null) {
                return null
            }
            return entries.firstOrNull { it.key == key }
        }
    }
}

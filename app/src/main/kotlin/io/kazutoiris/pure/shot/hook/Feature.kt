package io.kazutoiris.pure.shot.hook

/**
 * Independently switchable groups of system windows that PureShot can hide.
 */
enum class Feature(val key: String) {
    STATUS_BAR("status_bar"),
    NAVIGATION_BAR("navigation_bar"),
    INPUT_METHOD("input_method"),
    TOAST("toast"),
    OVERLAY("overlay"),
    OTHER("other"),

    /** Not a real feature; used for windows that PureShot never touches. */
    NONE("none");

    companion object {
        private val CONFIGURABLE: List<Feature> = entries.filter { it != NONE }

        /** Features that have a global switch and can be overridden per app. */
        @JvmStatic
        fun configurable(): List<Feature> = CONFIGURABLE

        @JvmStatic
        fun fromKey(key: String?): Feature? {
            if (key == null) {
                return null
            }
            return entries.firstOrNull { it.key == key }
        }
    }
}

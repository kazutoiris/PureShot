package io.kazutoiris.pure.shot

object PrefKeys {
    const val PREFS_FILE = "pure_shot_settings"
    const val REMOTE_PREFS_GROUP = "pure_shot"

    const val KEY_MODULE_ENABLED = "module_enabled"
    const val KEY_HIDE_STATUS_BAR = "hide_status_bar"
    const val KEY_HIDE_NAVIGATION_BAR = "hide_navigation_bar"
    const val KEY_HIDE_INPUT_METHOD = "hide_input_method"
    const val KEY_HIDE_TOAST = "hide_toast"
    const val KEY_HIDE_OVERLAYS = "hide_overlays"
    const val KEY_HIDE_OTHER_SYSTEM_UI = "hide_other_system_ui"
    const val KEY_PER_APP_CONFIG = "per_app_config"
    const val KEY_APP_LIST_VISIBILITY = "app_list_visibility"

    /** Local-only bookkeeping: the mirror still has changes that were not pushed remotely. */
    const val KEY_PENDING_SYNC = "pending_sync"

    /** Empty per-app configuration; kept in sync with [io.kazutoiris.pure.shot.hook.PerAppConfig.VERSION]. */
    const val DEFAULT_PER_APP_CONFIG = "{\"version\":1,\"apps\":{}}"
    const val DEFAULT_APP_LIST_VISIBILITY = 1

    const val DEFAULT_MODULE_ENABLED = true
    const val DEFAULT_HIDE_STATUS_BAR = true
    const val DEFAULT_HIDE_NAVIGATION_BAR = true
    const val DEFAULT_HIDE_INPUT_METHOD = true
    const val DEFAULT_HIDE_TOAST = true
    const val DEFAULT_HIDE_OVERLAYS = true
    const val DEFAULT_HIDE_OTHER_SYSTEM_UI = true
}

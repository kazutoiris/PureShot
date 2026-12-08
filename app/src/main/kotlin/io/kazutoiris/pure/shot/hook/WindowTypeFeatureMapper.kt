package io.kazutoiris.pure.shot.hook

import android.view.WindowManager

/**
 * Maps a WindowManager window type to the user-facing feature group that controls it.
 *
 * Many system window types (e.g. `TYPE_STATUS_BAR_PANEL`) are hidden from the public SDK, so they
 * are written as literals. The values are stable AOSP constants relative to
 * [WindowManager.LayoutParams.FIRST_SYSTEM_WINDOW] (2000) and are inlined by the compiler, which
 * also keeps this class usable from plain JVM unit tests.
 */
object WindowTypeFeatureMapper {

    private const val TYPE_STATUS_BAR_PANEL = 2014 // FIRST_SYSTEM_WINDOW + 14
    private const val TYPE_STATUS_BAR_SUB_PANEL = 2017 // FIRST_SYSTEM_WINDOW + 17
    private const val TYPE_NAVIGATION_BAR = 2019 // FIRST_SYSTEM_WINDOW + 19
    private const val TYPE_NAVIGATION_BAR_PANEL = 2024 // FIRST_SYSTEM_WINDOW + 24
    private const val TYPE_SECURE_SYSTEM_OVERLAY = 2015 // FIRST_SYSTEM_WINDOW + 15
    private const val TYPE_DISPLAY_OVERLAY = 2026 // FIRST_SYSTEM_WINDOW + 26
    private const val TYPE_NOTIFICATION_SHADE = 2040 // FIRST_SYSTEM_WINDOW + 40
    private const val TYPE_STATUS_BAR_ADDITIONAL = 2041 // FIRST_SYSTEM_WINDOW + 41

    @JvmStatic
    fun map(windowType: Int): Feature {
        if (windowType < WindowManager.LayoutParams.FIRST_SYSTEM_WINDOW) {
            return Feature.NONE
        }
        if (windowType == WindowManager.LayoutParams.TYPE_WALLPAPER) {
            return Feature.NONE
        }

        return when (windowType) {
            WindowManager.LayoutParams.TYPE_STATUS_BAR, // 2000
            TYPE_STATUS_BAR_PANEL,
            TYPE_STATUS_BAR_SUB_PANEL,
            TYPE_NOTIFICATION_SHADE,
            TYPE_STATUS_BAR_ADDITIONAL,
            -> Feature.STATUS_BAR

            TYPE_NAVIGATION_BAR,
            TYPE_NAVIGATION_BAR_PANEL,
            -> Feature.NAVIGATION_BAR

            WindowManager.LayoutParams.TYPE_INPUT_METHOD, // 2011
            WindowManager.LayoutParams.TYPE_INPUT_METHOD_DIALOG, // 2012
            -> Feature.INPUT_METHOD

            WindowManager.LayoutParams.TYPE_TOAST -> Feature.TOAST // 2005

            WindowManager.LayoutParams.TYPE_PHONE, // 2002
            WindowManager.LayoutParams.TYPE_SYSTEM_ALERT, // 2003
            WindowManager.LayoutParams.TYPE_SYSTEM_OVERLAY, // 2006
            WindowManager.LayoutParams.TYPE_PRIORITY_PHONE, // 2007
            WindowManager.LayoutParams.TYPE_SYSTEM_DIALOG, // 2008
            WindowManager.LayoutParams.TYPE_SYSTEM_ERROR, // 2010
            TYPE_SECURE_SYSTEM_OVERLAY,
            TYPE_DISPLAY_OVERLAY,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, // 2032
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, // 2038
            -> Feature.OVERLAY

            else -> Feature.OTHER
        }
    }
}

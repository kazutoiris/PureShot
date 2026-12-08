package io.kazutoiris.pure.shot.hook

import android.content.SharedPreferences
import android.os.SystemClock
import android.util.Log
import io.github.libxposed.api.XposedInterface
import io.kazutoiris.pure.shot.PrefKeys
import java.util.concurrent.ConcurrentHashMap

/**
 * Reads PureShot settings inside system_server from the libxposed remote preference group.
 *
 * The store keeps an immutable [Snapshot] and registers a change listener so settings changes can
 * be applied to already-existing system windows without restarting System UI. A short TTL re-read
 * is kept as a safety net for frameworks that drop listener callbacks. Any failure falls back to
 * "everything enabled", matching the legacy behaviour, and never escapes into system_server.
 *
 * The snapshot also carries the decoded per-app configuration; [isEnabled] delegates to
 * [PolicyResolver] so global switches, the per-app master switch and feature overrides all follow
 * one unit-tested truth table.
 */
class PolicyStore(
    private val xposed: XposedInterface,
    private val onChanged: Runnable?,
) {

    private val changeListener: SharedPreferences.OnSharedPreferenceChangeListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            snapshot = null
            xposed.log(Log.INFO, TAG, "remote preference changed: $key")
            val callback = onChanged
            if (callback != null) {
                try {
                    callback.run()
                } catch (t: Throwable) {
                    logFailureOnce(t)
                }
            }
        }

    private val loggedWarnings: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val perAppCache = PerAppConfigCache()

    @Volatile
    private var snapshot: Snapshot? = null
    private var prefs: SharedPreferences? = null
    private var loadFailureLogged = false

    @Volatile
    private var stopped = false

    /**
     * Resolves the remote preference group, starts listening for changes and loads the first
     * snapshot. Safe to call outside of hook callbacks.
     */
    fun start() {
        get()
    }

    fun isEnabled(feature: Feature, packageName: String?): Boolean {
        return get().isEnabled(feature, packageName)
    }

    /**
     * True only when the global master switch is on. Uses the same TTL snapshot as policy reads, so
     * repeated calls within one TTL window never touch remote preferences again.
     */
    fun isModuleEnabled(): Boolean {
        return get().isModuleEnabled()
    }

    fun get(): Snapshot {
        if (stopped) {
            return Snapshot.defaults(SystemClock.elapsedRealtime())
        }
        val current = snapshot
        val now = SystemClock.elapsedRealtime()
        if (current != null && now - current.loadedAt < TTL_MS) {
            return current
        }
        synchronized(this) {
            val second = snapshot
            val secondNow = SystemClock.elapsedRealtime()
            if (second != null && secondNow - second.loadedAt < TTL_MS) {
                return second
            }
            val loaded = load(secondNow)
            snapshot = loaded
            return loaded
        }
    }

    /**
     * Releases the remote preference listener. Used by the hot reload lifecycle in later phases.
     */
    fun shutdown() {
        synchronized(this) {
            stopped = true
            val current = prefs
            prefs = null
            snapshot = null
            if (current != null) {
                try {
                    current.unregisterOnSharedPreferenceChangeListener(changeListener)
                } catch (t: Throwable) {
                    logFailureOnce(t)
                }
            }
        }
    }

    private fun load(now: Long): Snapshot {
        if (stopped) {
            return Snapshot.defaults(now)
        }
        return try {
            val current = prefs ?: xposed.getRemotePreferences(PrefKeys.REMOTE_PREFS_GROUP)
                .also { fresh ->
                    fresh.registerOnSharedPreferenceChangeListener(changeListener)
                    prefs = fresh
                }
            Snapshot.from(current, now, this::logWarningOnce, perAppCache::decode)
        } catch (t: Throwable) {
            logFailureOnce(t)
            Snapshot.defaults(now)
        }
    }

    private fun logFailureOnce(t: Throwable) {
        synchronized(this) {
            if (loadFailureLogged) {
                return
            }
            loadFailureLogged = true
        }
        xposed.log(Log.ERROR, TAG, "failed to read remote settings, using defaults", t)
    }

    private fun logWarningOnce(message: String) {
        if (loggedWarnings.size >= MAX_WARNING_LOGS || !loggedWarnings.add(message)) {
            return
        }
        xposed.log(Log.WARN, TAG, message)
    }

    /**
     * Immutable global setting values plus the decoded per-app configuration.
     */
    class Snapshot private constructor(
        private val moduleEnabled: Boolean,
        private val hideStatusBar: Boolean,
        private val hideNavigationBar: Boolean,
        private val hideInputMethod: Boolean,
        private val hideToast: Boolean,
        private val hideOverlays: Boolean,
        private val hideOtherSystemUi: Boolean,
        val perApp: PerAppConfig,
        internal val loadedAt: Long,
    ) : PolicyResolver.Globals {

        override fun isModuleEnabled(): Boolean {
            return moduleEnabled
        }

        override fun isFeatureEnabled(feature: Feature?): Boolean {
            return when (feature) {
                Feature.STATUS_BAR -> hideStatusBar
                Feature.NAVIGATION_BAR -> hideNavigationBar
                Feature.INPUT_METHOD -> hideInputMethod
                Feature.TOAST -> hideToast
                Feature.OVERLAY -> hideOverlays
                Feature.OTHER -> hideOtherSystemUi
                else -> false
            }
        }

        fun isEnabled(feature: Feature, packageName: String?): Boolean {
            return PolicyResolver.isEnabled(this, perApp.apps, feature, packageName)
        }

        companion object {
            fun from(
                prefs: SharedPreferences,
                loadedAt: Long,
                warning: (String) -> Unit,
            ): Snapshot {
                return from(prefs, loadedAt, warning, PerAppConfig::decode)
            }

            fun from(
                prefs: SharedPreferences,
                loadedAt: Long,
                warning: (String) -> Unit,
                decoder: (String?, (String) -> Unit) -> PerAppConfig,
            ): Snapshot {
                val perApp = decoder(
                    readString(prefs, PrefKeys.KEY_PER_APP_CONFIG, PrefKeys.DEFAULT_PER_APP_CONFIG),
                    warning,
                )
                return Snapshot(
                    readBoolean(prefs, PrefKeys.KEY_MODULE_ENABLED, PrefKeys.DEFAULT_MODULE_ENABLED),
                    readBoolean(prefs, PrefKeys.KEY_HIDE_STATUS_BAR, PrefKeys.DEFAULT_HIDE_STATUS_BAR),
                    readBoolean(
                        prefs,
                        PrefKeys.KEY_HIDE_NAVIGATION_BAR,
                        PrefKeys.DEFAULT_HIDE_NAVIGATION_BAR,
                    ),
                    readBoolean(
                        prefs,
                        PrefKeys.KEY_HIDE_INPUT_METHOD,
                        PrefKeys.DEFAULT_HIDE_INPUT_METHOD,
                    ),
                    readBoolean(prefs, PrefKeys.KEY_HIDE_TOAST, PrefKeys.DEFAULT_HIDE_TOAST),
                    readBoolean(prefs, PrefKeys.KEY_HIDE_OVERLAYS, PrefKeys.DEFAULT_HIDE_OVERLAYS),
                    readBoolean(
                        prefs,
                        PrefKeys.KEY_HIDE_OTHER_SYSTEM_UI,
                        PrefKeys.DEFAULT_HIDE_OTHER_SYSTEM_UI,
                    ),
                    perApp,
                    loadedAt,
                )
            }

            fun defaults(loadedAt: Long): Snapshot {
                return Snapshot(
                    PrefKeys.DEFAULT_MODULE_ENABLED,
                    PrefKeys.DEFAULT_HIDE_STATUS_BAR,
                    PrefKeys.DEFAULT_HIDE_NAVIGATION_BAR,
                    PrefKeys.DEFAULT_HIDE_INPUT_METHOD,
                    PrefKeys.DEFAULT_HIDE_TOAST,
                    PrefKeys.DEFAULT_HIDE_OVERLAYS,
                    PrefKeys.DEFAULT_HIDE_OTHER_SYSTEM_UI,
                    PerAppConfig.EMPTY,
                    loadedAt,
                )
            }

            private fun readBoolean(
                prefs: SharedPreferences,
                key: String,
                defaultValue: Boolean,
            ): Boolean {
                return try {
                    prefs.getBoolean(key, defaultValue)
                } catch (ignored: Throwable) {
                    defaultValue
                }
            }

            private fun readString(
                prefs: SharedPreferences,
                key: String,
                defaultValue: String,
            ): String {
                return try {
                    prefs.getString(key, defaultValue) ?: defaultValue
                } catch (ignored: Throwable) {
                    defaultValue
                }
            }
        }
    }

    companion object {
        private const val TAG = "PureShot"

        /**
         * Safety net for frameworks that drop listener callbacks. Deliberately kept short: the
         * decoded per-app payload is cached by [PerAppConfigCache], so a TTL re-read no longer pays
         * the JSON decode cost, and a longer TTL would only delay settings changes reaching
         * system_server. Expiry is evaluated lazily on the next [get]; it never schedules work by
         * itself.
         */
        private const val TTL_MS = 5000L
        private const val MAX_WARNING_LOGS = 32
    }
}

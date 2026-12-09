package io.kazutoiris.pure.shot.hook

import android.content.ComponentName
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Field
import java.lang.reflect.Method

/**
 * Tracks the package name of the top resumed activity inside system_server.
 *
 * The tracker returns [FALLBACK_PACKAGE] whenever no package has been observed or the keyguard is
 * showing, which is the fallback used for lock screen / AOD policy.
 *
 * All callbacks are moved to the system_server main looper so no module-owned thread is created.
 */
class ForegroundAppTracker(
    private val xposed: XposedInterface,
    private val onForegroundChanged: Runnable?,
) {

    private val handler = Handler(Looper.getMainLooper())
    private val keyguardPoll = Runnable { pollKeyguardState() }
    private val keyguardCheck = Runnable { checkKeyguardState() }
    private val foregroundPoll = Runnable { pollForegroundState() }

    @Volatile
    private var currentPackage: String? = null

    @Volatile
    private var stopped = false

    @Volatile
    private var moduleEnabled = true

    private var keyguardEventDriven = false
    private var foregroundEventDriven = false
    private var keyguardRetryAt = 0L
    private var lastResumeRecord: Any? = null
    private var lastKeyguardShowing: Boolean? = null
    private var packageNameField: Field? = null
    private var activityComponentField: Field? = null
    private var lastResumedField: Field? = null
    private var atmService: Any? = null
    private var keyguardController: Any? = null
    private var keyguardMethod: Method? = null
    private var keyguardUsesDisplayId = false
    private var keyguardResolved = false
    private var failureLogged = false

    fun start(classLoader: ClassLoader) {
        if (stopped) {
            return
        }
        // Install the event hook first; a failure only degrades to the polling fallback.
        keyguardEventDriven = installKeyguardHooks(classLoader)
        try {
            val atmClass = Reflect.findClass(
                "com.android.server.wm.ActivityTaskManagerService",
                classLoader,
            )
            val recordClass = Reflect.findClass(
                "com.android.server.wm.ActivityRecord",
                classLoader,
            )
            if (atmClass == null || recordClass == null) {
                logOnce(Log.WARN, "ActivityTaskManagerService/ActivityRecord unavailable", null)
                return
            }

            packageNameField = Reflect.findField(recordClass, "packageName")
            activityComponentField = Reflect.findField(recordClass, "mActivityComponent")
            lastResumedField = Reflect.findField(atmClass, "mLastResumedActivity")

            val target = findResumeMethod(atmClass, recordClass)
            if (target == null) {
                logOnce(
                    Log.WARN,
                    "setLastResumedActivityUncheckLocked not found, falling back to polling",
                    null,
                )
                foregroundEventDriven = false
                handler.post { readInitialState() }
                scheduleForegroundPoll()
                scheduleKeyguardFallback()
                return
            }

            xposed.hook(target)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    val result = chain.proceed()
                    try {
                        val thisObject = chain.thisObject
                        if (thisObject != null) {
                            atmService = thisObject
                        }
                        val args = chain.args
                        val record = if (args.isEmpty()) null else args[0]
                        if (updateFromRecord(record) == null) {
                            readLastResumed(thisObject)
                        }
                    } catch (t: Throwable) {
                        logOnce(Log.WARN, "failed to read resumed activity", t)
                    }
                    result
                }

            foregroundEventDriven = true
            handler.post { readInitialState() }
            scheduleKeyguardFallback()
            xposed.log(Log.INFO, TAG, "foreground app tracker hooked")
        } catch (t: Throwable) {
            logOnce(Log.WARN, "failed to install foreground app tracker", t)
            foregroundEventDriven = false
            handler.post { readInitialState() }
            scheduleForegroundPoll()
            scheduleKeyguardFallback()
        }
    }

    /**
     * Hooks the KeyguardController state setters so lock/AOD transitions reach the policy without
     * polling. Android 12-17 expose `setKeyguardShown(...)`; OEM builds may use another signature,
     * so methods are selected by name and every match is hooked.
     *
     * @return true when at least one transition method was hooked
     */
    private fun installKeyguardHooks(classLoader: ClassLoader): Boolean {
        val controllerClass = Reflect.findClass(
            "com.android.server.wm.KeyguardController",
            classLoader,
        )
        if (controllerClass == null) {
            logOnce(Log.WARN, "KeyguardController unavailable, falling back to polling", null)
            return false
        }
        var hooked = 0
        for (method in controllerClass.declaredMethods) {
            val name = method.name
            if (name != "setKeyguardShown" && name != "setKeyguardShowing") {
                continue
            }
            try {
                xposed.hook(method)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept { chain ->
                        val result = chain.proceed()
                        try {
                            onKeyguardEvent()
                        } catch (t: Throwable) {
                            logOnce(Log.WARN, "keyguard event dispatch failed", t)
                        }
                        result
                    }
                hooked++
            } catch (t: Throwable) {
                logOnce(Log.WARN, "failed to hook KeyguardController#$name", t)
            }
        }
        if (hooked > 0) {
            xposed.log(Log.INFO, TAG, "keyguard events hooked ($hooked method(s))")
            return true
        }
        xposed.log(Log.INFO, TAG, "no keyguard event method hooked, falling back to polling")
        return false
    }

    /**
     * Called from the WMS thread by the keyguard hooks. Several overloads can fire back to back, so
     * the work is collapsed into one main-thread check instead of running policy logic inline.
     */
    private fun onKeyguardEvent() {
        if (stopped) {
            return
        }
        handler.removeCallbacks(keyguardCheck)
        handler.post(keyguardCheck)
    }

    /**
     * Fallback poller, used only when no KeyguardController transition hook could be installed.
     * Locking does not always resume a new activity, so transitions must still be observed.
     */
    private fun pollKeyguardState() {
        if (stopped || !moduleEnabled) {
            return
        }
        checkKeyguardState()
        handler.removeCallbacks(keyguardPoll)
        handler.postDelayed(keyguardPoll, nextKeyguardPollDelayMs())
    }

    /**
     * Event-driven (or polled) keyguard check; notifies the policy only when the state flips.
     */
    private fun checkKeyguardState() {
        if (stopped || !moduleEnabled) {
            return
        }
        val showing = isKeyguardShowing()
        val previous = lastKeyguardShowing
        if (previous == null || previous != showing) {
            lastKeyguardShowing = showing
            xposed.log(Log.INFO, TAG, "keyguard " + if (showing) "showing" else "hidden")
            val callback = onForegroundChanged
            if (callback != null) {
                try {
                    callback.run()
                } catch (t: Throwable) {
                    logOnce(Log.WARN, "keyguard callback failed", t)
                }
            }
        }
    }

    private fun nextKeyguardPollDelayMs(): Long {
        return if (keyguardMethod == null) KEYGUARD_RETRY_MS else KEYGUARD_FALLBACK_POLL_MS
    }

    private fun scheduleKeyguardFallback() {
        if (stopped || keyguardEventDriven) {
            return
        }
        handler.removeCallbacks(keyguardPoll)
        handler.postDelayed(keyguardPoll, KEYGUARD_FALLBACK_POLL_MS)
    }

    private fun scheduleForegroundPoll() {
        if (stopped || !moduleEnabled || foregroundEventDriven) {
            return
        }
        handler.removeCallbacks(foregroundPoll)
        handler.postDelayed(foregroundPoll, FOREGROUND_FALLBACK_POLL_MS)
    }

    /**
     * API 31 does not expose `setLastResumedActivityUncheckLocked`, so read the last resumed record
     * on the main looper instead. The poll stops while the master switch is off and is replaced by
     * the hook on platforms that provide it.
     */
    private fun pollForegroundState() {
        if (stopped || !moduleEnabled || foregroundEventDriven) {
            return
        }
        readInitialState()
        handler.removeCallbacks(foregroundPoll)
        handler.postDelayed(foregroundPoll, FOREGROUND_FALLBACK_POLL_MS)
    }

    fun packageForPolicy(): String {
        if (isKeyguardShowing()) {
            return FALLBACK_PACKAGE
        }
        return currentPackage ?: FALLBACK_PACKAGE
    }

    fun shutdown() {
        stopped = true
        lastResumeRecord = null
        handler.removeCallbacksAndMessages(null)
    }

    /**
     * Gates the tracker on the global master switch. Called from the policy callback, so it must be
     * safe from any thread; all state changes are moved to the main looper.
     */
    fun setModuleEnabled(enabled: Boolean) {
        if (moduleEnabled == enabled) {
            return
        }
        moduleEnabled = enabled
        handler.post {
            if (stopped) {
                return@post
            }
            handler.removeCallbacks(keyguardCheck)
            handler.removeCallbacks(keyguardPoll)
            handler.removeCallbacks(foregroundPoll)
            if (!enabled) {
                return@post
            }
            // Re-enabling: refresh the foreground app, then resume the fallback pollers if needed.
            readInitialState()
            handler.post(keyguardCheck)
            scheduleKeyguardFallback()
            scheduleForegroundPoll()
        }
    }

    /**
     * Finds the resume hook without hard-coding the method signature. Android 14-17 use
     * `(ActivityRecord, String)` but the parameter list has changed before.
     */
    private fun findResumeMethod(atmClass: Class<*>, recordClass: Class<*>): Method? {
        for (method in atmClass.declaredMethods) {
            if (method.name != "setLastResumedActivityUncheckLocked") {
                continue
            }
            val parameters = method.parameterTypes
            if (parameters.isNotEmpty() && parameters[0].isAssignableFrom(recordClass)) {
                try {
                    method.isAccessible = true
                } catch (ignored: Throwable) {
                    // Try to hook anyway; the framework may already allow access.
                }
                return method
            }
        }
        return null
    }

    private fun readInitialState() {
        val service = atmService ?: lookupActivityTaskManager().also { atmService = it }
        readLastResumed(service)
    }

    private fun readLastResumed(service: Any?) {
        if (service == null || lastResumedField == null) {
            return
        }
        try {
            val record = Reflect.get(lastResumedField, service)
            updateFromRecord(record)
        } catch (t: Throwable) {
            logOnce(Log.WARN, "failed to read mLastResumedActivity", t)
        }
    }

    /**
     * Lock screen and AOD show no resumed activity of the user's app; use the System UI policy so
     * per-app overrides never leak into the lock screen.
     */
    private fun isKeyguardShowing(): Boolean {
        var method = keyguardMethod
        if (method == null) {
            val now = SystemClock.elapsedRealtime()
            if (now < keyguardRetryAt) {
                return false
            }
            resolveKeyguardController()
            method = keyguardMethod
            if (method == null) {
                keyguardRetryAt = now + KEYGUARD_RETRY_MS
                return false
            }
        }
        val controller = keyguardController
        if (controller == null) {
            return false
        }
        return try {
            val result = if (keyguardUsesDisplayId) {
                method.invoke(controller, 0)
            } else {
                method.invoke(controller)
            }
            result is Boolean && result
        } catch (t: Throwable) {
            logOnce(Log.WARN, "failed to read keyguard state", t)
            false
        }
    }

    private fun resolveKeyguardController() {
        if (keyguardResolved) {
            return
        }
        try {
            // KeyguardController is owned by ActivityTaskManagerService on modern Android
            // releases; WindowManagerService used to expose it on some versions.
            var controller = keyguardControllerOf(
                atmService ?: lookupActivityTaskManager(),
            )
            if (controller == null) {
                controller = keyguardControllerOf(lookupService("window"))
            }
            if (controller == null) {
                return
            }

            var method = Reflect.findMethod(
                controller.javaClass,
                "isKeyguardOrAodShowing",
                Int::class.javaPrimitiveType!!,
            )
            val usesDisplayId = method != null
            if (method == null) {
                method = Reflect.findMethod(controller.javaClass, "isKeyguardOrAodShowing")
            }
            if (method == null) {
                method = Reflect.findMethod(controller.javaClass, "isKeyguardShowing")
            }
            if (method == null) {
                return
            }

            keyguardController = controller
            keyguardMethod = method
            keyguardUsesDisplayId = usesDisplayId
            keyguardResolved = true
            xposed.log(Log.INFO, TAG, "keyguard state available for policy fallback")
        } catch (t: Throwable) {
            logOnce(Log.WARN, "failed to resolve keyguard controller", t)
        }
    }

    private fun keyguardControllerOf(service: Any?): Any? {
        if (service == null) {
            return null
        }
        val field = Reflect.findField(service.javaClass, "mKeyguardController")
        return Reflect.get(field, service)
    }

    private fun updateFromRecord(record: Any?): String? {
        if (record == null || stopped || !moduleEnabled) {
            return null
        }
        // The package of an ActivityRecord never changes, so an identity hit can reuse the last read.
        if (record === lastResumeRecord && currentPackage != null) {
            return currentPackage
        }
        val packageName = packageOf(record)
        if (packageName.isNullOrEmpty()) {
            return null
        }
        lastResumeRecord = record
        if (packageName == currentPackage) {
            return packageName
        }
        currentPackage = packageName
        xposed.log(Log.DEBUG, TAG, "foreground app -> $packageName")
        val callback = onForegroundChanged
        if (callback != null) {
            try {
                callback.run()
            } catch (t: Throwable) {
                logOnce(Log.WARN, "foreground callback failed", t)
            }
        }
        return packageName
    }

    private fun packageOf(record: Any): String? {
        val packageName = Reflect.get(packageNameField, record)
        if (packageName is String && packageName.isNotEmpty()) {
            return packageName
        }
        val component = Reflect.get(activityComponentField, record)
        if (component is ComponentName) {
            return component.packageName
        }
        // Last resort: ActivityRecord#toString() contains "package/activity".
        val value = record.toString()
        val slash = value.indexOf('/')
        if (slash > 0) {
            val start = value.lastIndexOf(' ', slash)
            if (start >= 0 && start < slash - 1) {
                return value.substring(start + 1, slash)
            }
        }
        return null
    }

    private fun lookupActivityTaskManager(): Any? {
        try {
            val service = lookupService("activity_task")
            if (service != null && lastResumedField != null &&
                lastResumedField!!.declaringClass.isInstance(service)
            ) {
                return service
            }
            val wms = lookupService("window")
            if (wms != null) {
                val atmField = Reflect.findField(wms.javaClass, "mAtmService")
                val atm = Reflect.get(atmField, wms)
                if (atm != null) {
                    return atm
                }
            }
        } catch (t: Throwable) {
            logOnce(Log.WARN, "failed to resolve ActivityTaskManagerService", t)
        }
        return null
    }

    private fun lookupService(name: String): Any? {
        val serviceManager = Reflect.findClass(
            "android.os.ServiceManager",
            ForegroundAppTracker::class.java.classLoader,
        )
        val getService = Reflect.findMethod(serviceManager, "getService", String::class.java)
        return Reflect.call(getService, null, name)
    }

    private fun logOnce(priority: Int, message: String, t: Throwable?) {
        synchronized(this) {
            if (failureLogged) {
                return
            }
            failureLogged = true
        }
        if (t == null) {
            xposed.log(priority, TAG, message)
        } else {
            xposed.log(priority, TAG, message, t)
        }
    }

    companion object {
        const val FALLBACK_PACKAGE = "com.android.systemui"

        private const val TAG = "PureShot"

        /** Fallback cadence used only when no KeyguardController transition hook could be installed. */
        private const val KEYGUARD_FALLBACK_POLL_MS = 2000L

        /** Retry delay when the KeyguardController could not be resolved; avoids repeated reflection. */
        private const val KEYGUARD_RETRY_MS = 30_000L

        /** Foreground poll used only when the resume hook cannot be installed (e.g. API 31). */
        private const val FOREGROUND_FALLBACK_POLL_MS = 1000L
    }
}

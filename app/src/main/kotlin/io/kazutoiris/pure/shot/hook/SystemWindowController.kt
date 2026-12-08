package io.kazutoiris.pure.shot.hook

import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.SurfaceControl
import android.view.WindowManager
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.ArrayList
import java.util.HashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Owns the registry of system window surfaces and applies `SKIP_SCREENSHOT` dynamically.
 *
 * Window creation hooks only register the surface; every cross-process SurfaceFlinger call is
 * posted to the system_server main looper and coalesced. Unlike the legacy constructor flags, a
 * transaction can be applied and reverted at any time, which is what makes per-app and live
 * toggling possible.
 */
class SystemWindowController(
    private val xposed: XposedInterface,
    classLoader: ClassLoader,
    private val policyStore: PolicyStore?,
    private val foregroundTracker: ForegroundAppTracker?,
) {

    private val handler = Handler(Looper.getMainLooper())

    // Strong keys are required: a weakly held SurfaceControl can be collected while its native
    // surface is still alive, which leaves an un-clearable SKIP_SCREENSHOT flag behind.
    private val registry: MutableMap<SurfaceControl, Entry> = HashMap()
    private val loggedFailures: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val setSkipScreenshot: Method?
    private val applyRunnable = Runnable { applyNow() }
    private val registryGeneration = AtomicLong()
    private val lastDesired = BooleanArray(Feature.entries.size)

    @Volatile
    private var stopped = false

    @Volatile
    private var moduleEnabled = true

    @Volatile
    private var revertPending = false

    private var applyScheduled = false
    private var lastAppliedGeneration = -1L
    private var hasLastPolicy = false
    private var lastPackage = ForegroundAppTracker.FALLBACK_PACKAGE

    init {
        // Seed the gate from the real master switch so a user who disabled the module does not get
        // one default apply pass from boot-time window registration.
        moduleEnabled = policyStore == null || policyStore.isModuleEnabled()
        val transactionClass = Reflect.findClass(
            "android.view.SurfaceControl\$Transaction",
            classLoader,
        )
        setSkipScreenshot = Reflect.findMethod(
            transactionClass,
            "setSkipScreenshot",
            SurfaceControl::class.java,
            Boolean::class.javaPrimitiveType!!,
        )
        if (setSkipScreenshot == null) {
            logOnce(Log.WARN, "SurfaceControl.Transaction#setSkipScreenshot unavailable", null)
        }
    }

    /**
     * Registers a system window surface. Safe to call from WMS/ATMS threads; applying the policy
     * itself always hops to the main looper.
     */
    fun register(surfaceControl: SurfaceControl?, windowType: Int) {
        if (stopped || surfaceControl == null || setSkipScreenshot == null) {
            return
        }
        val feature = WindowTypeFeatureMapper.map(windowType)
        if (feature == Feature.NONE) {
            return
        }
        synchronized(registry) {
            val entry = registry[surfaceControl]
            if (entry == null) {
                registry[surfaceControl] = Entry(feature)
            } else {
                entry.feature = feature
            }
        }
        registryGeneration.incrementAndGet()
        requestApplyDebounced()
    }

    /**
     * Coalesces policy/foreground changes into a single main-thread pass. An already queued delayed
     * pass is promoted to run immediately.
     */
    fun requestApply() {
        if (stopped || setSkipScreenshot == null) {
            return
        }
        if (!moduleEnabled && !revertPending) {
            return
        }
        synchronized(this) {
            handler.removeCallbacks(applyRunnable)
            applyScheduled = true
        }
        handler.post(applyRunnable)
    }

    /**
     * Throttles window-registration bursts: the first registration schedules a pass after a short
     * delay and later registrations only merge into it, so a stream of new windows cannot postpone
     * the pass forever.
     */
    private fun requestApplyDebounced() {
        if (stopped || setSkipScreenshot == null || !moduleEnabled) {
            return
        }
        synchronized(this) {
            if (applyScheduled) {
                return
            }
            applyScheduled = true
        }
        handler.postDelayed(applyRunnable, WINDOW_REGISTER_DEBOUNCE_MS)
    }

    /**
     * Re-registers windows that already existed when the hooks were installed (boot-time windows,
     * and all windows after a hot reload).
     */
    fun rehydrateExistingWindows() {
        if (stopped) {
            return
        }
        handler.post { rehydrateNow() }
    }

    fun shutdown() {
        stopped = true
        handler.removeCallbacksAndMessages(null)
        synchronized(this) {
            applyScheduled = false
        }
        // Clear flags owned by this generation before dropping the registry. During hot reload the
        // new generation may track different SurfaceControl objects (WindowState container vs. the
        // WindowSurfaceController child), so leaving the old flags in place would make later policy
        // changes unable to restore the system bars.
        clearAllFlags()
        synchronized(registry) {
            registry.clear()
        }
        moduleEnabled = false
        revertPending = false
        lastAppliedGeneration = -1L
        hasLastPolicy = false
    }

    private fun clearAllFlags() {
        val surfaces = ArrayList<SurfaceControl>()
        synchronized(registry) {
            for ((surface, entry) in registry) {
                if (entry.appliedSkip == true) {
                    surfaces.add(surface)
                }
            }
        }
        clearSkipScreenshot(surfaces)
    }

    private fun clearSkipScreenshot(surfaces: List<SurfaceControl>) {
        if (surfaces.isEmpty()) {
            return
        }
        val method = setSkipScreenshot ?: return
        try {
            val transaction = SurfaceControl.Transaction()
            try {
                for (surface in surfaces) {
                    if (isValid(surface)) {
                        method.invoke(transaction, surface, false)
                    }
                }
                transaction.apply()
            } finally {
                transaction.close()
            }
        } catch (t: Throwable) {
            logOnce(Log.WARN, "failed to clear SKIP_SCREENSHOT flags", t)
        }
    }

    /**
     * Gates the controller on the global master switch. Called from the policy callback, so it must
     * be safe from any thread; the actual state change and revert pass run on the main looper.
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
            hasLastPolicy = false // force a full pass in both directions
            revertPending = !enabled // disabling must run one revert pass
            requestApply()
        }
    }

    private fun applyNow() {
        if (stopped) {
            return
        }
        val method = setSkipScreenshot ?: return
        synchronized(this) {
            applyScheduled = false
        }

        val enabled = moduleEnabled
        if (!enabled && !revertPending) {
            return
        }

        val generation = registryGeneration.get()
        val packageName = if (enabled && foregroundTracker != null) {
            foregroundTracker.packageForPolicy()
        } else {
            ForegroundAppTracker.FALLBACK_PACKAGE
        }

        // Resolve the policy vector once per pass instead of once per window.
        val desired = BooleanArray(Feature.entries.size)
        if (enabled && policyStore != null) {
            val snapshot = policyStore.get()
            for (feature in Feature.configurable()) {
                desired[feature.ordinal] = snapshot.isEnabled(feature, packageName)
            }
        }

        // Same effective policy and no new window registration: nothing to do.
        if (enabled && !revertPending &&
            generation == lastAppliedGeneration &&
            hasLastPolicy &&
            desired.contentEquals(lastDesired)
        ) {
            lastPackage = packageName
            xposed.log(Log.DEBUG, TAG, "apply skipped (unchanged), foreground=$lastPackage")
            return
        }

        // Collect under the registry lock; validity checks and SurfaceFlinger calls stay outside.
        val targets = ArrayList<Target>()
        synchronized(registry) {
            val iterator = registry.entries.iterator()
            while (iterator.hasNext()) {
                val item = iterator.next()
                val surface = item.key
                val entry = item.value
                val want = enabled && desired[entry.feature.ordinal]
                if (entry.appliedSkip == want) {
                    continue
                }
                targets.add(Target(surface, entry, want))
            }
        }
        val targetIterator = targets.iterator()
        while (targetIterator.hasNext()) {
            val target = targetIterator.next()
            if (!isValid(target.surface)) {
                remove(target.surface)
                targetIterator.remove()
            }
        }

        // One transaction for every window in this pass; the batch is committed exactly once.
        var appliedAll = true
        val applied = ArrayList<Target>(targets.size)
        if (targets.isNotEmpty()) {
            val transaction = SurfaceControl.Transaction()
            try {
                for (target in targets) {
                    try {
                        method.invoke(transaction, target.surface, target.desired)
                        applied.add(target)
                    } catch (t: Throwable) {
                        logOnce(Log.WARN, "failed to queue SKIP_SCREENSHOT=${target.desired}", t)
                        remove(target.surface)
                    }
                }
                if (applied.isNotEmpty()) {
                    transaction.apply()
                }
            } catch (t: Throwable) {
                appliedAll = false
                logOnce(Log.WARN, "failed to apply SKIP_SCREENSHOT batch", t)
            } finally {
                try {
                    transaction.close()
                } catch (ignored: Throwable) {
                    // Nothing useful to do here.
                }
            }

            if (appliedAll) {
                synchronized(registry) {
                    for (target in applied) {
                        if (registry[target.surface] === target.entry) {
                            target.entry.appliedSkip = target.desired
                        }
                    }
                }
            }
        }

        // Only a fully successful pass updates the "already applied" state; failures retry.
        if (appliedAll) {
            desired.copyInto(lastDesired)
            lastPackage = packageName
            hasLastPolicy = true
            lastAppliedGeneration = generation
            revertPending = false
            if (applied.isNotEmpty()) {
                xposed.log(
                    Log.DEBUG,
                    TAG,
                    "applied SKIP_SCREENSHOT to ${applied.size} window(s), foreground=$packageName",
                )
            }
        }
    }

    private fun isValid(surfaceControl: SurfaceControl): Boolean {
        return try {
            surfaceControl.isValid
        } catch (t: Throwable) {
            false
        }
    }

    private fun remove(surfaceControl: SurfaceControl) {
        synchronized(registry) {
            registry.remove(surfaceControl)
        }
    }

    private fun rehydrateNow() {
        if (stopped) {
            return
        }
        try {
            val wms = lookupService("window")
            if (wms == null) {
                logOnce(Log.WARN, "WindowManagerService unavailable for rehydrate", null)
                return
            }
            val wmsClass = wms.javaClass
            val windowMapField = Reflect.findField(wmsClass, "mWindowMap")
            val windowMap = Reflect.get(windowMapField, wms)
            if (windowMap !is Map<*, *>) {
                logOnce(Log.WARN, "WindowManagerService#mWindowMap unavailable", null)
                return
            }

            val globalLockField = Reflect.findField(wmsClass, "mGlobalLock")
            val globalLock = Reflect.get(globalLockField, wms)
            val guard = globalLock ?: wms

            val windows = ArrayList<WindowSurface>()
            val surfacesToClear = ArrayList<SurfaceControl>()
            var attrsField: Field? = null
            var surfaceField: Field? = null
            var controllerField: Field? = null
            var controllerSurfaceField: Field? = null
            // API 31-36: WindowState.mSurfaceControl is the container, while the constructor hook
            // registers the WindowSurfaceController child. Rehydrate the same child so a later
            // policy change can clear the flag instead of leaving an orphan on the child surface.
            val preferControllerSurface =
                Build.VERSION.SDK_INT <= Build.VERSION_CODES.BAKLAVA
            // Copy field values under the WMS lock, but never call into SurfaceFlinger there.
            synchronized(guard) {
                for (windowState in windowMap.values) {
                    if (windowState == null) {
                        continue
                    }
                    if (attrsField == null) {
                        attrsField = Reflect.findField(windowState.javaClass, "mAttrs")
                        surfaceField = Reflect.findField(windowState.javaClass, "mSurfaceControl")
                        if (preferControllerSurface) {
                            controllerField = findWindowSurfaceControllerField(
                                windowState.javaClass,
                            )
                        }
                    }
                    val attrs = Reflect.get(attrsField, windowState)
                    val containerSurface = Reflect.get(surfaceField, windowState)
                    var childSurface: Any? = null
                    if (preferControllerSurface && controllerField != null) {
                        val controller = Reflect.get(controllerField, windowState)
                        if (controller != null) {
                            if (controllerSurfaceField == null) {
                                controllerSurfaceField = findFieldQuiet(
                                    controller.javaClass,
                                    "mSurfaceControl",
                                )
                            }
                            childSurface = Reflect.get(controllerSurfaceField, controller)
                        }
                    }
                    val preferredSurface = if (childSurface is SurfaceControl) {
                        childSurface
                    } else {
                        containerSurface
                    }
                    if (attrs is WindowManager.LayoutParams && preferredSurface is SurfaceControl) {
                        windows.add(WindowSurface(preferredSurface, attrs.type))
                    }
                    if (containerSurface is SurfaceControl) {
                        surfacesToClear.add(containerSurface)
                    }
                    if (childSurface is SurfaceControl && childSurface !== containerSurface) {
                        surfacesToClear.add(childSurface)
                    }
                }
            }

            // Clear stale flags from earlier generations before registering the preferred surface.
            // Older builds tracked the WindowSurfaceController child while the rehydrate path used
            // the WindowState container, so an orphan on the other object could keep a bar hidden.
            clearSkipScreenshot(surfacesToClear)
            for (window in windows) {
                register(window.surfaceControl, window.windowType)
            }
            xposed.log(Log.INFO, TAG, "rehydrated ${windows.size} existing window(s)")
        } catch (t: Throwable) {
            logOnce(Log.WARN, "failed to rehydrate existing windows", t)
        }
    }

    private fun lookupService(name: String): Any? {
        val serviceManager = Reflect.findClass(
            "android.os.ServiceManager",
            SystemWindowController::class.java.classLoader,
        )
        val getService = Reflect.findMethod(serviceManager, "getService", String::class.java)
        return Reflect.call(getService, null, name)
    }

    /**
     * API 31 calls the field `mSurfaceController`; newer releases renamed it to
     * `mWindowSurfaceController`. Try both without emitting a warning for the missing name.
     */
    private fun findWindowSurfaceControllerField(clazz: Class<*>): Field? {
        return findFieldQuiet(clazz, "mSurfaceController")
            ?: findFieldQuiet(clazz, "mWindowSurfaceController")
    }

    private fun findFieldQuiet(clazz: Class<*>, name: String): Field? {
        var current: Class<*>? = clazz
        while (current != null) {
            try {
                val field = current.getDeclaredField(name)
                field.isAccessible = true
                return field
            } catch (ignored: NoSuchFieldException) {
                // Try the superclass or the alternative name.
            } catch (ignored: Throwable) {
                return null
            }
            current = current.superclass
        }
        return null
    }

    private fun logOnce(priority: Int, message: String, t: Throwable?) {
        if (!loggedFailures.add(message)) {
            return
        }
        if (t == null) {
            xposed.log(priority, TAG, message)
        } else {
            xposed.log(priority, TAG, message, t)
        }
    }

    private class Entry(var feature: Feature) {
        var appliedSkip: Boolean? = null
    }

    private class Target(
        val surface: SurfaceControl,
        val entry: Entry,
        val desired: Boolean,
    )

    private class WindowSurface(
        val surfaceControl: SurfaceControl,
        val windowType: Int,
    )

    companion object {
        private const val TAG = "PureShot"

        /** Coalesces a burst of window registrations into one apply pass. */
        private const val WINDOW_REGISTER_DEBOUNCE_MS = 50L
    }
}

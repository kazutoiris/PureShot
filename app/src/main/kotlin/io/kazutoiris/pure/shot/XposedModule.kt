package io.kazutoiris.pure.shot

import android.content.pm.ApplicationInfo
import android.os.Build
import android.util.Log
import android.util.SparseIntArray
import android.view.SurfaceControl
import android.view.WindowManager
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedInterface.HookHandle
import io.github.libxposed.api.XposedModuleInterface.HotReloadedParam
import io.github.libxposed.api.XposedModuleInterface.HotReloadingParam
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.SystemServerStartingParam
import io.kazutoiris.pure.shot.hook.ForegroundAppTracker
import io.kazutoiris.pure.shot.hook.PolicyStore
import io.kazutoiris.pure.shot.hook.Reflect
import io.kazutoiris.pure.shot.hook.SystemWindowController
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.util.concurrent.atomic.AtomicBoolean

/**
 * libxposed API 102 entry point.
 *
 * The module is scoped to `system` and only initializes inside system_server. Hooks are installed
 * from [onSystemServerStarting] and never throw into the system process.
 *
 * Window creation hooks only register surfaces with [SystemWindowController]; the policy is
 * applied and reverted through SurfaceControl transactions, so settings changes no longer require
 * restarting System UI.
 */
class XposedModule : io.github.libxposed.api.XposedModule() {

    private val windowFailureLogged = AtomicBoolean()

    @Volatile
    private var policyStore: PolicyStore? = null

    @Volatile
    private var foregroundTracker: ForegroundAppTracker? = null

    @Volatile
    private var windowController: SystemWindowController? = null

    @Volatile
    private var initialized = false

    override fun onModuleLoaded(param: ModuleLoadedParam) {
        // Do not call getFrameworkProperties() here: system_server's Binder proxy is not ready for
        // synchronous transactions this early and the framework logs a Binder WTF.
        log(
            Log.INFO,
            TAG,
            "loaded in ${param.processName}" +
                " (systemServer=${param.isSystemServer})" +
                ", API $apiVersion" +
                ", framework $frameworkName $frameworkVersion",
        )
    }

    override fun onSystemServerStarting(param: SystemServerStartingParam) {
        initializeSystemServer(param.classLoader)
    }

    /**
     * Runs in the old generation. The framework keeps the old hooks installed until
     * [onHotReloaded], so this only releases module-owned resources: the main-thread Handler queue
     * and the RemotePreferences listener. SKIP_SCREENSHOT flags are deliberately left untouched so
     * system bars do not flash during the swap.
     */
    override fun onHotReloading(param: HotReloadingParam): Boolean {
        return try {
            log(Log.INFO, TAG, "hot reload requested, retiring generation ${generationId()}")
            shutdown()
            true
        } catch (t: Throwable) {
            log(Log.ERROR, TAG, "failed to retire generation ${generationId()}", t)
            // The half-released generation must not stay active.
            false
        }
    }

    /**
     * Runs in the new generation. Resolves the system_server classloader from the old hooks before
     * removing them, then installs a fresh hook set and re-applies the current policy to windows
     * that already exist.
     */
    override fun onHotReloaded(param: HotReloadedParam) {
        val oldHandles = param.oldHookHandles
        val serverClassLoader = resolveSystemServerClassLoader(oldHandles)
        log(
            Log.INFO,
            TAG,
            "hot reloaded into generation ${generationId()}" +
                " (process=${param.processName}" +
                ", systemServer=${param.isSystemServer}" +
                ", oldHooks=${oldHandles.size}" +
                ", classLoader=$serverClassLoader)",
        )

        var unhooked = 0
        for (handle in oldHandles) {
            try {
                handle.unhook()
                unhooked++
            } catch (t: Throwable) {
                log(Log.WARN, TAG, "failed to unhook ${describe(handle)}", t)
            }
        }
        log(Log.INFO, TAG, "unhooked $unhooked/${oldHandles.size} old hook(s)")

        if (!param.isSystemServer) {
            log(Log.WARN, TAG, "hot reloaded outside system_server, skipping initialization")
            return
        }

        // This instance is new, but reset explicitly in case a framework reuses the entry object.
        initialized = false
        initializeSystemServer(serverClassLoader)

        windowController?.let { controller ->
            // New registry is empty; re-register the windows that survived the swap.
            controller.rehydrateExistingWindows()
        }
    }

    private fun shutdown() {
        val tracker = foregroundTracker
        foregroundTracker = null
        if (tracker != null) {
            try {
                tracker.shutdown()
            } catch (t: Throwable) {
                log(Log.WARN, TAG, "failed to stop foreground tracker", t)
            }
        }

        val controller = windowController
        windowController = null
        if (controller != null) {
            try {
                controller.shutdown()
            } catch (t: Throwable) {
                log(Log.WARN, TAG, "failed to stop window controller", t)
            }
        }

        val store = policyStore
        policyStore = null
        if (store != null) {
            try {
                store.shutdown()
            } catch (t: Throwable) {
                log(Log.WARN, TAG, "failed to stop policy store", t)
            }
        }

        initialized = false
    }

    /**
     * [HotReloadedParam] does not expose a classloader. System hooks (WindowState,
     * WindowManagerService, ActivityTaskManagerService) were declared by classes loaded by the
     * system_server loader, so the first non-boot old handle gives it to us. When every handle is
     * from the boot classpath, the module classloader's parent is the system_server loader.
     */
    private fun resolveSystemServerClassLoader(oldHandles: List<HookHandle>): ClassLoader? {
        for (handle in oldHandles) {
            try {
                val declaring = handle.executable.declaringClass
                val candidate = declaring.classLoader
                if (candidate != null && canLoadSystemServer(candidate)) {
                    log(
                        Log.INFO,
                        TAG,
                        "resolved system_server classloader from ${declaring.name}",
                    )
                    return candidate
                }
            } catch (ignored: Throwable) {
                // Try the next handle.
            }
        }

        val own = javaClass.classLoader
        val parent = own?.parent
        if (canLoadSystemServer(parent)) {
            log(Log.INFO, TAG, "resolved system_server classloader from module classloader parent")
            return parent
        }

        val system = ClassLoader.getSystemClassLoader()
        if (canLoadSystemServer(system)) {
            log(Log.INFO, TAG, "resolved system_server classloader from system classloader")
            return system
        }

        val fallback = parent ?: system
        log(Log.WARN, TAG, "could not validate a system_server classloader, using $fallback")
        return fallback
    }

    private fun canLoadSystemServer(classLoader: ClassLoader?): Boolean {
        if (classLoader == null) {
            return false
        }
        return try {
            Class.forName("com.android.server.wm.WindowManagerService", false, classLoader)
            true
        } catch (t: Throwable) {
            false
        }
    }

    private fun generationId(): String {
        val loader = javaClass.classLoader
        return "0x" + Integer.toHexString(System.identityHashCode(loader))
    }

    /**
     * Identifies the installed module APK the current generation was loaded from. The install
     * directory changes on every update, so a hot reload shows the newly installed APK here.
     */
    private fun moduleStamp(): String {
        return try {
            moduleApplicationInfo.sourceDir
        } catch (t: Throwable) {
            "unknown"
        }
    }

    private fun describe(handle: HookHandle): String {
        return try {
            handle.executable.toString()
        } catch (t: Throwable) {
            "<unknown hook>"
        }
    }

    @Synchronized
    private fun initializeSystemServer(classLoader: ClassLoader?) {
        if (initialized) {
            log(Log.WARN, TAG, "system_server hooks already initialized")
            return
        }
        initialized = true

        log(
            Log.INFO,
            TAG,
            "initializing system_server hooks, generation=${generationId()}" +
                ", SDK=${Build.VERSION.SDK_INT}, module=${moduleStamp()}",
        )
        try {
            val store = PolicyStore(this, Runnable { onPolicyChanged() })
            policyStore = store
            val tracker = ForegroundAppTracker(this, Runnable { requestWindowApply() })
            foregroundTracker = tracker
            val controller = SystemWindowController(this, classLoader!!, store, tracker)
            windowController = controller

            store.start()
            tracker.start(classLoader!!)
            // Apply the master switch once so a disabled module stays idle from the first pass.
            onPolicyChanged()

            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.BAKLAVA) {
                val hooked = hookSurfaceControlConstructor(classLoader)
                if (!hooked && Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                    // API 35-36 fallback when the private constructor path disappears.
                    hookWindowState(classLoader)
                }
            } else {
                // API 37+ (use_client_surface): the client owns its buffer surface, so mark the
                // server-owned WindowState container surface instead.
                hookWindowState(classLoader)
            }
            hookWindowManagerReady(classLoader)
        } catch (t: Throwable) {
            log(Log.ERROR, TAG, "failed to initialize system_server hooks", t)
        }
    }

    private fun requestWindowApply() {
        windowController?.requestApply()
    }

    /**
     * Fans a policy change out to the two components that gate their work on the master switch.
     * [PolicyStore] invokes this on whatever thread delivered the preference callback, so it only
     * reads volatile fields and delegates; each component hops to the main looper itself.
     */
    private fun onPolicyChanged() {
        val store = policyStore
        val enabled = store == null || store.isModuleEnabled()
        foregroundTracker?.setModuleEnabled(enabled)
        windowController?.setModuleEnabled(enabled)
        if (enabled) {
            // Disabling is handled by the controller's own revert pass; enabling needs a full apply.
            requestWindowApply()
        }
    }

    private fun hookSurfaceControlConstructor(classLoader: ClassLoader?): Boolean {
        val surfaceControlClass = Reflect.findClass("android.view.SurfaceControl", classLoader)
            ?: return false
        for (constructor in surfaceControlClass.declaredConstructors) {
            if (constructor.parameterCount != 10) {
                continue
            }
            hook(constructor)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    // Read the callsite before proceeding; only WindowSurfaceController-created
                    // surfaces are ours, everything else skips all further work (no toArray()).
                    val args = chain.args
                    val windowSurface = args.size > 9 &&
                        "WindowSurfaceController" == args[9]
                    val result = chain.proceed()
                    if (!windowSurface) {
                        return@intercept result
                    }
                    try {
                        val metadata = args[7] as? SparseIntArray
                        val windowType = metadata?.get(2, -1) ?: -1
                        val thisObject = chain.thisObject
                        if (thisObject is SurfaceControl) {
                            windowController?.register(thisObject, windowType)
                        }
                    } catch (t: Throwable) {
                        logWindowFailure(t)
                    }
                    result
                }
            log(Log.INFO, TAG, "hooked SurfaceControl 10-arg constructor")
            return true
        }
        log(Log.WARN, TAG, "SurfaceControl 10-arg constructor not found")
        return false
    }

    private fun hookWindowState(classLoader: ClassLoader?) {
        val windowStateClass = Reflect.findClass(
            "com.android.server.wm.WindowState",
            classLoader,
        ) ?: return
        val target = Reflect.findMethod(
            windowStateClass,
            "setInitialSurfaceControlProperties",
            SurfaceControl.Builder::class.java,
        )
        val attrsField = Reflect.findField(windowStateClass, "mAttrs")
        val surfaceField = Reflect.findField(windowStateClass, "mSurfaceControl")
        if (target == null || attrsField == null || surfaceField == null) {
            log(Log.WARN, TAG, "WindowState hook prerequisites missing")
            return
        }

        hook(target)
            .setExceptionMode(ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                val result = chain.proceed()
                try {
                    val thisObject = chain.thisObject
                    val attrsObject = Reflect.get(attrsField, thisObject)
                    val surfaceObject = Reflect.get(surfaceField, thisObject)
                    if (attrsObject is WindowManager.LayoutParams &&
                        surfaceObject is SurfaceControl
                    ) {
                        windowController?.register(surfaceObject, attrsObject.type)
                    }
                } catch (t: Throwable) {
                    logWindowFailure(t)
                }
                result
            }
        log(Log.INFO, TAG, "hooked WindowState#setInitialSurfaceControlProperties")
    }

    /**
     * Boot-time windows may be created before the module finishes registering its window hook.
     * Rehydrating from `WindowManagerService.mWindowMap` once WMS is ready closes that gap.
     */
    private fun hookWindowManagerReady(classLoader: ClassLoader?) {
        val wmsClass = Reflect.findClass(
            "com.android.server.wm.WindowManagerService",
            classLoader,
        )
        val systemReady = Reflect.findMethod(wmsClass, "systemReady")
        if (systemReady == null) {
            log(Log.WARN, TAG, "WindowManagerService#systemReady not found")
            return
        }
        hook(systemReady)
            .setExceptionMode(ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                val result = chain.proceed()
                try {
                    windowController?.rehydrateExistingWindows()
                } catch (t: Throwable) {
                    logWindowFailure(t)
                }
                result
            }
        log(Log.INFO, TAG, "hooked WindowManagerService#systemReady")
    }

    private fun logWindowFailure(t: Throwable) {
        if (windowFailureLogged.compareAndSet(false, true)) {
            log(Log.ERROR, TAG, "window registration failed", t)
        }
    }

    companion object {
        private const val TAG = "PureShot"
    }
}

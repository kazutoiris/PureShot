package io.kazutoiris.pure.shot;

import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.SparseIntArray;
import android.view.SurfaceControl;
import android.view.WindowManager;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

import io.kazutoiris.pure.shot.hook.Reflect;

/**
 * libxposed API 102 entry point.
 *
 * <p>The module is scoped to {@code system} and only initializes inside system_server. Hooks are
 * installed from {@link #onSystemServerStarting} and never throw into the system process.
 */
public class XposedModule extends io.github.libxposed.api.XposedModule {

	private static final String TAG = "PureShot";

	private final AtomicBoolean windowFailureLogged = new AtomicBoolean();
	private final Handler handler = new Handler(Looper.getMainLooper());
	private volatile boolean initialized;
	private volatile Method setSkipScreenshot;

	@Override
	public void onModuleLoaded(ModuleLoadedParam param) {
		log(Log.INFO, TAG, "loaded in " + param.getProcessName()
				+ " (systemServer=" + param.isSystemServer() + ")"
				+ ", API " + getApiVersion()
				+ ", framework " + getFrameworkName() + " " + getFrameworkVersion()
				+ ", properties=0x" + Long.toHexString(getFrameworkProperties())
				+ ", classLoader=" + getClass().getClassLoader()
				+ ", SDK=" + Build.VERSION.SDK_INT);
	}

	@Override
	public void onSystemServerStarting(SystemServerStartingParam param) {
		initializeSystemServer(param.getClassLoader());
	}

	private synchronized void initializeSystemServer(ClassLoader classLoader) {
		if (initialized) {
			log(Log.WARN, TAG, "system_server hooks already initialized");
			return;
		}
		initialized = true;

		log(Log.INFO, TAG, "initializing system_server hooks, SDK=" + Build.VERSION.SDK_INT);
		try {
			Class<?> transactionClass = Reflect.findClass(
					"android.view.SurfaceControl$Transaction", classLoader);
			setSkipScreenshot = Reflect.findMethod(transactionClass, "setSkipScreenshot",
					SurfaceControl.class, boolean.class);
			if (setSkipScreenshot == null) {
				log(Log.ERROR, TAG, "SurfaceControl.Transaction#setSkipScreenshot unavailable");
				return;
			}

			if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.BAKLAVA) {
				boolean hooked = hookSurfaceControlConstructor(classLoader);
				if (!hooked && Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
					// API 35-36 fallback when the private constructor path disappears.
					hookWindowState(classLoader);
				}
			} else {
				// API 37+ (use_client_surface): the client owns its buffer surface, so mark the
				// server-owned WindowState container surface instead.
				hookWindowState(classLoader);
			}
		} catch (Throwable t) {
			log(Log.ERROR, TAG, "failed to install system_server hooks", t);
		}
	}

	private boolean hookSurfaceControlConstructor(ClassLoader classLoader) {
		Class<?> surfaceControlClass = Reflect.findClass("android.view.SurfaceControl", classLoader);
		if (surfaceControlClass == null) {
			return false;
		}
		for (Constructor<?> constructor : surfaceControlClass.getDeclaredConstructors()) {
			if (constructor.getParameterCount() != 10) {
				continue;
			}
			hook(constructor)
					.setExceptionMode(ExceptionMode.PROTECTIVE)
					.intercept(chain -> {
						Object[] args = chain.getArgs().toArray();
						Object result = chain.proceed(args);
						try {
							String callsite = args[9] instanceof String ? (String) args[9] : null;
							if (Objects.equals(callsite, "WindowSurfaceController")) {
								SparseIntArray metadata = args[7] instanceof SparseIntArray
										? (SparseIntArray) args[7] : null;
								int windowType = metadata != null ? metadata.get(2, -1) : -1;
								Object thisObject = chain.getThisObject();
								if (thisObject instanceof SurfaceControl
										&& isSystemWindow(windowType)) {
									requestSkipScreenshot((SurfaceControl) thisObject);
								}
							}
						} catch (Throwable t) {
							logWindowFailure(t);
						}
						return result;
					});
			log(Log.INFO, TAG, "hooked SurfaceControl 10-arg constructor");
			return true;
		}
		log(Log.WARN, TAG, "SurfaceControl 10-arg constructor not found");
		return false;
	}

	private void hookWindowState(ClassLoader classLoader) {
		Class<?> windowStateClass = Reflect.findClass("com.android.server.wm.WindowState", classLoader);
		if (windowStateClass == null) {
			return;
		}
		Method target = Reflect.findMethod(windowStateClass, "setInitialSurfaceControlProperties",
				SurfaceControl.Builder.class);
		Field attrsField = Reflect.findField(windowStateClass, "mAttrs");
		Field surfaceField = Reflect.findField(windowStateClass, "mSurfaceControl");
		if (target == null || attrsField == null || surfaceField == null) {
			log(Log.WARN, TAG, "WindowState hook prerequisites missing");
			return;
		}

		hook(target)
				.setExceptionMode(ExceptionMode.PROTECTIVE)
				.intercept(chain -> {
					Object result = chain.proceed();
					try {
						Object thisObject = chain.getThisObject();
						Object attrsObject = Reflect.get(attrsField, thisObject);
						if (attrsObject instanceof WindowManager.LayoutParams) {
							int windowType = ((WindowManager.LayoutParams) attrsObject).type;
							if (isSystemWindow(windowType)) {
								Object surfaceObject = Reflect.get(surfaceField, thisObject);
								if (surfaceObject instanceof SurfaceControl) {
									requestSkipScreenshot((SurfaceControl) surfaceObject);
								}
							}
						}
					} catch (Throwable t) {
						logWindowFailure(t);
					}
					return result;
				});
		log(Log.INFO, TAG, "hooked WindowState#setInitialSurfaceControlProperties");
	}

	private static boolean isSystemWindow(int windowType) {
		return windowType >= WindowManager.LayoutParams.FIRST_SYSTEM_WINDOW
				&& windowType != WindowManager.LayoutParams.TYPE_WALLPAPER;
	}

	private void requestSkipScreenshot(SurfaceControl surface) {
		Method setter = setSkipScreenshot;
		if (setter == null) {
			return;
		}
		// SurfaceFlinger calls are posted to the system_server main looper and never run while
		// WindowManager holds its lock during surface creation.
		handler.post(() -> applySkipScreenshot(surface, setter));
	}

	private void applySkipScreenshot(SurfaceControl surface, Method setter) {
		SurfaceControl.Transaction transaction = null;
		try {
			transaction = new SurfaceControl.Transaction();
			setter.invoke(transaction, surface, true);
			transaction.apply();
		} catch (Throwable t) {
			logWindowFailure(t);
		} finally {
			if (transaction != null) {
				try {
					transaction.close();
				} catch (Throwable ignored) {
					// Nothing useful to do here.
				}
			}
		}
	}

	private void logWindowFailure(Throwable t) {
		if (windowFailureLogged.compareAndSet(false, true)) {
			log(Log.ERROR, TAG, "failed to apply SKIP_SCREENSHOT", t);
		}
	}
}

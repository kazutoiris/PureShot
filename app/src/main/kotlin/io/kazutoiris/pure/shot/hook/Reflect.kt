package io.kazutoiris.pure.shot.hook

import android.util.Log
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap

/**
 * Small reflection helper for system_server internals.
 *
 * Lookups are tolerant by design: a missing class/member is logged once and returns `null` so a
 * single Android version change cannot take down system_server.
 */
object Reflect {

    private const val TAG = "PureShot"
    private val LOGGED_FAILURES: MutableSet<String> = ConcurrentHashMap.newKeySet()

    @JvmStatic
    fun findClass(name: String, classLoader: ClassLoader?): Class<*>? {
        return try {
            Class.forName(name, false, classLoader)
        } catch (t: Throwable) {
            logOnce("class $name", t)
            null
        }
    }

    @JvmStatic
    fun findMethod(clazz: Class<*>?, name: String, vararg parameterTypes: Class<*>): Method? {
        if (clazz == null) {
            return null
        }
        var current: Class<*>? = clazz
        while (current != null) {
            try {
                val method = current.getDeclaredMethod(name, *parameterTypes)
                method.isAccessible = true
                return method
            } catch (ignored: NoSuchMethodException) {
                // Try the superclass.
            } catch (t: Throwable) {
                logOnce("method ${clazz.name}#$name", t)
                return null
            }
            current = current.superclass
        }
        logOnce("method ${clazz.name}#$name", null)
        return null
    }

    @JvmStatic
    fun findField(clazz: Class<*>?, name: String): Field? {
        if (clazz == null) {
            return null
        }
        var current: Class<*>? = clazz
        while (current != null) {
            try {
                val field = current.getDeclaredField(name)
                field.isAccessible = true
                return field
            } catch (ignored: NoSuchFieldException) {
                // Try the superclass.
            } catch (t: Throwable) {
                logOnce("field ${clazz.name}#$name", t)
                return null
            }
            current = current.superclass
        }
        logOnce("field ${clazz.name}#$name", null)
        return null
    }

    @JvmStatic
    fun get(field: Field?, target: Any?): Any? {
        if (field == null || target == null) {
            return null
        }
        return try {
            field.get(target)
        } catch (t: Throwable) {
            logOnce("get $field", t)
            null
        }
    }

    @JvmStatic
    fun call(method: Method?, target: Any?, vararg args: Any?): Any? {
        if (method == null) {
            return null
        }
        return try {
            method.invoke(target, *args)
        } catch (t: Throwable) {
            logOnce("call $method", t)
            null
        }
    }

    private fun logOnce(operation: String, t: Throwable?) {
        if (!LOGGED_FAILURES.add(operation)) {
            return
        }
        if (t == null) {
            Log.w(TAG, "reflection unavailable: $operation")
        } else {
            Log.w(TAG, "reflection failed: $operation", t)
        }
    }
}

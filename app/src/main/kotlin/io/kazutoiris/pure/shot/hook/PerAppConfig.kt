package io.kazutoiris.pure.shot.hook

import org.json.JSONException
import org.json.JSONObject
import java.util.Collections
import java.util.LinkedHashMap
import java.util.TreeMap

/**
 * Immutable, versioned per-application configuration.
 *
 * The wire format only stores explicit overrides:
 *
 * ```
 * {
 *   "version": 1,
 *   "apps": {
 *     "com.example.app": {
 *       "master": "off",
 *       "features": { "status_bar": true }
 *     }
 *   }
 * }
 * ```
 *
 * Decoding is intentionally tolerant: unknown feature keys, illegal value types and broken
 * entries are skipped with a warning instead of failing the whole configuration. A payload from a
 * future format version is ignored entirely. Neither method ever throws.
 */
class PerAppConfig(apps: Map<String, AppPolicy>? = null) {

    val apps: Map<String, AppPolicy> = run {
        val sorted = TreeMap<String, AppPolicy>()
        if (apps != null) {
            for ((packageName, policy) in apps) {
                if (packageName.isNotEmpty() && !policy.isEmpty()) {
                    sorted[packageName] = policy
                }
            }
        }
        Collections.unmodifiableMap(sorted)
    }

    operator fun get(packageName: String?): AppPolicy? {
        return if (packageName != null) apps[packageName] else null
    }

    fun isEmpty(): Boolean = apps.isEmpty()

    fun withPolicy(packageName: String?, policy: AppPolicy?): PerAppConfig {
        if (packageName.isNullOrEmpty()) {
            return this
        }
        if (policy == null || policy.isEmpty()) {
            return without(packageName)
        }
        val copy = LinkedHashMap(apps)
        copy[packageName] = policy
        return PerAppConfig(copy)
    }

    fun without(packageName: String?): PerAppConfig {
        if (packageName == null || !apps.containsKey(packageName)) {
            return this
        }
        val copy = LinkedHashMap(apps)
        copy.remove(packageName)
        return PerAppConfig(copy)
    }

    /**
     * Serializes only non-inherited values. Never throws; a failure returns the empty payload.
     */
    fun encode(): String {
        return try {
            val root = JSONObject()
            root.put(KEY_VERSION, VERSION)
            val appsObject = JSONObject()
            for ((packageName, policy) in apps) {
                if (policy.isEmpty()) {
                    continue
                }
                val appObject = JSONObject()
                if (policy.master != Override.INHERIT) {
                    appObject.put(KEY_MASTER, policy.master.key)
                }
                if (policy.features.isNotEmpty()) {
                    val featuresObject = JSONObject()
                    for (feature in Feature.configurable()) {
                        val value = policy.getFeatureOverride(feature)
                        if (value != null) {
                            featuresObject.put(feature.key, value)
                        }
                    }
                    appObject.put(KEY_FEATURES, featuresObject)
                }
                appsObject.put(packageName, appObject)
            }
            root.put(KEY_APPS, appsObject)
            root.toString()
        } catch (e: JSONException) {
            EMPTY_JSON
        }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) {
            return true
        }
        if (other !is PerAppConfig) {
            return false
        }
        return apps == other.apps
    }

    override fun hashCode(): Int = apps.hashCode()

    override fun toString(): String = "PerAppConfig{apps=$apps}"

    companion object {
        const val VERSION = 1

        /** Guard against absurd payloads arriving through RemotePreferences. */
        const val MAX_JSON_LENGTH = 512 * 1024

        private const val EMPTY_JSON = "{\"version\":1,\"apps\":{}}"
        private const val KEY_VERSION = "version"
        private const val KEY_APPS = "apps"
        private const val KEY_MASTER = "master"
        private const val KEY_FEATURES = "features"
        private const val MAX_PACKAGE_NAME_LENGTH = 255

        @JvmField
        val EMPTY: PerAppConfig = PerAppConfig(emptyMap())

        /**
         * @param warning receives one message per ignored or malformed entry; may be `null`.
         */
        fun decode(json: String?, warning: ((String) -> Unit)? = null): PerAppConfig {
            if (json.isNullOrEmpty()) {
                return EMPTY
            }
            if (json.length > MAX_JSON_LENGTH) {
                warn(warning, "per_app_config exceeds $MAX_JSON_LENGTH characters")
                return EMPTY
            }
            return try {
                val root = JSONObject(json)

                val rawVersion = root.opt(KEY_VERSION)
                if (rawVersion != null && rawVersion !== JSONObject.NULL) {
                    if (rawVersion !is Number) {
                        warn(warning, "per_app_config has a non-numeric version")
                        return EMPTY
                    }
                    val version = rawVersion.toInt()
                    if (version < 1 || version > VERSION) {
                        warn(warning, "per_app_config version $version is not supported")
                        return EMPTY
                    }
                }

                val appsObject = root.optJSONObject(KEY_APPS) ?: return EMPTY

                val parsed = LinkedHashMap<String, AppPolicy>()
                val packageNames = appsObject.keys()
                while (packageNames.hasNext()) {
                    val packageName = packageNames.next()
                    if (packageName.isEmpty() || packageName.length > MAX_PACKAGE_NAME_LENGTH) {
                        warn(warning, "per_app_config has an invalid package name")
                        continue
                    }
                    val appObject = appsObject.optJSONObject(packageName)
                    if (appObject == null) {
                        warn(warning, "per_app_config entry for $packageName is not an object")
                        continue
                    }
                    val policy = decodePolicy(packageName, appObject, warning)
                    if (!policy.isEmpty()) {
                        parsed[packageName] = policy
                    }
                }
                PerAppConfig(parsed)
            } catch (t: Throwable) {
                warn(warning, "per_app_config is not valid JSON: $t")
                EMPTY
            }
        }

        private fun decodePolicy(
            packageName: String,
            appObject: JSONObject,
            warning: ((String) -> Unit)?,
        ): AppPolicy {
            var master = Override.INHERIT
            val rawMaster = appObject.opt(KEY_MASTER)
            if (rawMaster != null && rawMaster !== JSONObject.NULL) {
                if (rawMaster is String) {
                    val parsed = Override.fromKey(rawMaster)
                    if (parsed == null) {
                        warn(warning, "per_app_config has unknown master \"$rawMaster\" for $packageName")
                    } else {
                        master = parsed
                    }
                } else {
                    warn(warning, "per_app_config has a non-string master for $packageName")
                }
            }

            val features = LinkedHashMap<Feature, Boolean>()
            val featuresObject = appObject.optJSONObject(KEY_FEATURES)
            if (featuresObject != null) {
                val featureKeys = featuresObject.keys()
                while (featureKeys.hasNext()) {
                    val featureKey = featureKeys.next()
                    val feature = Feature.fromKey(featureKey)
                    if (feature == null || feature == Feature.NONE) {
                        warn(warning, "per_app_config has unknown feature \"$featureKey\" for $packageName")
                        continue
                    }
                    val rawValue = featuresObject.opt(featureKey)
                    if (rawValue is Boolean) {
                        features[feature] = rawValue
                    } else {
                        warn(
                            warning,
                            "per_app_config has a non-boolean value for $featureKey in $packageName",
                        )
                    }
                }
            }
            return AppPolicy(master, features)
        }

        private fun warn(warning: ((String) -> Unit)?, message: String) {
            warning?.invoke(message)
        }
    }
}

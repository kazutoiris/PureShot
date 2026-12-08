package io.kazutoiris.pure.shot.hook

/**
 * Pure per-app policy evaluation. No Android dependencies, so the full truth table is unit tested
 * on the JVM and the same code runs inside system_server.
 *
 * ```
 * effective(feature, packageName):
 *   1. unknown/NONE feature       -> false
 *   2. !moduleEnabled             -> false
 *   3. no app policy              -> global feature
 *   4. app.master == OFF          -> false
 *   5. app feature override       -> override value
 *   6. otherwise                  -> global feature
 * ```
 */
object PolicyResolver {

    /** Global switch state needed to resolve a feature for one package. */
    interface Globals {
        fun isModuleEnabled(): Boolean
        fun isFeatureEnabled(feature: Feature?): Boolean
    }

    fun isEnabled(
        globals: Globals?,
        perApp: Map<String, AppPolicy>?,
        feature: Feature?,
        packageName: String?,
    ): Boolean {
        if (feature == null || feature == Feature.NONE) {
            return false
        }
        if (globals == null || !globals.isModuleEnabled()) {
            return false
        }

        val policy = if (perApp != null && packageName != null) perApp[packageName] else null
        if (policy == null) {
            return globals.isFeatureEnabled(feature)
        }
        if (policy.master == Override.OFF) {
            return false
        }
        val override = policy.getFeatureOverride(feature)
        if (override != null) {
            return override
        }
        return globals.isFeatureEnabled(feature)
    }
}

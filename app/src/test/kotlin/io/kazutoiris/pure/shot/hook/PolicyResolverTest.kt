package io.kazutoiris.pure.shot.hook

import io.kazutoiris.pure.shot.hook.PolicyResolver.Globals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PolicyResolverTest {

    private val app = "com.example.app"
    private val otherApp = "com.example.other"
    private val systemUi = "com.android.systemui"

    @Test
    fun globalModuleSwitchAlwaysWins() {
        val globals = globals(false, true)
        assertFalse(
            PolicyResolver.isEnabled(
                globals,
                emptyMap(),
                Feature.STATUS_BAR,
                app,
            ),
        )
        // Even an explicit per-app override cannot bypass the hard master switch.
        assertFalse(
            PolicyResolver.isEnabled(
                globals,
                apps(policy(Override.ON, Feature.STATUS_BAR, true)),
                Feature.STATUS_BAR,
                app,
            ),
        )
    }

    @Test
    fun unconfiguredAppInheritsGlobalFeature() {
        assertTrue(
            PolicyResolver.isEnabled(
                globals(true, true),
                emptyMap(),
                Feature.STATUS_BAR,
                app,
            ),
        )
        assertFalse(
            PolicyResolver.isEnabled(
                globals(true, false),
                emptyMap(),
                Feature.STATUS_BAR,
                app,
            ),
        )
    }

    @Test
    fun unknownPackageInheritsGlobalFeature() {
        val perApp = apps(policy(Override.OFF, null, null))
        assertTrue(
            PolicyResolver.isEnabled(
                globals(true, true),
                perApp,
                Feature.STATUS_BAR,
                otherApp,
            ),
        )
    }

    @Test
    fun nullPackageInheritsGlobalFeature() {
        assertTrue(
            PolicyResolver.isEnabled(
                globals(true, true),
                emptyMap(),
                Feature.NAVIGATION_BAR,
                null,
            ),
        )
    }

    @Test
    fun appMasterOffDisablesEveryFeature() {
        val perApp = apps(policy(Override.OFF, Feature.STATUS_BAR, true))
        assertFalse(
            PolicyResolver.isEnabled(
                globals(true, true),
                perApp,
                Feature.STATUS_BAR,
                app,
            ),
        )
        assertFalse(
            PolicyResolver.isEnabled(
                globals(true, true),
                perApp,
                Feature.NAVIGATION_BAR,
                app,
            ),
        )
    }

    @Test
    fun appMasterOnDoesNotForceFeaturesOn() {
        val perApp = apps(policy(Override.ON, null, null))
        assertTrue(
            PolicyResolver.isEnabled(
                globals(true, true),
                perApp,
                Feature.STATUS_BAR,
                app,
            ),
        )
        assertFalse(
            PolicyResolver.isEnabled(
                globals(true, false),
                perApp,
                Feature.STATUS_BAR,
                app,
            ),
        )
    }

    @Test
    fun featureOverrideCanTurnGlobalOffIntoOn() {
        val perApp = apps(policy(Override.INHERIT, Feature.NAVIGATION_BAR, true))
        assertTrue(
            PolicyResolver.isEnabled(
                globals(true, false),
                perApp,
                Feature.NAVIGATION_BAR,
                app,
            ),
        )
    }

    @Test
    fun featureOverrideCanTurnGlobalOnIntoOff() {
        val perApp = apps(policy(Override.INHERIT, Feature.NAVIGATION_BAR, false))
        assertFalse(
            PolicyResolver.isEnabled(
                globals(true, true),
                perApp,
                Feature.NAVIGATION_BAR,
                app,
            ),
        )
        // Other features keep following the global switch.
        assertTrue(
            PolicyResolver.isEnabled(
                globals(true, true),
                perApp,
                Feature.STATUS_BAR,
                app,
            ),
        )
    }

    @Test
    fun featureOverrideIsStillBlockedByAppMasterOff() {
        val policy = AppPolicy(
            Override.OFF,
            features(Feature.NAVIGATION_BAR to true),
        )
        assertFalse(
            PolicyResolver.isEnabled(
                globals(true, true),
                apps(policy),
                Feature.NAVIGATION_BAR,
                app,
            ),
        )
    }

    @Test
    fun systemUiFallbackUsesGlobalWhenUnconfigured() {
        assertTrue(
            PolicyResolver.isEnabled(
                globals(true, true),
                emptyMap(),
                Feature.STATUS_BAR,
                systemUi,
            ),
        )
        assertFalse(
            PolicyResolver.isEnabled(
                globals(true, false),
                emptyMap(),
                Feature.STATUS_BAR,
                systemUi,
            ),
        )
    }

    @Test
    fun systemUiFallbackUsesItsOwnAppPolicy() {
        val perApp = linkedMapOf(systemUi to policy(Override.OFF, null, null))
        assertFalse(
            PolicyResolver.isEnabled(
                globals(true, true),
                perApp,
                Feature.STATUS_BAR,
                systemUi,
            ),
        )
    }

    @Test
    fun noneFeatureIsAlwaysDisabled() {
        assertFalse(
            PolicyResolver.isEnabled(
                globals(true, true),
                apps(policy(Override.ON, Feature.STATUS_BAR, true)),
                Feature.NONE,
                app,
            ),
        )
    }

    @Test
    fun nullFeatureIsAlwaysDisabled() {
        assertFalse(
            PolicyResolver.isEnabled(
                globals(true, true),
                emptyMap(),
                null,
                app,
            ),
        )
    }

    private fun globals(moduleEnabled: Boolean, featureEnabled: Boolean): Globals {
        return object : Globals {
            override fun isModuleEnabled(): Boolean = moduleEnabled

            override fun isFeatureEnabled(feature: Feature?): Boolean = featureEnabled
        }
    }

    private fun apps(policy: AppPolicy): Map<String, AppPolicy> {
        return linkedMapOf(app to policy)
    }

    private fun policy(master: Override, feature: Feature?, value: Boolean?): AppPolicy {
        return AppPolicy(
            master,
            if (feature != null) features(feature to value!!) else emptyMap(),
        )
    }

    private fun features(vararg pairs: Pair<Feature, Boolean>): Map<Feature, Boolean> {
        return linkedMapOf(*pairs)
    }
}

package io.kazutoiris.pure.shot.hook

import androidx.compose.runtime.Immutable
import java.util.Collections
import java.util.EnumMap
import java.util.Objects

/**
 * Immutable configuration for a single application.
 *
 * [master] controls whether the app participates at all. An [Override.ON] master does not force
 * features on: it only lifts an application-level disable. Feature values override the global
 * switch in both directions when present.
 */
@Immutable
class AppPolicy(
    master: Override? = null,
    features: Map<Feature, Boolean?>? = null,
) {
    val master: Override = master ?: Override.INHERIT

    val features: Map<Feature, Boolean> = run {
        val copy = EnumMap<Feature, Boolean>(Feature::class.java)
        if (features != null) {
            for ((feature, value) in features) {
                if (feature != Feature.NONE && value != null) {
                    copy[feature] = value
                }
            }
        }
        Collections.unmodifiableMap(copy)
    }

    /** Returns the explicit override, or `null` when the app inherits the global value. */
    fun getFeatureOverride(feature: Feature?): Boolean? {
        return if (feature != null) features[feature] else null
    }

    fun withMaster(newMaster: Override?): AppPolicy {
        val normalized = newMaster ?: Override.INHERIT
        if (normalized == master) {
            return this
        }
        return AppPolicy(normalized, features)
    }

    /** Pass `null` to remove the override and inherit the global value again. */
    fun withFeature(feature: Feature?, value: Boolean?): AppPolicy {
        if (feature == null || feature == Feature.NONE) {
            return this
        }
        if (features[feature] == value) {
            return this
        }
        val copy = EnumMap<Feature, Boolean>(Feature::class.java)
        copy.putAll(features)
        if (value == null) {
            copy.remove(feature)
        } else {
            copy[feature] = value
        }
        return AppPolicy(master, copy)
    }

    fun isEmpty(): Boolean {
        return master == Override.INHERIT && features.isEmpty()
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) {
            return true
        }
        if (other !is AppPolicy) {
            return false
        }
        return master == other.master && features == other.features
    }

    override fun hashCode(): Int {
        return Objects.hash(master, features)
    }

    override fun toString(): String {
        return "AppPolicy{master=$master, features=$features}"
    }

    companion object {
        @JvmField
        val DEFAULT: AppPolicy = AppPolicy(Override.INHERIT, emptyMap())
    }
}

package io.kazutoiris.pure.shot.hook

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.EnumMap

class PerAppConfigCodecTest {

    private val app = "com.example.app"

    @Test
    fun emptyConfigRoundTrips() {
        val decoded = PerAppConfig.decode(PerAppConfig.EMPTY.encode())
        assertTrue(decoded.isEmpty())
        assertEquals(PerAppConfig.EMPTY, decoded)
    }

    @Test
    fun roundTripKeepsExplicitOverrides() {
        val policy = AppPolicy(
            Override.OFF,
            features(
                Feature.STATUS_BAR to true,
                Feature.TOAST to false,
            ),
        )
        val config = PerAppConfig.EMPTY.withPolicy(app, policy)

        val decoded = PerAppConfig.decode(config.encode())

        assertEquals(policy, decoded[app])
        assertEquals(1, decoded.apps.size)
    }

    @Test
    fun encodeOmitsInheritValuesAndEmptyApps() {
        val inherited = AppPolicy(
            Override.INHERIT,
            features(Feature.STATUS_BAR to true),
        )
        val config = PerAppConfig.EMPTY
            .withPolicy("com.example.inherit", inherited)
            .withPolicy("com.example.empty", AppPolicy.DEFAULT)

        val root = JSONObject(config.encode())
        val apps = root.getJSONObject("apps")

        assertEquals(1, apps.length())
        val encoded = apps.getJSONObject("com.example.inherit")
        assertFalse(encoded.has("master"))
        assertTrue(encoded.getJSONObject("features").getBoolean("status_bar"))
    }

    @Test
    fun encodeUsesStableFeatureKeys() {
        val policy = AppPolicy(
            Override.INHERIT,
            features(Feature.NAVIGATION_BAR to false),
        )
        val json = PerAppConfig.EMPTY.withPolicy(app, policy).encode()

        assertTrue(json.contains("\"navigation_bar\""))
        assertFalse(json.contains("NAVIGATION_BAR"))
    }

    @Test
    fun decodeIgnoresUnknownFeatureKeys() {
        val json = "{\"version\":1,\"apps\":{\"$app\":{\"features\":{" +
            "\"status_bar\":true,\"made_up\":true}}}}"

        val decoded = PerAppConfig.decode(json)

        assertEquals(true, decoded[app]!!.getFeatureOverride(Feature.STATUS_BAR))
        assertEquals(1, decoded[app]!!.features.size)
    }

    @Test
    fun decodeIgnoresUnknownMasterValues() {
        val json = "{\"version\":1,\"apps\":{\"$app\":{" +
            "\"master\":\"sometimes\",\"features\":{\"toast\":false}}}}"

        val decoded = PerAppConfig.decode(json)

        assertEquals(Override.INHERIT, decoded[app]!!.master)
        assertEquals(false, decoded[app]!!.getFeatureOverride(Feature.TOAST))
    }

    @Test
    fun decodeIgnoresNonBooleanFeatureValues() {
        val json = "{\"version\":1,\"apps\":{\"$app\":{\"features\":{" +
            "\"toast\":\"yes\",\"overlay\":1,\"other\":true}}}}"

        val decoded = PerAppConfig.decode(json)

        assertNull(decoded[app]!!.getFeatureOverride(Feature.TOAST))
        assertNull(decoded[app]!!.getFeatureOverride(Feature.OVERLAY))
        assertEquals(true, decoded[app]!!.getFeatureOverride(Feature.OTHER))
    }

    @Test
    fun invalidJsonReturnsEmpty() {
        assertTrue(PerAppConfig.decode("{not json").isEmpty())
        assertTrue(PerAppConfig.decode("null").isEmpty())
        assertTrue(PerAppConfig.decode("[]").isEmpty())
    }

    @Test
    fun futureVersionIsRejected() {
        assertTrue(
            PerAppConfig.decode(
                "{\"version\":2,\"apps\":{\"$app\":{\"master\":\"off\"}}}",
            ).isEmpty(),
        )
    }

    @Test
    fun missingVersionIsAccepted() {
        val decoded = PerAppConfig.decode(
            "{\"apps\":{\"$app\":{\"master\":\"off\"}}}",
        )
        assertEquals(Override.OFF, decoded[app]!!.master)
    }

    @Test
    fun oversizedPayloadIsRejected() {
        val oversized = CharArray(PerAppConfig.MAX_JSON_LENGTH + 1) { 'x' }.concatToString()

        assertTrue(PerAppConfig.decode(oversized).isEmpty())
    }

    @Test
    fun brokenAppEntriesAreSkipped() {
        val json = "{\"version\":1,\"apps\":{" +
            "\"com.example.bad\":42," +
            "\"com.example.good\":{\"master\":\"on\"}}}"

        val decoded = PerAppConfig.decode(json)

        assertEquals(1, decoded.apps.size)
        assertEquals(Override.ON, decoded["com.example.good"]!!.master)
    }

    @Test
    fun unknownTopLevelKeysAreIgnored() {
        val decoded = PerAppConfig.decode(
            "{\"version\":1,\"extra\":true,\"apps\":{}}",
        )
        assertTrue(decoded.isEmpty())
    }

    @Test
    fun warningsAreReportedForIgnoredEntries() {
        val warnings = ArrayList<String>()
        PerAppConfig.decode(
            "{\"version\":1,\"apps\":{\"$app\":{" +
                "\"features\":{\"made_up\":true,\"toast\":\"yes\"}}}}",
        ) { message -> warnings.add(message) }

        assertEquals(2, warnings.size)
        assertTrue(warnings.any { it.contains("made_up") })
        assertTrue(warnings.any { it.contains("toast") })
    }

    @Test
    fun allFeaturesSurviveRoundTrip() {
        val overrides = EnumMap<Feature, Boolean>(Feature::class.java)
        for (feature in Feature.configurable()) {
            overrides[feature] = feature.ordinal % 2 == 0
        }
        val policy = AppPolicy(Override.ON, overrides)

        val decoded = PerAppConfig.decode(
            PerAppConfig.EMPTY.withPolicy(app, policy).encode(),
        )

        assertEquals(policy, decoded[app])
        assertEquals(Feature.configurable().size, decoded[app]!!.features.size)
    }

    @Test
    fun malformedPolicyCanBeClearedFromConfig() {
        val config = PerAppConfig(
            mapOf(app to AppPolicy(Override.OFF, emptyMap())),
        )

        assertTrue(config.without(app).isEmpty())
        assertTrue(config.withPolicy(app, AppPolicy.DEFAULT).isEmpty())
    }

    private fun features(vararg pairs: Pair<Feature, Boolean>): Map<Feature, Boolean> {
        return linkedMapOf(*pairs)
    }
}

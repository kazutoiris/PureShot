package io.kazutoiris.pure.shot.hook

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class WindowTypeFeatureMapperTest {

    @Test
    fun mapsStatusBarTypes() {
        assertFeature(Feature.STATUS_BAR, 2000, 2014, 2017, 2040, 2041)
    }

    @Test
    fun mapsNavigationBarTypes() {
        assertFeature(Feature.NAVIGATION_BAR, 2019, 2024)
    }

    @Test
    fun mapsInputMethodTypes() {
        assertFeature(Feature.INPUT_METHOD, 2011, 2012)
    }

    @Test
    fun mapsToastType() {
        assertFeature(Feature.TOAST, 2005)
    }

    @Test
    fun mapsOverlayTypes() {
        assertFeature(
            Feature.OVERLAY,
            2002, 2003, 2006, 2007, 2008, 2010, 2015, 2026, 2032, 2038,
        )
    }

    @Test
    fun mapsRemainingSystemTypesToOther() {
        assertFeature(
            Feature.OTHER,
            2016, 2018, 2020, 2021, 2022, 2027, 2030, 2036, 2037, 2999,
        )
    }

    @Test
    fun neverMapsApplicationWindows() {
        assertFeature(Feature.NONE, -1, 0, 1, 1000, 1999)
    }

    @Test
    fun neverMapsWallpaper() {
        assertFeature(Feature.NONE, 2013)
    }

    @Test
    fun everySystemWindowTypeIsCovered() {
        for (windowType in 2000..2400) {
            val feature = WindowTypeFeatureMapper.map(windowType)
            if (windowType == 2013) {
                assertEquals(Feature.NONE, feature)
            } else {
                assertNotEquals(
                    "windowType $windowType must not be NONE",
                    Feature.NONE,
                    feature,
                )
            }
        }
    }

    private fun assertFeature(expected: Feature, vararg windowTypes: Int) {
        for (windowType in windowTypes) {
            assertEquals(
                "windowType $windowType",
                expected,
                WindowTypeFeatureMapper.map(windowType),
            )
        }
    }
}

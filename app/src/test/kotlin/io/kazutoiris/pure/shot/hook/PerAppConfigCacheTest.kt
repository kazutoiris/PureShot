package io.kazutoiris.pure.shot.hook

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class PerAppConfigCacheTest {

    private val app = "com.example.app"
    private val offJson = "{\"version\":1,\"apps\":{\"$app\":{\"master\":\"off\"}}}"
    private val onJson = "{\"version\":1,\"apps\":{\"$app\":{\"master\":\"on\"}}}"

    @Test
    fun sameJsonDecodesOnce() {
        val cache = PerAppConfigCache()

        val first = cache.decode(String(offJson.toCharArray()), { })
        val second = cache.decode(String(offJson.toCharArray()), { })

        assertSame(first, second)
        assertEquals(Override.OFF, second[app]!!.master)
    }

    @Test
    fun changedJsonIsDecodedAgain() {
        val cache = PerAppConfigCache()

        val off = cache.decode(offJson, null)
        val on = cache.decode(onJson, null)

        assertNotSame(off, on)
        assertEquals(Override.OFF, off[app]!!.master)
        assertEquals(Override.ON, on[app]!!.master)
    }

    @Test
    fun cacheHitDoesNotRepeatWarnings() {
        val cache = PerAppConfigCache()
        val json = "{\"version\":1,\"apps\":{\"$app\"" +
            ":{\"features\":{\"made_up\":true}}}}"
        val warnings = AtomicInteger()

        cache.decode(json) { warnings.incrementAndGet() }
        cache.decode(String(json.toCharArray())) { warnings.incrementAndGet() }

        assertEquals(1, warnings.get())
    }

    @Test
    fun nullAndEmptyJsonAreSafe() {
        val cache = PerAppConfigCache()

        assertSame(PerAppConfig.EMPTY, cache.decode(null, null))
        assertSame(PerAppConfig.EMPTY, cache.decode("", null))
        assertTrue(cache.decode("   ", null).isEmpty())
    }

    @Test
    fun onlyMostRecentJsonIsKept() {
        val cache = PerAppConfigCache()

        val first = cache.decode(offJson, null)
        cache.decode(onJson, null)
        val again = cache.decode(offJson, null)

        assertNotSame(first, again)
        assertEquals(Override.OFF, again[app]!!.master)
    }
}

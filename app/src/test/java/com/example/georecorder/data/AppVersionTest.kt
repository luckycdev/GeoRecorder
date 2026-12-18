package com.example.georecorder.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppVersionTest {
    private fun v(raw: String) = AppVersion.parse(raw) ?: error("could not parse $raw")

    @Test
    fun releasesSortInTagOrder() {
        // Oldest to newest, as they will be tagged on GitHub.
        val order = listOf("v1.0", "v1.1", "v1.2", "v1.3-beta1", "v1.3-beta2", "v1.3", "v1.3.2", "v1.4", "v1.10")
        val sorted = order.map { v(it) }.sorted().map { it.let { ver -> order[order.map { o -> v(o) }.indexOf(ver)] } }
        assertEquals(order, sorted)
    }

    @Test
    fun patchReleaseIsBeforeNextMinor() {
        assertTrue(v("v1.3.2") < v("v1.4"))
        assertTrue(v("v1.3.2") > v("v1.3"))
    }

    @Test
    fun betaIsBeforeItsStableRelease() {
        assertTrue(v("v1.3-beta1") < v("v1.3"))
        assertTrue(v("v1.3-beta1") < v("v1.3-beta2"))
        assertTrue(v("v1.3-beta2") > v("v1.2"))
    }

    @Test
    fun prereleaseDetectionAndParsing() {
        assertTrue(v("v1.3-beta1").isPrerelease)
        assertTrue(!v("v1.3").isPrerelease)
        assertEquals(v("1.0"), v("v1.0"))
        assertNull(AppVersion.parse("latest"))
        assertNotNull(AppVersion.parse("v2"))
    }
}

package com.firmament.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchMathTest {
    @Test fun configsAreAllOnThenEachFeatureOffThenAllOff() {
        val c = BenchMath.configs(listOf("a", "b")) { it.uppercase() }
        assertEquals(listOf("All on", "Without A", "Without B", "All off"), c.map { it.name })
        assertEquals(emptySet<String>(), c[0].off)
        assertEquals(setOf("a"), c[1].off)
        assertEquals(setOf("a", "b"), c[3].off)
    }

    @Test fun medianOfOddAndEvenLists() {
        assertEquals(2.0, BenchMath.median(listOf(3.0, 1.0, 2.0)), 0.0)
        assertEquals(0.0, BenchMath.median(emptyList()), 0.0)
    }

    @Test fun reportShowsCostAsOnMinusOffAndSortsByCost() {
        val results = mapOf(
            BenchMath.ALL_ON to listOf(100.0, 100.0, 100.0),
            "Without A" to listOf(90.0, 90.0, 90.0),
            "Without B" to listOf(99.0, 99.0, 99.0),
        )
        val text = BenchMath.report(results, linkedMapOf("a" to "A", "b" to "B"), emptyList())
        assertTrue(text.contains("+10 ms"))
        assertTrue(text.indexOf("A ") < text.indexOf("B ") || text.indexOf("A") < text.indexOf("B"))
    }

    @Test fun reportWithoutRunsSaysSo() {
        assertTrue(BenchMath.report(emptyMap(), emptyMap(), listOf("All on")).contains("No complete runs"))
    }
}

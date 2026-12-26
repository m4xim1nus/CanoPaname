package app.arbre.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IsBetterFixTest {

    private fun fix(provider: String, seconds: Double, accuracyM: Float) =
        FixQuality(provider, (seconds * 1_000_000_000L).toLong(), accuracyM)

    @Test fun `newer gps fix wins even when less accurate`() {
        assertTrue(isBetterFix(fix("gps", 100.5, 9f), current = fix("gps", 100.0, 4f)))
    }

    @Test fun `older or identical fix never wins`() {
        assertFalse(isBetterFix(fix("gps", 99.0, 1f), current = fix("gps", 100.0, 20f)))
        assertFalse(isBetterFix(fix("gps", 100.0, 4f), current = fix("gps", 100.0, 4f)))
    }

    @Test fun `imprecise network fix does not replace a fresh gps fix`() {
        assertFalse(isBetterFix(fix("network", 105.0, 80f), current = fix("gps", 100.0, 5f)))
    }

    @Test fun `network fix takes over once gps is stale or no better`() {
        assertTrue(isBetterFix(fix("network", 111.0, 80f), current = fix("gps", 100.0, 5f)))
        assertTrue(isBetterFix(fix("network", 101.0, 20f), current = fix("gps", 100.0, 30f)))
    }

    @Test fun `gps fix replaces a network fix`() {
        assertTrue(isBetterFix(fix("gps", 100.1, 40f), current = fix("network", 100.0, 20f)))
    }
}

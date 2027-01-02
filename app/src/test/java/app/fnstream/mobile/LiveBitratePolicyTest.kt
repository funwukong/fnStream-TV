package app.fnstream.mobile

import app.fnstream.mobile.core.LiveBitratePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveBitratePolicyTest {
    @Test fun adaptiveOnlyForLive() {
        assertFalse(LiveBitratePolicy.forceHighest(true))
        assertTrue(LiveBitratePolicy.forceHighest(false))
    }

    @Test fun capsAreIndependentAndConservative() {
        val device = 1920 to 1080
        assertEquals(1920 to 720, LiveBitratePolicy.resolutionCap(device, 720))
        assertEquals(device, LiveBitratePolicy.resolutionCap(device, 2160))
        assertEquals(device, LiveBitratePolicy.resolutionCap(device, 0))
        assertEquals(Int.MAX_VALUE to 720, LiveBitratePolicy.resolutionCap(null, 720))
        assertEquals(Int.MAX_VALUE to Int.MAX_VALUE, LiveBitratePolicy.resolutionCap(null, -1))
    }
}

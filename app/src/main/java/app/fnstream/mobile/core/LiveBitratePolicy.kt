package app.fnstream.mobile.core

/** Live and VOD share a device ceiling, but only live applies transient limits. */
object LiveBitratePolicy {
    fun resolutionCap(device: Pair<Int, Int>?, temporaryHeight: Int): Pair<Int, Int> {
        val width = device?.first?.takeIf { it > 0 } ?: Int.MAX_VALUE
        val height = device?.second?.takeIf { it > 0 } ?: Int.MAX_VALUE
        // Limit height without introducing an additional aspect-ratio assumption.
        return width to minOf(height, temporaryHeight.takeIf { it > 0 } ?: Int.MAX_VALUE)
    }

    fun forceHighest(live: Boolean): Boolean = !live
}

package io.github.hervad.idleframe

import io.github.hervad.idleframe.ClipRules.Warning
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipRulesTest {

    private val screen = 1080L * 2424

    private fun clip(width: Int = 1080, height: Int = 1920, fps: Double = 30.0, tenBit: Boolean = false) =
        ClipInfo("video/hevc", width, height, durationMs = 9_700, framesPerSecond = fps, tenBit = tenBit)

    @Test
    fun onlyAFlagThatTurnsThePictureCountsAsRotated() {
        for (upright in listOf(0, 360, -360, 720)) assertFalse("$upright", ClipRules.isRotated(upright))
        for (turned in listOf(90, 180, 270, -90, 450)) assertTrue("$turned", ClipRules.isRotated(turned))
    }

    @Test
    fun shortClipsAreRepeatedToAtLeastTenSeconds() {
        assertEquals(10, ClipRules.repeats(1_000))
        assertEquals(4, ClipRules.repeats(3_000))   // 12 seconds
        assertEquals(3, ClipRules.repeats(4_999))   // 15 seconds, since two repeats fall just short
        assertEquals(20, ClipRules.repeats(500))
        for (ms in listOf(1L, 333L, 1_000L, 2_500L, 4_999L)) {
            assertTrue("$ms", ClipRules.repeats(ms) * ms >= ClipRules.MIN_STORED_MS)
        }
    }

    @Test
    fun theLongestFrameIsTheLargestGapBetweenFramesInShowingOrder() {
        // Evenly spaced at 30 frames a second: every frame stays one thirtieth of a second.
        val even = LongArray(30) { it * 33_333L }
        assertEquals(33_333L, ClipRules.longestFrameUs(even, 1_000_000L - 10))
        // One frame held for two seconds in the middle.
        assertEquals(2_000_000L, ClipRules.longestFrameUs(longArrayOf(0, 100_000, 2_100_000, 2_200_000), 2_300_000))
        // Stored in decoding order, which is not showing order.
        assertEquals(40_000L, ClipRules.longestFrameUs(longArrayOf(0, 120_000, 40_000, 80_000), 160_000))
    }

    @Test
    fun theLastFrameStaysUntilThePassEnds() {
        assertEquals(1_500_000L, ClipRules.longestFrameUs(longArrayOf(0, 100_000, 200_000), 1_700_000))
        // A clip whose first frame is not at zero: the pass still ends one pass length after it.
        assertEquals(100_000L, ClipRules.longestFrameUs(longArrayOf(500_000, 600_000, 700_000), 300_000))
        // One frame: it stays for the whole pass.
        assertEquals(4_000_000L, ClipRules.longestFrameUs(longArrayOf(0), 4_000_000))
    }

    @Test
    fun noFramesMeansAnUnknownLongestFrame() {
        assertEquals(0L, ClipRules.longestFrameUs(LongArray(0), 1_000_000))
    }

    @Test
    fun clipsOfFiveSecondsOrMoreAreStoredOnce() {
        assertEquals(1, ClipRules.repeats(5_000))
        assertEquals(1, ClipRules.repeats(9_700))
        assertEquals(1, ClipRules.repeats(600_000))
    }

    @Test
    fun anUnknownLengthIsStoredOnce() {
        assertEquals(1, ClipRules.repeats(0))
        assertEquals(1, ClipRules.repeats(-1))
    }

    @Test
    fun theRecommendedClipHasNoWarnings() {
        assertEquals(emptySet<Warning>(), ClipRules.warnings(clip(), screen))
    }

    @Test
    fun eachWarningHasItsOwnCause() {
        assertEquals(setOf(Warning.TEN_BIT), ClipRules.warnings(clip(tenBit = true), screen))
        assertEquals(setOf(Warning.OVER_30_FPS), ClipRules.warnings(clip(fps = 60.0), screen))
        assertEquals(
            setOf(Warning.MORE_PIXELS_THAN_SCREEN),
            ClipRules.warnings(clip(width = 2160, height = 3840), screen)
        )
        assertEquals(
            setOf(Warning.TEN_BIT, Warning.MORE_PIXELS_THAN_SCREEN, Warning.OVER_30_FPS),
            ClipRules.warnings(clip(width = 2160, height = 3840, fps = 60.0, tenBit = true), screen)
        )
    }

    @Test
    fun framesPerSecondJustAroundThirtyDoNotWarn() {
        assertEquals(emptySet<Warning>(), ClipRules.warnings(clip(fps = 29.97), screen))
        assertEquals(emptySet<Warning>(), ClipRules.warnings(clip(fps = 30.3), screen))
        assertEquals(setOf(Warning.OVER_30_FPS), ClipRules.warnings(clip(fps = 48.0), screen))
    }

    @Test
    fun pixelCountIsComparedWhateverTheShape() {
        // Landscape full HD has fewer pixels than the screen, so no warning.
        assertEquals(emptySet<Warning>(), ClipRules.warnings(clip(width = 1920, height = 1080), screen))
        // Exactly the screen's pixels: no warning. One row more: warning.
        assertEquals(emptySet<Warning>(), ClipRules.warnings(clip(width = 1080, height = 2424), screen))
        assertEquals(
            setOf(Warning.MORE_PIXELS_THAN_SCREEN),
            ClipRules.warnings(clip(width = 1080, height = 2425), screen)
        )
    }
}

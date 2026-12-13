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

    private val black = 0xFF000000.toInt()
    private val white = 0xFFFFFFFF.toInt()

    private fun picture(pixels: Int, bright: Int, fill: Int = black, other: Int = white) =
        IntArray(pixels) { if (it < bright) other else fill }

    @Test
    fun blackPixelsAreCountedOfAHundred() {
        assertEquals(100, ClipRules.blackOf100(picture(1000, bright = 0)))
        assertEquals(99, ClipRules.blackOf100(picture(1000, bright = 10)))
        assertEquals("rounded down", 98, ClipRules.blackOf100(picture(1000, bright = 11)))
        assertEquals(50, ClipRules.blackOf100(picture(1000, bright = 500)))
        assertEquals(0, ClipRules.blackOf100(picture(1000, bright = 1000)))
        assertEquals("no picture", 0, ClipRules.blackOf100(IntArray(0)))
    }

    @Test
    fun nearlyBlackAndTransparentPixelsCountAsBlack() {
        fun all(colour: Int) = ClipRules.blackOf100(picture(1000, bright = 1000, other = colour))
        assertEquals(100, all(0xFF181818.toInt()))      // 24 of 255
        assertEquals(0, all(0xFF191919.toInt()))        // 25 of 255
        assertEquals(100, all(0x00FFFFFF))              // transparent white
        // A pure colour is not black, however dark it looks as grey; a dark one is.
        assertEquals(0, all(0xFF0000FF.toInt()))
        assertEquals(0, all(0xFF00FF00.toInt()))
        assertEquals(100, all(0xFF000018.toInt()))
    }

    /**
     * Thirty frames a second. [blackOf100] says how much of a frame is black, null that it
     * cannot be read; every frame not named is a normal picture with nothing black.
     */
    private fun trailing(frames: Int, stepUs: Long = 33_333, blackOf100: Map<Int, Int?>): Int {
        val times = LongArray(frames) { it * stepUs }
        return ClipRules.trailingBlack(times, frames * stepUs) { index ->
            if (blackOf100.containsKey(index)) blackOf100[index] else 0
        }
    }

    @Test
    fun aShortBlackEndingAfterANormalPictureIsLeftOut() {
        assertEquals(0, trailing(291, blackOf100 = emptyMap()))
        assertEquals(1, trailing(291, blackOf100 = mapOf(290 to 100)))
        assertEquals(1, trailing(291, blackOf100 = mapOf(290 to 99, 289 to 49, 0 to 98)))
        assertEquals(2, trailing(291, blackOf100 = mapOf(290 to 100, 289 to 100)))
        assertEquals(3, trailing(291, blackOf100 = mapOf(290 to 100, 289 to 100, 288 to 100)))
        assertEquals("not quite black", 0, trailing(291, blackOf100 = mapOf(290 to 98)))
    }

    @Test
    fun aLongerBlackEndingIsPartOfTheClip() {
        assertEquals(0, trailing(291, blackOf100 = mapOf(290 to 100, 289 to 100, 288 to 100, 287 to 100)))
        // Two black frames of a slow clip stay up for longer than a blink.
        assertEquals(0, trailing(20, stepUs = 125_000, blackOf100 = mapOf(19 to 100, 18 to 100)))
        assertEquals(1, trailing(20, stepUs = 125_000, blackOf100 = mapOf(19 to 100)))
        // One black frame that stays up for a second is a pause.
        assertEquals(0, trailing(6, stepUs = 1_000_000, blackOf100 = mapOf(5 to 100)))
    }

    @Test
    fun aClipThatFadesOutIsKeptWhole() {
        // As measured on a one-second fade: the frame before the black ones is mostly black.
        assertEquals(0, trailing(150, blackOf100 = mapOf(149 to 100, 148 to 100, 147 to 85, 146 to 3)))
        assertEquals(0, trailing(150, blackOf100 = mapOf(149 to 100, 148 to 50)))
        assertEquals(1, trailing(150, blackOf100 = mapOf(149 to 100, 148 to 49)))
    }

    @Test
    fun aClipThatStartsBlackAsWellIsKeptWhole() {
        assertEquals(0, trailing(291, blackOf100 = mapOf(290 to 100, 0 to 100)))
        assertEquals(0, trailing(291, blackOf100 = mapOf(290 to 100, 0 to 99)))
    }

    @Test
    fun aFrameThatCannotBeReadLeavesTheClipWhole() {
        assertEquals(0, trailing(291, blackOf100 = mapOf(290 to null)))
        assertEquals(0, trailing(291, blackOf100 = mapOf(290 to 100, 289 to null)))
        assertEquals(0, trailing(291, blackOf100 = mapOf(290 to 100, 0 to null)))
    }

    @Test
    fun atLeastTwoFramesStay() {
        assertEquals(0, trailing(2, blackOf100 = mapOf(1 to 100)))
        assertEquals(1, trailing(3, blackOf100 = mapOf(2 to 100)))
        assertEquals(0, trailing(3, blackOf100 = mapOf(2 to 100, 1 to 100)))
        assertEquals(0, trailing(0, blackOf100 = emptyMap()))
    }

    private fun us(frame: Int) = frame * 100_000L / 3

    @Test
    fun withoutReorderedFramesOnlyTheBlackFrameIsLeftOut() {
        val file = LongArray(150) { us(it) }
        assertEquals(149, ClipRules.samplesToKeep(file, cutUs = us(149), endUs = us(150)))
        assertEquals(148, ClipRules.samplesToKeep(file, cutUs = us(148), endUs = us(150)))
    }

    @Test
    fun framesStoredAfterTheBlackOneGoAsWell() {
        // The clip this was written for: 291 frames, the last one stored as the 276th,
        // followed by the fifteen frames shown just before it.
        val order = (0..274).toList() + listOf(290, 282, 278, 276, 275, 277, 280, 279, 281, 286, 284, 283, 285, 288, 287, 289)
        val file = LongArray(order.size) { us(order[it]) }
        assertEquals(291, file.size)
        assertEquals(275, ClipRules.samplesToKeep(file, cutUs = us(290), endUs = us(291)))
    }

    @Test
    fun aBlackFrameThatNothingFollowsCostsOneFrame() {
        // The last frame shown is also the last one stored.
        val order = (0..285).toList() + listOf(289, 287, 286, 288, 290)
        val file = LongArray(order.size) { us(order[it]) }
        assertEquals(290, ClipRules.samplesToKeep(file, cutUs = us(290), endUs = us(291)))
    }

    @Test
    fun aCutThatWouldLeaveAHoleIsNotMade() {
        // A frame stored after the black one is shown before a kept one.
        val order = (0..280).toList() + listOf(285, 290, 283, 284, 282, 281, 286, 287, 288, 289)
        val file = LongArray(order.size) { us(order[it]) }
        assertEquals(291, ClipRules.samplesToKeep(file, cutUs = us(290), endUs = us(291)))
    }

    @Test
    fun aCutThatCostsTooMuchIsNotMade() {
        // More than a second: the black frame is stored 40 frames before the end.
        val late = (0..250).toList() + listOf(290) + (251..289).toList()
        assertEquals(291, ClipRules.samplesToKeep(LongArray(291) { us(late[it]) }, us(290), us(291)))
        // More than a quarter of a short clip.
        val short = listOf(0, 1, 2, 3, 4, 5, 9, 6, 7, 8)
        assertEquals(10, ClipRules.samplesToKeep(LongArray(10) { us(short[it]) }, us(9), us(10)))
        // A quarter or less is fine.
        val fine = listOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 11, 9, 10)
        assertEquals(9, ClipRules.samplesToKeep(LongArray(12) { us(fine[it]) }, us(11), us(12)))
    }

    @Test
    fun nothingToLeaveOutKeepsEverything() {
        val file = LongArray(150) { us(it) }
        assertEquals(150, ClipRules.samplesToKeep(file, cutUs = us(150), endUs = us(150)))
        assertEquals("fewer than two frames would stay", 150, ClipRules.samplesToKeep(file, cutUs = us(1), endUs = us(150)))
        assertEquals(0, ClipRules.samplesToKeep(LongArray(0), cutUs = 0, endUs = 0))
        // Times before zero are times like any other.
        val early = LongArray(150) { us(it) - 66_666 }
        assertEquals(149, ClipRules.samplesToKeep(early, cutUs = us(149) - 66_666, endUs = us(150) - 66_666))
    }
}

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
    fun aVideoThatSuitsTheWallpaperIsNotConverted() {
        assertEquals(null, ClipRules.conversion(1080, 1920, 0, 30.0, false, screen))
        assertEquals(null, ClipRules.conversion(1920, 1080, 360, 29.97, false, screen))
        assertEquals(null, ClipRules.conversion(1080, 2424, 0, 24.0, false, screen))
        // Between 30 and 45 frames per second half of the frames would be too few.
        assertEquals(null, ClipRules.conversion(1080, 1920, 0, 40.0, false, screen))
    }

    @Test
    fun eachReasonAloneAsksForAConversion() {
        val turned = ClipRules.conversion(1920, 1080, 90, 30.0, false, screen)!!
        assertEquals(90, turned.degrees)
        assertEquals(1, turned.keepEvery)
        assertEquals(270, ClipRules.conversion(1920, 1080, -90, 30.0, false, screen)!!.degrees)

        val fast = ClipRules.conversion(1080, 1920, 0, 60.0, false, screen)!!
        assertEquals(0, fast.degrees)
        assertEquals(2, fast.keepEvery)

        val large = ClipRules.conversion(2160, 3840, 0, 30.0, false, screen)!!
        assertEquals(1, large.keepEvery)
        assertEquals(screen, large.maxPixels)

        val tenBit = ClipRules.conversion(1080, 1920, 0, 30.0, true, screen)!!
        assertEquals(0, tenBit.degrees)
        assertEquals(1, tenBit.keepEvery)
    }

    @Test
    fun framesAreLeftOutSoThatAtMostThirtyASecondStay() {
        assertEquals(1, ClipRules.keepEvery(24.0))
        assertEquals(1, ClipRules.keepEvery(30.0))
        assertEquals(1, ClipRules.keepEvery(44.9))
        assertEquals(2, ClipRules.keepEvery(48.0))
        assertEquals(2, ClipRules.keepEvery(50.0))
        assertEquals(2, ClipRules.keepEvery(59.94))
        assertEquals(2, ClipRules.keepEvery(60.0))
        assertEquals(3, ClipRules.keepEvery(90.0))
        assertEquals(4, ClipRules.keepEvery(120.0))
        assertEquals(8, ClipRules.keepEvery(240.0))
        for (fps in listOf(45.0, 48.0, 50.0, 59.94, 60.0, 61.0, 75.0, 90.0, 100.0, 120.0, 240.0)) {
            val left = fps / ClipRules.keepEvery(fps)
            assertTrue("$fps leaves $left", left <= 30.5 && left >= 15.0)
        }
    }

    @Test
    fun aPictureIsStoredNoLargerThanTheScreenInItsOwnShape() {
        // Small enough: its own size, rounded down to the encoder's steps.
        assertEquals(Pair(1080, 1920), ClipRules.fitSize(1080, 1920, screen, 2, 2))
        assertEquals(Pair(1072, 1920), ClipRules.fitSize(1080, 1920, screen, 16, 16))
        assertEquals(Pair(332, 250), ClipRules.fitSize(333, 251, screen, 2, 2))
        // Too large: as many pixels as the screen at most, in the same shape.
        for ((w, h) in listOf(Pair(2160, 3840), Pair(3840, 2160), Pair(1440, 2560), Pair(4000, 3000), Pair(1081, 2425))) {
            val (fw, fh) = ClipRules.fitSize(w, h, screen, 2, 2)
            assertTrue("$w x $h fits", fw.toLong() * fh <= screen)
            assertTrue("$w x $h is not made smaller than needed", fw.toLong() * fh > screen * 97 / 100)
            assertTrue("$w x $h keeps its shape", Math.abs(fw.toDouble() / fh - w.toDouble() / h) < 0.002)
            assertEquals(0, fw % 2)
            assertEquals(0, fh % 2)
        }
        assertEquals(Pair(1212, 2156), ClipRules.fitSize(2160, 3840, screen, 2, 2))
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
        assertEquals(100, ClipRules.look(picture(1000, bright = 0)).blackOf100)
        assertEquals(99, ClipRules.look(picture(1000, bright = 10)).blackOf100)
        assertEquals("rounded down", 98, ClipRules.look(picture(1000, bright = 11)).blackOf100)
        assertEquals(50, ClipRules.look(picture(1000, bright = 500)).blackOf100)
        assertEquals(0, ClipRules.look(picture(1000, bright = 1000)).blackOf100)
        assertEquals("no picture", 0, ClipRules.look(IntArray(0)).blackOf100)
        assertTrue("1 pixel in 100 may be bright", ClipRules.look(picture(1000, bright = 10)).isBlack)
        assertFalse(ClipRules.look(picture(1000, bright = 11)).isBlack)
    }

    @Test
    fun nearlyBlackAndTransparentPixelsCountAsBlack() {
        fun all(colour: Int) = ClipRules.look(picture(1000, bright = 1000, other = colour)).blackOf100
        assertEquals(100, all(0xFF181818.toInt()))      // 24 of 255
        assertEquals(0, all(0xFF191919.toInt()))        // 25 of 255
        assertEquals(100, all(0x00FFFFFF))              // transparent white
        // A pure colour is not black, however dark it looks as grey; a dark one is.
        assertEquals(0, all(0xFF0000FF.toInt()))
        assertEquals(0, all(0xFF00FF00.toInt()))
        assertEquals(100, all(0xFF000018.toInt()))
    }

    @Test
    fun brightnessIsTheAverageOfTheBrightestColour() {
        assertEquals(255, ClipRules.look(picture(1000, bright = 1000)).brightness)
        assertEquals(127, ClipRules.look(picture(1000, bright = 500)).brightness)
        assertEquals(0, ClipRules.look(picture(1000, bright = 0)).brightness)
        assertEquals(200, ClipRules.look(picture(10, bright = 10, other = 0xFF10C820.toInt())).brightness)
        assertEquals("transparent is black", 0, ClipRules.look(picture(10, bright = 10, other = 0x00FFFFFF)).brightness)
    }

    private val blackFrame = FrameLook(blackOf100 = 100, brightness = 0)
    private fun pictureFrame(brightness: Int = 120, blackOf100: Int = 0) = FrameLook(blackOf100, brightness)

    /**
     * Thirty frames a second by default. [special] names frames by index: null means the
     * frame cannot be read. Every frame not named is a picture of brightness 120. Half a
     * second back is 16 frames at this rate: 15 frames are just under half a second.
     */
    private fun trailing(frames: Int, stepUs: Long = 33_333, special: Map<Int, FrameLook?>): Int {
        val times = LongArray(frames) { it * stepUs }
        return ClipRules.trailingBlack(times, frames * stepUs) { index ->
            if (special.containsKey(index)) special[index] else pictureFrame()
        }
    }

    @Test
    fun aShortBlackEndingAfterAPictureIsLeftOut() {
        assertEquals(0, trailing(291, special = emptyMap()))
        assertEquals(1, trailing(291, special = mapOf(290 to blackFrame)))
        assertEquals(2, trailing(291, special = mapOf(290 to blackFrame, 289 to blackFrame)))
        assertEquals(3, trailing(291, special = mapOf(290 to blackFrame, 289 to blackFrame, 288 to blackFrame)))
        assertEquals("99 of 100 is black", 1, trailing(291, special = mapOf(290 to FrameLook(99, 2))))
        assertEquals("98 of 100 is not", 0, trailing(291, special = mapOf(290 to FrameLook(98, 4))))
        // A dark scene: most of the picture is black, and it stays as it was.
        val night = pictureFrame(brightness = 30, blackOf100 = 80)
        assertEquals(1, trailing(291, special = mapOf(290 to blackFrame, 289 to night, 273 to night, 0 to night)))
    }

    @Test
    fun aLongerBlackEndingIsPartOfTheClip() {
        assertEquals(
            0, trailing(291, special = mapOf(290 to blackFrame, 289 to blackFrame, 288 to blackFrame, 287 to blackFrame))
        )
        // Two black frames of a slow clip stay up for longer than a blink.
        assertEquals(0, trailing(20, stepUs = 125_000, special = mapOf(19 to blackFrame, 18 to blackFrame)))
        assertEquals(1, trailing(20, stepUs = 125_000, special = mapOf(19 to blackFrame)))
        // One black frame that stays up for a second is a pause.
        assertEquals(0, trailing(6, stepUs = 1_000_000, special = mapOf(5 to blackFrame)))
    }

    @Test
    fun aClipThatFadesOutIsKeptWhole() {
        // As measured on the phone with a one-second fade: two black frames, and the picture
        // before them at a tenth of the brightness it had half a second earlier.
        val fade = mapOf(149 to blackFrame, 148 to blackFrame, 147 to pictureFrame(12, 4), 131 to pictureFrame(64))
        assertEquals(0, trailing(150, special = fade))
        // Just under seven tenths of the earlier brightness is a fade; seven tenths is not.
        assertEquals(0, trailing(150, special = mapOf(149 to blackFrame, 148 to pictureFrame(69), 132 to pictureFrame(100))))
        assertEquals(1, trailing(150, special = mapOf(149 to blackFrame, 148 to pictureFrame(70), 132 to pictureFrame(100))))
        // A picture that got brighter is no fade.
        assertEquals(1, trailing(150, special = mapOf(149 to blackFrame, 148 to pictureFrame(200), 132 to pictureFrame(100))))
    }

    @Test
    fun theLookBackStopsAtTheFirstFrame() {
        // Ten frames a second, five frames: half a second back from frame 3 is before the start.
        val dimStart = mapOf(4 to blackFrame, 3 to pictureFrame(50), 0 to pictureFrame(100))
        assertEquals(0, trailing(5, stepUs = 100_000, special = dimStart))
        assertEquals(1, trailing(5, stepUs = 100_000, special = mapOf(4 to blackFrame)))
        // The frame half a second back cannot be read.
        assertEquals(0, trailing(150, special = mapOf(149 to blackFrame, 132 to null)))
    }

    @Test
    fun aClipThatStartsBlackAsWellIsKeptWhole() {
        assertEquals(0, trailing(291, special = mapOf(290 to blackFrame, 0 to blackFrame)))
        assertEquals(0, trailing(291, special = mapOf(290 to blackFrame, 0 to FrameLook(99, 3))))
    }

    @Test
    fun aFrameThatCannotBeReadLeavesTheClipWhole() {
        assertEquals(0, trailing(291, special = mapOf(290 to null)))
        assertEquals(0, trailing(291, special = mapOf(290 to blackFrame, 289 to null)))
        assertEquals(0, trailing(291, special = mapOf(290 to blackFrame, 0 to null)))
    }

    @Test
    fun atLeastTwoFramesStay() {
        assertEquals(0, trailing(2, special = mapOf(1 to blackFrame)))
        assertEquals(1, trailing(3, special = mapOf(2 to blackFrame)))
        assertEquals(0, trailing(3, special = mapOf(2 to blackFrame, 1 to blackFrame)))
        assertEquals(0, trailing(0, special = emptyMap()))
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

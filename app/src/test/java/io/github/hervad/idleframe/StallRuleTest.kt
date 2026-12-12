package io.github.hervad.idleframe

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StallRuleTest {

    // A 30 frames per second video: each frame stays up 33 ms.
    private val video = 33L

    @Test
    fun aPositionThatStandsStillIsAStallWhateverTheFrameCountSays() {
        assertTrue(StallRule.stalled(false, 100, 130, 1000, video))
        assertTrue(StallRule.stalled(false, StallRule.UNKNOWN, StallRule.UNKNOWN, 1000, video))
        assertTrue(StallRule.stalled(false, 100, 100, 1000, 0))
    }

    @Test
    fun aGrowingFrameCountWithAMovingPositionIsHealthy() {
        assertFalse(StallRule.stalled(true, 100, 130, 1000, video))
        assertFalse(StallRule.stalled(true, 0, 1, 1000, video))
    }

    @Test
    fun aFrameCountThatStandsStillIsAStallEvenWhenThePositionMoves() {
        assertTrue(StallRule.stalled(true, 100, 100, 1000, video))
        assertTrue(StallRule.stalled(true, 0, 0, 1400, video))
    }

    @Test
    fun withoutAFrameCountThePositionDecidesAlone() {
        assertFalse(StallRule.stalled(true, StallRule.UNKNOWN, StallRule.UNKNOWN, 1000, video))
        assertFalse(StallRule.stalled(true, StallRule.UNKNOWN, 50, 1000, video))
        assertFalse(StallRule.stalled(true, 100, StallRule.UNKNOWN, 1000, video))
        // A count that went down belongs to another player.
        assertFalse(StallRule.stalled(true, 100, 3, 1000, video))
    }

    @Test
    fun aSlowClipIsNotMistakenForAStall() {
        // A GIF that holds a frame for 2 seconds shows nothing new in 1.4 seconds.
        assertFalse(StallRule.stalled(true, 7, 7, 1400, 2000))
        // The count is believed once twice the longest frame, and a margin, has passed.
        assertFalse(StallRule.stalled(true, 7, 7, 4199, 2000))
        assertTrue(StallRule.stalled(true, 7, 7, 4200, 2000))
        // 10 frames per second: believed at the first look, one second after the start.
        assertTrue(StallRule.stalled(true, 7, 7, 1000, 100))
    }

    @Test
    fun aClipOfUnknownTimingIsJudgedByThePositionAlone() {
        // Clips stored by an earlier version carry no longest-frame time.
        assertFalse(StallRule.stalled(true, 100, 100, 1400, 0))
    }
}

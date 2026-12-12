package io.github.hervad.idleframe

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StallRuleTest {

    /** Longest frame of a clip of 30 frames per second, in milliseconds. */
    private val video = 34L

    @Test
    fun aPositionThatStandsStillIsAStallWhateverTheFrameCountSays() {
        assertTrue(StallRule.stalled(false, 100, 130, video))
        assertTrue(StallRule.stalled(false, StallRule.UNKNOWN, StallRule.UNKNOWN, video))
        assertTrue(StallRule.stalled(false, 100, 130, 0))
        assertTrue(StallRule.stalled(false, 7, 7, 1000))
    }

    @Test
    fun aGrowingFrameCountWithAMovingPositionIsHealthy() {
        assertFalse(StallRule.stalled(true, 100, 130, video))
        assertFalse(StallRule.stalled(true, 100, 101, video))
    }

    @Test
    fun aFrameCountThatStandsStillIsAStallEvenIfThePositionMoves() {
        assertTrue(StallRule.stalled(true, 100, 100, video))
        // 20 frames per second is the slowest clip whose count is believed.
        assertTrue(StallRule.stalled(true, 100, 100, StallRule.MAX_FRAME_MS_FOR_COUNT))
    }

    @Test
    fun aPlayerThatHasDecodedNothingYetHasNoCountAndThatIsTakenAsZero() {
        // A new player: no count at the start, frames a second later.
        assertFalse(StallRule.stalled(true, StallRule.UNKNOWN, 39, video))
        // Still nothing decoded a second later.
        assertTrue(StallRule.stalled(true, StallRule.UNKNOWN, 0, video))
        assertTrue(StallRule.stalled(true, 0, 0, video))
    }

    @Test
    fun withoutAFrameCountNowThePositionDecidesAlone() {
        assertFalse(StallRule.stalled(true, StallRule.UNKNOWN, StallRule.UNKNOWN, video))
        assertFalse(StallRule.stalled(true, 100, StallRule.UNKNOWN, video))
        // A count that went down belongs to another player.
        assertFalse(StallRule.stalled(true, 100, 3, video))
    }

    @Test
    fun aSlowClipIsJudgedByItsPositionAlone() {
        // Measured: a healthy player of a GIF with one frame per second kept its count for over two seconds.
        assertFalse(StallRule.stalled(true, 49, 49, 1000))
        // 15 and 10 frames per second.
        assertFalse(StallRule.stalled(true, 49, 49, 67))
        assertFalse(StallRule.stalled(true, 49, 49, 100))
        assertFalse(StallRule.stalled(true, 49, 49, StallRule.MAX_FRAME_MS_FOR_COUNT + 1))
    }

    @Test
    fun aClipOfUnknownTimingIsJudgedByItsPositionAlone() {
        // Clips stored by an earlier version carry no longest-frame time.
        assertFalse(StallRule.stalled(true, 100, 100, 0))
    }
}

package io.github.hervad.idleframe

import org.junit.Assert.assertEquals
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
    fun theFirstLookComesWhenTheFrameCountCanBeBelieved() {
        // Ordinary clips, and clips of unknown timing: one second after the start.
        for (longest in listOf(0L, 17L, 34L, 100L, 400L)) assertEquals(1000L, StallRule.firstLookMs(longest))
        // A clip that holds a frame longer is looked at later, and the count is believed then.
        for (longest in listOf(450L, 1000L, 2400L)) {
            val look = StallRule.firstLookMs(longest)
            assertEquals(2 * longest + 200, look)
            assertTrue("$longest", StallRule.stalled(true, 7, 7, look, longest))
            assertFalse("$longest", StallRule.stalled(true, 7, 8, look, longest))
        }
        // Never later than five seconds; a clip slower than that is judged by its position.
        assertEquals(5000L, StallRule.firstLookMs(10_000))
        assertFalse(StallRule.stalled(true, 7, 7, 5000, 10_000))
        assertTrue(StallRule.stalled(false, 7, 7, 5000, 10_000))
    }

    @Test
    fun aClipOfUnknownTimingIsJudgedByThePositionAlone() {
        // Clips stored by an earlier version carry no longest-frame time.
        assertFalse(StallRule.stalled(true, 100, 100, 1400, 0))
    }
}

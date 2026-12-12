package io.github.hervad.idleframe

import android.os.PowerManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class PlaybackRuleTest {

    @Test
    fun playsOnlyWhenVisibleWithoutBatterySaverAndNotTooHot() {
        var checked = 0
        for (visible in listOf(true, false)) {
            for (batterySaver in listOf(true, false)) {
                for (tooHot in listOf(true, false)) {
                    assertEquals(
                        "visible=$visible batterySaver=$batterySaver tooHot=$tooHot",
                        // Written out by hand: the one combination that plays.
                        visible && !batterySaver && !tooHot,
                        PlaybackRule.shouldPlay(visible, batterySaver, tooHot)
                    )
                    checked++
                }
            }
        }
        assertEquals(8, checked)
    }

    @Test
    fun tooHotFromSevereUpAndCoolAgainOnlyAtLightOrBelow() {
        // Written out by hand, status by status: none, light, moderate, severe, critical,
        // emergency, shutdown, and one hotter than any known status.
        val afterCool = listOf(false, false, false, true, true, true, true, true)
        val afterHot = listOf(false, false, true, true, true, true, true, true)
        for (status in 0..7) {
            assertEquals("cool before, status $status", afterCool[status], PlaybackRule.tooHot(false, status))
            assertEquals("hot before, status $status", afterHot[status], PlaybackRule.tooHot(true, status))
        }
    }

    @Test
    fun aPhoneHoveringAroundTheThresholdStopsOnce() {
        // Moderate, severe, then back and forth between moderate and severe, then light.
        val readings = listOf(2, 3, 2, 3, 2, 2, 1, 2)
        val expected = listOf(false, true, true, true, true, true, false, false)
        var hot = false
        val seen = readings.map { hot = PlaybackRule.tooHot(hot, it); hot }
        assertEquals(expected, seen)
    }

    @Test
    fun anEngineSetForOneScreenPlaysOnlyWhileThatScreenShows() {
        // Written out by hand: which engine plays when everything else allows it.
        val playing = setOf(
            PlaybackRule.Screens.BOTH to false,
            PlaybackRule.Screens.BOTH to true,
            PlaybackRule.Screens.HOME_ONLY to false,
            PlaybackRule.Screens.LOCK_ONLY to true
        )
        var checked = 0
        for (screens in PlaybackRule.Screens.values()) {
            for (locked in listOf(true, false)) {
                assertEquals(
                    "screens=$screens locked=$locked",
                    (screens to locked) in playing,
                    PlaybackRule.shouldPlay(true, false, false, screens, locked)
                )
                // Nothing about screens can make a hidden, saving or hot wallpaper play.
                assertFalse(PlaybackRule.shouldPlay(false, false, false, screens, locked))
                assertFalse(PlaybackRule.shouldPlay(true, true, false, screens, locked))
                assertFalse(PlaybackRule.shouldPlay(true, false, true, screens, locked))
                checked++
            }
        }
        assertEquals(6, checked)
    }

    @Test
    fun lightAndSevereAreTheValuesAndroidUses() {
        assertEquals(PowerManager.THERMAL_STATUS_LIGHT, PlaybackRule.THERMAL_STATUS_LIGHT)
        assertEquals(PowerManager.THERMAL_STATUS_SEVERE, PlaybackRule.THERMAL_STATUS_SEVERE)
    }
}

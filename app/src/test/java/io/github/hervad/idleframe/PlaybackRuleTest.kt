package io.github.hervad.idleframe

import android.os.PowerManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class PlaybackRuleTest {

    @Test
    fun playsOnlyWhenVisibleWithoutBatterySaverAndBelowSevere() {
        // Written out by hand, so the test does not repeat the rule's own formula.
        val playing = setOf(
            Triple(true, false, 0), // none
            Triple(true, false, 1), // light
            Triple(true, false, 2)  // moderate
        )
        var checked = 0
        for (visible in listOf(true, false)) {
            for (batterySaver in listOf(true, false)) {
                for (thermal in 0..6) {
                    assertEquals(
                        "visible=$visible batterySaver=$batterySaver thermal=$thermal",
                        Triple(visible, batterySaver, thermal) in playing,
                        PlaybackRule.shouldPlay(visible, batterySaver, thermal)
                    )
                    checked++
                }
            }
        }
        assertEquals(28, checked)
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
                    PlaybackRule.shouldPlay(true, false, 0, screens, locked)
                )
                // Nothing about screens can make a hidden, saving or hot wallpaper play.
                assertFalse(PlaybackRule.shouldPlay(false, false, 0, screens, locked))
                assertFalse(PlaybackRule.shouldPlay(true, true, 0, screens, locked))
                assertFalse(PlaybackRule.shouldPlay(true, false, 3, screens, locked))
                checked++
            }
        }
        assertEquals(6, checked)
    }

    @Test
    fun aStatusHotterThanAnyKnownOnePauses() {
        assertFalse(PlaybackRule.shouldPlay(visible = true, batterySaver = false, thermalStatus = 7))
    }

    @Test
    fun severeIsTheValueAndroidUses() {
        assertEquals(PowerManager.THERMAL_STATUS_SEVERE, PlaybackRule.THERMAL_STATUS_SEVERE)
    }
}

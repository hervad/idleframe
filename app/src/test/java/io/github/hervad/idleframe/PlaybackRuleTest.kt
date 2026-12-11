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
    fun aStatusHotterThanAnyKnownOnePauses() {
        assertFalse(PlaybackRule.shouldPlay(visible = true, batterySaver = false, thermalStatus = 7))
    }

    @Test
    fun severeIsTheValueAndroidUses() {
        assertEquals(PowerManager.THERMAL_STATUS_SEVERE, PlaybackRule.THERMAL_STATUS_SEVERE)
    }
}

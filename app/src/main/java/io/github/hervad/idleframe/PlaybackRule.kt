package io.github.hervad.idleframe

/**
 * The one rule that decides whether the wallpaper may play.
 *
 * It has no android.* imports, so every combination can be unit-tested on a plain JVM.
 * The wallpaper engine feeds it the current state and obeys the answer; nothing else
 * starts or pauses the player.
 */
internal object PlaybackRule {

    /** Same values as android.os.PowerManager.THERMAL_STATUS_LIGHT and _SEVERE (checked by a unit test). */
    const val THERMAL_STATUS_LIGHT = 1
    const val THERMAL_STATUS_SEVERE = 3

    /** Which screens an engine was set for. */
    enum class Screens { BOTH, HOME_ONLY, LOCK_ONLY }

    /**
     * True if the video should be playing.
     *
     * @param visible the wallpaper is on screen (Android reports "not visible" while an app
     *   covers it, while the screen is off and on the always-on display)
     * @param batterySaver Battery Saver is on
     * @param tooHot the phone is too hot to play, as [tooHot] decided
     * @param screens which screens this engine was set for. When the wallpaper is set
     *   separately for the home screen and the lock screen, Android runs two engines and has
     *   been seen to let both play at once; with this, only the one whose screen is showing plays.
     * @param locked the lock screen is showing
     */
    fun shouldPlay(
        visible: Boolean,
        batterySaver: Boolean,
        tooHot: Boolean,
        screens: Screens = Screens.BOTH,
        locked: Boolean = false
    ): Boolean {
        if (!visible || batterySaver || tooHot) return false
        return when (screens) {
            Screens.BOTH -> true
            Screens.HOME_ONLY -> !locked
            Screens.LOCK_ONLY -> locked
        }
    }

    /**
     * True if the phone is too hot to play.
     *
     * Playback stops at SEVERE and resumes only at LIGHT or cooler. In between
     * (MODERATE) the earlier answer stands, so a phone that hovers around the
     * threshold does not make the wallpaper start and stop over and over.
     *
     * @param wasTooHot the answer to the reading before this one; false if there was none
     * @param thermalStatus the value of PowerManager.getCurrentThermalStatus(), 0 (none) to 6
     *   (shutdown)
     */
    fun tooHot(wasTooHot: Boolean, thermalStatus: Int): Boolean = when {
        thermalStatus >= THERMAL_STATUS_SEVERE -> true
        thermalStatus <= THERMAL_STATUS_LIGHT -> false
        else -> wasTooHot
    }
}

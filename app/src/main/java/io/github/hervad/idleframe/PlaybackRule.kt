package io.github.hervad.idleframe

/**
 * The one rule that decides whether the wallpaper may play.
 *
 * It has no android.* imports, so every combination can be unit-tested on a plain JVM.
 * The wallpaper engine feeds it the current state and obeys the answer; nothing else
 * starts or pauses the player.
 */
internal object PlaybackRule {

    /** Same value as android.os.PowerManager.THERMAL_STATUS_SEVERE (checked by a unit test). */
    const val THERMAL_STATUS_SEVERE = 3

    /**
     * True if the video should be playing.
     *
     * @param visible the wallpaper is on screen (Android reports "not visible" while an app
     *   covers it, while the screen is off and on the always-on display)
     * @param batterySaver Battery Saver is on
     * @param thermalStatus the value of PowerManager.getCurrentThermalStatus(), 0 (none) to 6
     *   (shutdown). SEVERE and anything hotter pauses playback.
     */
    fun shouldPlay(visible: Boolean, batterySaver: Boolean, thermalStatus: Int): Boolean =
        visible && !batterySaver && thermalStatus < THERMAL_STATUS_SEVERE
}

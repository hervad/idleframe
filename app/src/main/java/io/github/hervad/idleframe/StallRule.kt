package io.github.hervad.idleframe

/**
 * Decides whether a player that was started is really playing.
 *
 * A player can report that it is playing, raise no error, and still show no
 * new picture. Two signs are read a moment after every start: the playback
 * position, and the player's own count of the frames it has shown. Either one
 * standing still means a stall.
 *
 * No android.* imports, so every case is unit-tested on a plain JVM.
 */
internal object StallRule {

    /** A frame count that could not be read. */
    const val UNKNOWN = -1

    /**
     * How long to wait, beyond the clip's longest frame, before a frame count
     * that has not grown is believed. Covers the decoder getting going again.
     */
    private const val MARGIN_MS = 200L

    /**
     * True if playback has stalled.
     *
     * @param positionMoved the playback position differs from the one at the start
     * @param framesAtStart the player's frame count right after the start, or [UNKNOWN]
     * @param framesNow the count now, or [UNKNOWN]
     * @param elapsedMs time since the start
     * @param longestFrameMs how long the clip's longest-standing frame stays up, or 0 if
     *   unknown. A slow GIF holds one frame for seconds; in that time a healthy player
     *   shows nothing new, so the count is believed only after twice that long.
     */
    fun stalled(
        positionMoved: Boolean,
        framesAtStart: Int,
        framesNow: Int,
        elapsedMs: Long,
        longestFrameMs: Long
    ): Boolean {
        if (!positionMoved) return true
        // No count, or a count that went down (a new player): the position alone decides.
        if (framesAtStart < 0 || framesNow < framesAtStart) return false
        if (longestFrameMs <= 0 || elapsedMs < 2 * longestFrameMs + MARGIN_MS) return false
        return framesNow == framesAtStart
    }
}

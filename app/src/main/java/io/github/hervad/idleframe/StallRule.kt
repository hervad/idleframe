package io.github.hervad.idleframe

/**
 * Decides whether a player that was started is really playing.
 *
 * A player can report that it is playing, raise no error, and still show no
 * new picture. Two signs are read a moment after every start: the playback
 * position, and the player's own count of the frames it has decoded. Either
 * one standing still means a stall.
 *
 * The count is believed only for clips of at least 20 frames per second. The
 * decoder works a few frames ahead of the screen, and for a slow clip it then
 * waits for seconds with its count unchanged: measured on a Pixel 9a, the
 * count of a healthy player showing a GIF of one frame per second stood still
 * for more than two seconds. A slow clip is judged by its position alone.
 *
 * No android.* imports, so every case is unit-tested on a plain JVM.
 */
internal object StallRule {

    /** A frame count that could not be read. */
    const val UNKNOWN = -1L

    /**
     * The longest frame time, in milliseconds, of a clip whose frame count is
     * believed: 20 frames per second. About a second after a start, a healthy
     * player of such a clip has decoded twenty frames or more.
     */
    const val MAX_FRAME_MS_FOR_COUNT = 50L

    /**
     * True if playback has stalled. To be asked about a second after the start, or later.
     *
     * @param positionMoved the playback position differs from the one at the start
     * @param framesAtStart the player's frame count right after the start, or [UNKNOWN].
     *   A player that has decoded nothing yet has no count; that is taken as zero.
     * @param framesNow the count now, or [UNKNOWN]
     * @param longestFrameMs how long the clip's longest-standing frame stays up, or 0 if
     *   unknown (a clip stored by an earlier version)
     */
    fun stalled(positionMoved: Boolean, framesAtStart: Long, framesNow: Long, longestFrameMs: Long): Boolean {
        if (!positionMoved) return true
        // A slow clip, or one of unknown timing: the position alone decides.
        if (longestFrameMs <= 0 || longestFrameMs > MAX_FRAME_MS_FOR_COUNT) return false
        if (framesNow < 0) return false
        val before = maxOf(framesAtStart, 0)
        // A count that went down belongs to another player.
        return framesNow == before
    }
}

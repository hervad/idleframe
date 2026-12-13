package io.github.hervad.idleframe

/** What import found out about a clip's video track. */
internal data class ClipInfo(
    val mime: String,
    val width: Int,
    val height: Int,
    /** Length of the clip as chosen, before any repeating. */
    val durationMs: Long,
    val framesPerSecond: Double,
    val tenBit: Boolean,
    /** How long the clip's longest-standing frame stays up; 0 if unknown. Read by [StallRule]. */
    val longestFrameMs: Long = 0,
    /** How many frames at the end were left out because the clip ended on a black frame. */
    val leftOutFrames: Int = 0
)

/** What import looks at in a frame to tell a black one from a picture. */
internal class FrameLook(
    /** How many of 100 pixels are black, rounded down. */
    val blackOf100: Int,
    /** The average, over all pixels, of the brightest of red, green and blue: 0 to 255. */
    val brightness: Int
) {
    val isBlack: Boolean get() = blackOf100 >= ClipRules.BLACK_PICTURE
}

/**
 * The rules import applies to a clip. No android.* imports, so they are
 * unit-tested on a plain JVM.
 */
internal object ClipRules {

    /** Things that are allowed but cost battery or risk a frozen picture. */
    enum class Warning { TEN_BIT, MORE_PIXELS_THAN_SCREEN, OVER_30_FPS }

    /** A clip shorter than this is stored as several repeats in one file. */
    const val SHORT_CLIP_MS = 5_000L

    /** The repeats of a short clip add up to at least this length. */
    const val MIN_STORED_MS = 10_000L

    /** Largest video track that is copied into the app's storage. */
    const val MAX_STORED_BYTES = 250L * 1024 * 1024

    /** A black ending of more frames than this is taken for part of the clip and stays. */
    const val MAX_TRAILING_BLACK_FRAMES = 3

    /** A black ending longer than this is taken for part of the clip and stays. */
    const val MAX_TRAILING_BLACK_MS = 200L

    /** Leaving out a black ending may cost at most this much of the clip's length ... */
    const val MAX_LEFT_OUT_MS = 1_000L

    /** ... and at most one frame in this many. */
    const val MAX_LEFT_OUT_SHARE = 4

    /** A pixel whose red, green and blue are all this low or lower, of 255, counts as black. */
    private const val BLACK_BRIGHTNESS = 24

    /** A picture counts as black if at least this many of 100 pixels are black. */
    const val BLACK_PICTURE = 99

    /**
     * A clip that fades out is told by looking this far back from its last picture:
     * if the picture was clearly brighter then, the black ending is where it was going.
     */
    const val FADE_LOOK_BACK_MS = 500L

    /** "Clearly brighter": the last picture has less than this many tenths of the earlier brightness. */
    private const val FADE_TENTHS = 7

    /** A little above 30, so that 30000/1001 and rounding do not count as "more than 30". */
    private const val FPS_LIMIT = 30.5

    /**
     * True if the clip is stored sideways or upside down with a rotation flag.
     * Direct output to the wallpaper surface would show it distorted.
     */
    fun isRotated(rotationDegrees: Int): Boolean = rotationDegrees % 360 != 0

    /**
     * How many times a clip of this length is written into the stored file.
     * Every restart of a looping clip holds the picture for a frame or two, so
     * a very short clip is stored as repeats to make restarts rare.
     */
    /**
     * How long the longest-standing frame of a clip stays up, in microseconds.
     *
     * @param frameTimesUs when each frame of one pass is shown, in any order (a file stores
     *   frames in decoding order, which is not always showing order)
     * @param passUs the length of the pass, which ends when the last frame's time is over
     */
    fun longestFrameUs(frameTimesUs: LongArray, passUs: Long): Long {
        if (frameTimesUs.isEmpty()) return 0
        val sorted = frameTimesUs.sortedArray()
        // The last frame stays up until the pass ends.
        var longest = sorted[0] + passUs - sorted[sorted.size - 1]
        for (i in 1 until sorted.size) longest = maxOf(longest, sorted[i] - sorted[i - 1])
        return maxOf(longest, 0)
    }

    /**
     * Looks at a picture. A transparent pixel counts as black, because that is
     * how [GifConverter] draws it.
     *
     * @param argbPixels the picture's pixels as 0xAARRGGBB
     */
    fun look(argbPixels: IntArray): FrameLook {
        if (argbPixels.isEmpty()) return FrameLook(0, 0)
        var black = 0
        var sum = 0L
        for (pixel in argbPixels) {
            if ((pixel ushr 24) < 128) {
                black++
                continue
            }
            // The brightest of red, green and blue: a pure dark colour is dark, a pure bright one is not.
            val brightest = maxOf((pixel shr 16) and 0xFF, (pixel shr 8) and 0xFF, pixel and 0xFF)
            if (brightest <= BLACK_BRIGHTNESS) black++
            sum += brightest
        }
        return FrameLook((black.toLong() * 100 / argbPixels.size).toInt(), (sum / argbPixels.size).toInt())
    }

    /**
     * How many frames at the end of a clip are a black ending to leave out.
     *
     * Some files end on a black frame that is not part of the picture: every time
     * the clip starts again it shows as a blink. Such an ending is short and comes
     * straight after a picture that is as bright as the clip was half a second
     * before. A clip that stays black for longer (a pause), that darkens towards
     * its end (a fade) or that starts black as well is meant to be like that and
     * is kept whole, as is a clip of which a frame could not be read.
     *
     * @param showTimesUs when each frame is shown, in rising order
     * @param endUs when the last frame's time is over
     * @param lookAt [look] at the frame with that index; null if it could not be read
     * @return 0 if nothing is to be left out
     */
    fun trailingBlack(showTimesUs: LongArray, endUs: Long, lookAt: (Int) -> FrameLook?): Int {
        val frames = showTimesUs.size
        if (frames < 3) return 0
        if (!(lookAt(frames - 1) ?: return 0).isBlack) return 0
        var count = 1
        var lastPicture: FrameLook
        while (true) {
            val index = frames - 1 - count
            if (index < 1) return 0 // fewer than two frames would stay
            lastPicture = lookAt(index) ?: return 0
            if (!lastPicture.isBlack) break
            count++
            if (count > MAX_TRAILING_BLACK_FRAMES) return 0
        }
        val firstBlack = frames - count
        if (endUs - showTimesUs[firstBlack] > MAX_TRAILING_BLACK_MS * 1000) return 0
        var earlier = firstBlack - 1
        while (earlier > 0 && showTimesUs[firstBlack - 1] - showTimesUs[earlier] < FADE_LOOK_BACK_MS * 1000) earlier--
        val earlierPicture = lookAt(earlier) ?: return 0
        if (lastPicture.brightness * 10 < earlierPicture.brightness * FADE_TENTHS) return 0
        if ((lookAt(0) ?: return 0).isBlack) return 0
        return count
    }

    /**
     * How many samples to copy, from the start of a file, to leave out everything
     * shown at [cutUs] or later.
     *
     * A file stores frames in decoding order, and a copy can only stop, not skip:
     * frames stored after the first one to leave out may need it. So they go as
     * well, and they are frames shown just before it. The cut is used only if it
     * leaves no hole (every kept frame is shown before every frame left out) and
     * costs little; otherwise everything is kept.
     *
     * @param fileTimesUs when each sample is shown, in the order the file stores them
     * @param endUs when the last frame's time is over
     * @return the number of samples to keep; all of them if there is no clean cut
     */
    fun samplesToKeep(fileTimesUs: LongArray, cutUs: Long, endUs: Long): Int {
        val all = fileTimesUs.size
        val keep = fileTimesUs.indexOfFirst { it >= cutUs }
        if (keep < 2) return all // nothing to leave out, or fewer than two frames would stay
        var lastKept = Long.MIN_VALUE
        for (i in 0 until keep) lastKept = maxOf(lastKept, fileTimesUs[i])
        var firstLeftOut = Long.MAX_VALUE
        for (i in keep until all) firstLeftOut = minOf(firstLeftOut, fileTimesUs[i])
        if (lastKept >= firstLeftOut) return all
        if (endUs - firstLeftOut > MAX_LEFT_OUT_MS * 1000) return all
        if ((all - keep).toLong() * MAX_LEFT_OUT_SHARE > all) return all
        return keep
    }

    fun repeats(durationMs: Long): Int {
        if (durationMs <= 0 || durationMs >= SHORT_CLIP_MS) return 1
        return ((MIN_STORED_MS + durationMs - 1) / durationMs).toInt()
    }

    fun warnings(info: ClipInfo, screenPixels: Long): Set<Warning> {
        val found = LinkedHashSet<Warning>()
        if (info.tenBit) found.add(Warning.TEN_BIT)
        if (info.width.toLong() * info.height > screenPixels) found.add(Warning.MORE_PIXELS_THAN_SCREEN)
        if (info.framesPerSecond > FPS_LIMIT) found.add(Warning.OVER_30_FPS)
        return found
    }
}

package io.github.hervad.idleframe

/** What import found out about a clip's video track. */
internal data class ClipInfo(
    val mime: String,
    val width: Int,
    val height: Int,
    /** Length of the clip as chosen, before any repeating. */
    val durationMs: Long,
    val framesPerSecond: Double,
    val tenBit: Boolean
)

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

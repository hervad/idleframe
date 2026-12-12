package io.github.hervad.idleframe

/**
 * Turns one plane of a picture by a quarter, a half or three quarters of a turn.
 *
 * A video frame is three such planes: brightness, and two of colour at half the
 * width and height. Turning each plane the same way turns the picture.
 */
internal object PlaneTurn {

    /** Source columns handled together, so that reads and writes stay close in memory. */
    private const val BAND = 64

    /**
     * Copies a plane into [dst], turned clockwise by [degrees] (90, 180 or 270).
     *
     * @param src the plane as a decoder gives it: the sample of column x and row y is at
     *   `offset + y * rowStride + x * pixelStride`
     * @param width columns of the source plane
     * @param height rows of the source plane
     * @param dst the turned plane, row after row without gaps. Its rows are [height] samples
     *   long after a quarter or three quarters of a turn, [width] samples after a half turn.
     */
    fun turn(
        src: ByteArray, offset: Int, rowStride: Int, pixelStride: Int,
        width: Int, height: Int, degrees: Int, dst: ByteArray
    ) {
        when (degrees) {
            // The source's left column, read from the bottom up, becomes the top row.
            90 -> for (band in 0 until width step BAND) {
                val bandEnd = minOf(band + BAND, width)
                for (y in 0 until height) {
                    val row = offset + y * rowStride
                    val column = height - 1 - y
                    for (x in band until bandEnd) dst[x * height + column] = src[row + x * pixelStride]
                }
            }
            // The last row, read from right to left, becomes the top row.
            180 -> {
                var i = 0
                for (y in height - 1 downTo 0) {
                    var s = offset + y * rowStride + (width - 1) * pixelStride
                    for (x in 0 until width) {
                        dst[i++] = src[s]
                        s -= pixelStride
                    }
                }
            }
            // The source's right column, read from the top down, becomes the top row.
            270 -> for (band in 0 until width step BAND) {
                val bandEnd = minOf(band + BAND, width)
                for (y in 0 until height) {
                    val row = offset + y * rowStride
                    for (x in band until bandEnd) dst[(width - 1 - x) * height + y] = src[row + x * pixelStride]
                }
            }
            else -> throw IllegalArgumentException("not a quarter turn: $degrees")
        }
    }
}

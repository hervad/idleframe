package io.github.hervad.idleframe

/**
 * Makes one plane of a picture smaller. Every new sample is the average of the
 * old samples it covers, each counted by how much of it is covered, so no
 * detail is skipped and fine patterns do not flicker.
 *
 * A video frame is three such planes: brightness, and two of colour at half the
 * width and height. Making each plane smaller the same way makes the picture smaller.
 */
internal object PlaneScale {

    /** The weights of one new sample add up to this. */
    private const val ONE = 1 shl 12

    /**
     * Which old samples each new sample covers along one side of a plane, and how much of each.
     *
     * @param from samples along this side before
     * @param to samples along this side afterwards, at most [from]
     */
    class Spans(val from: Int, val to: Int) {

        /** How many old samples are read for each new one. */
        val count: Int

        /** For each new sample, the first old sample that is read for it. */
        val first = IntArray(to)

        /** For each new sample, [count] weights that add up to [ONE]. */
        val weights: IntArray

        /** True if nothing changes along this side. */
        val same: Boolean get() = from == to

        init {
            require(to in 1..from) { "only smaller: $from to $to" }
            // Lengths are counted in units of which an old sample is `to` long and a new one `from`.
            var most = 1
            for (i in 0 until to) {
                val start = i.toLong() * from
                val end = start + from
                most = maxOf(most, ((end + to - 1) / to - start / to).toInt())
            }
            count = most
            weights = IntArray(to * count)
            for (i in 0 until to) {
                val start = i.toLong() * from
                val end = start + from
                val firstCovered = (start / to).toInt()
                val lastCovered = ((end + to - 1) / to).toInt() - 1
                // Near the far edge the samples read begin earlier, so that none lies outside.
                val base = minOf(firstCovered, from - count)
                first[i] = base
                var given = 0
                for (k in firstCovered..lastCovered) {
                    val covered = minOf(end, (k + 1L) * to) - maxOf(start, k.toLong() * to)
                    // The last one takes what rounding left over.
                    val weight = if (k == lastCovered) ONE - given else (covered * ONE / from).toInt()
                    weights[i * count + (k - base)] = weight
                    given += weight
                }
            }
        }
    }

    /**
     * Writes the plane, made smaller, into [dst] row after row without gaps.
     *
     * @param src the plane as a decoder gives it: the sample of column x and row y is at
     *   `offset + y * rowStride + x * pixelStride`
     * @param across the plane's columns before and after
     * @param down the plane's rows before and after
     * @param work memory for the step in between, at least `down.from * across.to` long
     */
    fun scale(
        src: ByteArray, offset: Int, rowStride: Int, pixelStride: Int,
        across: Spans, down: Spans, work: ByteArray, dst: ByteArray
    ) {
        val width = across.to
        if (across.same && down.same) {
            // Nothing to make smaller: the samples are only gathered.
            var i = 0
            for (y in 0 until down.to) {
                var s = offset + y * rowStride
                for (x in 0 until width) {
                    dst[i++] = src[s]
                    s += pixelStride
                }
            }
            return
        }

        // First every row is made narrower ...
        val taps = across.count
        var w = 0
        for (y in 0 until down.from) {
            val row = offset + y * rowStride
            var weightAt = 0
            for (x in 0 until width) {
                var s = row + across.first[x] * pixelStride
                var sum = ONE / 2
                for (t in 0 until taps) {
                    sum += across.weights[weightAt++] * (src[s].toInt() and 0xFF)
                    s += pixelStride
                }
                work[w++] = (sum shr 12).toByte()
            }
        }

        // ... then the rows are gathered into fewer rows.
        val sums = IntArray(width)
        val rows = down.count
        for (y in 0 until down.to) {
            sums.fill(ONE / 2)
            for (t in 0 until rows) {
                val weight = down.weights[y * rows + t]
                if (weight == 0) continue
                var s = (down.first[y] + t) * width
                for (x in 0 until width) sums[x] += weight * (work[s++].toInt() and 0xFF)
            }
            val out = y * width
            for (x in 0 until width) dst[out + x] = (sums[x] shr 12).toByte()
        }
    }
}

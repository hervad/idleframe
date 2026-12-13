package io.github.hervad.idleframe

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class PlaneScaleTest {

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    private fun values(plane: ByteArray) = plane.map { it.toInt() and 0xFF }

    /** Makes a plane without gaps smaller. */
    private fun scale(src: ByteArray, width: Int, height: Int, toWidth: Int, toHeight: Int): ByteArray {
        val dst = ByteArray(toWidth * toHeight)
        PlaneScale.scale(
            src, 0, width, 1, PlaneScale.Spans(width, toWidth), PlaneScale.Spans(height, toHeight),
            ByteArray(height * toWidth), dst
        )
        return dst
    }

    @Test
    fun theWeightsOfEveryNewSampleAddUpToOne() {
        for ((from, to) in listOf(Pair(1, 1), Pair(2, 1), Pair(3, 2), Pair(7, 3), Pair(3840, 2156), Pair(1080, 606), Pair(100, 99))) {
            val spans = PlaneScale.Spans(from, to)
            for (i in 0 until to) {
                var sum = 0
                for (t in 0 until spans.count) {
                    val weight = spans.weights[i * spans.count + t]
                    assertTrue("$from to $to, sample $i", weight >= 0)
                    sum += weight
                }
                assertEquals("$from to $to, sample $i", 4096, sum)
                assertTrue("$from to $to, sample $i", spans.first[i] >= 0 && spans.first[i] + spans.count <= from)
            }
        }
    }

    @Test
    fun halfTheSizeIsTheAverageOfEachTwoByTwoBlock() {
        val src = bytes(
            0, 100, 200, 200,
            100, 200, 200, 200,
            10, 10, 255, 255,
            30, 30, 255, 255
        )
        assertEquals(listOf(100, 200, 20, 255), values(scale(src, 4, 4, 2, 2)))
    }

    @Test
    fun threeToTwoCountsTheSharedSampleHalfOnEachSide() {
        // Each new sample covers one old sample and half of the middle one.
        assertEquals(listOf(60, 120), values(scale(bytes(30, 120, 120), 3, 1, 2, 1)))
        assertEquals(listOf(40, 160), values(scale(bytes(0, 120, 180), 3, 1, 2, 1)))
        // The same down a column.
        assertEquals(listOf(40, 160), values(scale(bytes(0, 120, 180), 1, 3, 1, 2)))
    }

    @Test
    fun anEvenPictureStaysEven() {
        for ((w, h, tw, th) in listOf(listOf(64, 48, 36, 27), listOf(100, 30, 99, 7), listOf(17, 13, 5, 11))) {
            for (value in listOf(0, 1, 127, 254, 255)) {
                val out = scale(ByteArray(w * h) { value.toByte() }, w, h, tw, th)
                assertTrue("$w x $h to $tw x $th of $value", values(out).all { it == value })
            }
        }
    }

    @Test
    fun aRampStaysARampAndKeepsItsEnds() {
        val width = 300
        val src = ByteArray(width) { (it * 255 / (width - 1)).toByte() }
        val out = values(scale(src, width, 1, 77, 1))
        for (i in 1 until out.size) assertTrue("rises at $i", out[i] >= out[i - 1])
        assertTrue("starts dark: ${out.first()}", out.first() <= 3)
        assertTrue("ends bright: ${out.last()}", out.last() >= 252)
    }

    @Test
    fun theSameSizeOnlyGathersTheSamplesFromADecodersPlane() {
        // Two rows of three samples, every second byte, after an offset of 5 and with rows 8 bytes apart.
        val src = ByteArray(5 + 8 * 2) { 99 }
        val picture = listOf(1, 2, 3, 4, 5, 6)
        for (y in 0 until 2) for (x in 0 until 3) src[5 + y * 8 + x * 2] = picture[y * 3 + x].toByte()
        val dst = ByteArray(6)
        PlaneScale.scale(src, 5, 8, 2, PlaneScale.Spans(3, 3), PlaneScale.Spans(2, 2), ByteArray(6), dst)
        assertEquals(picture, values(dst))
    }

    @Test
    fun aDecodersPlaneWithGapsIsReadWhereItsSamplesAre() {
        // Four by two samples, every second byte, rows 10 bytes apart, after an offset of 3.
        val src = ByteArray(3 + 10 * 2) { 77 }
        val picture = listOf(10, 30, 50, 70, 30, 50, 70, 90)
        for (y in 0 until 2) for (x in 0 until 4) src[3 + y * 10 + x * 2] = picture[y * 4 + x].toByte()
        val dst = ByteArray(2)
        PlaneScale.scale(src, 3, 10, 2, PlaneScale.Spans(4, 2), PlaneScale.Spans(2, 1), ByteArray(4), dst)
        assertEquals(listOf(30, 70), values(dst))
        assertArrayEquals(bytes(30, 70), dst)
    }

    @Test
    fun makingLargerIsRefused() {
        try {
            PlaneScale.Spans(3, 4)
            fail("expected a refusal")
        } catch (expected: IllegalArgumentException) {
            // As it should be.
        }
    }
}

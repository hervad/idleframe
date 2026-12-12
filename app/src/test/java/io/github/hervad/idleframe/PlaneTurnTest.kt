package io.github.hervad.idleframe

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class PlaneTurnTest {

    private fun bytes(text: String) = text.toByteArray(Charsets.US_ASCII)

    private fun turned(
        src: String, width: Int, height: Int, degrees: Int,
        offset: Int = 0, rowStride: Int = width, pixelStride: Int = 1
    ): String {
        val dst = ByteArray(width * height)
        PlaneTurn.turn(bytes(src), offset, rowStride, pixelStride, width, height, degrees, dst)
        return String(dst, Charsets.US_ASCII)
    }

    // The picture   a b c
    //               d e f

    @Test
    fun aQuarterTurnClockwisePutsTheLeftColumnOnTop() {
        //  d a
        //  e b
        //  f c
        assertEquals("daebfc", turned("abcdef", 3, 2, 90))
    }

    @Test
    fun aHalfTurnReversesThePicture() {
        //  f e d
        //  c b a
        assertEquals("fedcba", turned("abcdef", 3, 2, 180))
    }

    @Test
    fun threeQuartersClockwisePutsTheRightColumnOnTop() {
        //  c f
        //  b e
        //  a d
        assertEquals("cfbead", turned("abcdef", 3, 2, 270))
    }

    @Test
    fun rowPaddingAStartOffsetAndInterleavedSamplesAreSkipped() {
        // Two bytes before the plane, two bytes of padding after each row.
        assertEquals("daebfc", turned("..abc..def..", 3, 2, 90, offset = 2, rowStride = 5))
        // Every other byte belongs to another plane, as decoders store the two colour planes.
        assertEquals("daebfc", turned("a-b-c-d-e-f", 3, 2, 90, rowStride = 6, pixelStride = 2))
        assertEquals("fedcba", turned("a-b-c-d-e-f", 3, 2, 180, rowStride = 6, pixelStride = 2))
        assertEquals("cfbead", turned("a-b-c-d-e-f", 3, 2, 270, rowStride = 6, pixelStride = 2))
    }

    @Test
    fun fourQuarterTurnsGiveThePictureBack() {
        // Wider than one band of columns, and not a multiple of it.
        val width = 150
        val height = 7
        val picture = ByteArray(width * height) { (it * 31 + it / width).toByte() }
        var current = picture
        var w = width
        var h = height
        repeat(4) {
            val next = ByteArray(w * h)
            PlaneTurn.turn(current, 0, w, 1, w, h, 90, next)
            current = next
            w = h.also { h = w }
        }
        assertArrayEquals(picture, current)
    }

    @Test
    fun aQuarterAndThreeQuartersUndoEachOtherAndTwoQuartersAreAHalf() {
        val width = 130
        val height = 5
        val picture = ByteArray(width * height) { (it * 17 + 3).toByte() }
        val quarter = ByteArray(width * height)
        PlaneTurn.turn(picture, 0, width, 1, width, height, 90, quarter)

        val back = ByteArray(width * height)
        PlaneTurn.turn(quarter, 0, height, 1, height, width, 270, back)
        assertArrayEquals(picture, back)

        val twoQuarters = ByteArray(width * height)
        PlaneTurn.turn(quarter, 0, height, 1, height, width, 90, twoQuarters)
        val half = ByteArray(width * height)
        PlaneTurn.turn(picture, 0, width, 1, width, height, 180, half)
        assertArrayEquals(half, twoQuarters)
    }

    @Test
    fun otherAnglesAreRefused() {
        for (degrees in listOf(0, 45, 360, -90)) {
            assertThrows(IllegalArgumentException::class.java) {
                PlaneTurn.turn(ByteArray(6), 0, 3, 1, 3, 2, degrees, ByteArray(6))
            }
        }
    }
}

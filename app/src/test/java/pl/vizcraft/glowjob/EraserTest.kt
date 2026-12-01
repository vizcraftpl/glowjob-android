package pl.vizcraft.glowjob

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The eraser's region / crop / paste logic (same as glowjob eraser.py). */
class EraserTest {
    private fun mask(w: Int, h: Int, vararg rects: IntArray) = BooleanArray(w * h) { i ->
        val x = i % w; val y = i / w
        rects.any { x >= it[0] && x < it[2] && y >= it[1] && y < it[3] }
    }

    @Test
    fun separateStrokesAreSeparateRegions() {
        val m = mask(3000, 2000, intArrayOf(400, 400, 600, 600), intArrayOf(2500, 1500, 2700, 1900))
        assertEquals(2, EraserCore.regions(m, 3000, 2000, 40).size)
    }

    @Test
    fun closeStrokesMerge() {
        val m = mask(1000, 1000, intArrayOf(100, 100, 200, 200), intArrayOf(215, 100, 300, 200))
        assertEquals(1, EraserCore.regions(m, 1000, 1000, 20).size)
    }

    @Test
    fun contextSquareStaysInside() {
        assertEquals(Triple(0, 0, 512), EraserCore.contextSquare(intArrayOf(10, 10, 60, 60), 4000, 3000))
        val (x, y, s) = EraserCore.contextSquare(intArrayOf(3900, 2900, 4000, 3000), 4000, 3000)
        assertEquals(4000, x + s); assertEquals(3000, y + s)
    }

    @Test
    fun mirrorIsSymmetricPadding() {
        assertEquals(listOf(1, 0, 0, 1, 2, 2, 1), (-2..4).map { EraserCore.mirror(it, 3) })
    }

    @Test
    fun onlyTheHoleIsPasted() {
        val w = 600; val h = 400
        val px = IntArray(w * h) { 0xFF101010.toInt() }
        val box = intArrayOf(100, 100, 200, 200)
        val m = mask(w, h, box)
        val (x, y, s) = EraserCore.contextSquare(box, w, h)
        val hole = EraserCore.cropHole(m, w, h, x, y, s, box, 4)
        EraserCore.paste(px, w, h, IntArray(s * s) { 0xFFF0F0F0.toInt() }, EraserCore.feather(hole, s, 4), x, y, s)
        assertEquals(0xFFF0F0F0.toInt(), px[150 * w + 150])
        assertEquals(0xFF101010.toInt(), px[10 * w + 10])
        assertEquals(0xFF101010.toInt(), px[300 * w + 500])
        assertTrue(EraserCore.boxBlur(FloatArray(100) { 1f }, 10, 10, 3).all { kotlin.math.abs(it - 1f) < 1e-5f })
    }
}

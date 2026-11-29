package pl.vizcraft.glowjob

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import kotlin.math.sin

/** Checks the Kotlin ports against reference values from diffusers / transformers. */
class PortTest {
    @Test
    fun schedulerMatchesDiffusers() {
        val s = DpmSolver(16)
        assertArrayEquals(intArrayOf(999, 951, 898, 837, 768, 687, 594, 486, 367, 249, 146, 72, 30, 10, 3, 0), s.timesteps)
        val ref = doubleArrayOf(14.61465, 11.04333, 8.24778, 6.08216, 4.42343, 3.16861, 2.23216, 1.54371, 1.04591,
            0.69257, 0.44692, 0.28009, 0.16976, 0.09899, 0.05518, 0.02917, 0.0)
        for (i in ref.indices) assertEquals(ref[i], s.sigmas[i], 1e-4)

        // same update sequence as the Python reference (begin index 1, eps = 0.5 sin(0.7 k + i))
        var x = floatArrayOf(0.12573f, -0.132105f, 0.640423f, 0.1049f, -0.535669f, 0.361595f, 1.304f, 0.947081f)
        s.stepIndex = 1
        for (i in 0 until 15) {
            val eps = FloatArray(8) { (sin(it * 0.7 + i) * 0.5).toFloat() }
            x = s.step(eps, x)
        }
        val want = floatArrayOf(0.01979f, -2.75208f, 6.50665f, 1.54074f, -4.76756f, 5.42513f, 15.45259f, 10.60538f)
        for (i in want.indices) assertEquals(want[i], x[i], 2e-3f)
    }

    @Test
    fun tokenizerMatchesTransformers() {
        val dir = File("../../glowjob/models/phone/tokenizer")
        val tok = ClipTokenizer.load(dir)
        for (line in File(dir, "reference.txt").readLines()) {
            val (text, ids) = line.split("\t")
            assertArrayEquals(text, ids.split(" ").map { it.toLong() }.toLongArray(), tok.encode(text))
        }
    }
}

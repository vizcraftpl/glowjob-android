package pl.vizcraft.glowjob

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Colour pop and Tilt-shift maths (same as glowjob effects.py / tests/test_effects.py). */
class EffectsTest {
    @Test
    fun colourPopAmounts() {
        assertEquals(1f, Effects.popAmounts(0.6f).first, 1e-6f)
        assertEquals(1f, Effects.popAmounts(0.6f).second, 1e-6f)
        assertEquals(0.5f, Effects.popAmounts(0.3f).first, 1e-6f)
        assertEquals(0.75f, Effects.popAmounts(1f).second, 1e-6f)
    }

    @Test
    fun colourPopKeepsSubjectAndGreysBackground() {
        val red = floatArrayOf(0.8f, 0.1f, 0.05f)
        val subject = Effects.popPixel(red, 1f, 1f, 1f)
        for (c in 0..2) assertEquals(red[c], subject[c], 1e-6f)
        val bg = Effects.popPixel(red, 0f, 1f, 1f)
        assertEquals(bg[0], bg[1], 1e-6f); assertEquals(bg[1], bg[2], 1e-6f)
        assertEquals(Colour.lum(red[0], red[1], red[2]), bg[0], 1e-6f)   // same brightness, no colour
        val edge = Effects.popPixel(red, 0.5f, 1f, 1f)
        assertTrue(edge[0] > bg[0] && edge[0] < red[0])                   // soft edge blends
    }

    @Test
    fun tiltBandSharpEdgesBlurred() {
        val w = 50; val h = 100
        val m = Effects.tiltBlurMap(w, h, 0.5f, null)
        assertEquals(0f, m[50 * w + 10], 0f)
        assertTrue(m[2 * w + 10] > 0.7f && m[97 * w + 10] > 0.7f)
        assertTrue(m[30 * w] < m[10 * w])                                   // grows away from the band
    }

    @Test
    fun tiltFollowsDepth() {
        val w = 100; val h = 100
        val depth = FloatArray(w * h) { 0.5f }
        for (y in 45 until 55) for (x in 0 until 10) depth[y * w + x] = 0.95f   // something small and much closer in the band
        val m = Effects.tiltBlurMap(w, h, 0.5f, depth)
        assertEquals(0f, m[50 * w + 75], 0f)
        assertTrue(m[50 * w + 5] > 0.5f && m[2 * w + 75] > 0.5f)
        // same numbers as effects.tilt_blur_map
        assertEquals(0.5059629f, m[20 * w + 50], 1e-4f)
        assertEquals(1f, m[50 * w + 5], 1e-4f)
        assertEquals(0.0290806f, m[40 * w + 5], 1e-4f)
    }

    @Test
    fun tiltKeepsASubjectInTheBandSharp() {
        val w = 100; val h = 100
        val depth = FloatArray(w * h) { 0.03f }                                  // wall behind
        for (y in 40 until 80) for (x in 30 until 70) depth[y * w + x] = 0.24f   // car in front
        assertEquals(0f, Effects.tiltBlurMap(w, h, 0.6f, depth)[60 * w + 50], 0f)
    }
}

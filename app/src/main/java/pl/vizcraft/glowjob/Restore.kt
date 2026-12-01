package pl.vizcraft.glowjob

import android.graphics.Bitmap
import kotlin.math.max
import kotlin.math.min

/** Denoise (NAFNet-SIDD) and Low-light fix (SGZ curves, then Denoise). Same maths as the PC app's restore.py.
 *  NPU programs (npu/<SoC>/restore_npu/) where the phone has them, else the CPU models. */
object Restore {
    const val TILE = 256          // low-light curve net input
    // 1024 px denoise tiles: smaller ones give colour blotches on dark fine texture (NAFNet's channel attention
    // averages over each tile); more overlap doesn't help, bigger tiles do
    const val DENOISE_TILE = 1024
    private const val PAD = 96
    private const val CURVE_STEPS = 8

    /** Session for "denoise" or "lowlight": the NPU program, else the CPU model. */
    private fun session(npuName: String, cpuName: String): Pair<ai.onnxruntime.OrtSession, String> {
        if (!Models.cpuMode && Models.compiled(npuName)) {
            try { return Models.npuSession(npuName) to "NPU" } catch (e: Exception) {
                Job.log("NPU program ${npuName.substringAfterLast('/')} could not load: ${e.message?.take(120)}")
            }
        }
        if (!Models.file(cpuName).exists()) throw IllegalStateException("Model missing on the phone: $cpuName (run the setup)")
        return Models.cpu(cpuName) to "${Runtime.getRuntime().availableProcessors()} CPU cores"
    }

    fun denoiseAvailable() = Models.compiled(Models.DENOISE) || Models.file(Models.DENOISE_CPU).exists()
    fun lowlightAvailable() = Models.compiled(Models.LOWLIGHT) || Models.file(Models.LOWLIGHT_CPU).exists()

    /** RGB 0..1 (HWC) -> denoised, blended with the input by [strength]. 1024 px tiles, feathered. */
    fun denoise(img: FImg, strength: Float = 1f): FImg {
        val (s, dev) = session(Models.DENOISE, Models.DENOISE_CPU)
        val w = img.w; val h = img.h; val t = DENOISE_TILE; val step = t - 2 * PAD
        val ph = max(t, (h - 2 * PAD + step - 1) / step * step + 2 * PAD)
        val pw = max(t, (w - 2 * PAD + step - 1) / step * step + 2 * PAD)
        val acc = FloatArray(ph * pw * 3); val wsum = FloatArray(ph * pw)
        val ramp = FloatArray(t) { i -> (min(i + 1, t - i).toFloat() / PAD).coerceIn(0.02f, 1f) }
        val ys = (0..ph - t step step).toList(); val xs = (0..pw - t step step).toList()
        val total = ys.size * xs.size
        val chw = FloatArray(3 * t * t)
        val t0 = System.nanoTime(); var n = 0
        Job.report("Denoising", 0, total, dev)
        fun mirror(v: Int, size: Int): Int {   // reflect padding, like numpy's "reflect"
            if (size == 1) return 0
            var p = v
            while (p < 0 || p >= size) p = if (p < 0) -p else 2 * (size - 1) - p
            return p
        }
        for (y0 in ys) for (x0 in xs) {
            for (y in 0 until t) {
                val sy = mirror(y0 + y, h)
                for (x in 0 until t) {
                    val si = (sy * w + mirror(x0 + x, w)) * 3
                    val i = y * t + x
                    chw[i] = img.d[si]; chw[t * t + i] = img.d[si + 1]; chw[2 * t * t + i] = img.d[si + 2]
                }
            }
            val o = Models.run(s, mapOf("image" to (chw to longArrayOf(1, 3, t.toLong(), t.toLong()))))
            for (y in 0 until t) {
                val gy = y0 + y
                if (gy >= h) break
                for (x in 0 until t) {
                    val gx = x0 + x
                    if (gx >= w) break
                    val wt = min(ramp[y], ramp[x]); val i = y * t + x; val gi = gy * pw + gx
                    acc[gi * 3] += o[i] * wt; acc[gi * 3 + 1] += o[t * t + i] * wt; acc[gi * 3 + 2] += o[2 * t * t + i] * wt
                    wsum[gi] += wt
                }
            }
            n++
            val per = (System.nanoTime() - t0) / 1e9 / n
            Job.report("Denoising", n, total, "$dev · tile $n/$total · ~%.0f s left".format(per * (total - n)))
        }
        if (Models.cpuMode) Models.release(Models.DENOISE_CPU)
        val k = strength.coerceIn(0f, 1f)
        val out = FImg(w, h, 3)
        for (y in 0 until h) for (x in 0 until w) {
            val gi = y * pw + x; val oi = (y * w + x) * 3
            for (c in 0..2) {
                val d = (acc[gi * 3 + c] / max(wsum[gi], 1e-6f)).coerceIn(0f, 1f)
                out.d[oi + c] = img.d[oi + c] * (1 - k) + d * k
            }
        }
        return out
    }

    /** Brightening curves (-1..1 per pixel and channel) from the SGZ net run on a 256x256 copy, at the photo's size. */
    fun curves(img: FImg): FImg {
        val (s, dev) = session(Models.LOWLIGHT, Models.LOWLIGHT_CPU)
        Job.report("Brightening", detail = dev)
        val small = img.bilinear(TILE, TILE)
        val p = TILE * TILE
        val chw = FloatArray(3 * p)
        for (i in 0 until p) for (c in 0..2) chw[c * p + i] = small.d[i * 3 + c]
        val r = Models.run(s, mapOf("image" to (chw to longArrayOf(1, 3, TILE.toLong(), TILE.toLong()))))
        val hwc = FImg(TILE, TILE, 3)
        for (i in 0 until p) for (c in 0..2) hwc.d[i * 3 + c] = r[c * p + i]
        return hwc.bilinear(img.w, img.h)
    }

    /** x = x + r * (x^2 - x), 8 times; [strength] scales r (0 = unchanged). */
    fun applyCurves(img: FImg, r: FImg, strength: Float = 1f): FImg {
        val k = strength.coerceIn(0f, 1.5f)
        val out = FImg(img.w, img.h, 3)
        parallelRows(img.h) { y ->
            for (i in y * img.w * 3 until (y + 1) * img.w * 3) {
                var x = img.d[i]; val a = r.d[i] * k
                repeat(CURVE_STEPS) { x += a * (x * x - x) }
                out.d[i] = x.coerceIn(0f, 1f)
            }
        }
        return out
    }

    private fun toUnit(b: Bitmap): FImg = FImg.fromBitmap(b).also { for (i in it.d.indices) it.d[i] /= 255f }
    private fun toBitmap(f: FImg): Bitmap { for (i in f.d.indices) f.d[i] *= 255f; return f.toBitmap() }

    fun denoise(b: Bitmap, strength: Float = 1f): Bitmap = toBitmap(denoise(toUnit(b), strength))

    fun lowlight(b: Bitmap, strength: Float = 1f, denoiseStrength: Float = 0.7f): Bitmap {
        var out = toUnit(b).let { x -> applyCurves(x, curves(x), strength) }   // frees the input and curve map
        if (denoiseStrength > 0f && denoiseAvailable()) out = denoise(out, denoiseStrength)
        else if (denoiseStrength > 0f) Job.log("Denoise model not installed: brightened only")
        return toBitmap(out)
    }
}

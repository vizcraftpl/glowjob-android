package pl.vizcraft.glowjob

import android.graphics.Bitmap
import java.util.Random
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** diffusers' DPMSolverMultistepScheduler: dpmsolver++, midpoint, order 2, Karras sigmas, epsilon prediction,
 *  scaled_linear betas 0.00085..0.012 over 1000 steps, final sigma 0 (SD 1.5 settings). */
class DpmSolver(steps: Int) {
    val timesteps: IntArray
    val sigmas: DoubleArray // len = timesteps + 1
    private val outputs = arrayOfNulls<FloatArray>(2)
    private var lowerOrderNums = 0
    var stepIndex = 0

    init {
        val n = 1000
        val sb = sqrt(0.00085); val se = sqrt(0.012)
        var cum = 1.0
        val allSig = DoubleArray(n)
        for (i in 0 until n) {
            val beta = (sb + (se - sb) * i / (n - 1)).pow(2)
            cum *= (1 - beta)
            allSig[i] = sqrt((1 - cum) / cum)
        }
        val logSig = DoubleArray(n) { ln(allSig[it]) }
        val sMin = allSig[0]; val sMax = allSig[n - 1]
        val rho = 7.0
        val kar = DoubleArray(steps) { i ->
            val ramp = if (steps == 1) 0.0 else i.toDouble() / (steps - 1)
            (sMax.pow(1 / rho) + ramp * (sMin.pow(1 / rho) - sMax.pow(1 / rho))).pow(rho)
        }
        timesteps = IntArray(steps) { sigmaToT(kar[it], logSig).roundToInt() }
        sigmas = DoubleArray(steps + 1) { if (it < steps) kar[it] else 0.0 }
    }

    private fun sigmaToT(sigma: Double, logSig: DoubleArray): Double {
        val ls = ln(max(sigma, 1e-10))
        var low = 0
        for (i in logSig.indices) if (ls - logSig[i] >= 0) low = i // cumsum(dists>=0).argmax
        low = min(low, logSig.size - 2)
        val lo = logSig[low]; val hi = logSig[low + 1]
        val w = ((lo - ls) / (lo - hi)).coerceIn(0.0, 1.0)
        return (1 - w) * low + w * (low + 1)
    }

    private fun alphaSigma(s: Double): Pair<Double, Double> {
        val a = 1 / sqrt(s * s + 1)
        return a to s * a
    }

    /** img2img start: noisy latent at sigmas[begin]. */
    fun addNoise(x0: FloatArray, noise: FloatArray, begin: Int): FloatArray {
        val (a, s) = alphaSigma(sigmas[begin])
        return FloatArray(x0.size) { (a * x0[it] + s * noise[it]).toFloat() }
    }

    fun step(eps: FloatArray, sample: FloatArray): FloatArray {
        val i = stepIndex
        val total = timesteps.size
        val lowerOrderFinal = i == total - 1 // final sigma is 0 -> always first order at the end
        val (a0, s0) = alphaSigma(sigmas[i])
        val x0 = FloatArray(sample.size) { ((sample[it] - s0 * eps[it]) / a0).toFloat() }
        outputs[0] = outputs[1]; outputs[1] = x0
        val sigmaT = sigmas[i + 1]
        val out: FloatArray
        if (lowerOrderNums < 1 || lowerOrderFinal) {
            val (at, st) = alphaSigma(sigmaT)
            val lt = if (sigmaT == 0.0) Double.POSITIVE_INFINITY else ln(at) - ln(st)
            val ls = ln(a0) - ln(s0)
            val h = lt - ls
            val k1 = st / s0
            val k2 = at * (exp(-h) - 1.0)
            out = FloatArray(sample.size) { (k1 * sample[it] - k2 * x0[it]).toFloat() }
        } else {
            val (at, st) = alphaSigma(sigmaT)
            val (a1, s1) = alphaSigma(sigmas[i - 1])
            val lt = ln(at) - ln(st); val l0 = ln(a0) - ln(s0); val l1 = ln(a1) - ln(s1)
            val h = lt - l0; val h0 = l0 - l1
            val r0 = h0 / h
            val m0 = outputs[1]!!; val m1 = outputs[0]!!
            val k1 = st / s0
            val k2 = at * (exp(-h) - 1.0)
            out = FloatArray(sample.size) {
                val d0 = m0[it]; val d1 = (1.0 / r0) * (m0[it] - m1[it])
                (k1 * sample[it] - k2 * d0 - 0.5 * k2 * d1).toFloat()
            }
        }
        if (lowerOrderNums < 2) lowerOrderNums++
        stepIndex++
        return out
    }
}

/** IC-Light (SD 1.5, foreground-conditioned) on the NPU: UNet, VAE encoder/decoder compiled per canvas. */
object IcLight {
    private var tokenizer: ClipTokenizer? = null
    private val embCache = LinkedHashMap<String, FloatArray>()

    /** Canvas (compiled size) for a w x h image at maxSide: same long side, best fill. */
    fun canvasFor(imgW: Int, imgH: Int, maxSide: Int): Canvas {
        val (w, h) = sdSize(imgW, imgH, maxSide)
        if (Models.cpuMode) {   // dynamic-size CPU models: exactly the working size
            if (!Models.available(Models.UNET_CPU)) throw IllegalStateException("No IC-Light models on the phone. Run the setup first.")
            // batch 1: the two guidance passes one after the other - half the UNet's working memory (measured on
            // the Motorola: 4.1 GB peak with batch 2), which matters on the 6 GB phones that use CPU mode
            return Canvas(w, h, 1)
        }
        val usable = Models.CANVASES.filter { Models.available(Models.unet(it)) }
        usable.firstOrNull { it.w == w && it.h == h }?.let { return it }
        var best: Pair<Float, Canvas>? = null
        for (c in usable) {
            if (max(c.w, c.h) != max(w, h)) continue
            val k = min(min(c.w.toFloat() / w, c.h.toFloat() / h), 1f)
            val fill = (w * k) * (h * k) / (c.w * c.h)
            if (fill > 0.5f && (best == null || fill > best.first)) best = fill to c
        }
        best?.let { return it.second }
        // other long side: any canvas with the same orientation
        return usable.filter { (it.w >= it.h) == (w >= h) }.minByOrNull { kotlin.math.abs(max(it.w, it.h) - maxSide) }
            ?: usable.firstOrNull()
            ?: throw IllegalStateException("No IC-Light models on the phone. Run the setup first.")
    }

    fun sdSize(w: Int, h: Int, maxSide: Int): Pair<Int, Int> {
        val s = maxSide.toDouble() / max(w, h)
        return max(256, (w * s / 64).roundToInt() * 64) to max(256, (h * s / 64).roundToInt() * 64)
    }

    private fun embed(prompt: String): FloatArray {
        embCache[prompt]?.let { return it }
        val tok = tokenizer ?: ClipTokenizer.load(Models.file("tokenizer")).also { tokenizer = it }
        val ids = tok.encode(prompt)
        val s = Models.cpu(Models.TEXT)
        val t = Models.i64(ids, 1, 77)
        val e = try {
            s.run(mapOf("input_ids" to t)).use { Models.floats(it.get(0) as ai.onnxruntime.OnnxTensor) }
        } finally { t.close() }
        if (embCache.size > 8) embCache.remove(embCache.keys.first())
        embCache[prompt] = e
        return e
    }

    /** 0..1 light falloff, 1 at the light's side/corner (0.5 everywhere for "none"). */
    fun falloff(w: Int, h: Int, dir: String): FloatArray {
        val out = FloatArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val fx = x / (w - 1f); val fy = y / (h - 1f)
            val hx = mapOf("left" to 1 - fx, "right" to fx); val vy = mapOf("top" to 1 - fy, "bottom" to fy)
            out[y * w + x] = when {
                dir in hx -> hx[dir]!!
                dir in vy -> vy[dir]!!
                "_" in dir -> { val (v, hh) = dir.split("_"); (vy[v]!! + hx[hh]!!) / 2 }
                else -> 0.5f
            }
        }
        return out
    }

    private fun vaeEncodeMean(c: Canvas, chw: FloatArray, rng: Random?): FloatArray {
        val s = if (Models.cpuMode) Models.cpu(Models.VAE_ENC_CPU) else Models.npuSession(Models.vaeEnc(c))
        val moments = Models.run(s, mapOf("image" to (chw to longArrayOf(1, 3, c.h.toLong(), c.w.toLong()))))
        val n = 4 * (c.h / 8) * (c.w / 8)
        return FloatArray(n) {
            val mean = moments[it]
            if (rng == null) mean * 0.18215f else {
                val logvar = moments[n + it].coerceIn(-30f, 20f)
                (mean + exp(0.5 * logvar).toFloat() * rng.nextGaussian().toFloat()) * 0.18215f
            }
        }
    }

    /**
     * Generates a relit scene around the subject. `image` and `mask` are the (already reduced) photo and its mask.
     * Returns the generated picture at the image's aspect (cropped back out of the canvas).
     */
    fun run(image: Bitmap, mask: FImg, prompt: String, negative: String, lightDir: String, steps: Int, cfg: Float,
            maxSide: Int, seed: Long): Bitmap {
        val c = canvasFor(image.width, image.height, maxSide)
        val (sw, sh) = sdSize(image.width, image.height, maxSide)
        val k = min(min(c.w.toFloat() / sw, c.h.toFloat() / sh), 1f)
        val iw = (sw * k).roundToInt(); val ih = (sh * k).roundToInt()
        val bx = (c.w - iw) / 2; val by = (c.h - ih) / 2
        val cpu = Models.cpuMode
        val dev = if (cpu) "CPU" else "NPU"
        val unetName = if (cpu) Models.UNET_CPU else Models.unet(c)
        Job.log("IC-Light: ${sw}x$sh on ${if (cpu) "CPU" else "NPU canvas"} ${c.label}, $steps steps")

        // prompts first, then free the text encoder: memory goes to the UNet
        Job.report("Preparing diffusion", detail = "text encoder")
        val cond = embed(prompt)
        val uncond = embed(negative)
        Models.release(Models.TEXT)
        Models.release(Models.BIREFNET)
        // unet programs of other canvases would only take NPU memory
        Models.releaseWhere { it.startsWith("unet_npu/") && it != unetName }
        Models.release(Models.DEPTH)
        Models.release(Models.DEPTH_NPU)
        System.gc()
        Job.report("Loading IC-Light", detail = c.label + if (!Models.loaded(unetName)) (if (cpu) " · CPU" else " (first use: ~10 s)") else "")
        val unet = if (cpu) Models.cpu(unetName) else Models.npuSession(unetName)

        Job.report("Preparing diffusion", detail = "text + image encoders")
        // foreground on grey: subject over 127 grey, image centred in the canvas
        val sub = FImg.fromBitmap(image.scaledTo(iw, ih))
        val m = mask.resize(iw, ih)
        val chw = FloatArray(3 * c.w * c.h) { 127f / 127.5f - 1f }
        val plane = c.w * c.h
        for (y in 0 until ih) for (x in 0 until iw) {
            val a = m.d[y * iw + x]
            for (ch in 0 until 3) {
                val v = sub.d[(y * iw + x) * 3 + ch] * a + 127f * (1 - a)
                chw[ch * plane + (y + by) * c.w + x + bx] = v / 127.5f - 1f
            }
        }
        val concat = vaeEncodeMean(c, chw, null)
        Job.check()

        // light gradient as img2img start
        val fall = falloff(c.w, c.h, lightDir)
        val grad = FloatArray(3 * plane) { (fall[it % plane] * 255f).roundToInt() / 127.5f - 1f }
        val rng = Random(seed)
        val init = vaeEncodeMean(c, grad, rng)

        Job.check()

        val sched = DpmSolver(steps)
        val strength = if (lightDir != "none") 0.90 else 0.95
        val initT = min((steps * strength).toInt(), steps)
        val tStart = max(steps - initT, 0)
        sched.stepIndex = tStart
        val noise = FloatArray(init.size) { rng.nextGaussian().toFloat() }
        var lat = sched.addNoise(init, noise, tStart)

        val lh = c.h / 8L; val lw = c.w / 8L
        val n = init.size
        val todo = steps - tStart
        val t0 = System.nanoTime()
        Job.report("Diffusion", 0, todo, if (cpu) "CPU (slow on this phone)" else "Hexagon NPU")
        for (i in tStart until steps) {
            val ts = floatArrayOf(sched.timesteps[i].toFloat())
            val guided = cfg > 1f
            val batch = if (guided) 2 else 1
            // [uncond, cond] each = cat(latent, concat)
            val x = FloatArray(batch * 2 * n)
            for (b in 0 until batch) {
                System.arraycopy(lat, 0, x, b * 2 * n, n)
                System.arraycopy(concat, 0, x, b * 2 * n + n, n)
            }
            val ehs = if (guided) uncond + cond else cond
            val eps: FloatArray
            if (c.batch == batch) {
                eps = Models.run(unet, mapOf(
                    "sample" to (x to longArrayOf(batch.toLong(), 8, lh, lw)),
                    "timestep" to (ts to longArrayOf(1)),
                    "encoder_hidden_states" to (ehs to longArrayOf(batch.toLong(), 77, 768))))
            } else { // batch-1 program: run the passes one after the other
                eps = FloatArray(batch * n)
                for (b in 0 until batch) {
                    val o = Models.run(unet, mapOf(
                        "sample" to (x.copyOfRange(b * 2 * n, (b + 1) * 2 * n) to longArrayOf(1, 8, lh, lw)),
                        "timestep" to (ts to longArrayOf(1)),
                        "encoder_hidden_states" to (ehs.copyOfRange(b * 77 * 768, (b + 1) * 77 * 768) to longArrayOf(1, 77, 768))))
                    System.arraycopy(o, 0, eps, b * n, n)
                }
            }
            val e = if (guided) FloatArray(n) { eps[it] + cfg * (eps[n + it] - eps[it]) } else eps
            lat = sched.step(e, lat)
            val done = i - tStart + 1
            val per = (System.nanoTime() - t0) / 1e9 / done
            Job.report("Diffusion", done, todo, "$dev · %.1f s/step · ~%.0f s left".format(per, per * (todo - done)))
        }

        Job.report("Decoding image (VAE)", detail = dev)
        val z = FloatArray(n) { lat[it] / 0.18215f }
        val dec = if (cpu) Models.cpu(Models.VAE_DEC_CPU) else Models.npuSession(Models.vaeDec(c))
        val img = Models.run(dec, mapOf("latent" to (z to longArrayOf(1, 4, lh, lw))))
        // CPU mode is for phones with little memory: free IC-Light (~1.3 GB) before the full-size compositing;
        // reloading takes seconds, unlike an NPU program
        if (cpu) listOf(Models.UNET_CPU, Models.VAE_ENC_CPU, Models.VAE_DEC_CPU).forEach(Models::release)
        val out = FImg(iw, ih, 3)
        for (y in 0 until ih) for (x in 0 until iw) for (ch in 0 until 3) {
            out.d[(y * iw + x) * 3 + ch] = ((img[ch * plane + (y + by) * c.w + x + bx] + 1f) * 127.5f).coerceIn(0f, 255f)
        }
        return out.toBitmap()
    }
}

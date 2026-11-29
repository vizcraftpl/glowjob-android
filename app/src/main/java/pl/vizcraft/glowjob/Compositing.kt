package pl.vizcraft.glowjob

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Port of compositing.py. Smooth maps are computed at a working size (<= 1024 px); the final per-pixel
 *  pass runs at full resolution straight on bitmap rows, so big photos fit in memory. */
object Compositing {
    private const val WORK = 1024

    fun workSize(w: Int, h: Int, side: Int = WORK): Pair<Int, Int> {
        val k = min(1f, side.toFloat() / max(w, h))
        return max(2, (w * k).roundToInt()) to max(2, (h * k).roundToInt())
    }

    // ----------------------------------------------------------------------- filters
    fun lowpass(a: FImg, radius: Float): FImg {
        val f = max(1f, radius)
        return a.boxDown(max(2, (a.w / f).toInt()), max(2, (a.h / f).toInt())).bilinear(a.w, a.h)
    }

    /** Separable max filter (PIL MaxFilter(size)) on a 1-channel image. */
    fun maxFilter(a: FImg, size: Int): FImg {
        val r = size / 2
        val t = FImg(a.w, a.h, 1); val o = FImg(a.w, a.h, 1)
        for (y in 0 until a.h) for (x in 0 until a.w) {
            var m = -Float.MAX_VALUE
            for (k in max(0, x - r)..min(a.w - 1, x + r)) m = max(m, a.d[y * a.w + k])
            t.d[y * a.w + x] = m
        }
        for (y in 0 until a.h) for (x in 0 until a.w) {
            var m = -Float.MAX_VALUE
            for (k in max(0, y - r)..min(a.h - 1, y + r)) m = max(m, t.d[k * a.w + x])
            o.d[y * a.w + x] = m
        }
        return o
    }

    /** Approximate Gaussian blur (3 box passes) on a 1-channel image. */
    fun blur(a: FImg, radius: Int): FImg {
        var cur = a
        repeat(3) {
            val t = FImg(cur.w, cur.h, 1); val o = FImg(cur.w, cur.h, 1)
            for (y in 0 until cur.h) for (x in 0 until cur.w) {
                var s = 0f; var n = 0
                for (k in max(0, x - radius)..min(cur.w - 1, x + radius)) { s += cur.d[y * cur.w + k]; n++ }
                t.d[y * cur.w + x] = s / n
            }
            for (y in 0 until cur.h) for (x in 0 until cur.w) {
                var s = 0f; var n = 0
                for (k in max(0, y - radius)..min(cur.h - 1, y + radius)) { s += t.d[k * cur.w + x]; n++ }
                o.d[y * cur.w + x] = s / n
            }
            cur = o
        }
        return cur
    }

    /** Push-pull fill: low-weight pixels get a smooth continuation of the high-weight surroundings. */
    fun fillHoles(rgb: FImg, weight: FImg): FImg {
        val c0 = FImg(rgb.w, rgb.h, 3)
        for (i in 0 until rgb.w * rgb.h) for (ch in 0 until 3) c0.d[i * 3 + ch] = rgb.d[i * 3 + ch] * weight.d[i]
        val levels = arrayListOf(c0 to weight)
        while (min(levels.last().second.w, levels.last().second.h) > 4) {
            val (c, w) = levels.last()
            val nw = max(1, c.w / 2); val nh = max(1, c.h / 2)
            levels.add(c.boxDown(nw, nh) to w.boxDown(nw, nh))
        }
        val (cl, wl) = levels.last()
        val mean = FloatArray(3); var ws = 0f
        for (i in 0 until wl.w * wl.h) { ws += wl.d[i]; for (ch in 0 until 3) mean[ch] += cl.d[i * 3 + ch] }
        for (ch in 0 until 3) mean[ch] /= max(ws, 1e-6f)
        var result = FImg(cl.w, cl.h, 3)
        for (i in 0 until cl.w * cl.h) for (ch in 0 until 3)
            result.d[i * 3 + ch] = if (wl.d[i] > 1e-4f) cl.d[i * 3 + ch] / wl.d[i] else mean[ch]
        for (li in levels.size - 2 downTo 0) {
            val (c, w) = levels[li]
            val up = result.bilinear(c.w, c.h)
            val r = FImg(c.w, c.h, 3)
            for (i in 0 until c.w * c.h) {
                val wn = w.d[i].coerceIn(0f, 1f)
                for (ch in 0 until 3) {
                    val u = up.d[i * 3 + ch]
                    val v = if (w.d[i] > 1e-4f) c.d[i * 3 + ch] / max(w.d[i], 1e-4f) else u
                    r.d[i * 3 + ch] = v * wn + u * (1 - wn)
                }
            }
            result = r
        }
        return result
    }

    // ----------------------------------------------------------------------- full-resolution pass
    /** Calls fn(x, y, srcPixels, i) for every pixel of `w x h`, rows in parallel bands, writing into a new bitmap. */
    private fun fullPass(w: Int, h: Int, srcs: List<Bitmap>, hasAlpha: Boolean,
                         fn: (x: Int, y: Int, px: List<IntArray>, i: Int) -> Int): Bitmap {
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setHasAlpha(hasAlpha)
        val band = 32
        val bands = (h + band - 1) / band
        parallelRows(bands) { b ->
            val y0 = b * band; val y1 = min(h, y0 + band)
            val n = (y1 - y0) * w
            val px = srcs.map { s -> IntArray(n).also { s.getPixels(it, 0, w, 0, y0, w, y1 - y0) } }
            val o = IntArray(n)
            for (y in y0 until y1) for (x in 0 until w) {
                val i = (y - y0) * w + x
                o[i] = fn(x, y, px, i)
            }
            synchronized(out) { out.setPixels(o, 0, w, 0, y0, w, y1 - y0) }
        }
        return out
    }

    private fun argb(a: Int, r: Float, g: Float, b: Float): Int =
        (a shl 24) or (r.roundToInt().coerceIn(0, 255) shl 16) or (g.roundToInt().coerceIn(0, 255) shl 8) or
            b.roundToInt().coerceIn(0, 255)

    // ----------------------------------------------------------------------- virtual light
    val LIGHT_VECTORS = mapOf(
        "left" to floatArrayOf(-1f, 0f, 0.55f), "right" to floatArrayOf(1f, 0f, 0.55f),
        "top" to floatArrayOf(0f, -1f, 0.55f), "bottom" to floatArrayOf(0f, 1f, 0.55f),
        "top_left" to floatArrayOf(-0.75f, -0.75f, 0.55f), "top_right" to floatArrayOf(0.75f, -0.75f, 0.55f),
        "bottom_left" to floatArrayOf(-0.75f, 0.75f, 0.55f), "bottom_right" to floatArrayOf(0.75f, 0.75f, 0.55f),
        "none" to floatArrayOf(0f, -0.25f, 1f),
    )

    private fun median(v: FloatArray, n: Int): Float {
        if (n == 0) return 1f
        val s = v.copyOf(n); s.sort(); return s[n / 2]
    }

    /** Re-lights the subject with a virtual light computed from its 3-D shape (depth -> normals -> Lambert).
     *  Brightness only (linear light), so colours stay; the light colour is a gentle tint. */
    fun virtualLight(orig: Bitmap, mask: FImg, depth: FImg, direction: String, intensity: Float, softness: Float,
                     colour: String, ambient: Float = 0.35f, colourAmount: Float = 0.35f): Bitmap {
        val (ww, wh) = workSize(orig.width, orig.height)
        val dep = depth.resize(ww, wh)
        val alpha = mask.resize(ww, wh)
        val smooth = 0.004f + 0.02f * softness
        val d = lowpass(dep, max(1f, max(ww, wh) * smooth))
        val sc = max(ww, wh) / 100f
        val relief = 6f
        val lv = (LIGHT_VECTORS[direction] ?: LIGHT_VECTORS["none"]!!).copyOf()
        val ln = sqrt(lv[0] * lv[0] + lv[1] * lv[1] + lv[2] * lv[2]); for (i in 0..2) lv[i] /= ln
        val wrap = 0.15f + 0.85f * softness

        var minX = ww; var maxX = -1; var minY = wh; var maxY = -1
        for (y in 0 until wh) for (x in 0 until ww) if (alpha.d[y * ww + x] > 0.5f) {
            minX = min(minX, x); maxX = max(maxX, x); minY = min(minY, y); maxY = max(maxY, y)
        }
        val any = maxX >= 0
        if (!any) { minX = 0; maxX = ww - 1; minY = 0; maxY = wh - 1 }
        val shade = FloatArray(ww * wh)
        val f = FloatArray(ww * wh)
        val inside = FloatArray(ww * wh); var nIn = 0
        val norm = max(1e-3f, abs(lv[0]) + abs(lv[1]))
        for (y in 0 until wh) for (x in 0 until ww) {
            val i = y * ww + x
            val gx = (if (x == 0) d.d[i + 1] - d.d[i] else if (x == ww - 1) d.d[i] - d.d[i - 1]
                      else (d.d[i + 1] - d.d[i - 1]) / 2f) * sc
            val gy = (if (y == 0) d.d[i + ww] - d.d[i] else if (y == wh - 1) d.d[i] - d.d[i - ww]
                      else (d.d[i + ww] - d.d[i - ww]) / 2f) * sc
            val nx = -gx * relief; val ny = -gy * relief
            val nl = sqrt(nx * nx + ny * ny + 1f)
            val dot = (nx * lv[0] + ny * lv[1] + lv[2]) / nl
            val lam = ((dot + wrap) / (1 + wrap)).coerceIn(0f, 1f)
            val fx = (x - minX).toFloat() / max(1, maxX - minX); val fy = (y - minY).toFloat() / max(1, maxY - minY)
            val fall = if (direction == "none") 1f
                       else (0.5f + 0.5f * (lv[0] * (fx - 0.5f) * 2 + lv[1] * (fy - 0.5f) * 2) / norm).coerceIn(0f, 1f)
            shade[i] = lam * (0.55f + 0.45f * fall)
            f[i] = ambient + (1 - ambient) * shade[i]
            if (alpha.d[i] > 0.5f) inside[nIn++] = f[i]
        }
        val med = if (any) max(median(inside, nIn), 1e-3f) else 1f
        var shadeSum = 0.0; var shadeN = 0
        for (i in 0 until ww * wh) if (alpha.d[i] > 0.5f) { shadeSum += shade[i]; shadeN++ }
        val shadeMean = max(if (shadeN > 0) (shadeSum / shadeN).toFloat() else 0.5f, 1e-3f)
        val maps = FImg(ww, wh, 2) // 0: brightness factor, 1: normalised shade for the tint
        for (i in 0 until ww * wh) {
            maps.d[i * 2] = ((f[i] / med).coerceIn(0.15f, 3f).pow(1.4f * intensity)).coerceIn(0.3f, 2.4f)
            maps.d[i * 2 + 1] = (shade[i] / shadeMean).coerceIn(0f, 2f).coerceIn(0f, 1.5f)
        }
        val c = Colour.parseHex(colour)
        val cl = FloatArray(3) { Colour.linF(c[it]) }
        val cLum = max(Colour.lum(cl[0], cl[1], cl[2]), 1e-4f)
        for (i in 0..2) cl[i] /= cLum
        val tintK = colourAmount * intensity
        return applyGain(orig, mask, maps) { gain, shadeN, ch -> gain * (1 + (cl[ch] - 1) * tintK * shadeN) }
    }

    /** Full-res: luminance * map gain (with a soft highlight shoulder) and a per-channel tint, blended by alpha. */
    private fun applyGain(orig: Bitmap, mask: FImg, maps: FImg, tint: (Float, Float, Int) -> Float): Bitmap {
        val w = orig.width; val h = orig.height
        val sx = maps.w.toFloat() / w; val sy = maps.h.toFloat() / h
        val mx = mask.w.toFloat() / w; val my = mask.h.toFloat() / h
        val lin = Colour.toLin
        return fullPass(w, h, listOf(orig), false) { x, y, px, i ->
            val p = px[0][i]
            val a = mask.sample((x + 0.5f) * mx, (y + 0.5f) * my, 0)
            if (a <= 0.002f) return@fullPass p or (0xff shl 24)
            val r = lin[(p shr 16) and 255]; val g = lin[(p shr 8) and 255]; val b = lin[p and 255]
            val u = (x + 0.5f) * sx; val v = (y + 0.5f) * sy
            val gain = maps.sample(u, v, 0); val sn = maps.sample(u, v, 1)
            val lum = Colour.lum(r, g, b)
            var nl = lum * gain
            nl /= (1 + max(nl - 0.8f, 0f) * 1.5f)
            val k = (nl + 1e-5f) / (lum + 1e-5f)
            val rr = Colour.srgb(r * k * tint(1f, sn, 0)); val gg = Colour.srgb(g * k * tint(1f, sn, 1))
            val bb = Colour.srgb(b * k * tint(1f, sn, 2))
            val or = ((p shr 16) and 255).toFloat(); val og = ((p shr 8) and 255).toFloat(); val ob = (p and 255).toFloat()
            argb(255, rr * a + or * (1 - a), gg * a + og * (1 - a), bb * a + ob * (1 - a))
        }
    }

    /** IC-Light's own light transferred to the photo (brightness only), for the "IC-Light" subject-light option. */
    fun relightSubject(orig: Bitmap, relit: Bitmap, mask: FImg, strength: Float, tint: Float = 0.35f,
                       radiusFrac: Float = 0.025f, gainLo: Float = 0.45f, gainHi: Float = 2.2f): Bitmap {
        val (ww, wh) = workSize(orig.width, orig.height)
        val o = FImg.fromBitmap(orig.scaledTo(ww, wh)); val r = FImg.fromBitmap(relit.scaledTo(ww, wh))
        val alpha = mask.resize(ww, wh)
        val lo = FImg(ww, wh, 1); val lr = FImg(ww, wh, 1)
        val oSum = FloatArray(3); val rSum = FloatArray(3); var n = 0
        for (i in 0 until ww * wh) {
            val ol = FloatArray(3) { Colour.linF(o.d[i * 3 + it]) }; val rl = FloatArray(3) { Colour.linF(r.d[i * 3 + it]) }
            lo.d[i] = Colour.lum(ol[0], ol[1], ol[2]); lr.d[i] = Colour.lum(rl[0], rl[1], rl[2])
            if (alpha.d[i] > 0.5f) { n++; for (k in 0..2) { oSum[k] += ol[k]; rSum[k] += rl[k] } }
        }
        val radius = max(ww, wh) * radiusFrac
        val slo = lowpass(lo, radius); val slr = lowpass(lr, radius)
        val gain = FloatArray(ww * wh) { (max(slr.d[it], 0f) + 0.03f) / (max(slo.d[it], 0f) + 0.03f) }
        val inside = FloatArray(ww * wh); var nIn = 0
        for (i in gain.indices) if (alpha.d[i] > 0.5f) inside[nIn++] = gain[i]
        val maps = FImg(ww, wh, 2)
        val med = if (nIn > 0) max(median(inside, nIn), 1e-3f) else 1f
        val keep = med.coerceIn(0.85f, 1.15f)
        for (i in gain.indices) {
            maps.d[i * 2] = ((if (nIn > 0) gain[i] / med * keep else gain[i]).coerceIn(gainLo, gainHi)).pow(strength)
            maps.d[i * 2 + 1] = 1f
        }
        val t = FloatArray(3) { 1f }
        if (n > 0 && tint > 0) {
            val lc = FloatArray(3) { rSum[it] / n }; val bc = FloatArray(3) { oSum[it] / n }
            val ll = max(Colour.lum(lc[0], lc[1], lc[2]), 1e-4f); val bl = max(Colour.lum(bc[0], bc[1], bc[2]), 1e-4f)
            for (k in 0..2) t[k] = ((lc[k] / ll) / max(bc[k] / bl, 1e-4f)).coerceIn(0.8f, 1.25f)
            val tl = Colour.lum(t[0], t[1], t[2]); for (k in 0..2) t[k] /= tl
        }
        return applyGain(orig, mask, maps) { _, _, ch -> 1 + (t[ch] - 1) * tint * strength }
    }

    // ----------------------------------------------------------------------- compositing
    private fun tighten(a: Float) = ((a - 0.08f) / 0.84f).coerceIn(0f, 1f)

    /** Subject over a new background without a halo (see compositing.composite_clean). `background` may be any
     *  size with the photo's aspect ratio; it is sampled. */
    fun compositeClean(subject: Bitmap, original: Bitmap, background: Bitmap, mask: FImg, cleanPlate: Boolean): Bitmap {
        val w = subject.width; val h = subject.height
        val (ww, wh) = workSize(w, h, max(64, min(WORK, max(w, h) / 4)))
        val aW = mask.resize(ww, wh); for (i in aW.d.indices) aW.d[i] = tighten(aW.d[i])

        // 1) plate without the AI's copy of the subject
        val bgSmall = FImg.fromBitmap(background.scaledTo(ww, wh))
        val keep = blur(maxFilter(aW, 7), 2).also { for (i in it.d.indices) it.d[i] = 1 - it.d[i] }
        val keep2 = FImg(ww, wh, 1, FloatArray(ww * wh) { keep.d[it] * keep.d[it] })
        val plate = fillHoles(bgSmall, keep2)
        val far = FImg(ww, wh, 1, FloatArray(ww * wh) { 1 - keep.d[it] })

        // 2) estimate of the old background behind soft edges (colour decontamination)
        val oSmall = FImg.fromBitmap(original.scaledTo(ww, wh))
        val dil = maxFilter(aW, 5)
        val bgW = FImg(ww, wh, 1, FloatArray(ww * wh) { if (dil.d[it] < 0.02f) 1f else 0f })
        val oldBg = fillHoles(oSmall, bgW)

        val bgBig = if (background.width >= w && background.height >= h) background.scaledTo(w, h)
                    else background.scaledTo(w, h) // bilinear upsample of a generated (smaller) scene
        val sx = ww.toFloat() / w; val sy = wh.toFloat() / h
        val mx = mask.w.toFloat() / w; val my = mask.h.toFloat() / h
        return fullPass(w, h, listOf(subject, bgBig), false) { x, y, px, i ->
            val a = tighten(mask.sample((x + 0.5f) * mx, (y + 0.5f) * my, 0))
            val sp = px[0][i]; val bp = px[1][i]
            val u = (x + 0.5f) * sx; val v = (y + 0.5f) * sy
            val fr = if (cleanPlate) far.sample(u, v, 0) else 0f
            val res = FloatArray(3)
            for (ch in 0..2) {
                val shift = 16 - 8 * ch
                val s = ((sp shr shift) and 255).toFloat()
                val bg = ((bp shr shift) and 255).toFloat()
                val bgc = if (cleanPlate) bg * (1 - fr) + plate.sample(u, v, ch) * fr else bg
                val fg = if (a > 0.02f && a < 0.98f)
                    ((s - (1 - a) * oldBg.sample(u, v, ch)) / max(a, 0.15f)).coerceIn(0f, 255f) else s
                res[ch] = fg * a + bgc * (1 - a)
            }
            argb(255, res[0], res[1], res[2])
        }.also { if (bgBig !== background) bgBig.recycle() }
    }

    /** Photo with transparent background (mask as alpha), optionally at another size. */
    fun withAlpha(img: Bitmap, mask: FImg): Bitmap {
        val w = img.width; val h = img.height
        val mx = mask.w.toFloat() / w; val my = mask.h.toFloat() / h
        return fullPass(w, h, listOf(img), true) { x, y, px, i ->
            val a = (mask.sample((x + 0.5f) * mx, (y + 0.5f) * my, 0) * 255f).roundToInt().coerceIn(0, 255)
            (px[0][i] and 0xffffff) or (a shl 24)
        }
    }

    // ----------------------------------------------------------------------- user background pictures
    /** Scales + centre-crops to the w:h aspect (like CSS cover), at most maxSide on the long side. */
    fun fitCover(img: Bitmap, w: Int, h: Int, maxSide: Int = 4096): Bitmap {
        val (tw, th) = workSize(w, h, maxSide)
        val k = max(tw.toFloat() / img.width, th.toFloat() / img.height)
        val cw = (tw / k).roundToInt().coerceAtMost(img.width); val ch = (th / k).roundToInt().coerceAtMost(img.height)
        val crop = Bitmap.createBitmap(img, (img.width - cw) / 2, (img.height - ch) / 2, cw, ch)
        return crop.scaledTo(tw, th)
    }

    /** Where the light comes from in a photo (one of 9 positions) and its colour, from the brightest areas. */
    fun estimateSceneLight(bg: Bitmap): Pair<String, String> {
        val s = FImg.fromBitmap(bg).boxDown(96, 96)
        val lum = FloatArray(96 * 96) { i -> Colour.lum(Colour.linF(s.d[i * 3]), Colour.linF(s.d[i * 3 + 1]), Colour.linF(s.d[i * 3 + 2])) }
        val sorted = lum.copyOf().also { it.sort() }
        val thr = sorted[(0.85f * (sorted.size - 1)).toInt()]
        var sx = 0.0; var sy = 0.0; var n = 0
        val col = DoubleArray(3)
        for (i in lum.indices) if (lum[i] >= thr) {
            sx += i % 96; sy += i / 96; n++
            for (k in 0..2) col[k] += s.d[i * 3 + k]
        }
        val dx = (sx / n - 47.5) / 47.5; val dy = (sy / n - 47.5) / 47.5
        val dir = if (hypot(dx, dy) < 0.18) "none" else {
            val hh = if (dx < -0.2) "left" else if (dx > 0.2) "right" else ""
            val vv = if (dy < -0.2) "top" else if (dy > 0.2) "bottom" else ""
            if (hh.isNotEmpty() && vv.isNotEmpty()) "${vv}_$hh" else vv.ifEmpty { hh }.ifEmpty { "none" }
        }
        val m = max(col.max() / n, 1.0)
        val hex = "#%02x%02x%02x".format(*(0..2).map { (col[it] / n / m * 255).toInt().coerceIn(0, 255) }.toTypedArray())
        return dir to hex
    }
}

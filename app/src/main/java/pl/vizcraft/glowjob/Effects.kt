package pl.vizcraft.glowjob

import android.graphics.Bitmap
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Port of effects.py: Portrait (depth lens blur with bokeh) and Motion blur (pan / zoom burst) behind a sharp
 *  subject. CPU only, no extra models: the cut-out mask and the depth map. Blurs run in linear light at a
 *  working size (<= WORK px); the full-size original is kept wherever the photo stays in focus. */
object Effects {
    private const val WORK = 1024

    // ----------------------------------------------------------------------- helpers
    private fun linear(b: Bitmap, w: Int, h: Int): FImg {
        val f = FImg.fromBitmap(b.scaledTo(w, h))
        for (i in f.d.indices) f.d[i] = Colour.toLin[f.d[i].toInt().coerceIn(0, 255)]
        return f
    }

    private fun lumAt(f: FImg, i: Int) = Colour.lum(f.d[i * 3], f.d[i * 3 + 1], f.d[i * 3 + 2])

    /** The photo with the subject replaced by a smooth continuation of its surroundings (no halo when blurring). */
    private fun cleanPlate(lin: FImg, alpha: FImg): FImg {
        val m = Compositing.blur(Compositing.maxFilter(alpha, 9), 3)
        val keep = FImg(lin.w, lin.h, 1, FloatArray(lin.w * lin.h) { val k = 1 - m.d[it]; k * k })
        val filled = Compositing.fillHoles(lin, keep)
        val out = FImg(lin.w, lin.h, 3)
        for (i in 0 until lin.w * lin.h) {
            val k = keep.d[i]
            for (c in 0..2) out.d[i * 3 + c] = lin.d[i * 3 + c] * k + filled.d[i * 3 + c] * (1 - k)
        }
        return out
    }

    private fun bloomGain(l: Float, a: Float): Float {
        val t = ((l - 0.55f) / 0.4f).coerceIn(0f, 1f)
        return 1 + a * 4f * t * t
    }

    /** Lifts the brightest spots before blurring so they spread into bright discs / streaks like real lenses. */
    private fun bloom(f: FImg, a: Float): FImg {
        if (a <= 0f) return f
        val out = f.copy()
        for (i in 0 until f.w * f.h) {
            val g = bloomGain(lumAt(f, i), a)
            for (c in 0..2) out.d[i * 3 + c] *= g
        }
        return out
    }

    /** Inverse of bloom by luminance: flat areas come back exactly, spread-out highlights keep their glow. */
    private fun unbloom(f: FImg, a: Float) {
        if (a <= 0f) return
        val n = 600
        val grid = FloatArray(n) { it * 1.5f / (n - 1) }
        val fwd = FloatArray(n) { grid[it] * bloomGain(grid[it], a) }
        val top = bloomGain(1.5f, a)
        for (i in 0 until f.w * f.h) {
            val l = lumAt(f, i)
            val back = if (l >= fwd[n - 1]) grid[n - 1] + (l - fwd[n - 1]) / top else {
                var lo = 0; var hi = n - 1
                while (hi - lo > 1) { val mid = (lo + hi) / 2; if (fwd[mid] <= l) lo = mid else hi = mid }
                val t = (l - fwd[lo]) / max(1e-9f, fwd[hi] - fwd[lo])
                grid[lo] + (grid[hi] - grid[lo]) * t.coerceIn(0f, 1f)
            }
            val k = (back + 1e-6f) / (l + 1e-6f)
            for (c in 0..2) f.d[i * 3 + c] *= k
        }
    }

    /** Round-aperture blur (radius r px) with per-row prefix sums: O(r) per pixel; edges normalised. */
    fun discBlur(src: FImg, r: Float): FImg {
        val w = src.w; val h = src.h
        val R = ceil(r).toInt()
        val half = IntArray(2 * R + 1) { val dy = it - R; floor(sqrt(max(0f, (r + 0.5f).pow(2) - dy * dy))).toInt() }
        val W1 = w + 1
        val pre = FloatArray(h * W1 * 3)
        parallelRows(h) { y ->
            for (c in 0..2) {
                var s = 0f
                val base = (y * W1) * 3
                for (x in 0 until w) { s += src.d[(y * w + x) * 3 + c]; pre[base + (x + 1) * 3 + c] = s }
            }
        }
        val out = FImg(w, h, 3)
        parallelRows(h) { y ->
            val acc = FloatArray(3)
            for (x in 0 until w) {
                acc[0] = 0f; acc[1] = 0f; acc[2] = 0f
                var cnt = 0
                for (k in 0..2 * R) {
                    val yy = y + k - R
                    if (yy < 0 || yy >= h) continue
                    val x0 = max(0, x - half[k]); val x1 = min(w, x + half[k] + 1)
                    val b = yy * W1 * 3
                    for (c in 0..2) acc[c] += pre[b + x1 * 3 + c] - pre[b + x0 * 3 + c]
                    cnt += x1 - x0
                }
                for (c in 0..2) out.d[(y * w + x) * 3 + c] = acc[c] / max(1, cnt)
            }
        }
        return out
    }

    /** Straight streak of `length` px at angleDeg (0 = horizontal, 90 = vertical): average of bilinear taps. */
    fun lineBlur(src: FImg, length: Float, angleDeg: Float): FImg {
        val n = min(128, max(2, ceil(length).toInt()))
        val a = Math.toRadians(angleDeg.toDouble())
        val dx = cos(a).toFloat(); val dy = sin(a).toFloat()
        val offs = FloatArray(n) { (it.toFloat() / (n - 1) - 0.5f) * length }
        val out = FImg(src.w, src.h, 3)
        parallelRows(src.h) { y ->
            for (x in 0 until src.w) {
                var r = 0f; var g = 0f; var b = 0f
                for (t in offs) {
                    val u = x + 0.5f + t * dx; val v = y + 0.5f + t * dy
                    r += src.sample(u, v, 0); g += src.sample(u, v, 1); b += src.sample(u, v, 2)
                }
                val i = (y * src.w + x) * 3
                out.d[i] = r / n; out.d[i + 1] = g / n; out.d[i + 2] = b / n
            }
        }
        return out
    }

    /** Radial blur about (cx, cy): `passes` rounds of `taps` scaled copies = taps^passes evenly spread copies. */
    fun zoomBlur(src: FImg, cx: Float, cy: Float, amount: Float, taps: Int = 8, passes: Int = 3): FImg {
        val total = ln(1.0 + amount)
        var cur = src
        for (p in 0 until passes) {
            val step = total / taps.toDouble().pow(passes - p)
            val inv = FloatArray(taps) { (1.0 / exp(step * it)).toFloat() }
            val from = cur
            val out = FImg(src.w, src.h, 3)
            parallelRows(src.h) { y ->
                val qy = y + 0.5f - cy
                for (x in 0 until src.w) {
                    val qx = x + 0.5f - cx
                    var r = 0f; var g = 0f; var b = 0f
                    for (k in inv) {
                        val u = cx + qx * k; val v = cy + qy * k
                        r += from.sample(u, v, 0); g += from.sample(u, v, 1); b += from.sample(u, v, 2)
                    }
                    val i = (y * src.w + x) * 3
                    out.d[i] = r / taps; out.d[i + 1] = g / taps; out.d[i + 2] = b / taps
                }
            }
            cur = out
        }
        return cur
    }

    /** Full-size result: blurred plate where out of focus, the original where sharp, subject pasted back cleanly. */
    private fun finish(orig: Bitmap, blurredLin: FImg, sharp: FImg?, mask: FImg): Bitmap {
        val bl = FImg(blurredLin.w, blurredLin.h, 3, FloatArray(blurredLin.d.size) { Colour.srgb(blurredLin.d[it]) })
        val w = orig.width; val h = orig.height
        val sx = bl.w.toFloat() / w; val sy = bl.h.toFloat() / h
        val plate = Compositing.fullPass(w, h, listOf(orig), false) { x, y, px, i ->
            val u = (x + 0.5f) * sx; val v = (y + 0.5f) * sy
            val s = sharp?.sample(u, v, 0)?.coerceIn(0f, 1f) ?: 0f
            val p = px[0][i]
            val r = ((p shr 16) and 255) * s + bl.sample(u, v, 0) * (1 - s)
            val g = ((p shr 8) and 255) * s + bl.sample(u, v, 1) * (1 - s)
            val b = (p and 255) * s + bl.sample(u, v, 2) * (1 - s)
            Compositing.argb(255, r, g, b)
        }
        return Compositing.compositeClean(orig, orig, plate, mask, cleanPlate = false).also { plate.recycle() }
    }

    // ----------------------------------------------------------------------- portrait
    /** Portrait-mode lens blur. strength 0..1 (aperture), bokeh 0..1 (how much bright spots glow into discs). */
    fun portrait(orig: Bitmap, mask: FImg, depth: FImg?, strength: Float, bokeh: Float): Bitmap {
        val (ww, wh) = Compositing.workSize(orig.width, orig.height, WORK)
        val lin = linear(orig, ww, wh)
        val alpha = mask.resize(ww, wh)
        val n = ww * wh
        val dep = depth?.resize(ww, wh) ?: FImg(ww, wh, 1, FloatArray(n) { if (alpha.d[it] > 0.5f) 1f else 0f })
        val maxR = max(ww, wh) * 0.025f * (0.15f + 1.6f * strength.coerceIn(0f, 1f))

        // blur radius per pixel: 0 at the subject's depth, growing behind it (gently in front), never on the subject
        val inside = (0 until n).filter { alpha.d[it] > 0.5f }.map { dep.d[it] }.sorted()
        val focus = if (inside.isNotEmpty()) inside[inside.size / 2] else dep.d.sorted()[(n * 0.9f).toInt().coerceAtMost(n - 1)]
        val R = FloatArray(n) {
            val a = alpha.d[it]
            val behind = ((focus - dep.d[it]) / max(focus * 0.6f, 0.08f)).coerceIn(0f, 1f)
            val front = ((dep.d[it] - focus) / 0.25f).coerceIn(0f, 1f) * 0.5f
            val r = max(max(behind, front).pow(0.8f), 0.35f * (1 - a))
            r * maxR * (1 - a)
        }

        Job.check()
        val plate = cleanPlate(lin, alpha)
        val src = bloom(plate, bokeh)
        val radii = FloatArray(7) { if (it == 0) 0f else max(1.5f, maxR).pow((it - 1) / 5f) }  // 0, geomspace(1, maxR, 6)
        val out = FImg(ww, wh, 3)
        var prev = plate
        for (li in 1 until radii.size) {
            Job.report("Lens blur", li - 1, radii.size - 1)
            val next = discBlur(src, radii[li]).also { unbloom(it, bokeh) }
            val r0 = radii[li - 1]; val r1 = radii[li]
            val last = li == radii.size - 1
            for (i in 0 until n) {
                val r = R[i]
                if ((r >= r0 && r < r1) || (last && r >= r1)) {
                    val t = ((r - r0) / (r1 - r0)).coerceIn(0f, 1f)
                    for (c in 0..2) out.d[i * 3 + c] = prev.d[i * 3 + c] * (1 - t) + next.d[i * 3 + c] * t
                }
            }
            prev = next
        }
        val sharp = FImg(ww, wh, 1, FloatArray(n) { (1 - R[it] / 1.5f).coerceIn(0f, 1f) })
        return finish(orig, out, sharp, mask)
    }

    // ----------------------------------------------------------------------- motion
    /** Motion blur behind a sharp subject. style "pan": streaks along angleDeg; "zoom": out of the subject's centre. */
    fun motion(orig: Bitmap, mask: FImg, strength: Float, angleDeg: Float, style: String): Bitmap {
        val (ww, wh) = Compositing.workSize(orig.width, orig.height, WORK)
        val lin = linear(orig, ww, wh)
        val alpha = mask.resize(ww, wh)
        val src = bloom(cleanPlate(lin, alpha), 0.35f)
        val k = strength.coerceIn(0f, 1f)
        Job.check()
        val out = if (style == "zoom") {
            var sx = 0.0; var sy = 0.0; var cnt = 0
            for (y in 0 until wh) for (x in 0 until ww) if (alpha.d[y * ww + x] > 0.5f) { sx += x; sy += y; cnt++ }
            val cx = if (cnt > 0) (sx / cnt).toFloat() + 0.5f else ww / 2f
            val cy = if (cnt > 0) (sy / cnt).toFloat() + 0.5f else wh / 2f
            zoomBlur(src, cx, cy, 0.04f + 0.30f * k)
        } else lineBlur(src, max(ww, wh) * (0.01f + 0.11f * k), angleDeg)
        unbloom(out, 0.35f)
        return finish(orig, out, null, mask)
    }
}

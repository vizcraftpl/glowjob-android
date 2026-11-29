package pl.vizcraft.glowjob

import android.graphics.Bitmap
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

// --------------------------------------------------------------------------- progress + cancel
class Cancelled : Exception("Cancelled")

/** Progress of the running job: stage name, optional step counter and a free-text detail. */
data class Progress(val stage: String, val done: Int? = null, val total: Int? = null, val detail: String = "")

object Job {
    @Volatile var cancelRequested = false
    @Volatile var listener: ((Progress) -> Unit)? = null
    @Volatile var logger: ((String) -> Unit)? = null

    fun report(stage: String, done: Int? = null, total: Int? = null, detail: String = "") {
        check()
        if (done == null || done == 0) android.util.Log.d("GlowJobMem", "$stage | rss ${rssMb()} MB")
        listener?.invoke(Progress(stage, done, total, detail))
    }

    fun log(msg: String) {
        android.util.Log.i("GlowJob", msg)
        logger?.invoke(msg)
    }

    fun rssMb(): Long = try {
        java.io.File("/proc/self/status").readLines().first { it.startsWith("VmRSS") }
            .filter { it.isDigit() }.toLong() / 1024
    } catch (e: Exception) { -1 }

    fun check() {
        if (cancelRequested) throw Cancelled()
    }
}

// --------------------------------------------------------------------------- half floats
object Half16 {
    fun toHalf(f: Float): Short = android.util.Half.toHalf(f)
    fun toFloat(h: Short): Float = android.util.Half.toFloat(h)
}

// --------------------------------------------------------------------------- float images
/** Float image, interleaved channels (HWC). RGB images hold 0..255 unless stated otherwise. */
class FImg(val w: Int, val h: Int, val c: Int, val d: FloatArray = FloatArray(w * h * c)) {
    operator fun get(x: Int, y: Int, ch: Int = 0) = d[(y * w + x) * c + ch]

    fun copy() = FImg(w, h, c, d.copyOf())

    /** Bilinear sample at continuous pixel-centre coordinates (u,v in this image's pixel space). */
    fun sample(u: Float, v: Float, ch: Int): Float {
        val x = (u - 0.5f).coerceIn(0f, (w - 1).toFloat())
        val y = (v - 0.5f).coerceIn(0f, (h - 1).toFloat())
        val x0 = x.toInt(); val y0 = y.toInt()
        val x1 = min(x0 + 1, w - 1); val y1 = min(y0 + 1, h - 1)
        val fx = x - x0; val fy = y - y0
        val a = d[(y0 * w + x0) * c + ch]; val b = d[(y0 * w + x1) * c + ch]
        val e = d[(y1 * w + x0) * c + ch]; val f = d[(y1 * w + x1) * c + ch]
        return (a + (b - a) * fx) * (1 - fy) + (e + (f - e) * fx) * fy
    }

    /** Area-average down / bilinear up to (nw, nh). */
    fun resize(nw: Int, nh: Int): FImg {
        if (nw == w && nh == h) return copy()
        return if (nw <= w && nh <= h) boxDown(nw, nh) else bilinear(nw, nh)
    }

    fun bilinear(nw: Int, nh: Int): FImg {
        val out = FImg(nw, nh, c)
        val sx = w.toFloat() / nw; val sy = h.toFloat() / nh
        parallelRows(nh) { y ->
            val v = (y + 0.5f) * sy
            for (x in 0 until nw) {
                val u = (x + 0.5f) * sx
                for (ch in 0 until c) out.d[(y * nw + x) * c + ch] = sample(u, v, ch)
            }
        }
        return out
    }

    fun boxDown(nw: Int, nh: Int): FImg {
        val out = FImg(nw, nh, c)
        val sx = w.toDouble() / nw; val sy = h.toDouble() / nh
        parallelRows(nh) { oy ->
            val y0 = oy * sy; val y1 = (oy + 1) * sy
            val acc = DoubleArray(c)
            for (ox in 0 until nw) {
                val x0 = ox * sx; val x1 = (ox + 1) * sx
                java.util.Arrays.fill(acc, 0.0)
                var wsum = 0.0
                var yy = y0.toInt()
                while (yy < y1 && yy < h) {
                    val wy = min(yy + 1.0, y1) - max(yy.toDouble(), y0)
                    var xx = x0.toInt()
                    while (xx < x1 && xx < w) {
                        val wt = wy * (min(xx + 1.0, x1) - max(xx.toDouble(), x0))
                        val base = (yy * w + xx) * c
                        for (ch in 0 until c) acc[ch] += d[base + ch] * wt
                        wsum += wt
                        xx++
                    }
                    yy++
                }
                for (ch in 0 until c) out.d[(oy * nw + ox) * c + ch] = (acc[ch] / max(wsum, 1e-9)).toFloat()
            }
        }
        return out
    }

    fun channel(ch: Int): FImg {
        val out = FImg(w, h, 1)
        for (i in 0 until w * h) out.d[i] = d[i * c + ch]
        return out
    }

    fun toBitmap(alpha: FImg? = null): Bitmap {
        val px = IntArray(w * h)
        for (i in 0 until w * h) {
            val r = d[i * c].roundToInt().coerceIn(0, 255)
            val g = d[i * c + (if (c >= 3) 1 else 0)].roundToInt().coerceIn(0, 255)
            val b = d[i * c + (if (c >= 3) 2 else 0)].roundToInt().coerceIn(0, 255)
            val a = if (alpha != null) (alpha.d[i] * 255f).roundToInt().coerceIn(0, 255) else 255
            px[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }

    companion object {
        fun fromBitmap(b: Bitmap): FImg {
            val px = IntArray(b.width * b.height)
            b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
            val out = FImg(b.width, b.height, 3)
            for (i in px.indices) {
                val p = px[i]
                out.d[i * 3] = ((p shr 16) and 255).toFloat()
                out.d[i * 3 + 1] = ((p shr 8) and 255).toFloat()
                out.d[i * 3 + 2] = (p and 255).toFloat()
            }
            return out
        }

        /** Alpha channel of a bitmap as a 0..1 mask, or null if it is (almost) fully opaque. */
        fun alphaOf(b: Bitmap): FImg? {
            if (!b.hasAlpha()) return null
            val px = IntArray(b.width * b.height)
            b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
            var minA = 255
            val out = FImg(b.width, b.height, 1)
            for (i in px.indices) {
                val a = (px[i] ushr 24) and 255
                if (a < minA) minA = a
                out.d[i] = a / 255f
            }
            return if (minA < 250) out else null
        }
    }
}

/** Runs body(y) for y in 0 until n spread over all CPU cores. */
fun parallelRows(n: Int, body: (Int) -> Unit) {
    val threads = min(Runtime.getRuntime().availableProcessors(), max(1, n / 16))
    if (threads <= 1) { for (y in 0 until n) body(y); return }
    val next = java.util.concurrent.atomic.AtomicInteger(0)
    val err = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)
    val ts = List(threads) {
        Thread {
            try {
                while (true) {
                    val y = next.getAndIncrement()
                    if (y >= n || err.get() != null) break
                    body(y)
                }
            } catch (t: Throwable) { err.compareAndSet(null, t) }
        }.apply { start() }
    }
    ts.forEach { it.join() }
    err.get()?.let { throw it }
}

// --------------------------------------------------------------------------- colour
object Colour {
    /** sRGB byte -> linear 0..1 */
    val toLin = FloatArray(256) { i ->
        val c = i / 255.0
        (if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)).toFloat()
    }
    private const val N = 4096
    private val toS = FloatArray(N + 1) { i ->
        val c = i.toDouble() / N
        ((if (c <= 0.0031308) c * 12.92 else 1.055 * c.pow(1 / 2.4) - 0.055) * 255.0).toFloat()
    }

    fun linF(v: Float): Float { // float sRGB 0..255 -> linear
        val c = (v / 255f).toDouble()
        return (if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)).toFloat()
    }

    /** linear 0..1 -> sRGB 0..255 (clamped), via a 4096-entry table with interpolation */
    fun srgb(l: Float): Float {
        if (l <= 0f) return 0f
        if (l >= 1f) return 255f
        val p = l * N
        val i = p.toInt()
        return toS[i] + (toS[i + 1] - toS[i]) * (p - i)
    }

    fun lum(r: Float, g: Float, b: Float) = r * 0.2126f + g * 0.7152f + b * 0.0722f

    fun parseHex(s: String): FloatArray =
        floatArrayOf(s.substring(1, 3).toInt(16).toFloat(), s.substring(3, 5).toInt(16).toFloat(),
            s.substring(5, 7).toInt(16).toFloat())
}

// --------------------------------------------------------------------------- bitmap helpers
fun Bitmap.scaledTo(w: Int, h: Int): Bitmap =
    if (w == width && h == height) this else {
        // halve first for big reductions so the bilinear filter doesn't alias
        var b = this
        while (b.width / 2 >= w && b.height / 2 >= h) b = Bitmap.createScaledBitmap(b, b.width / 2, b.height / 2, true)
        Bitmap.createScaledBitmap(b, w, h, true)
    }

fun Bitmap.fitInside(maxSide: Int): Bitmap {
    val k = maxSide.toFloat() / max(width, height)
    return if (k >= 1f) this else scaledTo(max(1, (width * k).roundToInt()), max(1, (height * k).roundToInt()))
}

package pl.vizcraft.glowjob

import android.graphics.Bitmap
import android.graphics.Canvas as ACanvas
import android.graphics.Paint
import android.graphics.Path
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** One brush stroke on the photo: points in 0..1 of the photo's width/height, radius as a share of its long side.
 *  paint = false un-paints (the eraser's eraser). */
data class Stroke(val pts: List<Pair<Float, Float>>, val radius: Float, val paint: Boolean = true)

/** Object eraser: MI-GAN 512 (Picsart, MIT; glowjob export_eraser.py) fills what the strokes cover.
 *  Same algorithm as the PC (glowjob eraser.py): each separate painted area is cut out with context around it
 *  (at least 512 px, ~2x the area), filled at 512 and pasted back in a feathered mask, so every other pixel of the
 *  photo stays as it was. NPU program npu/<SoC>/eraser/ (compile_eraser.py), else the CPU model. */
object Eraser {
    const val MODEL = "eraser/migan_512.onnx"
    const val TILE = 512

    fun available() = Models.available(MODEL)

    /** True when the NPU path will be used (for labels). */
    val onNpu: Boolean get() = !Models.cpuMode && Models.npu != null && (Models.compiled(MODEL) || Models.present(MODEL))

    private var label = ""

    private fun session(): ai.onnxruntime.OrtSession {
        if (onNpu) {
            try {
                return Models.npuSession(MODEL).also { label = "Hexagon NPU" }
            } catch (t: Throwable) {
                Job.log("Eraser: NPU failed (${t.message?.lineSequence()?.firstOrNull()}), using the CPU")
            }
        }
        label = "${Runtime.getRuntime().availableProcessors()} CPU cores"
        return Models.cpu(MODEL)
    }

    /** The strokes drawn into a w x h mask, 1 = erase. */
    fun maskOf(strokes: List<Stroke>, w: Int, h: Int): BooleanArray {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ALPHA_8)
        val c = ACanvas(bmp)
        val long = max(w, h).toFloat()
        for (s in strokes) {
            val p = Paint().apply {
                isAntiAlias = true; style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
                strokeWidth = max(1f, 2f * s.radius * long)
                xfermode = if (s.paint) null else android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR)
            }
            val path = Path()
            s.pts.forEachIndexed { i, (x, y) -> if (i == 0) path.moveTo(x * w, y * h) else path.lineTo(x * w, y * h) }
            if (s.pts.size == 1) path.lineTo(s.pts[0].first * w + 0.01f, s.pts[0].second * h)
            c.drawPath(path, p)
        }
        val buf = ByteBuffer.allocate(bmp.rowBytes * h)
        bmp.copyPixelsToBuffer(buf)
        val rb = bmp.rowBytes
        val a = buf.array()
        bmp.recycle()
        return BooleanArray(w * h) { i -> (a[(i / w) * rb + i % w].toInt() and 255) > 127 }
    }

    /** Removes what the strokes cover and fills it in. Returns a new opaque bitmap the size of [img]. */
    fun erase(img: Bitmap, strokes: List<Stroke>): Bitmap {
        val w = img.width; val h = img.height
        val mask = maskOf(strokes, w, h)
        val px = IntArray(w * h)
        img.getPixels(px, 0, w, 0, 0, w, h)
        if (mask.none { it }) return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
        Job.report("Loading eraser model", detail = if (onNpu) "NPU" else "CPU")
        val s = session()
        val grow = max(3, (max(w, h) * 0.004f).roundToInt())
        val boxes = EraserCore.regions(mask, w, h, grow * 5)
        val input = s.inputNames.first()
        val chw = FloatArray(4 * TILE * TILE)
        val tilePx = IntArray(TILE * TILE)
        for ((n, box) in boxes.withIndex()) {
            Job.report("Erasing", n, boxes.size, label)
            val (x, y, side) = EraserCore.contextSquare(box, w, h, TILE)
            val crop = EraserCore.cropPixels(px, w, h, x, y, side)
            val hole = EraserCore.cropHole(mask, w, h, x, y, side, box, grow)
            // to the model's 512 tile
            val small = Bitmap.createBitmap(crop, side, side, Bitmap.Config.ARGB_8888).scaledTo(TILE, TILE)
            small.getPixels(tilePx, 0, TILE, 0, 0, TILE, TILE)
            val hs = FImg(side, side, 1, hole).resize(TILE, TILE).d
            val plane = TILE * TILE
            for (i in 0 until plane) {
                val m = if (hs[i] > 0.08f) 1f else 0f
                val p = tilePx[i]
                chw[i] = 0.5f - m
                chw[plane + i] = (((p shr 16) and 255) / 127.5f - 1f) * (1f - m)
                chw[2 * plane + i] = (((p shr 8) and 255) / 127.5f - 1f) * (1f - m)
                chw[3 * plane + i] = ((p and 255) / 127.5f - 1f) * (1f - m)
            }
            Job.check()
            val o = Models.run(s, mapOf(input to (chw to longArrayOf(1, 4, TILE.toLong(), TILE.toLong()))))
            for (i in 0 until plane) {
                val r = ((o[i] + 1f) * 127.5f).roundToInt().coerceIn(0, 255)
                val g = ((o[plane + i] + 1f) * 127.5f).roundToInt().coerceIn(0, 255)
                val b = ((o[2 * plane + i] + 1f) * 127.5f).roundToInt().coerceIn(0, 255)
                tilePx[i] = (255 shl 24) or (r shl 16) or (g shl 8) or b
            }
            val fill = IntArray(side * side)
            Bitmap.createScaledBitmap(Bitmap.createBitmap(tilePx, TILE, TILE, Bitmap.Config.ARGB_8888), side, side, true)
                .getPixels(fill, 0, side, 0, 0, side, side)
            EraserCore.paste(px, w, h, fill, EraserCore.feather(hole, side, grow), x, y, side)
        }
        Job.report("Erasing", boxes.size, boxes.size, label)
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }
}

/** The eraser's pixel work, free of Android classes (unit-tested on the PC). */
object EraserCore {
    /** Bounding boxes [x0, y0, x1, y1) of the separate painted areas, each grown by [grow] px; touching boxes merge. */
    fun regions(mask: BooleanArray, w: Int, h: Int, grow: Int): List<IntArray> {
        val cell = max(4, max(w, h) / 128)
        val gw = (w + cell - 1) / cell; val gh = (h + cell - 1) / cell
        val grid = BooleanArray(gw * gh)
        for (y in 0 until h) for (x in 0 until w) if (mask[y * w + x]) grid[(y / cell) * gw + x / cell] = true
        val seen = BooleanArray(gw * gh)
        val boxes = ArrayList<IntArray>()
        for (start in grid.indices) {
            if (!grid[start] || seen[start]) continue
            val stack = ArrayDeque<Int>().apply { add(start) }
            seen[start] = true
            var x0 = gw; var y0 = gh; var x1 = -1; var y1 = -1
            while (stack.isNotEmpty()) {
                val c = stack.removeLast()
                val cx = c % gw; val cy = c / gw
                x0 = min(x0, cx); x1 = max(x1, cx); y0 = min(y0, cy); y1 = max(y1, cy)
                for (ny in max(0, cy - 1)..min(gh - 1, cy + 1)) for (nx in max(0, cx - 1)..min(gw - 1, cx + 1)) {
                    val k = ny * gw + nx
                    if (grid[k] && !seen[k]) { seen[k] = true; stack.add(k) }
                }
            }
            boxes.add(intArrayOf(max(0, x0 * cell - grow), max(0, y0 * cell - grow),
                min(w, (x1 + 1) * cell + grow), min(h, (y1 + 1) * cell + grow)))
        }
        var merged = true
        while (merged) {
            merged = false
            loop@ for (i in boxes.indices) for (j in i + 1 until boxes.size) {
                val a = boxes[i]; val b = boxes[j]
                if (a[0] <= b[2] && b[0] <= a[2] && a[1] <= b[3] && b[1] <= a[3]) {
                    boxes[i] = intArrayOf(min(a[0], b[0]), min(a[1], b[1]), max(a[2], b[2]), max(a[3], b[3]))
                    boxes.removeAt(j); merged = true
                    break@loop
                }
            }
        }
        return boxes
    }

    /** (x, y, side) of the square crop around a box: ~2x the box, at least [tile] px, at most the long side. */
    fun contextSquare(box: IntArray, w: Int, h: Int, tile: Int = 512): Triple<Int, Int, Int> {
        val side = max(box[2] - box[0], box[3] - box[1])
        val s = min(max(tile, side * 2), max(w, h))
        val cx = (box[0] + box[2]) / 2; val cy = (box[1] + box[3]) / 2
        val x = if (s <= w) (cx - s / 2).coerceIn(0, max(0, w - s)) else Math.floorDiv(w - s, 2)
        val y = if (s <= h) (cy - s / 2).coerceIn(0, max(0, h - s)) else Math.floorDiv(h - s, 2)
        return Triple(x, y, s)
    }

    /** Mirrors an index into 0 until n (numpy's "symmetric" padding). */
    fun mirror(i: Int, n: Int): Int {
        if (n == 1) return 0
        val p = 2 * n
        var k = Math.floorMod(i, p)
        if (k >= n) k = p - 1 - k
        return k
    }

    /** Square crop of the photo; parts outside it are mirrored in (context only, never pasted back). */
    fun cropPixels(px: IntArray, w: Int, h: Int, x: Int, y: Int, s: Int): IntArray {
        val out = IntArray(s * s)
        for (j in 0 until s) {
            val sy = mirror(y + j, h)
            for (i in 0 until s) out[j * s + i] = px[sy * w + mirror(x + i, w)]
        }
        return out
    }

    /** This region's hole in the crop (0/1), grown by about [grow] px; other regions' strokes are left out. */
    fun cropHole(mask: BooleanArray, w: Int, h: Int, x: Int, y: Int, s: Int, box: IntArray, grow: Int): FloatArray {
        val hole = FloatArray(s * s)
        for (j in 0 until s) {
            val iy = y + j
            if (iy < box[1] || iy >= box[3]) continue
            for (i in 0 until s) {
                val ix = x + i
                if (ix >= box[0] && ix < box[2] && mask[iy * w + ix]) hole[j * s + i] = 1f
            }
        }
        val b = boxBlur(hole, s, s, max(1, grow / 2))
        for (k in hole.indices) {
            val ix = x + k % s; val iy = y + k / s
            val inBox = ix >= box[0] && ix < box[2] && iy >= box[1] && iy < box[3]
            hole[k] = if (inBox && (hole[k] > 0f || b[k] > 0.08f)) 1f else 0f
        }
        return hole
    }

    /** Paste weight: 1 inside the hole, falling off over a few px outside it. */
    fun feather(hole: FloatArray, s: Int, grow: Int): FloatArray {
        val b = boxBlur(hole, s, s, max(1, grow / 2))
        for (k in b.indices) b[k] = max(b[k], hole[k])
        return b
    }

    fun paste(px: IntArray, w: Int, h: Int, fill: IntArray, a: FloatArray, x: Int, y: Int, s: Int) {
        for (j in max(0, -y) until min(s, h - y)) for (i in max(0, -x) until min(s, w - x)) {
            val t = a[j * s + i]
            if (t <= 0f) continue
            val k = (y + j) * w + x + i
            val o = px[k]; val f = fill[j * s + i]
            fun mix(sh: Int) = ((((o shr sh) and 255) * (1f - t)) + (((f shr sh) and 255) * t)).roundToInt().coerceIn(0, 255)
            px[k] = (255 shl 24) or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
        }
    }

    /** Three running-sum box passes (~Gaussian), O(pixels) whatever the radius. */
    fun boxBlur(src: FloatArray, w: Int, h: Int, r: Int): FloatArray {
        var a = src.copyOf()
        val t = FloatArray(a.size)
        repeat(3) {
            for (y in 0 until h) {   // horizontal
                var sum = 0f
                val row = y * w
                for (x in -r..r) sum += a[row + x.coerceIn(0, w - 1)]
                for (x in 0 until w) {
                    t[row + x] = sum / (2 * r + 1)
                    sum += a[row + (x + r + 1).coerceAtMost(w - 1)] - a[row + (x - r).coerceAtLeast(0)]
                }
            }
            val o = FloatArray(a.size)
            for (x in 0 until w) {   // vertical
                var sum = 0f
                for (y in -r..r) sum += t[y.coerceIn(0, h - 1) * w + x]
                for (y in 0 until h) {
                    o[y * w + x] = sum / (2 * r + 1)
                    sum += t[(y + r + 1).coerceAtMost(h - 1) * w + x] - t[(y - r).coerceAtLeast(0) * w + x]
                }
            }
            a = o
        }
        return a
    }
}

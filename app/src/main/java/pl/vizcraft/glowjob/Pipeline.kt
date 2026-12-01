package pl.vizcraft.glowjob

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class Mode(val key: String, val label: String, val desc: String, val suffix: String) {
    RELIGHT("relight", "Relight", "Virtual 3-D light on your photo; colours and background stay", "_relit"),
    NEW_BG("new_bg", "New background", "Original subject pasted onto a generated scene", "_newbg"),
    RELIGHT_BG("relight_bg", "Relight + new background", "Generated scene, subject relit to match it", "_relit_newbg"),
    REMOVE_BG("remove_bg", "Remove background", "Transparent PNG cut-out", "_cutout"),
    REMOVE_BG_UP("remove_bg_up", "Remove background + upscale", "Transparent PNG, upscaled on the NPU", "_cutout_up"),
    ENHANCE("enhance", "Upscale only", "Real-ESRGAN on the NPU", "_enhanced"),
    PORTRAIT("portrait", "Portrait", "Lens blur that grows with distance, round bokeh, subject sharp", "_portrait"),
    MOTION("motion", "Motion blur", "Panning streaks or a zoom burst behind a sharp subject", "_motion"),
    COLOUR_POP("colourpop", "Colour pop", "Subject stays in colour, the background turns black-and-white", "_colourpop"),
    TILT_SHIFT("tiltshift", "Tilt-shift", "Miniature look: sharp band, blur above and below that follows depth", "_tiltshift"),
    DENOISE("denoise", "Denoise", "Removes camera noise (NAFNet on the NPU)", "_denoised"),
    LOWLIGHT("lowlight", "Low-light fix", "Brightens a dark photo, then removes the noise that brings out", "_brightened"),
    ERASE("erase", "Object eraser", "Paint over things you don't want; the AI fills the gap", "_erased");

    val lighting get() = this == RELIGHT || this == NEW_BG || this == RELIGHT_BG
    val usesBackground get() = this == NEW_BG || this == RELIGHT_BG
    val effect get() = this == PORTRAIT || this == MOTION || this == COLOUR_POP || this == TILT_SHIFT
    val needsMask get() = this != TILT_SHIFT   // of the cut-out modes: Tilt-shift needs depth only
    val usesUpscale get() = this == NEW_BG || this == RELIGHT_BG || this == ENHANCE || this == REMOVE_BG_UP
    val restore get() = this == DENOISE || this == LOWLIGHT
}

data class Params(
    val mode: Mode,
    val prompt: String,
    val negative: String,
    val lightDir: String = "left",
    val steps: Int = 16,
    val cfg: Float = 2.5f,
    val maxSide: Int = 512,
    val scale: Int = 2,
    val lightStrength: Float = 0.8f,
    val seed: Long = 42,
    val softness: Float = 0.5f,
    val lightColour: String = "#ffffff",
    val bgImage: Uri? = null,
    val subjectLight: String = "virtual",
    val maxOutput: Int = 4096,
    val strokes: List<Stroke> = emptyList(),   // Object eraser: what to remove
    val effectStrength: Float = 0.6f,
    val bokeh: Float = 0.5f,
    val motionAngle: Float = 0f,
    val motionStyle: String = "pan",
    val tiltFocus: Float = 0.6f,
)

class Output(val bitmap: Bitmap, val transparent: Boolean)

object Pipeline {
    private val masks = LinkedHashMap<String, FImg>()
    private val depths = LinkedHashMap<String, FImg>()

    // ----------------------------------------------------------------------- input
    /** Decodes a photo upright (EXIF applied), at most maxSide on the long side, software ARGB. */
    fun load(ctx: Context, uri: Uri, maxSide: Int): Bitmap {
        val src = ImageDecoder.createSource(ctx.contentResolver, uri)
        return ImageDecoder.decodeBitmap(src) { dec, info, _ ->
            dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            dec.isMutableRequired = false
            val w = info.size.width; val h = info.size.height
            val k = min(1f, maxSide.toFloat() / max(w, h))
            if (k < 1f) dec.setTargetSize(max(1, (w * k).roundToInt()), max(1, (h * k).roundToInt()))
        }.let { if (it.config != Bitmap.Config.ARGB_8888) it.copy(Bitmap.Config.ARGB_8888, false) else it }
    }

    // ----------------------------------------------------------------------- models
    /** Subject mask (BiRefNet: NPU program if this chip has one, else the CPU), 0..1 at <= 1024 px with the
     *  photo's aspect, cached per photo. */
    fun maskFor(key: String, img: Bitmap): FImg {
        masks[key]?.let { Job.report("Cutting out subject", detail = "cached"); return it }
        val inp = FImg.fromBitmap(img.scaledTo(1024, 1024))
        val mean = floatArrayOf(0.485f, 0.456f, 0.406f); val std = floatArrayOf(0.229f, 0.224f, 0.225f)
        val plane = 1024 * 1024
        val chw = FloatArray(3 * plane)
        for (i in 0 until plane) for (c in 0..2) chw[c * plane + i] = (inp.d[i * 3 + c] / 255f - mean[c]) / std[c]
        val pred = (if (npuCutout) try { cutoutNpu(chw) } catch (t: Throwable) {
            // the NPU program failed to load or run: CPU from now on (this app run)
            Job.log("Cut-out on the NPU failed, using the CPU: ${t.message}")
            npuCutoutFailed = true
            Models.release(Models.BIREFNET_NPU)
            null
        } else null) ?: cutoutCpu(chw)
        var lo = Float.MAX_VALUE; var hi = -Float.MAX_VALUE
        for (v in pred) { lo = min(lo, v); hi = max(hi, v) }
        if (lo < 0f || hi > 1f) {
            for (i in pred.indices) pred[i] = (1f / (1f + exp(-pred[i].coerceIn(-20f, 20f).toDouble()))).toFloat()
            lo = pred.min(); hi = pred.max()
        }
        for (i in pred.indices) pred[i] = (pred[i] - lo) / (hi - lo + 1e-8f)
        val (mw, mh) = Compositing.workSize(img.width, img.height)
        val m = FImg(1024, 1024, 1, pred).resize(mw, mh)
        if (masks.size > 20) masks.remove(masks.keys.first())
        masks[key] = m
        return m
    }

    private var npuCutoutFailed = false

    /** This phone has a usable NPU and the compiled cut-out program for its chip. */
    val npuCutout: Boolean get() = !npuCutoutFailed && !Models.cpuMode && Models.compiled(Models.BIREFNET_NPU)

    private fun runCutout(s: ai.onnxruntime.OrtSession, chw: FloatArray): FloatArray {
        val name = s.inputNames.first()
        val t = if (Models.inputIsHalf(s, name)) Models.f16(chw, 1, 3, 1024, 1024) else Models.f32(chw, 1, 3, 1024, 1024)
        return try {
            s.run(mapOf(name to t)).use { r -> Models.floats(r.get(r.size() - 1) as ai.onnxruntime.OnnxTensor) }
        } finally { t.close() }
    }

    private fun cutoutNpu(chw: FloatArray): FloatArray {
        // the NPU program is small (~0.2 GB) and loads in well under a second: kept loaded next to IC-Light
        Job.report("Loading cut-out model", detail = if (Models.loaded(Models.BIREFNET_NPU)) "" else "BiRefNet, NPU")
        val s = Models.npuSession(Models.BIREFNET_NPU)
        Job.report("Cutting out subject", detail = "BiRefNet on the NPU")
        return runCutout(s, chw)
    }

    private fun cutoutCpu(chw: FloatArray): FloatArray {
        Job.report("Loading cut-out model", detail = if (Models.loaded(Models.BIREFNET)) "" else "BiRefNet, ~5 s")
        // one big model in memory at a time: NPU programs (UNet ~1.7 GB) and the text encoder go first
        Models.releaseWhere { it != Models.BIREFNET && it != Models.DEPTH && it != Models.DEPTH_NPU }
        System.gc()
        android.util.Log.d("GlowJobMem", "released others | rss ${Job.rssMb()} MB")
        val s = Models.cpu(Models.BIREFNET)
        android.util.Log.d("GlowJobMem", "birefnet loaded | rss ${Job.rssMb()} MB")
        Job.report("Cutting out subject", detail = "BiRefNet on ${Runtime.getRuntime().availableProcessors()} CPU cores")
        val pred = runCutout(s, chw)
        // the cut-out model is ~1 GB; masks are cached, so free it for the big NPU models
        Models.release(Models.BIREFNET)
        return pred
    }

    /** Relative depth (Depth Anything V2 Small: NPU, else CPU), 0..1, larger = closer. */
    fun depthFor(key: String, img: Bitmap): FImg {
        depths[key]?.let { return it }
        if (!Models.cpuMode && !Models.loaded(Models.DEPTH_NPU) && !Models.compiled(Models.DEPTH_NPU))
            Job.report("Estimating depth", detail = "preparing it for the NPU, first time only (~1 min)")
        val npu = Models.depthNpu()
        Job.report("Estimating depth", detail = "Depth Anything V2 · ${if (npu != null) "NPU" else "CPU"}")
        val s = npu ?: Models.cpu(Models.DEPTH)
        val S = Models.DEPTH_SIDE
        val k = S.toFloat() / max(img.width, img.height)
        // NPU: fixed 518x518, long side fits, the short one is padded with edge pixels (cropped off after).
        // CPU: any size, long side 518, both sides multiples of 14.
        val dw = if (npu != null) min(S, max(1, (img.width * k).roundToInt())) else max(14, (img.width * k / 14).roundToInt() * 14)
        val dh = if (npu != null) min(S, max(1, (img.height * k).roundToInt())) else max(14, (img.height * k / 14).roundToInt() * 14)
        val iw = if (npu != null) S else dw; val ih = if (npu != null) S else dh
        val left = (iw - dw) / 2; val top = (ih - dh) / 2
        val x = FImg.fromBitmap(img.scaledTo(dw, dh))
        val mean = floatArrayOf(0.485f, 0.456f, 0.406f); val std = floatArrayOf(0.229f, 0.224f, 0.225f)
        val plane = iw * ih
        val chw = FloatArray(3 * plane)
        for (yy in 0 until ih) {
            val sy = (yy - top).coerceIn(0, dh - 1)
            for (xx in 0 until iw) {
                val si = sy * dw + (xx - left).coerceIn(0, dw - 1)
                val o = yy * iw + xx
                for (c in 0..2) chw[c * plane + o] = (x.d[si * 3 + c] / 255f - mean[c]) / std[c]
            }
        }
        val full = Models.run(s, mapOf("pixel_values" to (chw to longArrayOf(1, 3, ih.toLong(), iw.toLong()))))
        val d = FloatArray(dw * dh)
        for (yy in 0 until dh) System.arraycopy(full, (yy + top) * iw + left, d, yy * dw, dw)
        val lo = d.min(); val hi = d.max()
        for (i in d.indices) d[i] = (d[i] - lo) / (hi - lo + 1e-6f)
        val r = FImg(dw, dh, 1, d)
        if (depths.size > 20) depths.remove(depths.keys.first())
        depths[key] = r
        return r
    }

    /** Real-ESRGAN x4plus in 256 px tiles (NPU, or CPU in CPU mode). scale 2 = shrink by 2 first, then x4. */
    fun upscale(img: Bitmap, scale: Int, maxPixels: Long = 64_000_000L): Bitmap {
        var src = img
        if (scale == 2) src = img.scaledTo(max(1, img.width / 2), max(1, img.height / 2))
        while (src.width.toLong() * src.height * 16 > maxPixels) src = src.scaledTo(src.width * 3 / 4, src.height * 3 / 4)
        val T = Models.ESRGAN_TILE; val pad = 16; val core = T - 2 * pad
        val w = src.width; val h = src.height
        val out = Bitmap.createBitmap(w * 4, h * 4, Bitmap.Config.ARGB_8888)
        val s = if (Models.cpuMode) Models.cpu(Models.ESRGAN_CPU) else Models.npuSession(Models.ESRGAN)
        val tilesX = (w + core - 1) / core; val tilesY = (h + core - 1) / core
        val total = tilesX * tilesY
        val t0 = System.nanoTime()
        val inPx = IntArray(T * T)
        val chw = FloatArray(3 * T * T)
        var n = 0
        Job.report("Upscaling", 0, total, "Real-ESRGAN ${w}x$h -> ${w * 4}x${h * 4}")
        for (ty in 0 until tilesY) for (tx in 0 until tilesX) {
            val cx0 = tx * core; val cy0 = ty * core
            val cx1 = min(w, cx0 + core); val cy1 = min(h, cy0 + core)
            val ix0 = if (w <= T) 0 else (cx0 - pad).coerceIn(0, w - T)
            val iy0 = if (h <= T) 0 else (cy0 - pad).coerceIn(0, h - T)
            val rw = min(T, w - ix0); val rh = min(T, h - iy0)
            src.getPixels(inPx, 0, T, ix0, iy0, rw, rh)
            for (y in 0 until T) for (x in 0 until T) { // edge-extend if the image is smaller than a tile
                val p = inPx[min(y, rh - 1) * T + min(x, rw - 1)]
                val i = y * T + x
                chw[i] = ((p shr 16) and 255) / 255f
                chw[T * T + i] = ((p shr 8) and 255) / 255f
                chw[2 * T * T + i] = (p and 255) / 255f
            }
            val o = Models.run(s, mapOf("image" to (chw to longArrayOf(1, 3, T.toLong(), T.toLong()))))
            val O = T * 4
            val ox0 = (cx0 - ix0) * 4; val oy0 = (cy0 - iy0) * 4
            val ow = (cx1 - cx0) * 4; val oh = (cy1 - cy0) * 4
            val px = IntArray(ow * oh)
            for (y in 0 until oh) for (x in 0 until ow) {
                val i = (oy0 + y) * O + ox0 + x
                val r = (o[i] * 255f).roundToInt().coerceIn(0, 255)
                val g = (o[O * O + i] * 255f).roundToInt().coerceIn(0, 255)
                val b = (o[2 * O * O + i] * 255f).roundToInt().coerceIn(0, 255)
                px[y * ow + x] = (255 shl 24) or (r shl 16) or (g shl 8) or b
            }
            out.setPixels(px, 0, ow, cx0 * 4, cy0 * 4, ow, oh)
            n++
            val per = (System.nanoTime() - t0) / 1e9 / n
            Job.report("Upscaling", n, total, "tile $n/$total · ~%.0f s left".format(per * (total - n)))
        }
        if (Models.cpuMode) Models.release(Models.ESRGAN_CPU)   // low-memory phones: free it before compositing
        return out
    }

    // ----------------------------------------------------------------------- lighting modes
    private fun renderLighting(ctx: Context, key: String, orig: Bitmap, mask: FImg, p: Params, steps: Int,
                               upscaleBg: Boolean): Bitmap {
        if (p.mode == Mode.RELIGHT) {
            val depth = depthFor(key, orig)
            Job.report("Lighting", detail = "virtual light")
            return Compositing.virtualLight(orig, mask, depth, p.lightDir, p.lightStrength, p.softness, p.lightColour)
        }
        if (p.bgImage != null) { // the user's own background picture: no generation at all
            Job.report("Placing your background")
            val pic = load(ctx, p.bgImage, max(orig.width, orig.height) * 2)
            val bg = Compositing.fitCover(pic, orig.width, orig.height)
            var subject = orig
            if (p.mode == Mode.RELIGHT_BG) {
                val (d, col) = Compositing.estimateSceneLight(bg)
                Job.log("Light estimated from your background: from the ${d.replace('_', ' ')}, colour $col")
                val depth = depthFor(key, orig)
                Job.report("Lighting", detail = "matching your background (${d.replace('_', ' ')})")
                subject = Compositing.virtualLight(orig, mask, depth, d, p.lightStrength, p.softness, col)
            }
            Job.report("Compositing")
            return Compositing.compositeClean(subject, orig, bg, mask, cleanPlate = false)
        }
        val small = orig.fitInside(1024)
        val relit = IcLight.run(small, mask, p.prompt, p.negative, if (p.mode == Mode.NEW_BG) "none" else p.lightDir,
            steps, p.cfg, p.maxSide, p.seed)
        var bg = relit
        if (upscaleBg && p.scale > 1 && max(orig.width, orig.height) > max(relit.width, relit.height) * 1.5f) {
            bg = upscale(relit, 4) // sharpen the generated scene before stretching it to photo size
        }
        Job.report("Compositing")
        val subject = when {
            p.mode == Mode.NEW_BG -> orig
            p.subjectLight == "virtual" -> {
                val depth = depthFor(key, orig)
                Job.report("Lighting", detail = "virtual light")
                Compositing.virtualLight(orig, mask, depth, p.lightDir, p.lightStrength, p.softness, p.lightColour)
            }
            else -> Compositing.relightSubject(orig, relit, mask, p.lightStrength)
        }
        Job.report("Compositing")
        return Compositing.compositeClean(subject, orig, bg, mask, cleanPlate = true)
    }

    // ----------------------------------------------------------------------- camera effects
    /** mask is null only for Tilt-shift (no cut-out). */
    private fun renderEffect(key: String, orig: Bitmap, mask: FImg?, p: Params): Bitmap = when (p.mode) {
        Mode.PORTRAIT -> {
            val depth = depthFor(key, orig)
            Job.report("Lens blur", detail = "portrait")
            Effects.portrait(orig, mask!!, depth, p.effectStrength, p.bokeh)
        }
        Mode.TILT_SHIFT -> {
            val depth = depthFor(key, orig)
            Job.report("Tilt-shift blur", detail = "miniature")
            Effects.tiltShift(orig, depth, p.effectStrength, p.tiltFocus)
        }
        Mode.COLOUR_POP -> {
            Job.report("Colour pop")
            Effects.colourPop(orig, mask!!, p.effectStrength)
        }
        else -> {
            Job.report("Motion blur", detail = p.motionStyle)
            Effects.motion(orig, mask!!, p.effectStrength, p.motionAngle, p.motionStyle)
        }
    }

    private fun inputKey(uri: Uri, b: Bitmap) = "$uri@${b.width}x${b.height}"

    /** Runs one photo through the chosen mode. */
    fun process(ctx: Context, input: Uri, p: Params): Output {
        Job.report("Reading image")
        val orig = load(ctx, input, p.maxOutput)
        val alpha = FImg.alphaOf(orig)
        val key = inputKey(input, orig)
        if (p.mode == Mode.ERASE) {   // transparent photos stay transparent
            val out = Eraser.erase(orig, p.strokes)
            return if (alpha != null) Output(Compositing.withAlpha(out, alpha), true) else Output(out, false)
        }
        if (p.mode == Mode.ENHANCE) {
            val up = upscale(orig, max(2, p.scale))
            return if (alpha != null) Output(Compositing.withAlpha(up, alpha), true) else Output(up, false)
        }
        if (p.mode.restore) {
            val out = if (p.mode == Mode.DENOISE) Restore.denoise(orig) else Restore.lowlight(orig)
            return if (alpha != null) Output(Compositing.withAlpha(out, alpha), true) else Output(out, false)
        }
        if (!p.mode.needsMask) return Output(renderEffect(key, orig, null, p), false)
        val mask = alpha?.let { val (mw, mh) = Compositing.workSize(orig.width, orig.height); it.resize(mw, mh) }
            ?: maskFor(key, orig)
        if (alpha != null) Job.log("Using the photo's own transparency as the subject mask")
        return when (p.mode) {
            Mode.REMOVE_BG -> Output(Compositing.withAlpha(orig, mask), true)
            Mode.REMOVE_BG_UP -> {
                val up = upscale(orig, max(2, p.scale))
                Job.report("Scaling mask")
                Output(Compositing.withAlpha(up, mask), true)
            }
            Mode.PORTRAIT, Mode.MOTION, Mode.COLOUR_POP -> Output(renderEffect(key, orig, mask, p), false)
            else -> {
                val img = renderLighting(ctx, key, orig, mask, p, p.steps, upscaleBg = true)
                if (p.mode == Mode.RELIGHT && alpha != null) Output(Compositing.withAlpha(img, mask), true)
                else Output(img, false)
            }
        }
    }

    /** Fast look-ahead for the lighting and effect modes on a <= 1024 px copy. Relight and own-picture modes are
     *  deterministic, so they render one image; generated backgrounds use one image per seed (10 steps). */
    fun previews(ctx: Context, input: Uri, p: Params, seeds: List<Long>): List<Bitmap> {
        Job.report("Reading image")
        val orig = load(ctx, input, 1024)
        val alpha = FImg.alphaOf(orig)
        val key = inputKey(input, orig)
        if (!p.mode.needsMask) return listOf(renderEffect(key, orig, null, p))
        val mask = alpha?.let { val (mw, mh) = Compositing.workSize(orig.width, orig.height); it.resize(mw, mh) }
            ?: maskFor(key, orig)
        if (p.mode.effect) return listOf(renderEffect(key, orig, mask, p))
        val list = if (p.mode == Mode.RELIGHT || p.bgImage != null) seeds.take(1) else seeds
        return list.mapIndexed { i, seed ->
            Job.report("Preview", i, list.size, "variation $seed")
            val img = renderLighting(ctx, key, orig, mask, p.copy(seed = seed), steps = 10, upscaleBg = false)
            if (p.mode == Mode.RELIGHT && alpha != null) Compositing.withAlpha(img, mask) else img
        }
    }

    // ----------------------------------------------------------------------- saving
    fun displayName(ctx: Context, uri: Uri): String {
        ctx.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) return c.getString(0) ?: "photo"
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "photo"
    }

    /** Saves into Pictures/GlowJob; returns the new image's content Uri. */
    fun save(ctx: Context, out: Output, baseName: String, mode: Mode): Uri {
        Job.report("Saving")
        val stem = baseName.substringBeforeLast('.') + mode.suffix
        val png = out.transparent
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, stem + if (png) ".png" else ".jpg")
            put(MediaStore.Images.Media.MIME_TYPE, if (png) "image/png" else "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/GlowJob")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val r = ctx.contentResolver
        val uri = r.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("Could not create the output file")
        r.openOutputStream(uri)!!.use {
            out.bitmap.compress(if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 95, it)
        }
        values.clear(); values.put(MediaStore.Images.Media.IS_PENDING, 0)
        r.update(uri, values, null, null)
        return uri
    }
}

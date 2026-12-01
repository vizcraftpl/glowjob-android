package pl.vizcraft.glowjob

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job as CJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class Look(val name: String, val prompt: String, val c1: String, val c2: String, val desc: String)

const val DEFAULT_PROMPT = "soft warm bedroom lighting, moody cinematic photography, detailed background"
const val DEFAULT_NEG = "lowres, bad anatomy, plastic skin, oversaturated, blurry, watermark"

val LOOKS = listOf(
    Look("Warm bedroom", DEFAULT_PROMPT, "#ffb15e", "#4a2e22", "Cozy warm lamp light, moody shadows"),
    Look("Golden hour", "golden hour sunlight, outdoor park, warm backlight, bokeh, natural skin", "#ffd36e", "#c2552b", "Low warm sun, glowing rim light"),
    Look("Studio", "professional studio portrait, softbox lighting, clean grey backdrop, sharp focus", "#f4f4f4", "#6d6d6d", "Clean, even, neutral studio light"),
    Look("Neon night", "neon city street at night, cyberpunk pink and blue lights, cinematic, wet asphalt", "#ff4fb0", "#2457ff", "Pink and blue city neon at night"),
    Look("Window light", "soft natural window light, bright minimal interior, airy, natural skin tones", "#eef6ff", "#9db6d4", "Bright, soft, airy daylight"),
    Look("Beach sunset", "beach at sunset, orange sky, ocean in background, warm rim light", "#ff9752", "#6c3a86", "Orange sky, warm backlight"),
    Look("Candlelight", "warm candlelight, dark cozy room, soft flickering orange light, intimate mood", "#ffae42", "#2a1608", "Warm candles, dark intimate mood"),
    Look("Moonlight", "cool blue moonlight, night scene, soft silver light, deep shadows", "#b8cfff", "#0d1730", "Cool silver-blue night light"),
    Look("Overcast", "soft overcast daylight, diffuse light, no harsh shadows, muted outdoor colours", "#dfe3e8", "#7d8590", "Soft, shadowless cloudy daylight"),
    Look("Fireplace", "cozy fireplace glow, warm orange firelight, dark living room", "#ff7a2e", "#2b0f05", "Warm orange firelight"),
    Look("Spotlight", "dramatic single spotlight, dark background, high contrast stage lighting", "#ffffff", "#050505", "One hard spotlight, high contrast"),
    Look("Blue hour", "blue hour twilight, cool blue ambient light, warm city lights glowing in the distance", "#7aa6ff", "#1b2547", "Cool twilight with a warm city glow"),
    Look("Club lights", "nightclub lighting, purple and magenta lights, light haze, colourful stage lights", "#c03cff", "#ff2e7a", "Purple and magenta party lights"),
    Look("Rim light", "strong backlight, bright rim light outlining the subject, dark background, cinematic", "#fff3d6", "#121212", "Bright outline from behind, dark front"),
)

val LIGHT_PHRASES = mapOf(
    "Warm bedroom" to "soft warm lamp light, moody cinematic lighting",
    "Golden hour" to "golden hour sunlight, warm backlight, glowing rim light",
    "Studio" to "professional softbox studio lighting, even neutral light",
    "Neon night" to "pink and blue neon lighting, cinematic night light",
    "Window light" to "soft natural window daylight, bright and airy",
    "Beach sunset" to "warm orange sunset light, golden rim light",
    "Candlelight" to "warm flickering candlelight, soft orange glow, deep shadows",
    "Moonlight" to "cool blue moonlight, soft silver light",
    "Overcast" to "soft overcast daylight, diffuse shadowless light",
    "Fireplace" to "warm orange firelight glow",
    "Spotlight" to "single dramatic spotlight, high contrast",
    "Blue hour" to "cool blue twilight light with warm accents",
    "Club lights" to "purple and magenta club lights, colourful light haze",
    "Rim light" to "strong backlight, bright rim light outlining the subject",
)
// scene places (the look owns the lighting): SCENE_TILES in MainScreen.kt

/** Share of one image's time (0..1) that each stage covers, per mode (drives the overall bar). */
private val GEN = mapOf("Reading image" to (0f to 0.02f), "Loading cut-out model" to (0.02f to 0.05f),
    "Cutting out subject" to (0.05f to 0.15f), "Loading IC-Light" to (0.15f to 0.2f),
    "Preparing diffusion" to (0.2f to 0.25f), "Diffusion" to (0.25f to 0.62f), "Decoding image (VAE)" to (0.62f to 0.65f),
    "Upscaling" to (0.65f to 0.9f), "Estimating depth" to (0.9f to 0.92f), "Lighting" to (0.92f to 0.95f),
    "Compositing" to (0.95f to 0.98f), "Placing your background" to (0.3f to 0.6f), "Saving" to (0.98f to 1f))
val STAGES: Map<Mode, Map<String, Pair<Float, Float>>> = mapOf(
    Mode.RELIGHT to mapOf("Reading image" to (0f to 0.05f), "Loading cut-out model" to (0.05f to 0.12f),
        "Cutting out subject" to (0.12f to 0.55f), "Estimating depth" to (0.55f to 0.7f), "Lighting" to (0.7f to 0.95f),
        "Saving" to (0.95f to 1f)),
    Mode.NEW_BG to GEN, Mode.RELIGHT_BG to GEN,
    Mode.REMOVE_BG to mapOf("Reading image" to (0f to 0.05f), "Loading cut-out model" to (0.05f to 0.2f),
        "Cutting out subject" to (0.2f to 0.9f), "Saving" to (0.9f to 1f)),
    Mode.REMOVE_BG_UP to mapOf("Reading image" to (0f to 0.03f), "Loading cut-out model" to (0.03f to 0.08f),
        "Cutting out subject" to (0.08f to 0.3f), "Upscaling" to (0.3f to 0.92f), "Scaling mask" to (0.92f to 0.95f),
        "Saving" to (0.95f to 1f)),
    Mode.ENHANCE to mapOf("Reading image" to (0f to 0.03f), "Upscaling" to (0.03f to 0.95f), "Saving" to (0.95f to 1f)),
    Mode.ERASE to mapOf("Reading image" to (0f to 0.05f), "Loading eraser model" to (0.05f to 0.15f),
        "Erasing" to (0.15f to 0.95f), "Saving" to (0.95f to 1f)),
    Mode.PORTRAIT to mapOf("Reading image" to (0f to 0.05f), "Loading cut-out model" to (0.05f to 0.12f),
        "Cutting out subject" to (0.12f to 0.5f), "Estimating depth" to (0.5f to 0.6f), "Lens blur" to (0.6f to 0.95f),
        "Saving" to (0.95f to 1f)),
    Mode.MOTION to mapOf("Reading image" to (0f to 0.05f), "Loading cut-out model" to (0.05f to 0.12f),
        "Cutting out subject" to (0.12f to 0.55f), "Motion blur" to (0.55f to 0.95f), "Saving" to (0.95f to 1f)),
    Mode.COLOUR_POP to mapOf("Reading image" to (0f to 0.05f), "Loading cut-out model" to (0.05f to 0.15f),
        "Cutting out subject" to (0.15f to 0.8f), "Colour pop" to (0.8f to 0.95f), "Saving" to (0.95f to 1f)),
    Mode.TILT_SHIFT to mapOf("Reading image" to (0f to 0.05f), "Estimating depth" to (0.05f to 0.3f),
        "Tilt-shift blur" to (0.3f to 0.95f), "Saving" to (0.95f to 1f)),
    Mode.DENOISE to mapOf("Reading image" to (0f to 0.03f), "Denoising" to (0.03f to 0.95f), "Saving" to (0.95f to 1f)),
    Mode.LOWLIGHT to mapOf("Reading image" to (0f to 0.03f), "Brightening" to (0.03f to 0.1f),
        "Denoising" to (0.1f to 0.95f), "Saving" to (0.95f to 1f)),
)

/** One line of the setup screen: a model file and, for NPU models, its compiled program. */
data class SetupItem(val group: String, val file: String, val npu: Boolean, val optional: Boolean = false)

/** What the setup screen checks: NPU programs on phones with a usable NPU, the CPU model set otherwise. */
val SETUP_ITEMS: List<SetupItem> get() = if (Models.cpuMode) CPU_ITEMS else NPU_ITEMS

private val CPU_ITEMS: List<SetupItem> = listOf(
    SetupItem("Cut-out (BiRefNet, CPU)", Models.BIREFNET, false),
    SetupItem("Depth (Depth Anything V2, CPU)", Models.DEPTH, false),
    SetupItem("Text encoder (CLIP, CPU)", Models.TEXT, false),
    SetupItem("Tokenizer", Models.VOCAB, false), SetupItem("Tokenizer", Models.MERGES, false),
    SetupItem("Upscaler (Real-ESRGAN, CPU)", Models.ESRGAN_CPU, false),
    SetupItem("Denoise (NAFNet, CPU)", Models.DENOISE_CPU, false, optional = true),
    SetupItem("Low-light fix (CPU)", Models.LOWLIGHT_CPU, false, optional = true),
    SetupItem("IC-Light (CPU, int8)", Models.UNET_CPU, false),
    SetupItem("IC-Light (CPU, int8)", Models.VAE_ENC_CPU, false),
    SetupItem("IC-Light (CPU, int8)", Models.VAE_DEC_CPU, false),
    SetupItem("Object eraser (MI-GAN, CPU)", Eraser.MODEL, false, optional = true),
)

private val NPU_ITEMS: List<SetupItem> = buildList {
    add(SetupItem("Cut-out (BiRefNet, CPU)", Models.BIREFNET, false))
    // optional: phones whose model pack predates it keep cutting out on the CPU
    add(SetupItem("Cut-out (BiRefNet, NPU)", Models.BIREFNET_NPU, true, optional = true))
    add(SetupItem("Depth (Depth Anything V2, NPU)", Models.DEPTH, false))
    add(SetupItem("Text encoder (CLIP, CPU)", Models.TEXT, false))
    add(SetupItem("Tokenizer", Models.VOCAB, false)); add(SetupItem("Tokenizer", Models.MERGES, false))
    add(SetupItem("Upscaler (Real-ESRGAN, NPU)", Models.ESRGAN, true))
    add(SetupItem("Object eraser (MI-GAN, NPU)", Eraser.MODEL, true, optional = true))
    add(SetupItem("Denoise (NAFNet, NPU)", Models.DENOISE, true, optional = true))
    add(SetupItem("Low-light fix (NPU)", Models.LOWLIGHT, true, optional = true))
    for (c in Models.CANVASES) {
        val opt = c.batch == 1
        val g = "IC-Light ${c.label}" + if (opt) " (Detail 768, optional)" else " (Detail 512)"
        add(SetupItem(g, Models.unet(c), true, opt))
        add(SetupItem(g, Models.vaeEnc(c), true, opt))
        add(SetupItem(g, Models.vaeDec(c), true, opt))
    }
}

class AppState(app: Application) : AndroidViewModel(app) {
    private val ctx get() = getApplication<Application>()

    // --- input / output
    var input by mutableStateOf<Uri?>(null)
    var inputName by mutableStateOf("")
    var original by mutableStateOf<Bitmap?>(null)
    var result by mutableStateOf<Bitmap?>(null)
    var resultTransparent by mutableStateOf(false)
    var resultUri by mutableStateOf<Uri?>(null)
    var resultLabel by mutableStateOf("")
    var showResult by mutableStateOf(true)
    val previews = mutableStateListOf<Bitmap>()
    val previewSeeds = mutableStateListOf<Long>()

    // --- settings
    var mode by mutableStateOf(Mode.RELIGHT_BG)
    var look by mutableStateOf("Golden hour")
    var customPrompt by mutableStateOf("")
    var negative by mutableStateOf(DEFAULT_NEG)
    var lightDir by mutableStateOf("left")
    var strength by mutableStateOf(0.8f)
    var softness by mutableStateOf(0.5f)
    var seed by mutableStateOf(42L)
    var detail by mutableStateOf(512)
    var steps by mutableStateOf(16)
    var cfg by mutableStateOf(2.5f)
    var scene by mutableStateOf("rooftop terrace")
    var bgPic by mutableStateOf<Uri?>(null)
    var bgPicName by mutableStateOf("")
    var subjectLight by mutableStateOf("virtual")
    var scale by mutableStateOf(2)
    var maxOutput by mutableStateOf(4096)
    var effectStrength by mutableStateOf(0.6f)
    var bokeh by mutableStateOf(0.5f)
    var motionAngle by mutableStateOf(0f)
    var motionStyle by mutableStateOf("pan")
    var tiltFocus by mutableStateOf(0.6f)

    // --- job state
    var running by mutableStateOf(false)
    var stage by mutableStateOf("Ready")
    var stepFrac by mutableStateOf<Float?>(null)
    var overall by mutableStateOf(0f)
    var detailText by mutableStateOf("")
    var elapsed by mutableStateOf(0L)
    val log = mutableStateListOf<String>()
    var live = false
    private var liveJob: CJob? = null
    private var tickJob: CJob? = null

    // --- setup
    var setupTick by mutableStateOf(0)
    var compiling by mutableStateOf<String?>(null)

    // --- model download (ModelDownload.kt)
    var dlState by mutableStateOf("")   // "", "waiting", "running", "done", "failed"
    var dlDone by mutableStateOf(0L)
    var dlTotal by mutableStateOf(0L)
    var dlFile by mutableStateOf("")
    var dlBps by mutableStateOf(0L)
    var dlError by mutableStateOf("")
    var dlWith768 by mutableStateOf(true)   // "optional" files in the manifest (none since weight sharing)
    var dlMobile by mutableStateOf(false)
    val downloadAvailable get() = ModelSource.url(ctx).isNotBlank()

    /** Required models missing (the Setup list for this phone's mode). */
    fun modelsMissing() = SETUP_ITEMS.filter { !it.optional }.any { !Models.available(it.file) } ||
        SETUP_ITEMS.filter { it.npu && !it.optional }.any { !Models.compiled(it.file) }

    fun startDownload() = ModelSource.start(ctx, dlWith768, dlMobile, replace = true)
    fun stopDownload() = ModelSource.stop(ctx)

    private fun watchDownload() = viewModelScope.launch {
        WorkManager.getInstance(ctx).getWorkInfosForUniqueWorkFlow(ModelSource.WORK).collect { infos ->
            val w = infos.lastOrNull() ?: return@collect
            when (w.state) {
                WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> dlState = "waiting"
                WorkInfo.State.RUNNING -> {
                    dlState = "running"
                    val p = w.progress
                    if (p.keyValueMap.isNotEmpty()) {
                        dlDone = p.getLong("done", 0); dlTotal = p.getLong("total", 0)
                        dlFile = p.getString("file").orEmpty(); dlBps = p.getLong("bps", 0)
                    }
                }
                WorkInfo.State.SUCCEEDED -> if (dlState != "done") {
                    dlState = "done"; dlDone = w.outputData.getLong("total", dlTotal); dlTotal = dlDone
                    Models.releaseWhere { true }
                    Models.enableNpuIfInstalled()
                    if (!Models.cpuMode) scale = 2
                    setupTick++
                }
                WorkInfo.State.FAILED -> { dlState = "failed"; dlError = w.outputData.getString("error") ?: "failed" }
                WorkInfo.State.CANCELLED -> dlState = ""
            }
        }
    }

    init {
        Models.init(ctx)
        watchDownload()
        // first start without models: fetch them (Wi-Fi only; the Setup screen can stop it or allow mobile data)
        if (downloadAvailable && modelsMissing() && !ModelSource.declined(ctx))
            ModelSource.start(ctx, with768 = false, mobileData = false, replace = false)
        // CPU mode: sharpening the generated background is slow there (69 s on the Motorola's CPU, minutes on an
        // A70); off by default, the Output tab can still turn it on
        if (Models.cpuMode) scale = 1
        Job.logger = { m -> viewModelScope.launch(Dispatchers.Main) { log.add(m); if (log.size > 200) log.removeAt(0) } }
        log.add("Chip: ${Models.soc ?: "unknown"} - " + when {
            !Models.cpuMode -> "NPU ready: Hexagon (QNN), programs in npu/${Models.soc}"
            Models.npu == null -> "CPU mode (${Models.npuError})"
            else -> "CPU mode (no NPU programs for this chip)"
        })
    }

    val deterministic get() = mode == Mode.RELIGHT || mode.effect || (mode.usesBackground && bgPic != null)
    fun lookOf(name: String) = LOOKS.firstOrNull { it.name == name }
    val lightColour get() = lookOf(look)?.c1 ?: "#ffffff"

    fun composePrompt(): String {
        val base = customPrompt.ifBlank { lookOf(look)?.prompt ?: DEFAULT_PROMPT }
        val sc = scene.trim()
        return when {
            mode == Mode.NEW_BG -> "${sc.ifEmpty { "natural indoor room" }}, detailed background, high quality photo"
            mode == Mode.RELIGHT_BG && sc.isNotEmpty() ->
                "$sc, ${if (customPrompt.isNotBlank()) customPrompt else LIGHT_PHRASES[look] ?: base}, detailed background, high quality photo"
            else -> base
        }
    }

    fun params(seedOverride: Long = seed) = Params(
        mode = mode, prompt = composePrompt(), negative = negative, lightDir = lightDir, steps = steps, cfg = cfg,
        maxSide = detail, scale = scale, lightStrength = strength, seed = seedOverride, softness = softness,
        lightColour = lightColour, bgImage = if (mode.usesBackground) bgPic else null, subjectLight = subjectLight,
        maxOutput = maxOutput, effectStrength = effectStrength, bokeh = bokeh, motionAngle = motionAngle,
        motionStyle = motionStyle, tiltFocus = tiltFocus, strokes = if (mode == Mode.ERASE) strokes.toList() else emptyList(),
    )

    // ----------------------------------------------------------------------- input
    // --- object eraser: brush strokes on the current photo
    val strokes = mutableStateListOf<Stroke>()
    var brush by mutableStateOf(0.03f)   // radius, share of the photo's long side
    var unpaint by mutableStateOf(false)   // brush takes paint away instead
    val canErase get() = strokes.any { it.paint }

    fun openPhoto(uri: Uri) {
        input = uri
        strokes.clear()
        inputName = Pipeline.displayName(ctx, uri)
        result = null; resultUri = null; resultLabel = ""; previews.clear(); live = false
        viewModelScope.launch(Dispatchers.IO) {
            val b = runCatching { Pipeline.load(ctx, uri, 1600) }.getOrNull()
            withContext(Dispatchers.Main) { original = b; showResult = false }
        }
    }

    fun setBackground(uri: Uri?) {
        bgPic = uri
        bgPicName = uri?.let { Pipeline.displayName(ctx, it) } ?: ""
        live = false
    }

    fun continueWithResult() {
        val u = resultUri ?: return
        openPhoto(u)
    }

    // ----------------------------------------------------------------------- running jobs
    private fun startJob(label: String, work: suspend () -> Unit) {
        if (running) return
        running = true; Job.cancelRequested = false
        stage = label; stepFrac = null; overall = 0f; detailText = ""; elapsed = 0
        val t0 = System.currentTimeMillis()
        tickJob = viewModelScope.launch { while (true) { elapsed = (System.currentTimeMillis() - t0) / 1000; delay(500) } }
        val ranges = STAGES[mode] ?: emptyMap()
        Job.listener = { p ->
            viewModelScope.launch(Dispatchers.Main) {
                stage = p.stage
                detailText = p.detail
                stepFrac = if (p.done != null && p.total != null && p.total > 0) p.done.toFloat() / p.total else null
                ranges[p.stage]?.let { (a, b) -> overall = a + (b - a) * (stepFrac ?: 0f) }
            }
        }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.Default) { work() }
                stage = "Done"; overall = 1f
            } catch (c: Cancelled) {
                stage = "Cancelled"; log.add("Cancelled")
            } catch (t: Throwable) {
                stage = "Error"; detailText = t.message ?: t.toString()
                log.add("Error: ${t.message ?: t}")
                android.util.Log.e("GlowJob", "job failed", t)
            } finally {
                running = false; stepFrac = null
                tickJob?.cancel()
                Job.listener = null
                setupTick++
            }
        }
    }

    fun cancel() { Job.cancelRequested = true; stage = "Cancelling…" }

    fun process() {
        val uri = input ?: return
        val p = params()
        live = false
        startJob("Starting") {
            val t = System.currentTimeMillis()
            val out = Pipeline.process(ctx, uri, p)
            val saved = Pipeline.save(ctx, out, inputName, p.mode)
            withContext(Dispatchers.Main) {
                result = out.bitmap; resultTransparent = out.transparent; resultUri = saved; showResult = true
                resultLabel = "Saved to Pictures/GlowJob · ${out.bitmap.width}x${out.bitmap.height}"
                previews.clear()
                log.add("${p.mode.label}: done in ${(System.currentTimeMillis() - t) / 1000} s")
            }
        }
    }

    fun preview(count: Int) {
        val uri = input ?: return
        val seeds = if (count == 1) listOf(seed) else List(count) { seed + it * 1000L + 1 }.let { listOf(seed) + it.drop(1) }
        val p = params()
        startJob("Preview") {
            val imgs = Pipeline.previews(ctx, uri, p, seeds)
            withContext(Dispatchers.Main) {
                previews.clear(); previewSeeds.clear()
                if (imgs.size == 1) {
                    result = imgs[0]; resultTransparent = imgs[0].hasAlpha(); resultUri = null; showResult = true
                    live = deterministic
                    resultLabel = if (live) "Preview · sliders update it live · Process for full size"
                                  else "Preview · variation ${seeds[0]} · fast draft · Process for full quality"
                } else {
                    previews.addAll(imgs); previewSeeds.addAll(seeds.take(imgs.size))
                    resultLabel = "Tap a variation to use it"
                }
            }
        }
    }

    fun useVariation(i: Int) {
        seed = previewSeeds[i]
        result = previews[i]; resultUri = null; showResult = true
        resultLabel = "Variation $seed selected · Process for full quality"
        previews.clear()
    }

    /** After a fast deterministic preview, re-render when a light control changes. */
    fun onLightChanged() {
        if (!live || running || !deterministic) return
        liveJob?.cancel()
        liveJob = viewModelScope.launch { delay(450); if (!running) preview(1) }
    }

    // ----------------------------------------------------------------------- sharing
    /** Uri other apps can read: the saved file, or a temporary PNG of the preview. */
    fun shareableResult(): Uri? {
        resultUri?.let { return it }
        val b = result ?: return null
        val f = File(ctx.cacheDir, "preview_${System.currentTimeMillis()}.png")
        f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
    }

    fun intentFor(action: String, uri: Uri): Intent {
        val i = Intent(action).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        if (action == Intent.ACTION_SEND) i.setType("image/*").putExtra(Intent.EXTRA_STREAM, uri)
        else i.setDataAndType(uri, "image/*")
        return Intent.createChooser(i, null)
    }

    /** adb test hook (debug builds): waits for the photo to load, then runs the action and logs "TEST ...". */
    fun runTest(action: String, optional: Boolean) {
        viewModelScope.launch {
            while (running) delay(200)
            if (action != "compile") { var n = 0; while (original == null && n++ < 50) delay(100) }
            val t = System.currentTimeMillis()
            Job.log("TEST start $action ${mode.key}")
            when (action) {
                "compile" -> compileAll(optional)
                "preview" -> preview(1)
                "variations" -> preview(4)
                else -> process()
            }
            delay(300)
            while (running) delay(200)
            Job.log("TEST end $action ${mode.key} stage=$stage in ${(System.currentTimeMillis() - t) / 1000} s $detailText")
        }
    }

    // ----------------------------------------------------------------------- setup
    fun compileAll(includeOptional: Boolean) {
        val cand = SETUP_ITEMS.filter { it.npu && (includeOptional || !it.optional || it.file == Models.BIREFNET_NPU) && Models.present(it.file) && !Models.compiled(it.file) }
        // the 1.7 GB UNet needs more memory to compile than a phone has: it is compiled on the PC (compile_for_phone.py)
        val (big, todo) = cand.partition { it.file.startsWith("unet_npu/") }
        big.forEach { log.add("${it.file}: too big to compile on the phone - run compile_for_phone.py + push_models.ps1 on the PC") }
        if (todo.isEmpty()) { log.add("Nothing to compile on the phone"); return }
        startJob("Compiling for NPU") {
            todo.forEachIndexed { i, item ->
                withContext(Dispatchers.Main) { compiling = item.file }
                val t = System.currentTimeMillis()
                Job.report("Compiling for NPU", i, todo.size, "${item.file} (${i + 1}/${todo.size}) - large models take minutes")
                Models.releaseWhere { true }
                Models.compile(item.file)
                Job.log("Compiled ${item.file} in ${(System.currentTimeMillis() - t) / 1000} s")
                withContext(Dispatchers.Main) { setupTick++ }
            }
            Job.report("Compiling for NPU", todo.size, todo.size, "all done")
            withContext(Dispatchers.Main) { compiling = null }
        }
    }

    /** Copies a package's models folder (picked with the system folder picker) into the app's models folder.
     *  Files already there with the same size are skipped, so an interrupted import can just be repeated. */
    fun importModels(tree: Uri) {
        startJob("Importing models") {
            val root = androidx.documentfile.provider.DocumentFile.fromTreeUri(ctx, tree) ?: error("Can't open that folder")
            val src = root.findFile("models")?.takeIf { it.isDirectory } ?: root
            if (src.findFile("text_encoder.onnx") == null)
                error("No models found there - pick the package folder (the one with the models folder inside)")
            // a package holds NPU programs for several chips (npu/<SoC>) and the CPU set: take only what this phone uses
            val pack = Models.soc?.let { s -> src.findFile("npu")?.listFiles()?.firstOrNull { it.name.equals(s, true) } }
            if (pack != null) Job.log("Importing the NPU programs for ${pack.name}")
            else Job.log("No NPU programs for ${Models.soc ?: "this chip"} in that package - importing the CPU set")
            val files = ArrayList<Pair<String, androidx.documentfile.provider.DocumentFile>>()
            fun walk(d: androidx.documentfile.provider.DocumentFile, rel: String) {
                for (f in d.listFiles()) {
                    val r = if (rel.isEmpty()) f.name!! else "$rel/${f.name}"
                    if (f.isDirectory) {
                        if (r == "npu") { pack?.let { walk(it, "npu/${Models.soc}") }; continue }
                        if (r == "cpu" && pack != null) continue
                        walk(f, r)
                    } else files.add(r to f)
                }
            }
            walk(src, "")
            // checksums from the package's manifest.json: a same-size file on the phone can still be an older
            // version (per-size NPU programs and their weight-shared replacements have the same size)
            val sums = try {
                src.findFile("manifest.json")?.let { m -> ctx.contentResolver.openInputStream(m.uri)!!.use { it.readBytes().decodeToString() } }
                    ?.let { Manifest.parse(it) }?.associate { it.path to it.sha256 }
            } catch (e: Exception) { null }.orEmpty()
            fun pkgPath(rel: String) = if (pack != null && rel.startsWith("npu/${Models.soc}/")) "npu/${pack.name}/" + rel.removePrefix("npu/${Models.soc}/") else rel
            val total = files.sumOf { it.second.length() }
            var done = 0L
            val t0 = System.nanoTime()
            val buf = ByteArray(8 shl 20)
            for ((rel, f) in files) {
                val dst = File(Models.dir, rel)
                if (dst.exists() && dst.length() == f.length() && sums[pkgPath(rel)].let { it == null || it == sha256(dst) }) {
                    done += f.length(); continue
                }
                dst.parentFile?.mkdirs()
                val tmp = File(dst.path + ".part")
                ctx.contentResolver.openInputStream(f.uri)!!.use { inp ->
                    tmp.outputStream().use { out ->
                        while (true) {
                            val n = inp.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            val mbs = done / 1e6 / ((System.nanoTime() - t0) / 1e9).coerceAtLeast(0.1)
                            Job.report("Importing models", (done shr 20).toInt(), (total shr 20).toInt(),
                                "$rel · %.0f MB/s".format(mbs))
                        }
                    }
                }
                dst.delete()
                if (!tmp.renameTo(dst)) error("Can't save $rel")
            }
            Models.releaseWhere { true }
            // a package without this chip's NPU programs never deletes the ones already on the phone
            if (pack != null || !Models.hasNpuPack()) removeOtherSets(pack == null)
            removeStaleModels(pack == null, files.map { it.first })
            Job.log("Imported ${files.size} files (${total / 1_000_000} MB) - restart GlowJob to switch to them")
        }
    }

    /** Deletes the source models whose NPU programs exist (frees ~1.7 GB per UNet). */
    fun freeSpace(): Long {
        var freed = 0L
        for (it in SETUP_ITEMS) if (it.npu && Models.compiled(it.file)) {
            for (f in listOf(Models.file(it.file), File(Models.file(it.file).path + ".data"))) {
                if (f.exists()) { freed += f.length(); f.delete() }
            }
        }
        setupTick++
        return freed
    }
}

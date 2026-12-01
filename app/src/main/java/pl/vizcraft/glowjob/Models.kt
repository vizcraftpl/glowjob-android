package pl.vizcraft.glowjob

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtEpDevice
import ai.onnxruntime.OrtHardwareDevice
import ai.onnxruntime.OrtSession
import android.content.Context
import android.system.Os
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer

/** A working size IC-Light (UNet + VAE) is compiled for. batch 2 = both guidance passes at once. */
data class Canvas(val w: Int, val h: Int, val batch: Int) {
    val label get() = "${w}x$h"
}

/** Model files on the phone, in the app's external files dir:
 *    models/                  shared by every phone (cut-out, depth, text encoder, tokenizer)
 *    models/npu/<SoC>/        NPU programs - compiled per chip (Build.SOC_MODEL, e.g. SM8845)
 *    models/cpu/              CPU set (int8 IC-Light, Real-ESRGAN) for chips without NPU programs
 *  The APK is the same for all phones; which set is used is decided here from the phone's chip. */
object Models {
    lateinit var dir: File
    val env: OrtEnvironment by lazy {
        // no usage telemetry (its auto-start provider is removed in AndroidManifest.xml too)
        OrtEnvironment.getEnvironment().also { e -> try { e.setTelemetry(false) } catch (t: Throwable) {} }
    }
    var npu: OrtEpDevice? = null
        private set
    var npuError: String = ""
        private set

    const val BIREFNET = "birefnet-general-lite-dc.onnx"  // lite + native DeformConv: 1.6 GB peak instead of ~6 GB
    const val DEPTH = "depth.onnx"
    const val TEXT = "text_encoder.onnx"
    const val VOCAB = "tokenizer/vocab.json"
    const val MERGES = "tokenizer/merges.txt"
    const val ESRGAN = "realesrgan_x4_256.onnx"            // NPU program name (npu/<SoC>/realesrgan_x4_256.npu_ctx*)
    const val ESRGAN_CPU = "cpu/realesrgan_x4_256.onnx"
    const val ESRGAN_TILE = 256
    // Denoise / Low-light fix (export_restore_models.py, compile_restore.py in the PC repo)
    const val DENOISE = "restore_npu/nafnet_denoise_1024.onnx"       // NPU program: npu/<SoC>/restore_npu/
    const val DENOISE_CPU = "cpu/restore/nafnet_denoise_1024.onnx"
    const val LOWLIGHT = "restore_npu/lowlight_curves_256.onnx"      // NPU program
    const val LOWLIGHT_CPU = "restore/lowlight_curves_256.onnx"      // tiny, shared by every phone

    val CANVASES = listOf(Canvas(384, 512, 2), Canvas(512, 384, 2), Canvas(576, 768, 1), Canvas(768, 576, 1))

    // CPU mode (phones without a usable NPU): int8 UNet + fp32 VAE with dynamic sizes (export_phone_cpu_models.py)
    const val UNET_CPU = "cpu/unet_cpu.onnx"
    const val VAE_ENC_CPU = "cpu/vae_enc.onnx"
    const val VAE_DEC_CPU = "cpu/vae_dec.onnx"

    /** This phone's chip, e.g. SM8845 (Android 12+; older phones report none and use the CPU set). */
    val soc: String? = if (android.os.Build.VERSION.SDK_INT >= 31) android.os.Build.SOC_MODEL?.takeIf { it.isNotBlank() } else null

    /** Where this chip's NPU programs live. */
    val npuDir: File get() = File(dir, "npu/${soc ?: "unknown"}")

    /** NPU programs for this chip are installed (or NPU source models to compile them from - developer setup). */
    fun hasNpuPack() = soc != null && (npuDir.isDirectory || File(dir, "unet_npu").isDirectory)

    /** Everything on the CPU: no usable NPU, or no NPU programs for this chip. */
    val cpuMode: Boolean get() = npu == null || !hasNpuPack()

    fun unet(c: Canvas) = "unet_npu/unet_${c.label}${if (c.batch == 1) "_b1" else ""}.onnx"
    fun vaeEnc(c: Canvas) = "vae_npu/vae_enc_${c.label}.onnx"
    fun vaeDec(c: Canvas) = "vae_npu/vae_dec_${c.label}.onnx"

    fun file(name: String) = File(dir, name)
    fun ctxFile(name: String) = File(npuDir, name.removeSuffix(".onnx") + ".npu_ctx.onnx")
    fun ctxBin(name: String) = File(npuDir, name.removeSuffix(".onnx") + ".npu_ctx_qnn.bin")

    /** NPU program exists: its .npu_ctx.onnx and the _qnn.bin it references. Programs compiled with weight
     *  sharing (compile_for_phone.py --shared) all reference the first size's .bin, e.g. every UNet size
     *  uses unet_384x512.npu_ctx_qnn.bin. */
    fun compiled(name: String): Boolean {
        val ctx = ctxFile(name)
        if (!ctx.exists()) return false
        return referencedBin(ctx)?.exists() ?: ctxBin(name).exists()
    }

    private val binRef = Regex("""[A-Za-z][A-Za-z0-9_.-]*_qnn\.bin""")
    private fun referencedBin(ctx: File): File? = try {
        binRef.find(String(ctx.readBytes(), Charsets.ISO_8859_1))?.let { File(ctx.parentFile, it.value) }
    } catch (e: Exception) { null }

    /** Source model present (and, for big models, its external weights). */
    fun present(name: String): Boolean {
        val f = file(name)
        if (!f.exists()) return false
        val data = File(f.path + ".data")
        return !name.startsWith("unet_npu/") && !name.startsWith("vae_npu/") && !name.startsWith("cpu/vae_") ||
            data.exists()
    }

    /** Usable: compiled, or a source to compile from. */
    fun available(name: String) = compiled(name) || present(name)

    fun init(ctx: Context) {
        if (::dir.isInitialized) return
        dir = File(ctx.getExternalFilesDir(null), "models").apply { mkdirs() }
        appCtx = ctx.applicationContext
        migrateLegacyLayout()
        if (!hasNpuPack() && File(dir, "cpu").isDirectory) {   // CPU set: don't even load Qualcomm's NPU libraries
            npuError = "no NPU programs for ${soc ?: "this chip"}"
            return
        }
        registerNpu()
    }

    private var appCtx: Context? = null
    private var npuTried = false

    /** After a download brought NPU programs: turn the NPU on without restarting the app. */
    fun enableNpuIfInstalled() {
        if (npu == null && !npuTried && hasNpuPack()) registerNpu()
    }

    @Synchronized
    private fun registerNpu() {
        if (npuTried) return
        npuTried = true
        val ctx = appCtx ?: return
        try {
            val libDir = ctx.applicationInfo.nativeLibraryDir
            Os.setenv("ADSP_LIBRARY_PATH",
                "$libDir;/vendor/lib/rfsa/adsp;/vendor/lib64/rfsa/adsp;/vendor/dsp/cdsp;/system/lib/rfsa/adsp;/dsp", true)
            env.registerExecutionProviderLibrary(ai.onnxruntime.qnnpluginep.getEpName(),
                ai.onnxruntime.qnnpluginep.getLibraryPath())
            npu = env.epDevices.firstOrNull {
                it.epName == "QNNExecutionProvider" && it.device.type == OrtHardwareDevice.OrtHardwareDeviceType.NPU
            }
            if (npu == null) npuError = "QNN plugin loaded but no NPU device was found"
        } catch (t: Throwable) {
            npuError = t.message ?: t.toString()
            Job.log("NPU not available: $npuError")
        }
    }

    /** Versions up to 1.2 kept NPU programs next to the shared models, the CPU set in phone_cpu/ and the
     *  package's chip in phone.json. Moves them into npu/<SoC>/ and cpu/ (renames - instant). */
    private fun migrateLegacyLayout() {
        val pj = file("phone.json")
        if (!pj.exists()) return
        val j = try { org.json.JSONObject(pj.readText()) } catch (e: Exception) { org.json.JSONObject() }
        fun move(from: File, to: File) {
            if (!from.exists()) return
            to.parentFile?.mkdirs(); to.delete()
            if (from.renameTo(to)) Job.log("Moved ${from.relativeTo(dir)} -> ${to.relativeTo(dir)}")
        }
        if (j.optBoolean("cpu", false)) {
            File(dir, "phone_cpu").listFiles()?.forEach { move(it, File(dir, "cpu/${it.name}")) }
            File(dir, "phone_cpu").delete()
            move(file(ESRGAN), file(ESRGAN_CPU))
        } else {
            val target = File(dir, "npu/${j.optString("soc").ifBlank { soc ?: "unknown" }}")
            for (sub in listOf(dir, File(dir, "unet_npu"), File(dir, "vae_npu")))
                sub.listFiles { f -> f.isFile && ".npu_ctx" in f.name }?.forEach { move(it, File(target, it.relativeTo(dir).path)) }
            for (sub in listOf("unet_npu", "vae_npu")) File(dir, sub).takeIf { it.list()?.isEmpty() == true }?.delete()
        }
        pj.delete()
    }

    // ----------------------------------------------------------------------- sessions
    private val sessions = HashMap<String, OrtSession>()

    @Synchronized
    fun cpu(name: String): OrtSession = sessions.getOrPut(name) {
        val so = OrtSession.SessionOptions()
        so.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        so.setIntraOpNumThreads(Runtime.getRuntime().availableProcessors())
        // give working memory back after every run (BiRefNet peaks at several GB, which would otherwise stay
        // reserved and get the app killed when the 1.7 GB UNet loads)
        so.setCPUArenaAllocator(false)
        so.setMemoryPatternOptimization(false)
        val f = file(name)
        if (!f.exists()) throw IllegalStateException("Model missing on the phone: $name (run push_models.ps1 on the PC)")
        env.createSession(f.path, so)
    }

    private fun npuOptions(): OrtSession.SessionOptions {
        val dev = npu ?: throw IllegalStateException("NPU not available: $npuError")
        val so = OrtSession.SessionOptions()
        so.addExecutionProvider(listOf(dev), mapOf("htp_performance_mode" to "burst", "enable_htp_fp16_precision" to "1"))
        return so
    }

    /** NPU session from the compiled program (compiles it first if needed - slow, minutes). */
    @Synchronized
    fun npuSession(name: String, keep: Boolean = true): OrtSession {
        sessions[name]?.let { return it }
        if (!compiled(name)) compile(name)
        val s = env.createSession(ctxFile(name).path, npuOptions())
        if (keep) sessions[name] = s
        return s
    }

    /** Builds the NPU program for a model and stores it next to it (EP context cache). */
    fun compile(name: String) {
        if (!present(name)) throw IllegalStateException("Model missing on the phone: $name")
        val so = npuOptions()
        ctxFile(name).parentFile?.mkdirs()
        so.addConfigEntry("ep.context_enable", "1")
        so.addConfigEntry("ep.context_file_path", ctxFile(name).path)
        so.addConfigEntry("ep.context_embed_mode", "0")
        ctxFile(name).delete(); ctxBin(name).delete()
        env.createSession(file(name).path, so).close()
        if (!compiled(name)) throw IllegalStateException("Compiling $name produced no NPU program")
    }

    /** Frees a session (e.g. the UNet of another canvas). */
    @Synchronized
    fun release(name: String) {
        sessions.remove(name)?.close()
    }

    @Synchronized
    fun releaseWhere(pred: (String) -> Boolean) {
        sessions.keys.filter(pred).forEach { release(it) }
    }

    fun loaded(name: String) = synchronized(this) { name in sessions }

    // ----------------------------------------------------------------------- tensors
    fun f32(data: FloatArray, vararg shape: Long): OnnxTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(data), shape)

    fun f16(data: FloatArray, vararg shape: Long): OnnxTensor {
        val bb = ByteBuffer.allocateDirect(data.size * 2).order(ByteOrder.nativeOrder())
        val sb = bb.asShortBuffer()
        for (v in data) sb.put(Half16.toHalf(v))
        return OnnxTensor.createTensor(env, bb, shape, OnnxJavaType.FLOAT16)
    }

    fun i64(data: LongArray, vararg shape: Long): OnnxTensor = OnnxTensor.createTensor(env, LongBuffer.wrap(data), shape)

    /** Any float tensor (fp32 or fp16) -> FloatArray. */
    fun floats(t: OnnxTensor): FloatArray {
        return if (t.info.type == OnnxJavaType.FLOAT16) {
            val sb = t.byteBuffer.order(ByteOrder.nativeOrder()).asShortBuffer()
            FloatArray(sb.remaining()) { Half16.toFloat(sb.get(it)) }
        } else {
            val fb = t.floatBuffer
            FloatArray(fb.remaining()).also { fb.get(it) }
        }
    }

    /** Input element type of a session's input (FLOAT16 or FLOAT). */
    fun inputIsHalf(s: OrtSession, input: String): Boolean =
        (s.inputInfo[input]?.info as? ai.onnxruntime.TensorInfo)?.type == OnnxJavaType.FLOAT16

    /** Runs a session with float inputs, converting to the model's input precision. Returns the first output. */
    fun run(s: OrtSession, inputs: Map<String, Pair<FloatArray, LongArray>>): FloatArray {
        val tensors = inputs.mapValues { (k, v) ->
            if (inputIsHalf(s, k)) f16(v.first, *v.second) else f32(v.first, *v.second)
        }
        try {
            s.run(tensors).use { r -> return floats(r.get(0) as OnnxTensor) }
        } finally {
            tensors.values.forEach { it.close() }
        }
    }
}

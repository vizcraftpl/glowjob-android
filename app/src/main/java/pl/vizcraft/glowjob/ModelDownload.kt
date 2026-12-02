package pl.vizcraft.glowjob

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.StatFs
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

fun sha256(file: File): String {
    val md = MessageDigest.getInstance("SHA-256")
    val buf = ByteArray(1 shl 20)
    file.inputStream().use { inp -> while (true) { val n = inp.read(buf); if (n < 0) break; md.update(buf, 0, n) } }
    return md.digest().joinToString("") { "%02x".format(it) }
}

/** Deletes the set this phone doesn't use (from an earlier install, or another chip's NPU programs). */
fun removeOtherSets(cpuSet: Boolean) {
    if (cpuSet) File(Models.dir, "npu").deleteRecursively()
    else {
        File(Models.dir, "cpu").deleteRecursively()
        File(Models.dir, "npu").listFiles()?.filter { it.name != Models.soc }?.forEach { it.deleteRecursively() }
    }
}

/** Deletes files in this phone's set folder that aren't in [keep] (paths relative to the models folder),
 *  e.g. per-size NPU programs replaced by weight-shared ones. */
fun removeStaleModels(cpuSet: Boolean, keep: Collection<String>) {
    val keepPaths = keep.map { File(Models.dir, it).canonicalPath }.toSet()
    File(Models.dir, if (cpuSet) "cpu" else "npu/${Models.soc}").walkTopDown()
        .filter { it.isFile && it.canonicalPath !in keepPaths }
        .forEach { Job.log("Removed old ${it.relativeTo(Models.dir)}"); it.delete() }
}

/** One model file listed in manifest.json (written by make_packages.ps1 next to the models). */
data class RemoteFile(val path: String, val size: Long, val sha256: String, val set: String, val optional: Boolean)

/** manifest.json: every file of every set - "shared", "npu/<SoC>", "cpu" - with size and SHA-256.
 *  Files live next to it on the server at the same relative path they get on the phone. */
object Manifest {
    fun parse(json: String): List<RemoteFile> {
        val arr = JSONObject(json).getJSONArray("files")
        return List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            RemoteFile(o.getString("path"), o.getLong("size"), o.getString("sha256").lowercase(),
                o.getString("set"), o.optBoolean("optional", false))
        }
    }

    /** The set this chip uses: its NPU programs if the manifest has them, else the CPU set. */
    fun setFor(files: List<RemoteFile>, soc: String?): String =
        soc?.let { s -> files.map { it.set }.firstOrNull { it.equals("npu/$s", ignoreCase = true) } } ?: "cpu"

    /** Files this phone needs, small shared ones first (cut-out and Relight work early), optional ones last.
     *  Paired with the path on the phone (npu/<SoC as the phone reports it>/...). */
    fun needed(files: List<RemoteFile>, soc: String?, with768: Boolean): List<Pair<RemoteFile, String>> {
        val set = setFor(files, soc)
        return files.filter { (it.set == "shared" || it.set == set) && (with768 || !it.optional) }
            .sortedWith(compareBy({ it.set != "shared" }, { it.optional }, { it.size }))
            .map { f -> f to if (f.set.startsWith("npu/") && soc != null) "npu/$soc/" + f.path.substringAfter("/").substringAfter("/") else f.path }
    }
}

/** Where the manifest is downloaded from. Empty = online download not set up in this build.
 *  Override for testing: put the URL into files/models_url.txt (only adb and the app itself can write there):
 *    adb shell "echo http://127.0.0.1:8765/manifest.json > /sdcard/Android/data/pl.vizcraft.glowjob/files/models_url.txt" */
object ModelSource {
    /** Pinned to one upload (commit) of huggingface.co/vizcraft/glowjob-models, so later uploads never change what an
     *  installed app version downloads. New models: upload, then put the new commit here in the next app release. */
    const val DEFAULT_URL =
        "https://huggingface.co/vizcraft/glowjob-models/resolve/131b94a4b9758000b2350df64a8a7255b18b80b0/manifest.json"
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("models", Context.MODE_PRIVATE)
    fun url(ctx: Context): String = try {
        File(ctx.getExternalFilesDir(null), "models_url.txt").takeIf { it.exists() }?.readText()?.trim()
    } catch (e: Exception) { null }?.takeIf { it.isNotBlank() } ?: DEFAULT_URL
    /** The user stopped a download: don't start it again by itself. */
    fun declined(ctx: Context) = prefs(ctx).getBoolean("declined", false)
    fun setDeclined(ctx: Context, v: Boolean) = prefs(ctx).edit().putBoolean("declined", v).apply()

    const val WORK = "models"

    fun start(ctx: Context, with768: Boolean, mobileData: Boolean, replace: Boolean) {
        val req = OneTimeWorkRequestBuilder<ModelDownloadWorker>()
            .setConstraints(Constraints.Builder()
                .setRequiredNetworkType(if (mobileData) NetworkType.CONNECTED else NetworkType.UNMETERED).build())
            .setInputData(workDataOf("with768" to with768))   // the address is looked up when the work runs
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        setDeclined(ctx, false)
        WorkManager.getInstance(ctx).enqueueUniqueWork(WORK, if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP, req)
    }

    fun stop(ctx: Context) {
        setDeclined(ctx, true)
        WorkManager.getInstance(ctx).cancelUniqueWork(WORK)
    }
}

/** Downloads this phone's models in the background (survives leaving the app; resumes after a dropped
 *  connection or a reboot from the .part file; every file is checked against its SHA-256). */
class ModelDownloadWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    private val nm = ctx.getSystemService(NotificationManager::class.java)
    private var lastUi = 0L

    override suspend fun doWork(): Result {
        Models.init(applicationContext)
        // looked up now, not stored in the queued work: a download queued before an app update (or before a
        // test address was removed) must use the current address
        val url = ModelSource.url(applicationContext)
        if (url.isBlank()) return fail("No download address set in this build")
        val with768 = inputData.getBoolean("with768", false)
        nm.createNotificationChannel(NotificationChannel("models", "Model download", NotificationManager.IMPORTANCE_LOW))
        try { setForeground(info("Preparing the download", 0, 0)) } catch (e: Exception) { /* not allowed now: run anyway */ }
        return try {
            val manifestText = get(url).let { c -> try { c.inputStream.use { it.readBytes().decodeToString() } } finally { c.disconnect() } }
            val all = Manifest.parse(manifestText)
            val need = Manifest.needed(all, Models.soc, with768)
            val set = Manifest.setFor(all, Models.soc)
            Job.log("Model download: ${need.size} files for ${Models.soc ?: "this chip"} ($set)")
            // the set this phone doesn't use (an earlier install, or a different chip's package)
            removeOtherSets(set == "cpu")
            // a file counts as present only with the right content: same-size files differ (e.g. a per-size NPU
            // program and its weight-shared replacement are both 1015 bytes), so same-size files are hashed
            // (about 3 GB: seconds, in the background)
            try { setForeground(info("Checking the models on the phone", 0, 0)) } catch (e: Exception) {}
            val todo = need.filter { (f, dst) ->
                val file = File(Models.dir, dst)
                !(file.length() == f.size && sha256(file) == f.sha256)
            }
            val total = need.sumOf { it.first.size }
            var done = total - todo.sumOf { it.first.size }
            val left = todo.sumOf { (f, dst) -> f.size - File(Models.dir, "$dst.part").length().coerceAtMost(f.size) }
            val free = StatFs(Models.dir.path).availableBytes
            if (left + (300L shl 20) > free)
                return fail("Not enough space: needs %.1f GB more, %.1f GB free".format(left / 1e9, free / 1e9))
            val t0 = System.nanoTime(); val done0 = done
            for ((f, dst) in todo) {
                var tries = 0
                while (true) {
                    try {
                        done = fetch(url.substringBeforeLast('/') + "/" + f.path, f, File(Models.dir, dst), done, total) { d ->
                            val secs = (System.nanoTime() - t0) / 1e9
                            report(f.path, d, total, ((d - done0) / secs.coerceAtLeast(0.5)).toLong())
                        }
                        break
                    } catch (e: IOException) {   // brief dropouts: continue right away (longer ones: WorkManager retries later)
                        if (isStopped || ++tries > 5) throw e
                        Job.log("Download: ${e.message} - continuing")
                        kotlinx.coroutines.delay(2000L * tries)
                    }
                }
            }
            // files of this set that the manifest no longer lists (e.g. per-size programs replaced by shared ones)
            removeStaleModels(set == "cpu", need.map { it.second })
            File(Models.dir, "manifest.json").writeText(manifestText)
            Job.log("Model download complete (%.1f GB)".format(total / 1e9))
            Result.success(workDataOf("total" to total))
        } catch (e: IOException) {
            Job.log("Model download interrupted (${e.message}) - will continue")
            if (runAttemptCount < 20) Result.retry() else fail("Download keeps failing: ${e.message}")
        } catch (e: ChecksumException) {
            fail(e.message ?: "checksum mismatch")
        }
    }

    private class ChecksumException(msg: String) : Exception(msg)

    private fun fail(msg: String): Result {
        Job.log("Model download failed: $msg")
        return Result.failure(workDataOf("error" to msg))
    }

    private fun get(url: String, from: Long = 0): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 20_000; c.readTimeout = 60_000
        c.instanceFollowRedirects = true   // Hugging Face / CDNs answer with redirects
        if (from > 0) c.setRequestProperty("Range", "bytes=$from-")
        if (c.responseCode !in 200..299) throw IOException("HTTP ${c.responseCode} for ${url.substringAfterLast('/')}")
        return c
    }

    /** Downloads one file into dst (via dst.part, resuming it). Returns the new overall byte count. */
    private suspend fun fetch(url: String, f: RemoteFile, dst: File, doneBefore: Long, total: Long,
                              progress: suspend (Long) -> Unit): Long {
        dst.parentFile?.mkdirs()
        val part = File(dst.path + ".part")
        if (part.length() > f.size) part.delete()
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(1 shl 20)
        var have = part.length()
        if (have > 0) part.inputStream().use { inp -> while (true) { val n = inp.read(buf); if (n < 0) break; md.update(buf, 0, n) } }
        if (have < f.size) {
            val c = get(url, have)
            if (have > 0 && c.responseCode != 206) { have = 0; md.reset() }   // server ignored the range: start over
            RandomAccessFile(part, "rw").use { out ->
                out.setLength(have); out.seek(have)
                c.inputStream.use { inp ->
                    while (true) {
                        if (isStopped) throw IOException("stopped")
                        val n = inp.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n); md.update(buf, 0, n); have += n
                        progress(doneBefore + have)
                    }
                }
            }
        }
        val hex = md.digest().joinToString("") { "%02x".format(it) }
        if (have < f.size) throw IOException("connection ended at ${have shr 20} of ${f.size shr 20} MB")   // keep .part: resume
        if (have != f.size || hex != f.sha256) {
            part.delete()
            throw ChecksumException("${f.path} is damaged (checksum mismatch) - tap Download to try again")
        }
        dst.delete()
        if (!part.renameTo(dst)) throw IOException("Can't save ${dst.name}")
        return doneBefore + f.size
    }

    private suspend fun report(file: String, done: Long, total: Long, bps: Long) {
        val now = System.currentTimeMillis()
        if (now - lastUi < 500) return
        lastUi = now
        setProgress(workDataOf("done" to done, "total" to total, "file" to file, "bps" to bps))
        val pct = if (total > 0) (done * 100 / total).toInt() else 0
        try { setForeground(info("%.1f of %.1f GB · %.0f MB/s".format(done / 1e9, total / 1e9, bps / 1e6), pct, 100)) } catch (e: Exception) {}
    }

    private fun info(text: String, p: Int, max: Int): ForegroundInfo {
        val n = NotificationCompat.Builder(applicationContext, "models")
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("GlowJob: downloading AI models")
            .setContentText(text)
            .setProgress(max, p, max == 0)
            .setOngoing(true).setOnlyAlertOnce(true)
            .build()
        return ForegroundInfo(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }
}

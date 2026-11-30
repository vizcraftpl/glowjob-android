package pl.vizcraft.glowjob

import pl.vizcraft.glowjob.theme.Glow
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** A Snapdragon phone running in CPU mode because GlowJob has no NPU programs for its chip yet: ask the user to
 *  request them on GitHub. The app can't file an issue by itself (that needs a GitHub login), so it opens the
 *  new-issue page filled in - chip, phone, Android, RAM, app version, nothing personal - and the user taps Submit. */
object NpuRequest {
    const val REPO = "vizcraftpl/glowjob-android"
    const val LABEL = "npu-request"

    /** Qualcomm chip (Android 12+ reports it) and GlowJob has no NPU programs for it: this phone was given the CPU
     *  set, or the downloaded model list has nothing for the chip. (Not merely "not downloaded yet".) */
    fun applies(): Boolean {
        if (Build.VERSION.SDK_INT < 31 || Models.soc == null || Models.hasNpuPack()) return false
        if (!Build.SOC_MANUFACTURER.let { it.equals("QTI", true) || it.contains("qualcomm", true) }) return false
        if (java.io.File(Models.dir, "cpu").isDirectory) return true
        val manifest = java.io.File(Models.dir, "manifest.json")
        return manifest.isFile && try { Manifest.setFor(Manifest.parse(manifest.readText()), Models.soc) == "cpu" }
                                  catch (e: Exception) { false }
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("npu_request", Context.MODE_PRIVATE)
    /** Asked once per chip (the user can still request it from Setup). */
    fun shouldAsk(ctx: Context) = applies() && !prefs(ctx).getBoolean("asked_${Models.soc}", false)
    fun markAsked(ctx: Context) = prefs(ctx).edit().putBoolean("asked_${Models.soc}", true).apply()

    fun issueUrl(ctx: Context): String {
        val soc = Models.soc ?: "unknown"
        val version = try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName } catch (e: Exception) { "?" }
        val ram = ctx.getSystemService(ActivityManager::class.java)?.let { am ->
            ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.totalMem
        }?.let { "%.0f GB".format(it / 1e9) } ?: "?"
        val phone = phoneName()
        val title = "NPU support for $soc ($phone)"
        val body = """
            |GlowJob runs in CPU mode on this phone because there are no NPU programs for its chip yet.
            |
            || | |
            ||---|---|
            || Chip | $soc (${if (Build.VERSION.SDK_INT >= 31) Build.SOC_MANUFACTURER else "?"}) |
            || Phone | $phone |
            || Android | ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) |
            || RAM | $ram |
            || GlowJob | $version |
            |
            |_Sent from the app. Add anything else here (optional)._
        """.trimMargin()
        return Uri.parse("https://github.com/$REPO/issues/new").buildUpon()
            .appendQueryParameter("title", title)
            .appendQueryParameter("body", body)
            .appendQueryParameter("labels", LABEL)
            .build().toString()
    }

    /** "motorola signature", "samsung SM-F741B": the maker only once (many models already start with it). */
    fun phoneName(maker: String = Build.MANUFACTURER, model: String = Build.MODEL): String =
        if (model.startsWith(maker, ignoreCase = true)) model else "$maker $model"

    fun open(ctx: Context) {
        markAsked(ctx)
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(issueUrl(ctx))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

@Composable
fun NpuRequestDialog(ctx: Context, onDone: () -> Unit) {
    AlertDialog(
        onDismissRequest = { NpuRequest.markAsked(ctx); onDone() },
        containerColor = Glow.Panel,
        title = { Text("Make GlowJob faster on this phone?", fontWeight = FontWeight.SemiBold) },
        text = {
            Column {
                Text("This phone has a Snapdragon NPU (${Models.soc}), but GlowJob has no NPU programs for it yet, so " +
                    "AI backgrounds run on the CPU and take minutes instead of seconds.", fontSize = 14.sp)
                Text("\nRequest them on GitHub: the request is filled in with your chip, phone model, Android version " +
                    "and RAM - nothing personal. You need a GitHub account to send it.", fontSize = 13.sp, color = Glow.Muted)
            }
        },
        confirmButton = { TextButton(onClick = { NpuRequest.open(ctx); onDone() }) { Text("Request on GitHub", color = Glow.Gold) } },
        dismissButton = { TextButton(onClick = { NpuRequest.markAsked(ctx); onDone() }) { Text("Not now") } },
    )
}

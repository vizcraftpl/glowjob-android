package pl.vizcraft.glowjob

import pl.vizcraft.glowjob.theme.Glow
import pl.vizcraft.glowjob.theme.NeonButton
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties

/** Licence texts (assets/licenses, same files as the model package's LICENSES folder) and the user's acceptance of
 *  the CreativeML OpenRAIL-M use restrictions, which the licence requires before anyone uses the AI background models. */
object Terms {
    /** Raise when the terms change: everyone is asked again. */
    private const val VERSION = 1
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("terms", Context.MODE_PRIVATE)
    fun accepted(ctx: Context) = prefs(ctx).getInt("accepted", 0) >= VERSION
    fun accept(ctx: Context) = prefs(ctx).edit().putInt("accepted", VERSION).apply()

    fun read(ctx: Context, name: String): String =
        try { ctx.assets.open("licenses/$name").use { it.readBytes().decodeToString() } } catch (e: Exception) { "" }

    /** The use restrictions, word for word from the licence (Attachment A). */
    fun restrictions(ctx: Context): String = restrictionsFrom(read(ctx, "CreativeML-OpenRAIL-M.txt"))
    fun restrictionsFrom(licence: String): String =
        licence.substringAfter("Attachment A", "").substringAfter("Use Restrictions", "").trim()

    /** Licence files, notices first. */
    fun files(ctx: Context): List<String> {
        val all = ctx.assets.list("licenses")?.toList().orEmpty()
        val first = listOf("APP_NOTICES.txt", "MODEL_NOTICES.txt", "CreativeML-OpenRAIL-M.txt")
        return first.filter { it in all } + all.filter { it !in first }.sorted()
    }

    fun title(file: String) = when (file) {
        "APP_NOTICES.txt" -> "GlowJob licence (Apache-2.0) and components"
        "MODEL_NOTICES.txt" -> "AI models: sources, changes, use restrictions"
        "Apache-2.0.txt" -> "Apache License 2.0"
        else -> file.removeSuffix(".txt").replace('_', ' ')
    }
}

/** Shown on first start (and after the terms change) until the user agrees. */
@Composable
fun TermsDialog(onAgree: () -> Unit, onLicences: () -> Unit) {
    val ctx = LocalContext.current
    val restrictions = remember { Terms.restrictions(ctx) }
    AlertDialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        containerColor = Glow.Panel,
        title = { Text("Before you start", fontWeight = FontWeight.SemiBold) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                Text("GlowJob's AI backgrounds use IC-Light and Realistic Vision 5.1, licensed under the CreativeML " +
                    "OpenRAIL-M licence. By using GlowJob you agree to its use restrictions:", fontSize = 14.sp)
                Spacer(Modifier.height(8.dp))
                Text(restrictions, fontSize = 12.sp, color = Glow.Muted)
                Spacer(Modifier.height(8.dp))
                Text("You are responsible for the pictures you make with GlowJob. GlowJob itself is © 2026 " +
                    "Vizcraft.pl Jacek Jabłonowski, licensed under the Apache License 2.0 and provided as is, without " +
                    "warranty. All licences: Setup > Licences & terms.", fontSize = 13.sp)
            }
        },
        confirmButton = { TextButton(onClick = onAgree) { Text("I agree", color = Glow.Gold) } },
        dismissButton = { TextButton(onClick = onLicences) { Text("Licences") } },
    )
}

/** Every licence text in the app: the notices open, the rest one tap away. */
@Composable
fun LicencesScreen(close: () -> Unit) {
    val ctx = LocalContext.current
    val files = remember { Terms.files(ctx) }
    var open by remember { mutableStateOf(setOf("APP_NOTICES.txt", "MODEL_NOTICES.txt")) }
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            Text("Licences", fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            Text("GlowJob's own licence, the software it includes, and the AI models it uses with their licences.",
                color = Glow.Muted, fontSize = 13.sp, modifier = Modifier.padding(vertical = 8.dp))
            for (f in files) {
                val isOpen = f in open
                Row(Modifier.fillMaxWidth().padding(top = 6.dp).clip(RoundedCornerShape(10.dp)).background(Glow.Panel)
                    .clickable { open = if (isOpen) open - f else open + f }.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(Terms.title(f), fontSize = 14.sp, modifier = Modifier.weight(1f))
                    Text(if (isOpen) "–" else "+", color = Glow.Gold, fontSize = 18.sp)
                }
                if (isOpen) {
                    val text = remember(f) { Terms.read(ctx, f) }
                    // the notices are laid out in columns: monospace, scrolled sideways; licence texts wrap
                    val table = f.endsWith("NOTICES.txt")
                    Text(text, fontSize = if (table) 10.sp else 12.sp, color = Glow.Muted, softWrap = !table,
                        fontFamily = if (table) FontFamily.Monospace else FontFamily.Default,
                        modifier = (if (table) Modifier.horizontalScroll(rememberScrollState()) else Modifier).padding(vertical = 8.dp))
                }
            }
            Spacer(Modifier.height(16.dp))
        }
        Column(Modifier.fillMaxWidth().background(Glow.Panel).padding(16.dp)) {
            NeonButton("Done", enabled = true, modifier = Modifier.fillMaxWidth(), onClick = close)
        }
    }
}

package pl.vizcraft.glowjob

import pl.vizcraft.glowjob.theme.Glow
import pl.vizcraft.glowjob.theme.GlowTheme
import pl.vizcraft.glowjob.theme.NeonButton
import pl.vizcraft.glowjob.theme.Wordmark
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlin.math.roundToInt

private val Accent = Glow.Pink
private val Panel = Glow.Panel
private val Muted = Glow.Muted

fun hexColor(s: String) = Color(android.graphics.Color.parseColor(s))

class MainActivity : ComponentActivity() {
    private val vm: AppState by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIntent(intent)
        setContent {
            GlowTheme {
                Surface(Modifier.fillMaxSize(), color = Glow.Bg) { App(vm) }
            }
            // keep the screen on while working (NPU compiles take minutes)
            LaunchedEffect(vm.running) {
                if (vm.running) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(i: Intent?) {
        // debug builds: drive the app from adb, e.g.
        //   am start -n pl.vizcraft.glowjob/.MainActivity --es test process --es input /sdcard/.../1.jpg --es mode relight_bg
        val debuggable = applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0
        val test = i?.getStringExtra("test")
        if (debuggable && test != null) {
            i.getStringExtra("input")?.let { vm.openPhoto(Uri.fromFile(java.io.File(it))) }
            i.getStringExtra("mode")?.let { m -> Mode.entries.firstOrNull { it.key == m }?.let { vm.mode = it } }
            i.getStringExtra("look")?.let { vm.look = it }
            i.getStringExtra("dir")?.let { vm.lightDir = it }
            i.getStringExtra("scene")?.let { vm.scene = it }
            i.getStringExtra("subject")?.let { vm.subjectLight = it }
            i.getStringExtra("bg")?.let { vm.setBackground(Uri.fromFile(java.io.File(it))) }
            if (i.hasExtra("detail")) vm.detail = i.getIntExtra("detail", 512)
            if (i.hasExtra("scale")) vm.scale = i.getIntExtra("scale", 2)
            if (i.hasExtra("seed")) vm.seed = i.getLongExtra("seed", 42)
            vm.runTest(test, i.getBooleanExtra("optional", false))
            return
        }
        val uri: Uri? = when (i?.action) {
            Intent.ACTION_SEND -> if (android.os.Build.VERSION.SDK_INT >= 33)
                i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) else @Suppress("DEPRECATION") i.getParcelableExtra(Intent.EXTRA_STREAM)
            Intent.ACTION_EDIT, Intent.ACTION_VIEW -> i.data
            else -> null
        }
        uri?.let { vm.openPhoto(it) }
    }
}

@Composable
fun App(vm: AppState) {
    var showSetup by remember { mutableStateOf(false) }
    val needsSetup = remember(vm.setupTick) {
        SETUP_ITEMS.filter { !it.optional }.any { !Models.available(it.file) } ||
            SETUP_ITEMS.filter { it.npu && !it.optional }.any { !Models.compiled(it.file) }
    }
    LaunchedEffect(Unit) { if (needsSetup) showSetup = true }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var termsOk by remember { mutableStateOf(Terms.accepted(ctx)) }
    var showLicences by remember { mutableStateOf(false) }
    if (!termsOk && !showLicences) TermsDialog(onAgree = { Terms.accept(ctx); termsOk = true }, onLicences = { showLicences = true })
    // Snapdragon without NPU programs: offer to request them on GitHub (once per chip; re-checked after downloads)
    var askNpu by remember(vm.setupTick) { mutableStateOf(NpuRequest.shouldAsk(ctx)) }
    if (termsOk && askNpu && !showLicences) NpuRequestDialog(ctx) { askNpu = false }

    Column(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Wordmark(Modifier.weight(1f))
            val npuOk = Models.npu != null
            val chipText = when {
                vm.dlState == "running" && vm.dlTotal > 0 -> "Downloading ${vm.dlDone * 100 / vm.dlTotal}%"
                vm.dlState == "waiting" && needsSetup -> "Waiting for Wi-Fi"
                needsSetup -> "Setup needed"
                !Models.cpuMode -> "NPU ready"
                else -> "CPU mode"
            }
            AssistChip(onClick = { showSetup = true }, label = { Text(chipText) },
                border = AssistChipDefaults.assistChipBorder(true, borderColor = Glow.Border),
                colors = AssistChipDefaults.assistChipColors(labelColor = if (needsSetup) Glow.Warn else if (!Models.cpuMode) Glow.Ok else Glow.Gold))
        }
        when {
            showLicences -> LicencesScreen { showLicences = false }
            showSetup -> SetupScreen(vm, openLicences = { showLicences = true }) { showSetup = false }
            else -> MainScreen(vm)
        }
    }
}

// =========================================================================== setup screen
@Composable
fun SetupScreen(vm: AppState, openLicences: () -> Unit, close: () -> Unit) {
    val tick = vm.setupTick
    var withOptional by remember { mutableStateOf(false) }
    var freed by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            val importTree = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { it?.let(vm::importModels) }
            Text("Setup", fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            if (vm.downloadAvailable) DownloadPanel(vm)
            Text((if (vm.downloadAvailable) "Or without internet: c" else "C") +
                "opy the GlowJob package folder to the phone (USB file transfer, SD card or cloud), " +
                "then tap Import models and pick that folder. Or, with the phone on USB, run Install on the PC.",
                color = Muted, fontSize = 13.sp, modifier = Modifier.padding(vertical = 8.dp))
            Button(onClick = { importTree.launch(null) }, enabled = !vm.running) { Text("Import models…") }
            key(tick) {
                Text("Chip: ${Models.soc ?: "not reported (Android 11 or older)"} · " +
                    if (Models.hasNpuPack()) "NPU programs installed ✓" else "no NPU programs for this chip - CPU set",
                    fontSize = 13.sp, color = if (Models.hasNpuPack()) Glow.Ok else Glow.Gold, modifier = Modifier.padding(top = 6.dp))
            }
            Text("Models folder: ${Models.dir.path}", color = Muted, fontSize = 11.sp)
            Text(if (!Models.cpuMode) "NPU: Hexagon via QNN ✓"
                 else "CPU mode (${Models.npuError.ifEmpty { "no NPU" }}): everything runs on the CPU - AI backgrounds take minutes.",
                fontSize = 13.sp, color = if (!Models.cpuMode) Glow.Ok else Glow.Gold, modifier = Modifier.padding(vertical = 6.dp))
            key(tick) {
                for ((group, items) in SETUP_ITEMS.groupBy { it.group }) {
                    Text(group, fontWeight = FontWeight.Medium, fontSize = 14.sp, modifier = Modifier.padding(top = 10.dp))
                    for (it in items) {
                        val present = Models.present(it.file); val comp = it.npu && Models.compiled(it.file)
                        val status = when {
                            vm.compiling == it.file -> "compiling…"
                            comp -> "NPU program ✓"
                            present && it.npu -> "needs compiling"
                            present -> "✓"
                            else -> "missing"
                        }
                        val col = when {
                            vm.compiling == it.file -> Glow.Warn
                            comp || (present && !it.npu) -> Glow.Ok
                            present -> Glow.Warn
                            else -> if (it.optional) Muted else Glow.Err
                        }
                        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                            Text(it.file, fontSize = 12.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(status, fontSize = 12.sp, color = col)
                        }
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 12.dp)) {
                Checkbox(withOptional, { withOptional = it }); Text("Also compile Detail 768 (optional, slower)", fontSize = 13.sp)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { vm.compileAll(withOptional) }, enabled = !vm.running && Models.npu != null) { Text("Compile for NPU") }
                OutlinedButton(onClick = { freed = "Freed %.1f GB".format(vm.freeSpace() / 1e9) }, enabled = !vm.running) { Text("Free space") }
            }
            if (freed.isNotEmpty()) Text(freed, color = Muted, fontSize = 12.sp)
            Text("Free space deletes the original model files of everything already compiled (the NPU programs stay).",
                color = Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
            if (NpuRequest.applies()) {
                val ctx = androidx.compose.ui.platform.LocalContext.current
                OutlinedButton(onClick = { NpuRequest.open(ctx) }, modifier = Modifier.padding(top = 12.dp)) {
                    Text("Request NPU support for ${Models.soc} on GitHub")
                }
            }
            OutlinedButton(onClick = openLicences, modifier = Modifier.padding(top = 12.dp)) { Text("Licences & terms") }
            SectionTitle("Log")
            for (l in vm.log.takeLast(12)) Text(l, fontSize = 11.sp, color = Muted)
            Spacer(Modifier.height(16.dp))
        }
        Column(Modifier.fillMaxWidth().background(Panel).padding(16.dp)) {
            Text(vm.stage + if (vm.detailText.isNotEmpty()) " · ${vm.detailText}" else "", fontSize = 13.sp, maxLines = 2)
            if (vm.running) {
                Text("${vm.elapsed / 60}:${"%02d".format(vm.elapsed % 60)} elapsed", fontSize = 12.sp, color = Muted)
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 6.dp))
                Button(onClick = vm::cancel, modifier = Modifier.fillMaxWidth()) { Text("Stop after this model") }
            } else NeonButton("Done", enabled = true, modifier = Modifier.fillMaxWidth(), onClick = close)
        }
    }
}

// =========================================================================== model download
@Composable
fun DownloadPanel(vm: AppState) {
    val notify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { vm.startDownload() }
    val start = {
        if (android.os.Build.VERSION.SDK_INT >= 33) notify.launch(android.Manifest.permission.POST_NOTIFICATIONS) else vm.startDownload()
    }
    val active = vm.dlState == "running" || vm.dlState == "waiting"
    Column(Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(12.dp)).background(Glow.Panel).padding(12.dp)) {
        Text("Download models", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
        val (line, col) = when (vm.dlState) {
            "running" -> (if (vm.dlTotal > 0) "%.1f of %.1f GB · %.0f MB/s".format(vm.dlDone / 1e9, vm.dlTotal / 1e9, vm.dlBps / 1e6)
                          else "Starting…") to Glow.Text
            "waiting" -> (if (vm.dlMobile) "Waiting for a connection…" else "Waiting for Wi-Fi… (or allow mobile data below)") to Glow.Warn
            "done" -> "All models downloaded ✓" to Glow.Ok
            "failed" -> "Stopped: ${vm.dlError}" to Glow.Err
            else -> "The models for this phone's chip (${Models.soc ?: "CPU set"}) download in the background, also when you leave the app." to Muted
        }
        Text(line, fontSize = 13.sp, color = col, modifier = Modifier.padding(vertical = 4.dp))
        if (vm.dlState == "running" && vm.dlTotal > 0) {
            LinearProgressIndicator(progress = { (vm.dlDone.toFloat() / vm.dlTotal).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp), color = Glow.Gold, trackColor = Glow.Line)
            Text(vm.dlFile, fontSize = 11.sp, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(vm.dlMobile, { vm.dlMobile = it; if (active) vm.startDownload() }); Text("Use mobile data too", fontSize = 13.sp)
        }
        if (active) OutlinedButton(onClick = vm::stopDownload) { Text("Stop download") }
        else NeonButton(if (vm.dlState == "done") "Check for updates" else "Download", enabled = !vm.running, onClick = start)
    }
}

// =========================================================================== widgets
@Composable
fun SectionTitle(t: String) = Text(t, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 16.dp, bottom = 6.dp))

@Composable
fun SegmentedPick(labels: List<String>, selected: Int, enabled: List<Boolean>, onPick: (Int) -> Unit) {
    Row(Modifier.clip(RoundedCornerShape(8.dp)).border(1.dp, Glow.Border, RoundedCornerShape(8.dp))) {
        labels.forEachIndexed { i, l ->
            Text(l, fontSize = 13.sp, color = if (!enabled[i]) Glow.Dim else Color.White,
                modifier = Modifier.background(if (i == selected) Accent else Color.Transparent)
                    .clickable(enabled = enabled[i]) { onPick(i) }.padding(horizontal = 12.dp, vertical = 6.dp))
        }
    }
}

@Composable
fun LabeledSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, enabled: Boolean = true,
                  fmt: (Float) -> String = { "%.2f".format(it) }, onChange: (Float) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 14.sp, modifier = Modifier.width(72.dp), color = if (enabled) Color.Unspecified else Glow.Dim)
        Slider(value, onChange, valueRange = range, enabled = enabled, modifier = Modifier.weight(1f))
        Text(fmt(value), fontSize = 12.sp, color = Muted, modifier = Modifier.width(40.dp), textAlign = TextAlign.End)
    }
}

@Composable
fun LookTile(look: Look, selected: Boolean, onClick: () -> Unit) {
    Box(Modifier.size(width = 92.dp, height = 64.dp).clip(RoundedCornerShape(10.dp))
        .background(Brush.linearGradient(listOf(hexColor(look.c1), hexColor(look.c2))))
        .then(if (selected) Modifier.border(2.5.dp, Glow.Neon, RoundedCornerShape(10.dp)) else Modifier)
        .clickable(onClick = onClick), contentAlignment = Alignment.BottomStart) {
        Text(look.name, fontSize = 11.sp, fontWeight = FontWeight.Medium, color = Color.White,
            modifier = Modifier.fillMaxWidth().background(Color(0x88000000)).padding(horizontal = 6.dp, vertical = 3.dp),
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private val DIRS = listOf(listOf("top_left", "top", "top_right"), listOf("left", "none", "right"),
    listOf("bottom_left", "bottom", "bottom_right"))

/** 3x3 light position picker with a glow drawn from the chosen side. */
@Composable
fun LightPicker(dir: String, colour: Color, onPick: (String) -> Unit) {
    val sizeDp = 120.dp
    Box(Modifier.size(sizeDp).clip(RoundedCornerShape(12.dp)).background(Glow.Deep)) {
        Canvas(Modifier.matchParentSize()) {
            val pos = DIRS.flatten().indexOf(dir).let { if (it < 0) 4 else it }
            val cx = (pos % 3) * size.width / 2; val cy = (pos / 3) * size.height / 2
            drawRect(Brush.radialGradient(listOf(colour.copy(alpha = 0.85f), Color.Transparent),
                center = Offset(cx, cy), radius = size.width * if (dir == "none") 0.6f else 1.0f))
            drawCircle(Color(0xFF3A2160), radius = size.width * 0.17f, center = Offset(size.width / 2, size.height * 0.56f))
            drawCircle(Color(0xFF3A2160), radius = size.width * 0.1f, center = Offset(size.width / 2, size.height * 0.3f))
        }
        Column(Modifier.matchParentSize()) {
            for (row in DIRS) Row(Modifier.weight(1f)) {
                for (d in row) Box(Modifier.weight(1f).fillMaxHeight().clickable { onPick(d) }, contentAlignment = Alignment.Center) {
                    if (d == dir) Box(Modifier.size(12.dp).clip(RoundedCornerShape(6.dp)).background(Glow.Gold))
                    else Box(Modifier.size(6.dp).clip(RoundedCornerShape(3.dp)).background(Color(0x66FFFFFF)))
                }
            }
        }
    }
}

@Composable
fun Checkerboard(modifier: Modifier) {
    Canvas(modifier) {
        val s = 12.dp.toPx()
        val cols = (size.width / s).toInt() + 1; val rows = (size.height / s).toInt() + 1
        drawRect(Color(0xFF241338))
        for (y in 0 until rows) for (x in 0 until cols) if ((x + y) % 2 == 0)
            drawRect(Color(0xFF2F1A47), topLeft = Offset(x * s, y * s), size = Size(s, s))
    }
}

/** Full-screen zoom / pan viewer: pinch, drag, double-tap to toggle 1x / 3x, tap outside image to close. */
@Composable
fun ImageViewer(bmp: Bitmap, onClose: () -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        var scale by remember { mutableStateOf(1f) }
        var offset by remember { mutableStateOf(Offset.Zero) }
        Box(Modifier.fillMaxSize().background(Color.Black)
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    scale = (scale * zoom).coerceIn(1f, 8f)
                    offset = if (scale == 1f) Offset.Zero else offset + pan
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = { if (scale > 1f) { scale = 1f; offset = Offset.Zero } else scale = 3f },
                    onTap = { if (scale == 1f) onClose() })
            }) {
            Image(bmp.asImageBitmap(), null, Modifier.fillMaxSize().graphicsLayer {
                scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y
            }, contentScale = ContentScale.Fit)
            TextButton(onClick = onClose, modifier = Modifier.align(Alignment.TopEnd).systemBarsPadding()) { Text("✕ Close", color = Color.White) }
            Text("${bmp.width} × ${bmp.height}", color = Muted, fontSize = 12.sp,
                modifier = Modifier.align(Alignment.BottomCenter).systemBarsPadding().padding(8.dp))
        }
    }
}

package pl.vizcraft.glowjob

import android.content.Intent
import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

private val Accent = Glow.Pink
private val Panel = Glow.Panel
private val Muted = Glow.Muted
private val Dim = Glow.Dim

private enum class Tab(val label: String) { MODE("Mode"), LIGHT("Light"), SCENE("Scene"), OUTPUT("Output") }

/** Editing screen: the photo stays on screen (top), settings live in short tabs underneath. */
@Composable
fun MainScreen(vm: AppState) {
    val ctx = LocalContext.current
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { it?.let(vm::openPhoto) }
    val pickBg = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { it?.let(vm::setBackground) }
    val imageOnly = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
    var viewer by remember { mutableStateOf<Bitmap?>(null) }
    var tab by remember { mutableStateOf(Tab.LIGHT) }

    val tabs = Tab.entries.filter {
        when (it) {
            Tab.LIGHT -> vm.mode.lighting
            Tab.SCENE -> vm.mode.usesBackground
            else -> true
        }
    }
    if (tab !in tabs) tab = if (Tab.LIGHT in tabs) Tab.LIGHT else Tab.MODE

    Column(Modifier.fillMaxSize()) {
        PhotoPane(vm, Modifier.weight(1f).fillMaxWidth().padding(horizontal = 8.dp),
            onPick = { pick.launch(imageOnly) }, onOpen = { viewer = it },
            onShare = { action -> vm.shareableResult()?.let { ctx.startActivity(vm.intentFor(action, it)) } })

        if (vm.previews.size > 1) {
            LazyRow(Modifier.fillMaxWidth().padding(top = 6.dp), contentPadding = PaddingValues(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                itemsIndexed(vm.previews) { i, b ->
                    Box(Modifier.height(86.dp).aspectRatio(b.width.toFloat() / b.height).clip(RoundedCornerShape(8.dp))
                        .clickable { vm.useVariation(i) }) {
                        Image(b.asImageBitmap(), null, Modifier.fillMaxSize())
                        Text("#${vm.previewSeeds[i]}", fontSize = 10.sp, modifier = Modifier.align(Alignment.BottomStart)
                            .background(Color(0x99000000)).padding(horizontal = 4.dp))
                    }
                }
            }
        }

        // ---- tabs
        Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 6.dp)) {
            for (t in tabs) {
                val sel = t == tab
                Column(Modifier.weight(1f).clickable { tab = t }.padding(vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(t.label, fontSize = 14.sp, fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (sel) Glow.Text else Muted)
                    Spacer(Modifier.height(4.dp))
                    Box(Modifier.height(3.dp).width(32.dp).clip(RoundedCornerShape(2.dp))
                        .then(if (sel) Modifier.background(Glow.Neon) else Modifier))
                }
            }
        }
        HorizontalDivider(color = Glow.Line)
        Column(Modifier.fillMaxWidth().height(250.dp).verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 10.dp)) {
            when (tab) {
                Tab.MODE -> ModeTab(vm)
                Tab.LIGHT -> LightTab(vm)
                Tab.SCENE -> SceneTab(vm) { pickBg.launch(imageOnly) }
                Tab.OUTPUT -> OutputTab(vm)
            }
        }
        ActionBar(vm)
    }
    viewer?.let { ImageViewer(it) { viewer = null } }
}

// =========================================================================== photo
@Composable
private fun PhotoPane(vm: AppState, modifier: Modifier, onPick: () -> Unit, onOpen: (Bitmap) -> Unit,
                      onShare: (String) -> Unit) {
    var holdOriginal by remember { mutableStateOf(false) }
    val hasResult = vm.result != null
    val showingResult = hasResult && vm.showResult && !holdOriginal
    val shown = if (showingResult) vm.result else vm.original
    Box(modifier.clip(RoundedCornerShape(14.dp)).background(Glow.Deep)
        .border(1.dp, Glow.Line, RoundedCornerShape(14.dp))) {
        if (shown == null) {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("No photo yet", color = Muted)
                Spacer(Modifier.height(10.dp))
                NeonButton("Pick a photo", enabled = true, modifier = Modifier.width(180.dp), onClick = onPick)
            }
        } else {
            if (showingResult && vm.resultTransparent) Checkerboard(Modifier.matchParentSize())
            Image(shown.asImageBitmap(), null, Modifier.fillMaxSize().pointerInput(shown, hasResult) {
                detectTapGestures(
                    onLongPress = { if (hasResult) holdOriginal = true },
                    onPress = { tryAwaitRelease(); holdOriginal = false },
                    onTap = { onOpen(shown) },
                )
            }, contentScale = ContentScale.Fit)

            // top: which image + actions
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (hasResult) {
                    Pill(if (showingResult) "Result" else "Original", selected = true) { vm.showResult = !vm.showResult }
                } else Pill(vm.inputName.ifEmpty { "Original" }, selected = false) {}
                Spacer(Modifier.weight(1f))
                Pill("Photo", false, onClick = onPick)
                if (hasResult) {
                    Spacer(Modifier.width(6.dp)); Pill("Share", false) { onShare(Intent.ACTION_SEND) }
                    Spacer(Modifier.width(6.dp)); Pill("Open in…", false) { onShare(Intent.ACTION_EDIT) }
                }
            }

            // bottom: progress while working, otherwise status + continue
            Column(Modifier.align(Alignment.BottomStart).fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xDD0B0218))))
                .padding(horizontal = 12.dp, vertical = 10.dp)) {
                if (vm.running) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(vm.stage + if (vm.detailText.isNotEmpty()) " · ${vm.detailText}" else "", fontSize = 13.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        Text("${vm.elapsed / 60}:${"%02d".format(vm.elapsed % 60)}", fontSize = 13.sp, color = Muted)
                    }
                    Spacer(Modifier.height(6.dp))
                    val f = vm.stepFrac
                    if (f == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                    else LinearProgressIndicator(progress = { f }, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(3.dp))
                    LinearProgressIndicator(progress = { vm.overall }, modifier = Modifier.fillMaxWidth().height(3.dp),
                        color = Glow.Gold, trackColor = Glow.Line)
                } else {
                    val msg = when {
                        vm.stage == "Error" -> "Error: ${vm.detailText}"
                        vm.resultLabel.isNotEmpty() -> vm.resultLabel
                        hasResult -> ""
                        else -> "Tap to zoom"
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(msg + if (hasResult) "  ·  hold to compare" else "", fontSize = 12.sp, maxLines = 2,
                            color = if (vm.stage == "Error") Glow.Err else Glow.Text,
                            modifier = Modifier.weight(1f))
                        if (vm.resultUri != null) Pill("⤷ Edit result", false) { vm.continueWithResult() }
                    }
                }
            }
        }
    }
}

@Composable
private fun Pill(text: String, selected: Boolean, onClick: () -> Unit) {
    Text(text, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
        color = Color.White,
        modifier = Modifier.widthIn(max = 150.dp).clip(RoundedCornerShape(50))
            .background(if (selected) Accent else Color(0xAA12031F)).clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp))
}

// =========================================================================== tabs
private val MODE_CARD = mapOf(
    Mode.RELIGHT to ("Relight" to "New light, same photo"),
    Mode.NEW_BG to ("New background" to "AI scene, subject as shot"),
    Mode.RELIGHT_BG to ("Relight + background" to "AI scene, subject relit"),
    Mode.REMOVE_BG to ("Cut-out" to "Transparent PNG"),
    Mode.REMOVE_BG_UP to ("Cut-out + upscale" to "Transparent, 2-4× bigger"),
    Mode.ENHANCE to ("Upscale" to "2-4× bigger, sharper"),
)

@Composable
private fun ModeTab(vm: AppState) {
    for (row in Mode.entries.chunked(2)) {
        Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (m in row) {
                val sel = vm.mode == m
                Column(Modifier.weight(1f).height(64.dp).clip(RoundedCornerShape(10.dp))
                    .background(if (sel) Glow.CardSel else Panel)
                    .then(if (sel) Modifier.border(1.5.dp, Glow.Neon, RoundedCornerShape(10.dp)) else Modifier)
                    .clickable(enabled = !vm.running) { vm.mode = m; vm.live = false }
                    .padding(horizontal = 10.dp, vertical = 6.dp)) {
                    val (title, sub) = MODE_CARD[m]!!
                    Text(title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(sub, fontSize = 11.sp, color = if (sel) Glow.PinkSoft else Muted, maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 13.sp)
                }
            }
        }
    }
}

@Composable
private fun LightTab(vm: AppState) {
    val pic = vm.mode.usesBackground && vm.bgPic != null
    when {
        vm.mode == Mode.NEW_BG -> {
            Text("New background keeps your subject exactly as shot - no lighting here. " +
                "Use Relight + new background to light the subject to match the scene.", color = Muted, fontSize = 13.sp)
            return
        }
        vm.mode == Mode.RELIGHT_BG && pic -> {
            Text("Light direction and colour are taken from your background picture.", color = Muted, fontSize = 13.sp)
            LabeledSlider("Effect", vm.strength, 0f..1.5f) { vm.strength = it; vm.onLightChanged() }
            LabeledSlider("Softness", vm.softness, 0f..1f) { vm.softness = it; vm.onLightChanged() }
            return
        }
    }
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(LOOKS) { lk -> LookTile(lk, vm.look == lk.name) { vm.look = lk.name; vm.onLightChanged() } }
    }
    Text(vm.lookOf(vm.look)?.desc ?: "", color = Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        LightPicker(vm.lightDir, hexColor(vm.lightColour)) { vm.lightDir = it; vm.onLightChanged() }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            LabeledSlider("Effect", vm.strength, 0f..1.5f) { vm.strength = it; vm.onLightChanged() }
            val softOn = vm.mode == Mode.RELIGHT || vm.subjectLight == "virtual"
            LabeledSlider("Softness", vm.softness, 0f..1f, enabled = softOn) { vm.softness = it; vm.onLightChanged() }
            if (vm.mode == Mode.RELIGHT_BG) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(vm.subjectLight == "virtual", { vm.subjectLight = "virtual" }, Modifier.size(32.dp))
                    Text("3-D", fontSize = 13.sp)
                    Spacer(Modifier.width(8.dp))
                    RadioButton(vm.subjectLight == "iclight", { vm.subjectLight = "iclight" }, Modifier.size(32.dp))
                    Text("IC-Light", fontSize = 13.sp)
                }
            }
        }
    }
}

@Composable
private fun SceneTab(vm: AppState, pickBg: () -> Unit) {
    if (vm.bgPic == null) {
        SceneField(vm)
        Text("Prompt: ${vm.composePrompt()}", color = Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp),
            maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
        OutlinedButton(onClick = pickBg, enabled = !vm.running) { Text(if (vm.bgPic == null) "🖼  Use my picture…" else "🖼  Change picture") }
        if (vm.bgPic != null) {
            Text(vm.bgPicName, fontSize = 12.sp, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
            TextButton(onClick = { vm.setBackground(null) }) { Text("✕") }
        }
    }
    if (vm.bgPic != null) return
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
        Text("Variation", fontSize = 13.sp, maxLines = 1, softWrap = false, modifier = Modifier.width(72.dp))
        OutlinedTextField(vm.seed.toString(), { s -> s.toLongOrNull()?.let { vm.seed = it } }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.width(86.dp),
            textStyle = LocalTextStyle.current.copy(fontSize = 14.sp))
        TextButton(onClick = { vm.seed = (0..999_999).random().toLong() }, contentPadding = PaddingValues(horizontal = 4.dp),
            modifier = Modifier.widthIn(min = 40.dp)) { Text("🎲") }
        Spacer(Modifier.weight(1f))
        Text("Detail", fontSize = 13.sp)
        // CPU mode: 512 only (768 on a phone CPU is too slow and too big for 6 GB phones)
        for (d in if (Models.cpuMode) listOf(512) else listOf(512, 768)) {
            val ok = if (Models.cpuMode) d == 512 && Models.available(Models.UNET_CPU)   // 768 on a phone CPU: too slow
                     else Models.CANVASES.any { maxOf(it.w, it.h) == d && Models.available(Models.unet(it)) }
            FilterChip(vm.detail == d, { vm.detail = d }, enabled = ok, label = { Text("$d") },
                modifier = Modifier.padding(start = 4.dp))
        }
    }
    var adv by remember { mutableStateOf(false) }
    TextButton(onClick = { adv = !adv }, contentPadding = PaddingValues(0.dp)) { Text(if (adv) "Hide advanced" else "Advanced…") }
    if (adv) {
        LabeledSlider("Steps", vm.steps.toFloat(), 8f..30f, fmt = { "${it.roundToInt()}" }) { vm.steps = it.roundToInt() }
        LabeledSlider("Guidance", vm.cfg, 1f..7f) { vm.cfg = it }
        OutlinedTextField(vm.customPrompt, { vm.customPrompt = it }, label = { Text("Custom light prompt (optional)") },
            modifier = Modifier.fillMaxWidth())
        OutlinedTextField(vm.negative, { vm.negative = it }, label = { Text("Negative prompt") }, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun OutputTab(vm: AppState) {
    if (vm.mode.usesUpscale) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Upscale", fontSize = 13.sp, modifier = Modifier.width(80.dp))
            val opts = if (vm.mode.usesBackground) listOf(1, 2, 4) else listOf(2, 4)
            // upscale-only modes treat "Off" (1) as 2x
            for (s in opts) FilterChip(vm.scale == s || (s == 2 && vm.scale == 1 && !vm.mode.usesBackground), { vm.scale = s }, label = { Text(if (s == 1) "Off" else "${s}×") },
                modifier = Modifier.padding(end = 6.dp))
        }
        if (vm.mode.usesBackground) Text("Sharpens the generated scene before it is stretched to photo size.",
            color = Muted, fontSize = 11.sp)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Max size", fontSize = 13.sp, modifier = Modifier.width(80.dp))
        for ((s, l) in listOf(2048 to "2K", 4096 to "4K", 8192 to "Full")) FilterChip(vm.maxOutput == s, { vm.maxOutput = s },
            label = { Text(l) }, modifier = Modifier.padding(end = 6.dp))
    }
    Text("Long side of the photo that is processed. Saved to Pictures/GlowJob.", color = Muted, fontSize = 11.sp)
    Text("Log", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 10.dp, bottom = 4.dp))
    for (l in vm.log.takeLast(10).reversed()) Text(l, fontSize = 11.sp, color = Muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
}

// =========================================================================== actions
@Composable
fun ActionBar(vm: AppState) {
    Row(Modifier.fillMaxWidth().background(Panel).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val has = vm.input != null && !vm.running
        if (vm.mode.lighting) {
            OutlinedButton(onClick = { vm.preview(1) }, enabled = has, modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 6.dp)) { Text("Preview") }
            if (!vm.deterministic) OutlinedButton(onClick = { vm.preview(4) }, enabled = has, modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 6.dp)) { Text("4 variations") }
        }
        if (vm.running) Button(onClick = vm::cancel, colors = ButtonDefaults.buttonColors(containerColor = Glow.Err, contentColor = Color.White),
            modifier = Modifier.weight(1f)) { Text("✕ Cancel") }
        else NeonButton("Process", enabled = has, modifier = Modifier.weight(1f), onClick = vm::process)
    }
}

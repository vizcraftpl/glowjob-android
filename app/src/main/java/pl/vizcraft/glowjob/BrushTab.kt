package pl.vizcraft.glowjob

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke as DrawStroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import pl.vizcraft.glowjob.theme.Glow
import kotlin.math.max
import kotlin.math.min

/** Where the photo is drawn inside a box of (bw, bh) with ContentScale.Fit: (left, top, scale). */
private fun fitRect(bw: Float, bh: Float, iw: Int, ih: Int): Triple<Float, Float, Float> {
    val k = min(bw / iw, bh / ih)
    return Triple((bw - iw * k) / 2, (bh - ih * k) / 2, k)
}

/** Object eraser brush over the photo: one finger paints what should go. */
@Composable
fun BrushLayer(vm: AppState, photo: Bitmap, modifier: Modifier) {
    var cursor by remember { mutableStateOf<Offset?>(null) }
    Canvas(modifier
        .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen, alpha = 0.6f)
        .pointerInput(photo) {
            awaitEachGesture {
                val down = awaitFirstDown()
                val (ox, oy, k) = fitRect(size.width.toFloat(), size.height.toFloat(), photo.width, photo.height)
                fun norm(p: Offset) = ((p.x - ox) / (photo.width * k)).coerceIn(0f, 1f) to
                    ((p.y - oy) / (photo.height * k)).coerceIn(0f, 1f)
                down.consume()
                val pts = arrayListOf(norm(down.position))
                vm.strokes.add(Stroke(pts.toList(), vm.brush, vm.unpaint.not()))
                cursor = down.position
                while (true) {
                    val ev = awaitPointerEvent()
                    val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                    if (!ch.pressed) break
                    ch.consume()
                    pts.add(norm(ch.position))
                    cursor = ch.position
                    vm.strokes[vm.strokes.lastIndex] = Stroke(pts.toList(), vm.brush, vm.unpaint.not())
                }
                cursor = null
            }
        }) {
        val (ox, oy, k) = fitRect(size.width, size.height, photo.width, photo.height)
        val long = max(photo.width, photo.height) * k
        for (s in vm.strokes) {
            val path = Path()
            s.pts.forEachIndexed { i, (x, y) ->
                val px = ox + x * photo.width * k; val py = oy + y * photo.height * k
                if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
            }
            if (s.pts.size == 1) path.relativeLineTo(0.01f, 0f)
            drawPath(path, Glow.Pink, style = DrawStroke(width = 2 * s.radius * long, cap = StrokeCap.Round,
                join = StrokeJoin.Round), blendMode = if (s.paint) BlendMode.SrcOver else BlendMode.Clear)
        }
        cursor?.let { drawCircle(Glow.Gold, vm.brush * long, it, style = DrawStroke(2f)) }
    }
}

@Composable
fun BrushTab(vm: AppState) {
    LabeledSlider("Brush", vm.brush, 0.005f..0.12f, fmt = { "${(it * 1000).toInt() / 10f}%" }) { vm.brush = it }
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        androidx.compose.material3.FilterChip(!vm.unpaint, { vm.unpaint = false }, label = { Text("Paint") })
        androidx.compose.material3.FilterChip(vm.unpaint, { vm.unpaint = true }, label = { Text("Un-paint") })
        Spacer(Modifier.weight(1f))
        OutlinedButton(onClick = { if (vm.strokes.isNotEmpty()) vm.strokes.removeAt(vm.strokes.lastIndex) },
            enabled = vm.strokes.isNotEmpty() && !vm.running) { Text("Undo") }
        OutlinedButton(onClick = { vm.strokes.clear() }, enabled = vm.strokes.isNotEmpty() && !vm.running) { Text("Clear") }
    }
    Text("Paint over what should go, with a little margin, then tap Erase. Only the painted area changes. " +
        "To remove more, tap ⤷ Edit result and paint again.", color = Glow.Muted, fontSize = 11.sp,
        modifier = Modifier.padding(top = 6.dp))
    if (!Eraser.available()) Text("The eraser model is not on this phone yet: download the models again in Setup.",
        color = Glow.Err, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
    else Text(if (Eraser.onNpu) "Runs on the Hexagon NPU." else "Runs on the CPU.", color = Glow.Muted, fontSize = 11.sp)
}

package com.motcap.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.motcap.analysis.ClipPath

private val UP = Color(0xFF3CE678)
private val DOWN = Color(0xFFFFAA28)

/** The current rep's path of the shoulders and hips, its straight line, and where the body is now. */
@Composable
internal fun PathOverlay(o: ClipPath, tNow: Double, modifier: Modifier) {
    val legs = o.repAt(tNow).let { rep -> o.legs.filter { it.rep == rep } }
    Canvas(modifier) {
        fun pt(p: List<Double>) = Offset((p[1] / o.width * size.width).toFloat(), (p[2] / o.height * size.height).toFloat())
        for (track in listOf(ClipPath.Leg::shoulders, ClipPath.Leg::hips)) {
            // Lines first, so no path is hidden by the next leg's line.
            for (leg in legs) track(leg).path.let { drawLine(Color.White, pt(it.first()), pt(it.last()), strokeWidth = 1.5.dp.toPx()) }
            for (leg in legs) {
                val path = Path()
                track(leg).path.forEachIndexed { i, p -> pt(p).let { if (i == 0) path.moveTo(it.x, it.y) else path.lineTo(it.x, it.y) } }
                drawPath(path, if (leg.up) UP else DOWN, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
            legs.firstNotNullOfOrNull { track(it).at(tNow) }?.let { drawCircle(Color.White, 5.dp.toPx(), pt(it)) }
        }
    }
}

/** What the video shows on top: the skeleton, or a path and its numbers. */
internal enum class Layer(val label: String) { SKELETON("Skeleton"), PHONE("Path"), RECEIVER("Path from receiver") }

/** One button per layer the clip has; nothing to choose with only the skeleton. */
@Composable
internal fun LayerPicker(layers: List<Layer>, selected: Layer, onPick: (Layer) -> Unit) {
    if (layers.size < 2) return
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (l in layers) FilterChip(selected = l == selected, onClick = { onPick(l) }, label = { Text(l.label, fontSize = 13.sp) })
    }
}

/** The numbers of each part of each rep. [side] is false when the clip was not filmed from the side. */
@Composable
internal fun PathNumbers(o: ClipPath, side: Boolean, tNow: Double, seek: (Double) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("Up", color = UP, fontSize = 12.sp)
        Text("Down", color = DOWN, fontSize = 12.sp)
        Text("Straight line", color = Color.White, fontSize = 12.sp)
    }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(top = 6.dp)) {
        item { Cells("", "Area under\nthe curve", "Average\noff the line", "Furthest\noff the line", Color.Gray, 11) }
        items(o.legs, key = { it.label }) { leg ->
            Column(
                Modifier.fillMaxWidth()
                    .background(if (tNow in leg.t0..leg.t1) Color(0xFF263238) else Color(0xFF151515), RoundedCornerShape(6.dp))
                    .clickable { seek(leg.t0) }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            ) {
                Text("${leg.label} · %.1f s".format(leg.t1 - leg.t0), color = if (leg.up) UP else DOWN, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                for ((name, t) in listOf("Shoulders" to leg.shoulders, "Hips" to leg.hips))
                    Cells(name, "%.1f".format(t.area), "%.1f%%".format(t.meanOff), "%+.1f%%".format(t.maxOff), Color.White, 13)
            }
        }
        item {
            Text(
                "Area in hundredths of your torso length squared, distances in % of torso length; plus is to the right in the picture. " +
                    "Lower is closer to the line. Tap a row to jump there." +
                    if (side) "" else " This clip isn't filmed from the side, so it shows drift to the sides, not forward and back.",
                color = Color.Gray, fontSize = 12.sp, modifier = Modifier.padding(vertical = 6.dp),
            )
        }
    }
}

@Composable
private fun Cells(name: String, a: String, b: String, c: String, color: Color, sp: Int) {
    Row(Modifier.fillMaxWidth()) {
        Text(name, color = Color.LightGray, fontSize = sp.sp, modifier = Modifier.weight(1.1f))
        for (v in listOf(a, b, c)) Text(v, color = color, fontSize = sp.sp, lineHeight = (sp + 3).sp, textAlign = TextAlign.End, modifier = Modifier.weight(1f))
    }
}

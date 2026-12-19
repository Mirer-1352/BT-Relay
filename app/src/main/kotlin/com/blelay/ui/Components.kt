package com.blelay.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.blelay.R

internal enum class Glyph { Radio, Phone, Search, Arrow, Tune, More, Tick, Cross, Back, Laptop, History, Network, Copy, Shield, Edit, Help, Plus, Clock, Stop, Run, Refresh }

@Composable
internal fun Mark(icon: Glyph, modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) {
    Canvas(modifier.size(22.dp)) {
        val u = size.minDimension / 24f
        fun p(x: Number, y: Number) = Offset(x.toFloat() * u, y.toFloat() * u)
        val stroke = Stroke(1.85f * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
        fun line(x: Number, y: Number, a: Number, b: Number) =
            drawLine(tint, p(x,y), p(a,b), stroke.width, StrokeCap.Round)
        fun box(x: Float, y: Float, w: Float, h: Float, r: Float = 2f) =
            drawRoundRect(tint, p(x,y), Size(w*u,h*u), CornerRadius(r*u), style = stroke)
        fun dot(x: Number, y: Number, r: Float) = drawCircle(tint, r*u, p(x,y))
        fun circle(x: Number, y: Number, r: Float) = drawCircle(tint, r*u, p(x,y), style = stroke)
        fun curve(x: Float, y: Float, radius: Float, start: Float, sweep: Float) =
            drawArc(tint, start, sweep, false, p(x-radius,y-radius), Size(2*radius*u,2*radius*u), style = stroke)
        when (icon) {
            Glyph.Radio -> { line(7,7,17,16); line(17,16,11,21); line(11,21,11,3); line(11,3,17,8); line(17,8,7,17)
                curve(12f,12f,10f,-22f,44f); curve(12f,12f,10f,158f,44f) }
            Glyph.Laptop -> { box(3f,4f,18f,16f,2.6f); line(10,17,14,17) }
            Glyph.Phone -> { box(6f,2f,12f,20f,2.6f); line(10.7,18.6,13.3,18.6) }
            Glyph.Search -> { circle(10.5,10.5,7f); line(16,16,21,21) }
            Glyph.Arrow -> { line(9,6,15,12); line(15,12,9,18) }
            Glyph.Tune -> { line(3,7,7,7); line(13,7,21,7); circle(10,7,2.8f); line(3,17,11,17); line(17,17,21,17); circle(14,17,2.8f) }
            Glyph.More -> { dot(5,12,1.7f); dot(12,12,1.7f); dot(19,12,1.7f) }
            Glyph.Tick -> { line(4,12,10,18); line(10,18,21,6) }
            Glyph.Cross -> { line(6,6,18,18); line(18,6,6,18) }
            Glyph.Back -> { line(5,12,20,12); line(5,12,12,5); line(5,12,12,19) }
            Glyph.History, Glyph.Clock -> {
                if (icon == Glyph.Clock) circle(12,12,9f)
                else { curve(12f,12f,9f,177f,320f); line(2.4,6,2.4,12); line(2.4,12,7.8,12) }
                line(12,7,12,12); line(12,12,16,14.5)
            }
            Glyph.Network -> { curve(12f,21f,16f,230f,80f); curve(12f,21f,11f,230f,80f); curve(12f,21f,6f,230f,80f); dot(12,20,1.7f) }
            Glyph.Copy -> { box(8f,8f,13f,13f); line(16,4,16,3); line(16,3,3,3); line(3,3,3,16); line(3,16,4,16) }
            Glyph.Shield -> {
                val shield = Path().apply {
                    moveTo(12*u,2*u); lineTo(21*u,6*u); lineTo(21*u,11*u)
                    cubicTo(21*u,16*u,17*u,20*u,12*u,22*u)
                    cubicTo(7*u,20*u,3*u,16*u,3*u,11*u); lineTo(3*u,6*u); close()
                }
                drawPath(shield, tint, style = stroke); line(8,11.5,11,14.5); line(11,14.5,16,9)
            }
            Glyph.Edit -> { line(4,16,16,4); line(16,4,20,8); line(20,8,8,20); line(8,20,3,21); line(3,21,4,16); line(13,7,17,11) }
            Glyph.Help -> { circle(12,12,9.5f); curve(12f,9.7f,2.7f,190f,253f); line(12,12.4,12,13.7); dot(12,17,1.1f) }
            Glyph.Plus -> { line(12,4,12,20); line(4,12,20,12) }
            Glyph.Stop -> drawRoundRect(tint, p(5,5), Size(14*u,14*u), CornerRadius(3*u))
            Glyph.Run -> drawPath(Path().apply {
                moveTo(6*u,4*u); lineTo(20*u,12*u); lineTo(6*u,20*u); close()
            }, tint)
            Glyph.Refresh -> { curve(12f,12f,8.5f,-42f,302f); line(19,3,19,9); line(19,9,13,9) }
        }
    }
}

@Composable
internal fun Tool(icon: Glyph, description: String, action: () -> Unit) {
    IconButton(onClick = action, modifier = Modifier.semantics { contentDescription = description }) {
        Mark(icon, Modifier.size(24.dp))
    }
}
@Composable
internal fun Tile(glyph: Glyph, color: Color = MaterialTheme.colorScheme.primary, bg: Color = MaterialTheme.colorScheme.primaryContainer) {
    Box(Modifier.size(42.dp).background(bg, RoundedCornerShape(13.dp)), contentAlignment = Alignment.Center) {
        Mark(glyph, tint = color)
    }
}

@Composable
internal fun Header(openGuide: () -> Unit, tools: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 58.dp), verticalAlignment = Alignment.CenterVertically) {
        Surface(shape = RoundedCornerShape(13.dp), color = Color(0xff174bb9)) {
            Image(painterResource(R.drawable.ic_launcher_foreground), null, Modifier.size(38.dp))
        }
        Spacer(Modifier.width(10.dp))
        Text("BT Relay", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
            letterSpacing = (-0.5).sp, modifier = Modifier.weight(1f))
        Tool(Glyph.Help, "使用指南", openGuide)
        Tool(Glyph.Tune, "设置与诊断", tools)
    }
}

@Composable
fun Hint(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium, lineHeight = 21.sp)
}

@Composable
internal fun Block(content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(21.dp), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(17.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
}

@Composable
internal fun Heading(text: String, badge: String? = null) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(text, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        badge?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.secondary) }
    }
}

@Composable
internal fun Line(label: String, detail: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Hint(label, Modifier.widthIn(min = 78.dp, max = 108.dp).padding(end = 10.dp))
        Text(detail, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium,
            textAlign = TextAlign.End)
    }
}

@Composable
internal fun Options(names: List<String>, selected: Int, change: (Int) -> Unit) {
    val c = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().background(c.surfaceVariant, RoundedCornerShape(15.dp)).padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        names.forEachIndexed { i, name ->
            val active = i == selected
            Surface(selected = active, onClick = { change(i) }, modifier = Modifier.weight(1f),
                color = if (active) c.surface else Color.Transparent, shape = RoundedCornerShape(12.dp),
                shadowElevation = if (active) 1.dp else 0.dp) {
                Box(Modifier.heightIn(min = 45.dp).padding(4.dp), contentAlignment = Alignment.Center) {
                    Text(name, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center,
                        color = if (active) c.primary else c.onSurfaceVariant, fontWeight = if (active) FontWeight.Bold else FontWeight.Medium)
                }
            }
        }
    }
}

@Composable
internal fun PickRow(icon: Glyph, text: String, secondary: String = "", selected: Boolean = false,
                     enabled: Boolean = true, click: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Surface(onClick = click, enabled = enabled, shape = RoundedCornerShape(14.dp),
        color = if (selected) c.primaryContainer else Color.Transparent, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 11.dp).heightIn(min = 32.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Mark(icon, tint = if (selected) c.primary else c.onSurfaceVariant)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(text, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, overflow = TextOverflow.Ellipsis)
                if (secondary.isNotEmpty()) Hint(secondary)
            }
            if (enabled) Mark(if (selected) Glyph.Tick else Glyph.Arrow, Modifier.size(18.dp), if (selected) c.primary else c.onSurfaceVariant)
        }
    }
}

@Composable
internal fun StatusHero(info: HomeStatus, label: String, meta: String? = null) {
    val dot = when (info.stage) {
        Stage.CONNECTED, Stage.SCANNING -> Color(0xff6df4c7)
        Stage.ACTION, Stage.ERROR -> Color(0xffffcf7b)
        else -> Color(0xff9ccfff)
    }
    BoxWithConstraints(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp))
        .background(Brush.linearGradient(listOf(Color(0xff102956), Color(0xff163f87), Color(0xff126498))))) {
        val compact = maxWidth < 308.dp || LocalDensity.current.fontScale > 1.35f
        if (!compact) {
            Canvas(Modifier.matchParentSize()) {
                val center = Offset(size.width - 54.dp.toPx(), size.height * .5f)
                for (r in 1..5) {
                    drawCircle(dot.copy(alpha = .19f - r * .026f), (15*r+14).dp.toPx(), center,
                        style = Stroke(1.1.dp.toPx()))
                }
                drawCircle(Color.White.copy(alpha = .095f), 30.dp.toPx(), center)
                drawCircle(dot, 3.3.dp.toPx(), center + Offset(0f, -44.dp.toPx()))
                drawCircle(dot.copy(alpha = .65f), 2.7.dp.toPx(), center + Offset(-59.dp.toPx(), 0f))
            }
            Mark(Glyph.Radio, Modifier.align(Alignment.CenterEnd).padding(end = 36.dp).size(36.dp), Color.White)
        }
        Column(Modifier.padding(start = 20.dp, end = if (compact) 20.dp else 104.dp, top = 19.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Box(Modifier.size(7.dp).background(dot, CircleShape))
                Text(label, color = Color(0xffd0e6ff), style = MaterialTheme.typography.labelLarge)
            }
            Text(info.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                color = Color.White, letterSpacing = (-0.4).sp)
            Text(info.detail, style = MaterialTheme.typography.bodyMedium, color = Color(0xffdfecff), lineHeight = 21.sp)
            if (meta != null) Text(meta, style = MaterialTheme.typography.labelMedium, color = dot)
        }
    }
}

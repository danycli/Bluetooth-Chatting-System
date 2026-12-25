package com.example.bluetoothchattingsystem.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** [distance] is 0 at the centre and 1 at the edge of Bluetooth range; above 1 is reached through others. */
data class RadarDot(val id: String, val name: String, val avatarId: Int, val distance: Float, val linked: Boolean, val label: String)

/** Where each phone really is, as far as the radio can tell: strong signals sit close to the middle. */
@Composable
fun Radar(dots: List<RadarDot>, me: Pair<String, Int>, scanning: Boolean, modifier: Modifier = Modifier, onTap: (RadarDot) -> Unit) {
    val tones = MaterialTheme.tones
    val sweep = if (!scanning) 0f else rememberInfiniteTransition(label = "sweep")
        .animateFloat(0f, 360f, infiniteRepeatable(tween(5_000, easing = LinearEasing)), label = "angle").value
    BoxWithConstraints(modifier.aspectRatio(1f), contentAlignment = Alignment.Center) {
        val radius = maxWidth / 2
        Canvas(Modifier.fillMaxSize()) {
            val r = size.minDimension / 2
            for (ring in listOf(0.34f, 0.62f)) drawCircle(tones.radarLine, r * ring, style = Stroke(1.dp.toPx()))
            drawCircle(tones.radarLine, r * 0.88f, style = Stroke(1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 6.dp.toPx()))))
            if (scanning) rotate(sweep - 90f) {
                drawCircle(
                    Brush.sweepGradient(0f to tones.inReach.copy(alpha = 0f), 0.75f to tones.inReach.copy(alpha = 0f), 1f to tones.inReach.copy(alpha = 0.28f)),
                    r * 0.88f
                )
            }
        }
        Avatar(me.first, me.second, 52.dp, Modifier.semantics { contentDescription = "You" })
        dots.forEach { dot ->
            key(dot.id) {
                // The direction is not something Bluetooth can tell, so it is only kept steady per person.
                val angle = (dot.id.hashCode() and 0xFFFF) / 65536.0 * 2 * PI
                val target = if (dot.distance > 1f) 0.88f else 0.32f + dot.distance.coerceIn(0f, 1f) * 0.4f
                val far by animateFloatAsState(target, spring(stiffness = 60f), label = "distance")
                Box(Modifier.offset(radius * (far * cos(angle)).toFloat(), radius * (far * sin(angle)).toFloat())) {
                    Column(
                        Modifier.width(76.dp).clip(RoundedCornerShape(16.dp)).clickable(onClickLabel = "Open chat") { onTap(dot) },
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center
                    ) {
                        Avatar(dot.name, dot.avatarId, 42.dp, inReach = dot.linked)
                        Text(dot.name, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

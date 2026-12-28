package com.hourchord.android

import android.animation.ValueAnimator
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable
internal fun AnimatedAppIcon(
    motion: AppIconMotion,
    active: Boolean,
    description: String,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
) {
    if (!ValueAnimator.areAnimatorsEnabled()) {
        Icon(if (active) motion.end else motion.start, description, modifier, tint)
        return
    }
    val progress = animateFloatAsState(if (active) 1f else 0f,
        spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium), label = "图标形变")
    val resting by remember(progress) { derivedStateOf { progress.value <= 0f || progress.value >= 1f } }
    if (resting) {
        Icon(if (progress.value >= 1f) motion.end else motion.start, description, modifier, tint)
    } else {
        val path = remember { Path() }
        Canvas(modifier.size(24.dp).semantics { contentDescription = description }) {
            val fraction = progress.value.coerceIn(0f, 1f)
            scale(size.width / 24f, size.height / 24f, pivot = Offset.Zero) {
                path.reset()
                for (segment in motion.paths) {
                    fun point(index: Int) = segment.start[index] + fraction * (segment.end[index] - segment.start[index])
                    path.moveTo(point(0), point(1))
                    for (index in 2 until segment.start.size step 2) path.lineTo(point(index), point(index + 1))
                    if (segment.closed) path.close()
                }
                drawPath(path, tint, style = Stroke(width = 2f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
    }
}

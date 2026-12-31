package dev.asfakul.yumedl.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.asfakul.yumedl.ui.theme.M3eMotion
import kotlin.math.PI
import kotlin.math.sin

enum class ExpressiveBadgeShape { COOKIE, CLOVER, ARCH, SQUIRCLE }

@Composable
fun ExpressiveAvatar(
    label: String,
    shape: ExpressiveBadgeShape,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
) {
    val clipShape = when (shape) {
        ExpressiveBadgeShape.COOKIE -> RoundedCornerShape(18.dp)
        ExpressiveBadgeShape.CLOVER -> RoundedCornerShape(14.dp)
        ExpressiveBadgeShape.ARCH -> RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp, bottomStart = 10.dp, bottomEnd = 10.dp)
        ExpressiveBadgeShape.SQUIRCLE -> RoundedCornerShape(16.dp)
    }
    Box(
        modifier = modifier
            .size(46.dp)
            .clip(clipShape)
            .background(containerColor),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = label, color = contentColor, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.5.sp)
    }
}

@Composable
fun ConnectedButtonGroup(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        options.forEachIndexed { index, text ->
            val selected = index == selectedIndex
            val radius by animateDpAsState(
                targetValue = if (selected) 24.dp else 10.dp,
                animationSpec = M3eMotion.spatialSpring(),
                label = "connectedRadius",
            )
            val bg = if (selected) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh
            val fg = if (selected) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onSurfaceVariant

            Surface(
                shape = RoundedCornerShape(radius),
                color = bg,
                modifier = Modifier.clickable { onSelect(index) },
            ) {
                Text(
                    text = text,
                    color = fg,
                    fontSize = 13.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                )
            }
        }
    }
}

@Composable
fun WavyLinearProgressIndicator(
    progress: Float,
    isActive: Boolean,
    modifier: Modifier = Modifier,
) {
    val activeColor = MaterialTheme.colorScheme.primary
    val trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
    val amplitude by animateFloatAsState(
        targetValue = if (isActive) 4.2f else 0f,
        animationSpec = M3eMotion.effectsSpring(),
        label = "waveAmplitude",
    )
    val transition = rememberInfiniteTransition(label = "wavePhase")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(animation = tween(1200, easing = LinearEasing), repeatMode = RepeatMode.Restart),
        label = "phase",
    )

    Canvas(modifier = modifier.fillMaxWidth().height(14.dp)) {
        val midY = size.height / 2f
        val activeEndX = size.width * progress.coerceIn(0f, 1f)
        drawLine(color = trackColor, start = Offset(activeEndX, midY), end = Offset(size.width, midY), strokeWidth = 4.dp.toPx(), cap = StrokeCap.Round)
        if (activeEndX > 2f) {
            val path = Path()
            val wavelength = 24.dp.toPx()
            val ampPx = amplitude.dp.toPx()
            var x = 0f
            while (x <= activeEndX) {
                val y = midY + sin((x / wavelength) * 2.0 * PI + phase).toFloat() * ampPx
                if (x == 0f) path.moveTo(x, y) else path.lineTo(x, y)
                x += 3f
            }
            drawPath(path = path, color = activeColor, style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round))
        }
    }
}

@Composable
fun SegmentedListCard(
    isFirst: Boolean,
    isLast: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val topRadius = if (isFirst) 24.dp else 8.dp
    val bottomRadius = if (isLast) 24.dp else 8.dp
    Surface(
        shape = RoundedCornerShape(topStart = topRadius, topEnd = topRadius, bottomStart = bottomRadius, bottomEnd = bottomRadius),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.fillMaxWidth().clickable(onClick = onClick),
    ) { content() }
}

@Composable
fun SplitDownloadButton(
    primaryLabel: String,
    onPrimaryClick: () -> Unit,
    onMenuClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier = modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        Surface(
            shape = RoundedCornerShape(topStart = 28.dp, bottomStart = 28.dp, topEnd = 8.dp, bottomEnd = 8.dp),
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.weight(1f).height(52.dp).clickable(onClick = onPrimaryClick),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(text = primaryLabel, color = MaterialTheme.colorScheme.onPrimary, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            }
        }
        Surface(
            shape = RoundedCornerShape(topStart = 8.dp, bottomStart = 8.dp, topEnd = 28.dp, bottomEnd = 28.dp),
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.width(52.dp).height(52.dp).clickable(onClick = onMenuClick),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(imageVector = Icons.Rounded.KeyboardArrowDown, contentDescription = "Container options", tint = MaterialTheme.colorScheme.onPrimary)
            }
        }
    }
}

package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.HelpOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.core.LogFormatter
import com.example.model.StableList
import com.example.model.TrafficPoint
import com.example.ui.theme.LocalExtendedColors

private val DefaultCardShape = RoundedCornerShape(12.dp)
private val DefaultButtonShape = RoundedCornerShape(10.dp)

/**
 * Flat, zero-shadow card primitive for 60/120 FPS LazyColumn scrolling and restrained surfaces.
 */
@Composable
fun FastCard(
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surface,
    borderColor: Color = MaterialTheme.colorScheme.outlineVariant,
    shape: Shape = DefaultCardShape,
    contentPadding: Dp = 16.dp,
    verticalSpacing: Dp = 12.dp,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(containerColor, shape)
            .border(1.dp, borderColor, shape)
            .padding(contentPadding),
        verticalArrangement = Arrangement.spacedBy(verticalSpacing),
        content = content
    )
}

/**
 * Lightweight 48dp touch-target action button without nested Surface shadow layers.
 */
@Composable
fun FastActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    containerColor: Color = MaterialTheme.colorScheme.primary,
    contentColor: Color = MaterialTheme.colorScheme.onPrimary,
    borderColor: Color? = null,
    shape: Shape = DefaultButtonShape
) {
    val bg = if (enabled) containerColor else containerColor.copy(alpha = 0.45f)
    val fg = if (enabled) contentColor else contentColor.copy(alpha = 0.65f)
    Row(
        modifier = modifier
            .height(48.dp)
            .clip(shape)
            .background(bg, shape)
            .then(if (borderColor != null) Modifier.border(1.dp, borderColor, shape) else Modifier)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
        }
        Text(
            text = text,
            color = fg,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * Accessible 48x48dp "?" help button with 18dp visual icon.
 */
@Composable
fun HelpIconButton(
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    IconButton(
        onClick = onClick,
        modifier = modifier
    ) {
        Icon(
            imageVector = Icons.Outlined.HelpOutline,
            contentDescription = contentDescription,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp)
        )
    }
}

/**
 * Minimalist 20-second throughput chart following Tufte principles (U12-U16):
 * subtle 1px horizontal grid, no outer frame, no shadows, direct endpoint labels.
 */
@Composable
fun ThroughputChart(
    history: StableList<TrafficPoint>,
    isRussian: Boolean,
    downloadLabel: String,
    uploadLabel: String,
    modifier: Modifier = Modifier
) {
    val extended = LocalExtendedColors.current
    val points = history.items
    val maxVal = remember(points) {
        val peak = points.maxOfOrNull { maxOf(it.rxBytesPerSec, it.txBytesPerSec) } ?: 0L
        maxOf(peak, 1024L)
    }
    val peakText = remember(maxVal, isRussian) { LogFormatter.formatSpeed(maxVal, isRussian) }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = peakText,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "↓ $downloadLabel",
                    style = MaterialTheme.typography.labelSmall,
                    color = extended.chartDownload
                )
                Text(
                    text = "↑ $uploadLabel",
                    style = MaterialTheme.typography.labelSmall,
                    color = extended.chartUpload
                )
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        val rxPath = remember { Path() }
        val txPath = remember { Path() }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(84.dp)
        ) {
            Canvas(modifier = Modifier.matchParentSize()) {
                val width = size.width
                val height = size.height
                val gridLines = 3
                val gridStroke = 1.dp.toPx()
                for (i in 0..gridLines) {
                    val y = height * (i.toFloat() / gridLines.toFloat())
                    drawLine(
                        color = extended.gridLine,
                        start = Offset(0f, y),
                        end = Offset(width, y),
                        strokeWidth = gridStroke
                    )
                }

                if (points.size >= 2) {
                    val count = 20
                    val stepX = width / (count - 1).coerceAtLeast(1)
                    val startOffset = (count - points.size).coerceAtLeast(0)

                    rxPath.reset()
                    txPath.reset()
                    val padY = 2.dp.toPx()
                    val usableHeight = height - 4.dp.toPx()

                    points.forEachIndexed { idx, pt ->
                        val x = (startOffset + idx) * stepX
                        val rxNorm = (pt.rxBytesPerSec.toFloat() / maxVal.toFloat()).coerceIn(0f, 1f)
                        val txNorm = (pt.txBytesPerSec.toFloat() / maxVal.toFloat()).coerceIn(0f, 1f)
                        val yRx = height - (rxNorm * usableHeight) - padY
                        val yTx = height - (txNorm * usableHeight) - padY
                        if (idx == 0) {
                            rxPath.moveTo(x, yRx)
                            txPath.moveTo(x, yTx)
                        } else {
                            rxPath.lineTo(x, yRx)
                            txPath.lineTo(x, yTx)
                        }
                    }

                    val stroke = Stroke(
                        width = 1.75.dp.toPx(),
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round
                    )
                    drawPath(path = txPath, color = extended.chartUpload, style = stroke)
                    drawPath(path = rxPath, color = extended.chartDownload, style = stroke)
                }
            }
        }
    }
}

package dev.providergo.desktop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp

/**
 * Small hand-drawn navigation icons.
 *
 * They are drawn with the canvas instead of shipping a large icon library so the
 * desktop UI stays dependency-light and scales crisply at any size class.
 */
internal enum class AppIcon {
    Overview,
    Providers,
    FreeModels,
    Routing,
    Gateway,
    Settings,
}

@Composable
internal fun AppIconGlyph(
    icon: AppIcon,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier.size(24.dp)) {
        val stroke = size.minDimension * 0.085f
        val brush = SolidColor(tint)
        when (icon) {
            AppIcon.Overview -> {
                // Four tiles forming a grid.
                val gap = size.width * 0.12f
                val tile = (size.width - gap * 3f) / 2f
                for (row in 0..1) {
                    for (col in 0..1) {
                        drawRoundRect(
                            brush = brush,
                            topLeft = androidx.compose.ui.geometry.Offset(
                                x = gap + col * (tile + gap),
                                y = gap + row * (tile + gap),
                            ),
                            size = androidx.compose.ui.geometry.Size(tile, tile),
                            cornerRadius = androidx.compose.ui.geometry.CornerRadius(tile * 0.22f),
                            style = Stroke(width = stroke),
                        )
                    }
                }
            }

            AppIcon.Providers -> {
                // Three stacked layers.
                val inset = size.width * 0.14f
                val rowHeight = size.height * 0.2f
                repeat(3) { index ->
                    val y = inset + index * rowHeight * 1.35f
                    drawLine(
                        brush = brush,
                        start = androidx.compose.ui.geometry.Offset(inset, y),
                        end = androidx.compose.ui.geometry.Offset(size.width - inset, y),
                        strokeWidth = stroke,
                        cap = StrokeCap.Round,
                    )
                }
                drawLine(
                    brush = brush,
                    start = androidx.compose.ui.geometry.Offset(size.width * 0.3f, size.height * 0.2f),
                    end = androidx.compose.ui.geometry.Offset(size.width * 0.7f, size.height * 0.2f),
                    strokeWidth = stroke,
                    cap = StrokeCap.Round,
                )
            }

            AppIcon.Gateway -> {
                // A rounded port with a signal dot, suggesting a listening socket.
                drawRoundRect(
                    brush = brush,
                    topLeft = androidx.compose.ui.geometry.Offset(size.width * 0.12f, size.height * 0.12f),
                    size = androidx.compose.ui.geometry.Size(size.width * 0.76f, size.height * 0.76f),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(size.width * 0.22f),
                    style = Stroke(width = stroke),
                )
                drawCircle(
                    brush = brush,
                    radius = size.minDimension * 0.1f,
                    center = center,
                )
            }

            AppIcon.Routing -> {
                // Two nodes joined by a line: a simple routing graph.
                val r = size.minDimension * 0.1f
                val left = androidx.compose.ui.geometry.Offset(size.width * 0.24f, size.height * 0.5f)
                val right = androidx.compose.ui.geometry.Offset(size.width * 0.76f, size.height * 0.5f)
                drawLine(
                    brush = brush,
                    start = left,
                    end = right,
                    strokeWidth = stroke,
                    cap = StrokeCap.Round,
                )
                drawCircle(brush = brush, radius = r, center = left)
                drawCircle(brush = brush, radius = r, center = right)
                drawCircle(
                    brush = brush,
                    radius = r * 0.8f,
                    center = androidx.compose.ui.geometry.Offset(size.width * 0.5f, size.height * 0.32f),
                    style = Stroke(width = stroke),
                )
            }

            AppIcon.FreeModels -> {
                // A gift-box outline: a free-tier affordance.
                drawRoundRect(
                    brush = brush,
                    topLeft = androidx.compose.ui.geometry.Offset(size.width * 0.16f, size.height * 0.42f),
                    size = androidx.compose.ui.geometry.Size(size.width * 0.68f, size.height * 0.46f),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(size.width * 0.08f),
                    style = Stroke(width = stroke),
                )
                drawLine(
                    brush = brush,
                    start = androidx.compose.ui.geometry.Offset(size.width * 0.16f, size.height * 0.52f),
                    end = androidx.compose.ui.geometry.Offset(size.width * 0.84f, size.height * 0.52f),
                    strokeWidth = stroke,
                    cap = StrokeCap.Round,
                )
                drawLine(
                    brush = brush,
                    start = androidx.compose.ui.geometry.Offset(size.width * 0.5f, size.height * 0.42f),
                    end = androidx.compose.ui.geometry.Offset(size.width * 0.5f, size.height * 0.88f),
                    strokeWidth = stroke,
                    cap = StrokeCap.Round,
                )
                // The bow on top.
                drawArc(
                    brush = brush,
                    startAngle = 200f,
                    sweepAngle = 140f,
                    useCenter = false,
                    topLeft = androidx.compose.ui.geometry.Offset(size.width * 0.3f, size.height * 0.18f),
                    size = androidx.compose.ui.geometry.Size(size.width * 0.2f, size.height * 0.24f),
                    style = Stroke(width = stroke),
                )
                drawArc(
                    brush = brush,
                    startAngle = 200f,
                    sweepAngle = 140f,
                    useCenter = false,
                    topLeft = androidx.compose.ui.geometry.Offset(size.width * 0.5f, size.height * 0.18f),
                    size = androidx.compose.ui.geometry.Size(size.width * 0.2f, size.height * 0.24f),
                    style = Stroke(width = stroke),
                )
            }

            AppIcon.Settings -> {
                // Three sliders: a lightweight settings affordance.
                val rows = listOf(0.3f, 0.5f, 0.7f)
                val knobX = listOf(0.68f, 0.36f, 0.6f)
                rows.forEachIndexed { index, fraction ->
                    val y = size.height * fraction
                    drawLine(
                        brush = brush,
                        start = androidx.compose.ui.geometry.Offset(size.width * 0.14f, y),
                        end = androidx.compose.ui.geometry.Offset(size.width * 0.86f, y),
                        strokeWidth = stroke,
                        cap = StrokeCap.Round,
                    )
                    drawCircle(
                        brush = brush,
                        radius = size.minDimension * 0.11f,
                        center = androidx.compose.ui.geometry.Offset(size.width * knobX[index], y),
                    )
                }
            }
        }
    }
}

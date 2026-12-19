package dev.prism

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

@Composable
fun TabMark(tab: Int, color: Color, modifier: Modifier = Modifier.size(23.dp)) {
    Canvas(modifier) {
        val outline = Stroke(1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        scale(size.width / 24f, pivot = Offset.Zero) {
            when (tab) {
                0 -> {
                    repeat(6) { n ->
                        rotate(n * 60f, Offset(12f, 12f)) {
                            drawRoundRect(
                                color,
                                Offset(9.6f, 1.8f),
                                Size(4.8f, 7.5f),
                                CornerRadius(2.4f),
                                style = outline,
                            )
                        }
                    }
                    drawCircle(color, 1.6f, Offset(12f, 12f))
                }
                1 -> {
                    val folder =
                        Path().apply {
                            moveTo(2f, 7f)
                            quadraticTo(2f, 4f, 5f, 4f)
                            lineTo(9f, 4f)
                            lineTo(12f, 7f)
                            lineTo(19f, 7f)
                            quadraticTo(22f, 7f, 22f, 10f)
                            lineTo(22f, 17f)
                            quadraticTo(22f, 20f, 19f, 20f)
                            lineTo(5f, 20f)
                            quadraticTo(2f, 20f, 2f, 17f)
                            close()
                        }
                    drawPath(folder, color, style = outline)
                    drawLine(color, Offset(3f, 10f), Offset(21f, 10f), 1.6f)
                }
                2 -> {
                    rotate(-18f, Offset(12f, 12f)) {
                        drawOval(color, Offset(1f, 8f), Size(22f, 8f), style = outline)
                        drawCircle(color, 7.5f, Offset(12f, 12f), style = outline)
                    }
                    drawCircle(color, 1.6f, Offset(20f, 3f))
                }
                3 -> {
                    val star =
                        Path().apply {
                            moveTo(10f, 3f)
                            quadraticTo(11f, 12f, 19f, 13f)
                            quadraticTo(11f, 14f, 10f, 22f)
                            quadraticTo(9f, 14f, 2f, 13f)
                            quadraticTo(9f, 12f, 10f, 3f)
                            close()
                        }
                    drawPath(star, color, style = outline)
                    drawLine(color, Offset(19f, 2f), Offset(19f, 8f), 2f, StrokeCap.Round)
                    drawLine(color, Offset(16f, 5f), Offset(22f, 5f), 2f, StrokeCap.Round)
                }
                else -> {
                    drawCircle(color, 7.5f, Offset(10f, 10f), style = outline)
                    drawLine(color, Offset(15.5f, 15.5f), Offset(21f, 21f), 2.5f, StrokeCap.Round)
                }
            }
        }
    }
}

@Composable
fun EmptyLibrary(tab: Int) {
    val palette = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        TabMark(
            tab,
            palette.primary,
            Modifier.size(72.dp)
                .background(
                    Brush.linearGradient(
                        listOf(palette.primary.copy(.18f), Color(0xff34dac3).copy(.13f))
                    ),
                    CircleShape,
                )
                .padding(18.dp),
        )
        Spacer(Modifier.height(14.dp))
        Text(
            listOf(
                "No media here",
                "No files here",
                "No screenshots yet",
                "Nothing to review",
                "No matches",
            )[tab],
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            listOf(
                "Check your media access or try another album.",
                "Open a folder on this device or a connected drive.",
                "Share an image to Prism or allow screenshot access. Open a screenshot to read its text offline.",
                "Only accessible files appear here. No files are removed automatically.",
                "Try a file name, album, month or phrase from a saved note.",
            )[tab],
            textAlign = TextAlign.Center,
            color = palette.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

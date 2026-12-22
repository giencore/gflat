package com.bibicam.app.ui.compose

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bibicam.app.processing.BokehStyle
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

private val BokehAccentYellow = Color(0xFFFFD60A)
private val BokehInactiveText = Color(0xFF9EA4B0)
private val BokehPanelBg = Color(0xEB15151A)

@Composable
fun BokehMiniPanel(
    state: CameraUiState,
    onStyleSelected: (String) -> Unit,
    onIntensityChange: (Float) -> Unit,
    onFocusRadiusChange: (Float) -> Unit,
    onCenterReset: () -> Unit,
    modifier: Modifier = Modifier
) {
    val activeStyle = BokehStyle.fromStored(state.bokehStyle)
    val isActive = activeStyle.isActive
    val isOffCenter = abs(state.bokehFocusX - 0.5f) > 0.03f || abs(state.bokehFocusY - 0.5f) > 0.03f
    val virtualFStop = 8.0f - (state.bokehIntensity.coerceIn(0f, 1f) * 6.8f) // f/8.0 -> f/1.2

    Column(
        modifier = modifier
            .width(268.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(BokehPanelBg)
            .border(0.8.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(18.dp))
            .padding(13.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Bokeh Optik",
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (isActive) {
                    Text(
                        text = "MATIKAN",
                        color = BokehInactiveText,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.5.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { onStyleSelected(BokehStyle.OFF.name) }
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                            .testTag("bokeh_disable_button")
                    )
                }
                Text(
                    text = if (isActive) String.format(Locale.US, "f/%.1f", virtualFStop) else "MATI",
                    color = if (isActive) BokehAccentYellow else BokehInactiveText,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.5.sp
                )
            }
        }

        // Grid 3x2 gaya bentuk bokeh dengan pratinjau bentuk kanvas
        val rows = BokehStyle.SELECTABLE.chunked(3)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            rows.forEach { rowItems ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    rowItems.forEach { style ->
                        val selected = activeStyle == style
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(11.dp))
                                .background(
                                    if (selected) BokehAccentYellow.copy(alpha = 0.16f)
                                    else Color.White.copy(alpha = 0.06f)
                                )
                                .border(
                                    width = if (selected) 1.2.dp else 0.6.dp,
                                    color = if (selected) BokehAccentYellow else Color.White.copy(alpha = 0.10f),
                                    shape = RoundedCornerShape(11.dp)
                                )
                                .clickable {
                                    onStyleSelected(if (selected) BokehStyle.OFF.name else style.name)
                                }
                                .padding(vertical = 8.dp, horizontal = 4.dp)
                                .testTag("bokeh_style_${style.name.lowercase(Locale.US)}"),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            BokehShapePreview(
                                style = style,
                                tint = if (selected) BokehAccentYellow else Color.White.copy(alpha = 0.85f),
                                modifier = Modifier.size(22.dp)
                            )
                            Text(
                                text = style.shortLabel,
                                color = if (selected) BokehAccentYellow else Color.White.copy(alpha = 0.88f),
                                fontSize = 10.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }

        // Deskripsi singkat gaya aktif
        Text(
            text = if (isActive) activeStyle.description else "Pilih gaya bokeh untuk mengaktifkan blur optik real-time.",
            color = Color.White.copy(alpha = 0.68f),
            fontSize = 10.sp,
            lineHeight = 13.5.sp
        )

        if (isActive) {
            // Slider Intensitas (Aperture)
            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Intensitas Blur",
                        color = Color.White.copy(alpha = 0.8f),
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = "${(state.bokehIntensity * 100f).toInt()}%",
                        color = BokehAccentYellow,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Slider(
                    value = state.bokehIntensity,
                    onValueChange = onIntensityChange,
                    valueRange = 0.05f..1.0f,
                    colors = SliderDefaults.colors(
                        thumbColor = BokehAccentYellow,
                        activeTrackColor = BokehAccentYellow,
                        inactiveTrackColor = Color.White.copy(alpha = 0.22f)
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(28.dp)
                        .testTag("bokeh_intensity_slider")
                )
            }

            // Slider Ukuran Area Fokus (Sharp Zone Radius)
            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Area Fokus Tajam",
                        color = Color.White.copy(alpha = 0.8f),
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = "${(state.bokehFocusRadius * 100f).toInt()}%",
                        color = Color.White.copy(alpha = 0.72f),
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
                Slider(
                    value = state.bokehFocusRadius,
                    onValueChange = onFocusRadiusChange,
                    valueRange = 0.12f..0.52f,
                    colors = SliderDefaults.colors(
                        thumbColor = Color.White,
                        activeTrackColor = Color.White.copy(alpha = 0.88f),
                        inactiveTrackColor = Color.White.copy(alpha = 0.22f)
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(28.dp)
                        .testTag("bokeh_radius_slider")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Ketuk layar untuk pindah titik fokus",
                    color = Color.White.copy(alpha = 0.56f),
                    fontSize = 9.5.sp
                )
                if (isOffCenter) {
                    Text(
                        text = "Pusatkan",
                        color = BokehAccentYellow,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(onClick = onCenterReset)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                            .testTag("bokeh_reset_center_button")
                    )
                }
            }
        }
    }
}

/**
 * Cincin panduan transparan area tajam yang hanya muncul ketika panel Bokeh sedang dibuka,
 * membantu pengguna mengatur titik dan lebar area fokus dengan presisi.
 */
@Composable
fun BokehFocusGuideOverlay(
    focusX: Float,
    focusY: Float,
    focusRadius: Float,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.fillMaxSize()) {
        val cx = size.width * focusX.coerceIn(0f, 1f)
        val cy = size.height * focusY.coerceIn(0f, 1f)
        val r = size.height * focusRadius.coerceIn(0.10f, 0.55f)
        val dash = PathEffect.dashPathEffect(floatArrayOf(12f, 10f), 0f)
        drawCircle(
            color = BokehAccentYellow.copy(alpha = 0.65f),
            radius = r,
            center = Offset(cx, cy),
            style = Stroke(width = 1.6.dp.toPx(), pathEffect = dash)
        )
        drawCircle(
            color = BokehAccentYellow.copy(alpha = 0.9f),
            radius = 3.dp.toPx(),
            center = Offset(cx, cy)
        )
    }
}

@Composable
private fun BokehShapePreview(
    style: BokehStyle,
    tint: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val c = Offset(w / 2f, h / 2f)
        val r = minOf(w, h) * 0.40f
        when (style) {
            BokehStyle.CREAMY -> {
                drawCircle(color = tint.copy(alpha = 0.25f), radius = r * 1.05f, center = c)
                drawCircle(color = tint.copy(alpha = 0.72f), radius = r * 0.68f, center = c)
            }
            BokehStyle.DREAMY -> {
                drawCircle(color = tint.copy(alpha = 0.20f), radius = r * 1.15f, center = c)
                drawCircle(color = tint.copy(alpha = 0.42f), radius = r * 0.80f, center = c)
                drawCircle(color = tint, radius = r * 0.36f, center = c)
            }
            BokehStyle.SWIRLY -> {
                val stroke = Stroke(width = 1.7.dp.toPx())
                drawArc(
                    color = tint,
                    startAngle = -20f,
                    sweepAngle = 110f,
                    useCenter = false,
                    topLeft = Offset(c.x - r, c.y - r),
                    size = Size(r * 2f, r * 2f),
                    style = stroke
                )
                drawArc(
                    color = tint,
                    startAngle = 160f,
                    sweepAngle = 110f,
                    useCenter = false,
                    topLeft = Offset(c.x - r, c.y - r),
                    size = Size(r * 2f, r * 2f),
                    style = stroke
                )
                drawCircle(color = tint.copy(alpha = 0.65f), radius = r * 0.25f, center = c)
            }
            BokehStyle.BUBBLE -> {
                drawCircle(
                    color = tint,
                    radius = r,
                    center = c,
                    style = Stroke(width = 1.9.dp.toPx())
                )
                drawCircle(
                    color = tint.copy(alpha = 0.16f),
                    radius = r * 0.86f,
                    center = c
                )
            }
            BokehStyle.HEXAGON -> {
                val path = Path()
                for (i in 0 until 6) {
                    val a = (PI * 2.0 * i / 6.0) - PI / 2.0
                    val px = c.x + (cos(a) * r).toFloat()
                    val py = c.y + (sin(a) * r).toFloat()
                    if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
                }
                path.close()
                drawPath(path = path, color = tint.copy(alpha = 0.28f))
                drawPath(path = path, color = tint, style = Stroke(width = 1.6.dp.toPx()))
            }
            BokehStyle.ANAMORPHIC -> {
                drawOval(
                    color = tint.copy(alpha = 0.25f),
                    topLeft = Offset(c.x - r * 1.15f, c.y - r * 0.56f),
                    size = Size(r * 2.30f, r * 1.12f)
                )
                drawOval(
                    color = tint,
                    topLeft = Offset(c.x - r * 1.15f, c.y - r * 0.56f),
                    size = Size(r * 2.30f, r * 1.12f),
                    style = Stroke(width = 1.6.dp.toPx())
                )
            }
            BokehStyle.OFF -> Unit
        }
    }
}

package com.bibicam.app.ui.compose

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Kumpulan ikon vektor tipis bergaya Samsung One UI Camera.
 * Semua dibuat langsung dengan ImageVector.Builder tanpa file aset eksternal.
 */
object OneUiIcons {

    private fun strokeIcon(name: String, block: ImageVector.Builder.() -> Unit): ImageVector {
        return ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).apply(block).build()
    }

    val FlashOn: ImageVector by lazy {
        strokeIcon("OneUiFlashOn") {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 1.7f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(13.2f, 2.5f)
                lineTo(5.8f, 13.0f)
                horizontalLineTo(11.6f)
                lineTo(10.8f, 21.5f)
                lineTo(18.2f, 11.0f)
                horizontalLineTo(12.4f)
                close()
            }
        }
    }

    val FlashOff: ImageVector by lazy {
        strokeIcon("OneUiFlashOff") {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 1.7f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(13.4f, 2.5f)
                lineTo(9.2f, 8.6f)
                moveTo(6.2f, 13.0f)
                horizontalLineTo(11.6f)
                lineTo(10.8f, 21.5f)
                lineTo(15.2f, 15.2f)
                moveTo(17.9f, 11.3f)
                horizontalLineTo(12.9f)
                moveTo(3.5f, 3.5f)
                lineTo(20.5f, 20.5f)
            }
        }
    }

    val MotionPhotoOff: ImageVector by lazy {
        strokeIcon("OneUiMotionPhotoOff") {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 1.6f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                // Rounded rectangle frame
                moveTo(6.5f, 5.5f)
                horizontalLineTo(17.5f)
                arcTo(3f, 3f, 0f, false, true, 20.5f, 8.5f)
                verticalLineTo(15.5f)
                arcTo(3f, 3f, 0f, false, true, 17.5f, 18.5f)
                horizontalLineTo(6.5f)
                arcTo(3f, 3f, 0f, false, true, 3.5f, 15.5f)
                verticalLineTo(8.5f)
                arcTo(3f, 3f, 0f, false, true, 6.5f, 5.5f)
                close()
                // Diagonal slash
                moveTo(4.0f, 4.0f)
                lineTo(20.0f, 20.0f)
            }
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 1.5f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(10.5f, 9.2f)
                lineTo(15.0f, 12.0f)
                lineTo(10.5f, 14.8f)
                close()
            }
        }
    }

    val MotionPhotoOn: ImageVector by lazy {
        strokeIcon("OneUiMotionPhotoOn") {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 1.6f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(6.5f, 5.5f)
                horizontalLineTo(17.5f)
                arcTo(3f, 3f, 0f, false, true, 20.5f, 8.5f)
                verticalLineTo(15.5f)
                arcTo(3f, 3f, 0f, false, true, 17.5f, 18.5f)
                horizontalLineTo(6.5f)
                arcTo(3f, 3f, 0f, false, true, 3.5f, 15.5f)
                verticalLineTo(8.5f)
                arcTo(3f, 3f, 0f, false, true, 6.5f, 5.5f)
                close()
            }
            path(fill = SolidColor(Color.White)) {
                moveTo(10.2f, 8.8f)
                lineTo(15.6f, 12.0f)
                lineTo(10.2f, 15.2f)
                close()
            }
        }
    }

    val FilterDots: ImageVector by lazy {
        strokeIcon("OneUiFilterDots") {
            // Top circle
            path(stroke = SolidColor(Color.White), strokeLineWidth = 1.6f) {
                moveTo(12f, 4.2f)
                arcTo(4.1f, 4.1f, 0f, true, true, 11.99f, 4.2f)
                close()
            }
            // Right filled/soft circle
            path(fill = SolidColor(Color.White.copy(alpha = 0.85f))) {
                moveTo(16.1f, 11.1f)
                arcTo(3.9f, 3.9f, 0f, true, true, 16.09f, 11.1f)
                close()
            }
            // Left stippled dots cluster
            val dots = listOf(
                6.2f to 13.0f, 8.6f to 13.0f, 11.0f to 13.0f,
                5.4f to 15.4f, 7.8f to 15.4f, 10.2f to 15.4f,
                6.4f to 17.8f, 8.8f to 17.8f, 11.2f to 17.8f
            )
            for ((cx, cy) in dots) {
                path(fill = SolidColor(Color.White)) {
                    moveTo(cx, cy - 0.85f)
                    arcTo(0.85f, 0.85f, 0f, true, true, cx - 0.01f, cy - 0.85f)
                    close()
                }
            }
        }
    }

    val AutoFramingOff: ImageVector by lazy {
        strokeIcon("OneUiAutoFramingOff") {
            // Running person silhouette (clean thin strokes)
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 1.65f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                // Head
                moveTo(13.8f, 4.6f)
                arcTo(1.5f, 1.5f, 0f, true, true, 13.79f, 4.6f)
                close()
                // Torso & legs
                moveTo(12.2f, 8.4f)
                lineTo(10.6f, 13.5f)
                lineTo(7.4f, 16.2f)
                lineTo(5.6f, 20.0f)
                moveTo(10.6f, 13.5f)
                lineTo(14.0f, 15.6f)
                lineTo(14.6f, 20.0f)
                // Arms
                moveTo(8.0f, 10.8f)
                lineTo(11.6f, 8.7f)
                lineTo(15.6f, 10.4f)
                lineTo(17.8f, 9.2f)
                // Slash
                moveTo(3.5f, 3.5f)
                lineTo(20.5f, 20.5f)
            }
        }
    }

    val AutoFramingOn: ImageVector by lazy {
        strokeIcon("OneUiAutoFramingOn") {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 1.65f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(13.8f, 4.6f)
                arcTo(1.5f, 1.5f, 0f, true, true, 13.79f, 4.6f)
                close()
                moveTo(12.2f, 8.4f)
                lineTo(10.6f, 13.5f)
                lineTo(7.4f, 16.2f)
                lineTo(5.6f, 20.0f)
                moveTo(10.6f, 13.5f)
                lineTo(14.0f, 15.6f)
                lineTo(14.6f, 20.0f)
                moveTo(8.0f, 10.8f)
                lineTo(11.6f, 8.7f)
                lineTo(15.6f, 10.4f)
                lineTo(17.8f, 9.2f)
            }
        }
    }

    val FourDotsGrid: ImageVector by lazy {
        strokeIcon("OneUiFourDots") {
            val centers = listOf(8.5f to 8.5f, 15.5f to 8.5f, 8.5f to 15.5f, 15.5f to 15.5f)
            for ((cx, cy) in centers) {
                path(fill = SolidColor(Color.White)) {
                    moveTo(cx, cy - 2.15f)
                    arcTo(2.15f, 2.15f, 0f, true, true, cx - 0.01f, cy - 2.15f)
                    close()
                }
            }
        }
    }

    val TimerStopwatch: ImageVector by lazy {
        strokeIcon("OneUiTimer") {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 1.65f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                // Circle body
                moveTo(12f, 5.2f)
                arcTo(7.5f, 7.5f, 0f, true, true, 11.99f, 5.2f)
                close()
                // Top button
                moveTo(10.0f, 2.8f)
                horizontalLineTo(14.0f)
                // Hand
                moveTo(12.0f, 12.7f)
                lineTo(15.4f, 9.4f)
            }
            path(fill = SolidColor(Color.White)) {
                moveTo(12f, 11.6f)
                arcTo(1.1f, 1.1f, 0f, true, true, 11.99f, 11.6f)
                close()
            }
        }
    }

    val FocusTrackingOff: ImageVector by lazy {
        strokeIcon("OneUiFocusTrackingOff") {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 1.6f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                // Corner brackets
                moveTo(4.5f, 8.5f); verticalLineTo(5.8f); lineTo(5.8f, 4.5f); horizontalLineTo(8.5f)
                moveTo(15.5f, 4.5f); horizontalLineTo(18.2f); lineTo(19.5f, 5.8f); verticalLineTo(8.5f)
                moveTo(4.5f, 15.5f); verticalLineTo(18.2f); lineTo(5.8f, 19.5f); horizontalLineTo(8.5f)
                moveTo(15.5f, 19.5f); horizontalLineTo(18.2f); lineTo(19.5f, 18.2f); verticalLineTo(15.5f)
                // Slash
                moveTo(4.0f, 4.0f)
                lineTo(20.0f, 20.0f)
            }
        }
    }

    val FocusTrackingOn: ImageVector by lazy {
        strokeIcon("OneUiFocusTrackingOn") {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 1.65f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(4.5f, 8.5f); verticalLineTo(5.8f); lineTo(5.8f, 4.5f); horizontalLineTo(8.5f)
                moveTo(15.5f, 4.5f); horizontalLineTo(18.2f); lineTo(19.5f, 5.8f); verticalLineTo(8.5f)
                moveTo(4.5f, 15.5f); verticalLineTo(18.2f); lineTo(5.8f, 19.5f); horizontalLineTo(8.5f)
                moveTo(15.5f, 19.5f); horizontalLineTo(18.2f); lineTo(19.5f, 18.2f); verticalLineTo(15.5f)
                moveTo(12f, 9.6f)
                arcTo(2.4f, 2.4f, 0f, true, true, 11.99f, 9.6f)
                close()
            }
        }
    }

    val CrescentMoon: ImageVector by lazy {
        strokeIcon("OneUiCrescentMoon") {
            path(fill = SolidColor(Color(0xFFFFC107))) {
                moveTo(15.8f, 3.2f)
                curveTo(10.6f, 3.6f, 6.6f, 7.9f, 6.6f, 13.1f)
                curveTo(6.6f, 18.5f, 11.0f, 22.0f, 16.0f, 20.9f)
                curveTo(17.9f, 20.5f, 19.6f, 19.4f, 20.7f, 17.8f)
                curveTo(16.6f, 18.6f, 12.6f, 15.5f, 12.6f, 11.2f)
                curveTo(12.6f, 7.8f, 13.9f, 5.0f, 15.8f, 3.2f)
                close()
            }
        }
    }

    val FlipCamera: ImageVector by lazy {
        strokeIcon("OneUiFlipCamera") {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 1.7f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                // Upper curved arc
                moveTo(5.8f, 10.6f)
                arcTo(6.6f, 6.6f, 0f, false, true, 17.8f, 8.2f)
                // Upper arrowhead
                moveTo(15.2f, 7.9f)
                lineTo(18.1f, 8.4f)
                lineTo(18.2f, 5.5f)
                // Lower curved arc
                moveTo(18.2f, 13.4f)
                arcTo(6.6f, 6.6f, 0f, false, true, 6.2f, 15.8f)
                // Lower arrowhead
                moveTo(8.8f, 16.1f)
                lineTo(5.9f, 15.6f)
                lineTo(5.8f, 18.5f)
            }
        }
    }

    val SettingsGear: ImageVector by lazy {
        strokeIcon("OneUiSettingsGear") {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 1.6f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(12f, 8.8f)
                arcTo(3.2f, 3.2f, 0f, true, true, 11.99f, 8.8f)
                close()
                moveTo(10.2f, 3.0f); horizontalLineTo(13.8f); lineTo(14.3f, 5.2f)
                lineTo(16.2f, 6.0f); lineTo(18.1f, 4.7f); lineTo(20.6f, 7.2f); lineTo(19.3f, 9.1f)
                lineTo(20.1f, 11.0f); lineTo(22.0f, 11.5f); verticalLineTo(12.5f)
                lineTo(20.1f, 13.0f); lineTo(19.3f, 14.9f); lineTo(20.6f, 16.8f); lineTo(18.1f, 19.3f)
                lineTo(16.2f, 18.0f); lineTo(14.3f, 18.8f); lineTo(13.8f, 21.0f); horizontalLineTo(10.2f)
                lineTo(9.7f, 18.8f); lineTo(7.8f, 18.0f); lineTo(5.9f, 19.3f); lineTo(3.4f, 16.8f)
                lineTo(4.7f, 14.9f); lineTo(3.9f, 13.0f); lineTo(2.0f, 12.5f); verticalLineTo(11.5f)
                lineTo(3.9f, 11.0f); lineTo(4.7f, 9.1f); lineTo(3.4f, 7.2f); lineTo(5.9f, 4.7f)
                lineTo(7.8f, 6.0f); lineTo(9.7f, 5.2f); close()
            }
        }
    }

    val CloseX: ImageVector by lazy {
        strokeIcon("OneUiCloseX") {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round
            ) {
                moveTo(7.0f, 7.0f); lineTo(17.0f, 17.0f)
                moveTo(17.0f, 7.0f); lineTo(7.0f, 17.0f)
            }
        }
    }

    val StabilizationHand: ImageVector by lazy {
        strokeIcon("OneUiStabilization") {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 1.6f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(6.5f, 8.5f); horizontalLineTo(17.5f); verticalLineTo(16.5f); horizontalLineTo(6.5f); close()
                moveTo(3.5f, 10.0f); lineTo(3.5f, 15.0f)
                moveTo(20.5f, 10.0f); lineTo(20.5f, 15.0f)
            }
        }
    }

    val FlatFieldAperture: ImageVector by lazy {
        strokeIcon("OneUiFlatField") {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 1.55f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(12f, 3.5f)
                arcTo(8.5f, 8.5f, 0f, true, true, 11.99f, 3.5f)
                close()
                moveTo(12f, 3.5f); lineTo(14.5f, 10.0f)
                moveTo(19.4f, 7.8f); lineTo(13.2f, 12.2f)
                moveTo(19.4f, 16.2f); lineTo(11.8f, 14.5f)
                moveTo(12f, 20.5f); lineTo(9.5f, 14.0f)
                moveTo(4.6f, 16.2f); lineTo(10.8f, 11.8f)
                moveTo(4.6f, 7.8f); lineTo(12.2f, 9.5f)
            }
        }
    }

    val FocusPeakingOn: ImageVector by lazy {
        strokeIcon("OneUiFocusPeakingOn") {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 1.65f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(4.5f, 8.5f); verticalLineTo(5.8f); lineTo(5.8f, 4.5f); horizontalLineTo(8.5f)
                moveTo(15.5f, 4.5f); horizontalLineTo(18.2f); lineTo(19.5f, 5.8f); verticalLineTo(8.5f)
                moveTo(4.5f, 15.5f); verticalLineTo(18.2f); lineTo(5.8f, 19.5f); horizontalLineTo(8.5f)
                moveTo(15.5f, 19.5f); horizontalLineTo(18.2f); lineTo(19.5f, 18.2f); verticalLineTo(15.5f)
                // Edge-peaking mountain / waveform lines inside frame
                moveTo(7.5f, 14.5f); lineTo(10.6f, 10.2f); lineTo(13.0f, 13.0f); lineTo(14.8f, 11.2f); lineTo(16.8f, 14.5f)
            }
        }
    }

    val FocusPeakingOff: ImageVector by lazy {
        strokeIcon("OneUiFocusPeakingOff") {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 1.6f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(4.5f, 8.5f); verticalLineTo(5.8f); lineTo(5.8f, 4.5f); horizontalLineTo(8.5f)
                moveTo(15.5f, 4.5f); horizontalLineTo(18.2f); lineTo(19.5f, 5.8f); verticalLineTo(8.5f)
                moveTo(4.5f, 15.5f); verticalLineTo(18.2f); lineTo(5.8f, 19.5f); horizontalLineTo(8.5f)
                moveTo(15.5f, 19.5f); horizontalLineTo(18.2f); lineTo(19.5f, 18.2f); verticalLineTo(15.5f)
                moveTo(7.5f, 14.5f); lineTo(10.6f, 10.2f); lineTo(13.0f, 13.0f)
                // Diagonal slash
                moveTo(4.0f, 4.0f); lineTo(20.0f, 20.0f)
            }
        }
    }

    val WbSliders: ImageVector by lazy {
        strokeIcon("OneUiWbSliders") {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 1.7f,
                strokeLineCap = StrokeCap.Round
            ) {
                moveTo(4f, 8f); horizontalLineTo(12.5f)
                moveTo(16f, 8f); horizontalLineTo(20f)
                moveTo(14.2f, 5.6f); verticalLineTo(10.4f)
                moveTo(4f, 16f); horizontalLineTo(8f)
                moveTo(11.5f, 16f); horizontalLineTo(20f)
                moveTo(9.8f, 13.6f); verticalLineTo(18.4f)
            }
        }
    }

    val WbBulb: ImageVector by lazy {
        strokeIcon("OneUiWbBulb") {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 1.65f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(9.2f, 15.0f)
                curveTo(7.4f, 13.9f, 6.5f, 12.1f, 6.5f, 10.0f)
                curveTo(6.5f, 7.0f, 9.0f, 4.6f, 12.0f, 4.6f)
                curveTo(15.0f, 4.6f, 17.5f, 7.0f, 17.5f, 10.0f)
                curveTo(17.5f, 12.1f, 16.6f, 13.9f, 14.8f, 15.0f)
                verticalLineTo(17.0f)
                horizontalLineTo(9.2f)
                close()
                moveTo(9.8f, 19.6f); horizontalLineTo(14.2f)
                moveTo(12f, 1.8f); verticalLineTo(3.0f)
                moveTo(4.0f, 10f); horizontalLineTo(2.8f)
                moveTo(20.0f, 10f); horizontalLineTo(21.2f)
                moveTo(5.8f, 4.4f); lineTo(4.9f, 3.5f)
                moveTo(18.2f, 4.4f); lineTo(19.1f, 3.5f)
            }
        }
    }

    val WbSun: ImageVector by lazy {
        strokeIcon("OneUiWbSun") {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 1.65f,
                strokeLineCap = StrokeCap.Round
            ) {
                moveTo(12f, 8f)
                arcTo(4f, 4f, 0f, true, false, 12f, 16f)
                arcTo(4f, 4f, 0f, true, false, 12f, 8f)
                moveTo(12f, 2.5f); verticalLineTo(4.8f)
                moveTo(12f, 19.2f); verticalLineTo(21.5f)
                moveTo(2.5f, 12f); horizontalLineTo(4.8f)
                moveTo(19.2f, 12f); horizontalLineTo(21.5f)
                moveTo(5.3f, 5.3f); lineTo(6.9f, 6.9f)
                moveTo(17.1f, 17.1f); lineTo(18.7f, 18.7f)
                moveTo(18.7f, 5.3f); lineTo(17.1f, 6.9f)
                moveTo(6.9f, 17.1f); lineTo(5.3f, 18.7f)
            }
        }
    }

    val WbFluorescent: ImageVector by lazy {
        strokeIcon("OneUiWbFluorescent") {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 1.7f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(4.5f, 10.5f); horizontalLineTo(19.5f); verticalLineTo(13.5f); horizontalLineTo(4.5f); close()
                moveTo(8f, 6.5f); verticalLineTo(8.0f)
                moveTo(12f, 5.8f); verticalLineTo(8.0f)
                moveTo(16f, 6.5f); verticalLineTo(8.0f)
                moveTo(8f, 16.0f); verticalLineTo(17.5f)
                moveTo(12f, 16.0f); verticalLineTo(18.2f)
                moveTo(16f, 16.0f); verticalLineTo(17.5f)
            }
        }
    }

    val WbCloud: ImageVector by lazy {
        strokeIcon("OneUiWbCloud") {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 1.65f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(7.2f, 17.2f)
                horizontalLineTo(17.2f)
                curveTo(19.3f, 17.2f, 20.8f, 15.8f, 20.8f, 13.9f)
                curveTo(20.8f, 12.1f, 19.5f, 10.7f, 17.7f, 10.6f)
                curveTo(17.1f, 7.9f, 14.8f, 6.2f, 12.1f, 6.2f)
                curveTo(9.4f, 6.2f, 7.1f, 8.0f, 6.6f, 10.6f)
                curveTo(4.6f, 10.8f, 3.2f, 12.2f, 3.2f, 14.0f)
                curveTo(3.2f, 15.8f, 4.9f, 17.2f, 7.2f, 17.2f)
                close()
            }
        }
    }

    val MacroFlower: ImageVector by lazy {
        strokeIcon("OneUiMacroFlower") {
            path(
                fill = SolidColor(Color.White),
                stroke = SolidColor(Color.White),
                strokeLineWidth = 0.8f,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(12f, 19.2f)
                curveTo(8.0f, 18.8f, 5.5f, 15.8f, 5.5f, 11.2f)
                lineTo(5.5f, 7.5f)
                lineTo(9.2f, 10.2f)
                lineTo(12f, 5.6f)
                lineTo(14.8f, 10.2f)
                lineTo(18.5f, 7.5f)
                lineTo(18.5f, 11.2f)
                curveTo(18.5f, 15.8f, 16.0f, 18.8f, 12f, 19.2f)
                close()
            }
        }
    }

    val FocusMountain: ImageVector by lazy {
        strokeIcon("OneUiFocusMountain") {
            path(
                fill = SolidColor(Color.White),
                stroke = SolidColor(Color.White),
                strokeLineWidth = 1.0f,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(3.0f, 18.5f)
                lineTo(9.0f, 7.8f)
                lineTo(13.2f, 14.0f)
                lineTo(16.0f, 10.2f)
                lineTo(21.0f, 18.5f)
                close()
            }
        }
    }

    val PhotoCamera: ImageVector by lazy {
        strokeIcon("OneUiPhotoCamera") {
            path(
                fill = SolidColor(Color.White),
                stroke = SolidColor(Color.White),
                strokeLineWidth = 0.6f,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(9.2f, 5.5f)
                lineTo(10.4f, 4.0f)
                horizontalLineTo(13.6f)
                lineTo(14.8f, 5.5f)
                horizontalLineTo(18.5f)
                curveTo(19.9f, 5.5f, 21.0f, 6.6f, 21.0f, 8.0f)
                verticalLineTo(17.2f)
                curveTo(21.0f, 18.6f, 19.9f, 19.7f, 18.5f, 19.7f)
                horizontalLineTo(5.5f)
                curveTo(4.1f, 19.7f, 3.0f, 18.6f, 3.0f, 17.2f)
                verticalLineTo(8.0f)
                curveTo(3.0f, 6.6f, 4.1f, 5.5f, 5.5f, 5.5f)
                close()
            }
            path(
                fill = SolidColor(Color(0xFF1A1A1D))
            ) {
                moveTo(12f, 9.2f)
                curveTo(13.9f, 9.2f, 15.4f, 10.7f, 15.4f, 12.6f)
                curveTo(15.4f, 14.5f, 13.9f, 16.0f, 12f, 16.0f)
                curveTo(10.1f, 16.0f, 8.6f, 14.5f, 8.6f, 12.6f)
                curveTo(8.6f, 10.7f, 10.1f, 9.2f, 12f, 9.2f)
                close()
            }
            path(
                fill = SolidColor(Color.White)
            ) {
                moveTo(12f, 10.5f)
                curveTo(13.2f, 10.5f, 14.1f, 11.4f, 14.1f, 12.6f)
                curveTo(14.1f, 13.8f, 13.2f, 14.7f, 12f, 14.7f)
                curveTo(10.8f, 14.7f, 9.9f, 13.8f, 9.9f, 12.6f)
                curveTo(9.9f, 11.4f, 10.8f, 10.5f, 12f, 10.5f)
                close()
            }
        }
    }

    val VideoCamera: ImageVector by lazy {
        strokeIcon("OneUiVideoCamera") {
            path(
                fill = SolidColor(Color.White),
                stroke = SolidColor(Color.White),
                strokeLineWidth = 0.6f,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(4.2f, 6.8f)
                horizontalLineTo(14.3f)
                curveTo(15.5f, 6.8f, 16.5f, 7.8f, 16.5f, 9.0f)
                verticalLineTo(15.0f)
                curveTo(16.5f, 16.2f, 15.5f, 17.2f, 14.3f, 17.2f)
                horizontalLineTo(4.2f)
                curveTo(3.0f, 17.2f, 2.0f, 16.2f, 2.0f, 15.0f)
                verticalLineTo(9.0f)
                curveTo(2.0f, 7.8f, 3.0f, 6.8f, 4.2f, 6.8f)
                close()
            }
            path(
                fill = SolidColor(Color.White),
                stroke = SolidColor(Color.White),
                strokeLineWidth = 0.6f,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(16.8f, 10.4f)
                lineTo(21.6f, 7.6f)
                verticalLineTo(16.4f)
                lineTo(16.8f, 13.6f)
                close()
            }
        }
    }

    val BokehIcon: ImageVector by lazy {
        strokeIcon("OneUiBokeh") {
            // Lingkaran besar kiri-bawah
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 1.6f
            ) {
                moveTo(9.2f, 9.0f)
                arcTo(5.2f, 5.2f, 0f, true, true, 9.19f, 9.0f)
                close()
            }
            // Lingkaran sedang kanan-atas
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 1.45f
            ) {
                moveTo(15.6f, 4.4f)
                arcTo(3.6f, 3.6f, 0f, true, true, 15.59f, 4.4f)
                close()
            }
            // Lingkaran kecil kanan-bawah (filled highlight)
            path(fill = SolidColor(Color.White)) {
                moveTo(17.8f, 14.3f)
                arcTo(2.0f, 2.0f, 0f, true, true, 17.79f, 14.3f)
                close()
            }
        }
    }
}

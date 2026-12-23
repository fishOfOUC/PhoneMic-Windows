package com.phonemic.android.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * 极轻量内置矢量图标集（避免引入 10MB+ 的 material-icons-extended，保持 APK 精简与极速冷启动）。
 */
object AppIcons {

    val QrScan: ImageVector by lazy {
        icon("QrScan") {
            // 4 corner brackets + center bar
            strokePath("M4,9V6a2,2 0,0 1,2 -2h3M15,4h3a2,2 0,0 1,2 2v3M20,15v3a2,2 0,0 1,-2 2h-3M9,20H6a2,2 0,0 1,-2 -2v-3")
            strokePath("M7,12h10")
        }
    }

    val Send: ImageVector by lazy {
        icon("Send") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(3.4f, 20.4f)
                lineTo(20.85f, 12.92f)
                curveTo(21.66f, 12.57f, 21.66f, 11.43f, 20.85f, 11.08f)
                lineTo(3.4f, 3.6f)
                curveTo(2.74f, 3.31f, 2.01f, 3.8f, 2.01f, 4.51f)
                lineTo(2f, 9.12f)
                curveTo(2f, 9.62f, 2.37f, 10.05f, 2.87f, 10.11f)
                lineTo(17f, 12f)
                lineTo(2.87f, 13.88f)
                curveTo(2.37f, 13.95f, 2f, 14.38f, 2f, 14.88f)
                lineTo(2.01f, 19.49f)
                curveTo(2.01f, 20.2f, 2.74f, 20.69f, 3.4f, 20.4f)
                close()
            }
        }
    }

    val Bolt: ImageVector by lazy {
        icon("Bolt") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(13f, 2f)
                lineTo(4.5f, 13.5f)
                horizontalLineTo(11.5f)
                lineTo(10.5f, 22f)
                lineTo(19.5f, 10.5f)
                horizontalLineTo(12.5f)
                close()
            }
        }
    }

    val Mic: ImageVector by lazy {
        icon("Mic") {
            strokePath("M12,3a3,3 0,0 1,3 3v6a3,3 0,0 1,-6 0V6a3,3 0,0 1,3 -3z")
            strokePath("M19,11a7,7 0,0 1,-14 0")
            strokePath("M12,18v3M8.5,21h7")
        }
    }

    val Computer: ImageVector by lazy {
        icon("Computer") {
            strokePath("M3,6a2,2 0,0 1,2 -2h14a2,2 0,0 1,2 2v9a2,2 0,0 1,-2 2H5a2,2 0,0 1,-2 -2V6z")
            strokePath("M8,20h8M12,17v3")
        }
    }

    val Lock: ImageVector by lazy {
        icon("Lock") {
            strokePath("M6,11h12a2,2 0,0 1,2 2v6a2,2 0,0 1,-2 2H6a2,2 0,0 1,-2 -2v-6a2,2 0,0 1,2 -2z")
            strokePath("M8,11V7a4,4 0,0 1,8 0v4")
        }
    }

    val Close: ImageVector by lazy {
        icon("Close") {
            strokePath("M6,6l12,12M18,6L6,18")
        }
    }

    val Clear: ImageVector by lazy {
        icon("Clear") {
            strokePath("M4,7h16M10,11v6M14,11v6M6,7l1,12a2,2 0,0 0,2 2h6a2,2 0,0 0,2 -2l1,-12M9,7V4a1,1 0,0 1,1 -1h4a1,1 0,0 1,1 1v3")
        }
    }

    val Refresh: ImageVector by lazy {
        icon("Refresh") {
            strokePath("M20,12a8,8 0,1 1,-2.34 -5.66L20,8.7")
            strokePath("M20,4v4.7h-4.7")
        }
    }

    val FlashOn: ImageVector by lazy {
        icon("FlashOn") {
            strokePath("M13,2L4.5,13.5H11.5L10.5,22L19.5,10.5H12.5L13,2z")
        }
    }

    val Copy: ImageVector by lazy {
        icon("Copy") {
            strokePath("M9,9h10a2,2 0,0 1,2 2v9a2,2 0,0 1,-2 2H9a2,2 0,0 1,-2 -2v-9a2,2 0,0 1,2 -2z")
            strokePath("M5,15H4a2,2 0,0 1,-2 -2V4a2,2 0,0 1,2 -2h9a2,2 0,0 1,2 2v1")
        }
    }

    val ChevronDown: ImageVector by lazy {
        icon("ChevronDown") {
            strokePath("M6,9l6,6 6,-6")
        }
    }

    val Add: ImageVector by lazy {
        icon("Add") {
            strokePath("M12,5v14M5,12h14")
        }
    }

    val Keyboard: ImageVector by lazy {
        icon("Keyboard") {
            strokePath("M3,6h18a2,2 0,0 1,2 2v8a2,2 0,0 1,-2 2H3a2,2 0,0 1,-2 -2V8a2,2 0,0 1,2 -2z")
            strokePath("M6,10h.01M10,10h.01M14,10h.01M18,10h.01M7,14h10")
        }
    }

    val Folder: ImageVector by lazy {
        icon("Folder") {
            strokePath("M3,7a2,2 0,0 1,2 -2h4l2,2h8a2,2 0,0 1,2 2v8a2,2 0,0 1,-2 2H5a2,2 0,0 1,-2 -2V7z")
        }
    }

    val Photo: ImageVector by lazy {
        icon("Photo") {
            strokePath("M4,5h16a2,2 0,0 1,2 2v10a2,2 0,0 1,-2 2H4a2,2 0,0 1,-2 -2V7a2,2 0,0 1,2 -2z")
            strokePath("M8.5,10a1.5,1.5 0,1 0,0.01 0z")
            strokePath("M21,15l-5,-5L5,21")
        }
    }

    val Camera: ImageVector by lazy {
        icon("Camera") {
            strokePath("M4,8h3l2,-2h6l2,2h3a2,2 0,0 1,2 2v8a2,2 0,0 1,-2 2H4a2,2 0,0 1,-2 -2v-8a2,2 0,0 1,2 -2z")
            strokePath("M12,11a3,3 0,1 0,0.01 0z")
        }
    }

    val Touchpad: ImageVector by lazy {
        icon("Touchpad") {
            strokePath("M4,4h16a2,2 0,0 1,2 2v12a2,2 0,0 1,-2 2H4a2,2 0,0 1,-2 -2V6a2,2 0,0 1,2 -2z")
            strokePath("M2,15h20M12,15v5")
        }
    }

    val Joystick: ImageVector by lazy {
        icon("Joystick") {
            strokePath("M12,4a3.5,3.5 0,1 0,0.01 0z")
            strokePath("M12,11v5M5,19a2,2 0,0 1,2 -2h10a2,2 0,0 1,2 2v1H5v-1z")
        }
    }

    val Settings: ImageVector by lazy {
        icon("Settings") {
            strokePath("M12,9a3,3 0,1 0,0.01 0z")
            strokePath("M19.4,15a1.65,1.65 0,0 0,0.33 1.82l0.06,0.06a2,2 0,1 1,-2.83 2.83l-0.06,-0.06a1.65,1.65 0,0 0,-1.82 -0.33a1.65,1.65 0,0 0,-1 1.51V21a2,2 0,1 1,-4 0v-0.09a1.65,1.65 0,0 0,-1 -1.51a1.65,1.65 0,0 0,-1.82 0.33l-0.06,0.06a2,2 0,1 1,-2.83 -2.83l0.06,-0.06a1.65,1.65 0,0 0,0.33 -1.82a1.65,1.65 0,0 0,-1.51 -1H3a2,2 0,1 1,0 -4h0.09a1.65,1.65 0,0 0,1.51 -1a1.65,1.65 0,0 0,-0.33 -1.82l-0.06,-0.06a2,2 0,1 1,2.83 -2.83l0.06,0.06a1.65,1.65 0,0 0,1.82 0.33h0.01a1.65,1.65 0,0 0,1 -1.51V3a2,2 0,1 1,4 0v0.09a1.65,1.65 0,0 0,1 1.51a1.65,1.65 0,0 0,1.82 -0.33l0.06,-0.06a2,2 0,1 1,2.83 2.83l-0.06,0.06a1.65,1.65 0,0 0,-0.33 1.82v0.01a1.65,1.65 0,0 0,1.51 1H21a2,2 0,1 1,0 4h-0.09a1.65,1.65 0,0 0,-1.51 1z")
        }
    }

    val ArrowUp: ImageVector by lazy {
        icon("ArrowUp") {
            strokePath("M18,15l-6,-6 -6,6")
        }
    }

    val Check: ImageVector by lazy {
        icon("Check") {
            strokePath("M5,13l4,4L19,7")
        }
    }

    private fun icon(name: String, block: ImageVector.Builder.() -> Unit): ImageVector {
        return ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).apply(block).build()
    }

    private fun ImageVector.Builder.strokePath(pathData: String) {
        path(
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            // Simple parser for M/L/H/V/A/a/l/h/v/z used above
            val tokens = Regex("[A-Za-z]|-?\\d+(?:\\.\\d+)?").findAll(pathData).map { it.value }.toList()
            var i = 0
            var cmd = ' '
            while (i < tokens.size) {
                val t = tokens[i]
                if (t.length == 1 && t[0].isLetter()) {
                    cmd = t[0]
                    i++
                    if (cmd == 'z' || cmd == 'Z') {
                        close()
                        continue
                    }
                }
                when (cmd) {
                    'M' -> { moveTo(tokens[i].toFloat(), tokens[i + 1].toFloat()); i += 2; cmd = 'L' }
                    'L' -> { lineTo(tokens[i].toFloat(), tokens[i + 1].toFloat()); i += 2 }
                    'l' -> { lineToRelative(tokens[i].toFloat(), tokens[i + 1].toFloat()); i += 2 }
                    'H' -> { horizontalLineTo(tokens[i].toFloat()); i += 1 }
                    'h' -> { horizontalLineToRelative(tokens[i].toFloat()); i += 1 }
                    'V' -> { verticalLineTo(tokens[i].toFloat()); i += 1 }
                    'v' -> { verticalLineToRelative(tokens[i].toFloat()); i += 1 }
                    'A' -> {
                        arcTo(
                            tokens[i].toFloat(), tokens[i + 1].toFloat(), tokens[i + 2].toFloat(),
                            tokens[i + 3].toInt() != 0, tokens[i + 4].toInt() != 0,
                            tokens[i + 5].toFloat(), tokens[i + 6].toFloat()
                        )
                        i += 7
                    }
                    'a' -> {
                        arcToRelative(
                            tokens[i].toFloat(), tokens[i + 1].toFloat(), tokens[i + 2].toFloat(),
                            tokens[i + 3].toInt() != 0, tokens[i + 4].toInt() != 0,
                            tokens[i + 5].toFloat(), tokens[i + 6].toFloat()
                        )
                        i += 7
                    }
                    else -> i++
                }
            }
        }
    }
}

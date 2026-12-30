package com.tftcoach.app.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * Self-contained 24dp Material vector icons used by TFT AI Voice Coach.
 *
 * Replaces `androidx.compose.material:material-icons-extended` (~40 MB / 11,000+ classes) so
 * R8 release builds finish 3-4x faster while keeping exact vector crispness and minimal APK size.
 */
object CoachIcons {

    val AutoAwesome: ImageVector by lazy {
        materialIcon(
            name = "AutoAwesome",
            pathData = "M19,9l1.25,-2.75L23,5l-2.75,-1.25L19,1l-1.25,2.75L15,5l2.75,1.25L19,9zm-7.5,0.5L9,4 6.5,9.5 1,12l5.5,2.5L9,20l2.5,-5.5L17,12l-5.5,-2.5zM19,15l-1.25,2.75L15,19l2.75,1.25L19,23l1.25,-2.75L23,19l-2.75,-1.25L19,15z"
        )
    }

    val CheckCircle: ImageVector by lazy {
        materialIcon(
            name = "CheckCircle",
            pathData = "M12,2C6.48,2 2,6.48 2,12s4.48,10 10,10 10,-4.48 10,-10S17.52,2 12,2zm-2,15l-5,-5 1.41,-1.41L10,14.17l7.59,-7.59L19,8l-9,9z"
        )
    }

    val Close: ImageVector by lazy {
        materialIcon(
            name = "Close",
            pathData = "M19,6.41L17.59,5 12,10.59 6.41,5 5,6.41 10.59,12 5,17.59 6.41,19 12,13.41 17.59,19 19,17.59 13.41,12z"
        )
    }

    val DeleteOutline: ImageVector by lazy {
        materialIcon(
            name = "DeleteOutline",
            pathData = "M6,19c0,1.1 0.9,2 2,2h8c1.1,0 2,-0.9 2,-2V7H6v12zM8,9h8v10H8V9zm7.5,-5l-1,-1h-5l-1,1H5v2h14V4z"
        )
    }

    val GraphicEq: ImageVector by lazy {
        materialIcon(
            name = "GraphicEq",
            pathData = "M7,18h2V6H7v12zm4,4h2V2h-2v20zm-8,-8h2v-4H3v4zm12,4h2V6h-2v12zm4,-8v4h2v-4h-2z"
        )
    }

    val History: ImageVector by lazy {
        materialIcon(
            name = "History",
            pathData = "M13,3c-4.97,0 -9,4.03 -9,9H1l3.89,3.89 0.07,0.14L9,12H6c0,-3.87 3.13,-7 7,-7s7,3.13 7,7 -3.13,7 -7,7c-1.93,0 -3.68,-0.79 -4.94,-2.06l-1.42,1.42C8.27,19.99 10.51,21 13,21c4.97,0 9,-4.03 9,-9s-4.03,-9 -9,-9zm-1,5v5l4.28,2.54 0.72,-1.21 -3.5,-2.08V8H12z"
        )
    }

    val Pause: ImageVector by lazy {
        materialIcon(
            name = "Pause",
            pathData = "M6,19h4V5H6v14zm8,-14v14h4V5h-4z"
        )
    }

    val PlayArrow: ImageVector by lazy {
        materialIcon(
            name = "PlayArrow",
            pathData = "M8,5v14l11,-7z"
        )
    }

    val Psychology: ImageVector by lazy {
        materialIcon(
            name = "Psychology",
            pathData = "M13,8.57c-0.79,0 -1.43,0.64 -1.43,1.43s0.64,1.43 1.43,1.43 1.43,-0.64 1.43,-1.43 -0.64,-1.43 -1.43,-1.43zM13,3C9.25,3 6.2,5.94 6.02,9.64L4.1,12.2c-0.25,0.33 -0.01,0.8 0.4,0.8H6v3c0,1.1 0.9,2 2,2h1v3h7v-4.68c2.36,-1.12 4,-3.53 4,-6.32 0,-3.87 -3.13,-7 -7,-7zm3,7c0,0.13 -0.01,0.26 -0.02,0.39l0.83,0.66c0.08,0.06 0.1,0.16 0.05,0.25l-0.8,1.39c-0.05,0.09 -0.16,0.12 -0.24,0.09l-0.99,-0.4c-0.21,0.16 -0.43,0.29 -0.67,0.39L14,13.83c-0.01,0.1 -0.1,0.17 -0.2,0.17h-1.6c-0.1,0 -0.18,-0.07 -0.2,-0.17l-0.15,-1.06c-0.25,-0.1 -0.47,-0.23 -0.68,-0.39l-0.99,0.4c-0.09,0.03 -0.2,0 -0.25,-0.09l-0.8,-1.39c-0.05,-0.08 -0.03,-0.19 0.05,-0.25l0.84,-0.66c-0.01,-0.13 -0.02,-0.26 -0.02,-0.39s0.01,-0.26 0.02,-0.39l-0.84,-0.66c-0.08,-0.06 -0.1,-0.16 -0.05,-0.25l0.8,-1.39c0.05,-0.09 0.16,-0.12 0.24,-0.09l0.99,0.4c0.21,-0.16 0.43,-0.29 0.67,-0.39L12,6.17c0.02,-0.1 0.1,-0.17 0.2,-0.17h1.6c0.1,0 0.18,0.07 0.2,0.17l0.15,1.06c0.24,0.1 0.46,0.23 0.67,0.39l0.99,-0.4c0.09,-0.03 0.2,0 0.24,0.09l0.8,1.39c0.05,0.09 0.03,0.19 -0.05,0.25l-0.83,0.66c0.01,0.13 0.03,0.26 0.03,0.39z"
        )
    }

    val Refresh: ImageVector by lazy {
        materialIcon(
            name = "Refresh",
            pathData = "M17.65,6.35C16.2,4.9 14.21,4 12,4c-4.42,0 -7.99,3.58 -7.99,8s3.57,8 7.99,8c3.73,0 6.84,-2.55 7.73,-6h-2.08c-0.82,2.33 -3.04,4 -5.65,4 -3.31,0 -6,-2.69 -6,-6s2.69,-6 6,-6c1.66,0 3.14,0.69 4.22,1.78L13,11h7V4l-2.35,2.35z"
        )
    }

    val Security: ImageVector by lazy {
        materialIcon(
            name = "Security",
            pathData = "M12,1L3,5v6c0,5.55 3.84,10.74 9,12 5.16,-1.26 9,-6.45 9,-12V5l-9,-4zm0,10.99h7c-0.53,4.12 -3.28,7.79 -7,8.94V12H5V6.3l7,-3.11v8.8z"
        )
    }

    val Settings: ImageVector by lazy {
        materialIcon(
            name = "Settings",
            pathData = "M19.14,12.94c0.04,-0.3 0.06,-0.61 0.06,-0.94 0,-0.32 -0.02,-0.64 -0.07,-0.94l2.03,-1.58c0.18,-0.14 0.23,-0.41 0.12,-0.61l-1.92,-3.32c-0.12,-0.22 -0.37,-0.29 -0.59,-0.22l-2.39,0.96c-0.5,-0.38 -1.03,-0.7 -1.62,-0.94L14.4,2.81c-0.04,-0.24 -0.24,-0.41 -0.48,-0.41h-3.84c-0.24,0 -0.43,0.17 -0.47,0.41L9.25,5.35C8.66,5.59 8.12,5.92 7.63,6.29L5.24,5.33c-0.22,-0.08 -0.47,0 -0.59,0.22L2.74,8.87C2.62,9.08 2.66,9.34 2.86,9.48l2.03,1.58C4.84,11.36 4.8,11.69 4.8,12s0.02,0.64 0.07,0.94l-2.03,1.58c-0.18,0.14 -0.23,0.41 -0.12,0.61l1.92,3.32c0.12,0.22 0.37,0.29 0.59,0.22l2.39,-0.96c0.5,0.38 1.03,0.7 1.62,0.94l0.36,2.54c0.05,0.24 0.24,0.41 0.48,0.41h3.84c0.24,0 0.44,-0.17 0.47,-0.41l0.36,-2.54c0.59,-0.24 1.13,-0.56 1.62,-0.94l2.39,0.96c0.22,0.08 0.47,0 0.59,-0.22l1.92,-3.32c0.12,-0.22 0.07,-0.47 -0.12,-0.61l-2.01,-1.58zM12,15.6c-1.98,0 -3.6,-1.62 -3.6,-3.6s1.62,-3.6 3.6,-3.6 3.6,1.62 3.6,3.6 -1.62,3.6 -3.6,3.6z"
        )
    }

    val Stop: ImageVector by lazy {
        materialIcon(
            name = "Stop",
            pathData = "M6,6h12v12H6z"
        )
    }

    val Visibility: ImageVector by lazy {
        materialIcon(
            name = "Visibility",
            pathData = "M12,4.5C7,4.5 2.73,7.61 1,12c1.73,4.39 6,7.5 11,7.5s9.27,-3.11 11,-7.5c-1.73,-4.39 -6,-7.5 -11,-7.5zM12,17c-2.76,0 -5,-2.24 -5,-5s2.24,-5 5,-5 5,2.24 5,5 -2.24,5 -5,5zm0,-8c-1.66,0 -3,1.34 -3,3s1.34,3 3,3 3,-1.34 3,-3 -1.34,-3 -3,-3z"
        )
    }

    val VolumeUp: ImageVector by lazy {
        materialIcon(
            name = "VolumeUp",
            pathData = "M3,9v6h4l5,5V4L7,9H3zm13.5,3c0,-1.77 -1.02,-3.29 -2.5,-4.03v8.05c1.48,-0.73 2.5,-2.25 2.5,-4.02zM14,3.23v2.06c2.89,0.86 5,3.54 5,6.71s-2.11,5.85 -5,6.71v2.06c4.01,-0.91 7,-4.49 7,-8.77s-2.99,-7.86 -7,-8.77z"
        )
    }

    val Dashboard: ImageVector by lazy {
        materialIcon(
            name = "Dashboard",
            pathData = "M3,13h8V3H3v10zm0,8h8v-6H3v6zm10,0h8V11h-8v10zm0,-18v6h8V3h-8z"
        )
    }

    val WarningAmber: ImageVector by lazy {
        materialIcon(
            name = "WarningAmber",
            pathData = "M12,5.99L19.53,19H4.47L12,5.99M12,2L1,21h22L12,2zm1,14h-2v2h2v-2zm0,-6h-2v4h2v-4z"
        )
    }

    private fun materialIcon(name: String, pathData: String): ImageVector =
        ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).addPath(
            pathData = addPathNodes(pathData),
            fill = SolidColor(Color.White)
        ).build()
}

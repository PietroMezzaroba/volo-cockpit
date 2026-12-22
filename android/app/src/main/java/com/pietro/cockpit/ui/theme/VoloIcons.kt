package com.pietro.cockpit.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** The app's own icons: one weight, round ends. */
object VoloIcons {
    private fun stroked(name: String, path: String) = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).addPath(
        addPathNodes(path), stroke = SolidColor(Color.White), strokeLineWidth = 2.1f,
        strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
    ).build()

    private fun filled(name: String, path: String) =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).addPath(addPathNodes(path), fill = SolidColor(Color.White)).build()

    val Plane = filled("plane", "M21,16v-2l-8,-5V3.5C13,2.67 12.33,2 11.5,2S10,2.67 10,3.5V9l-8,5v2l8,-2.5V19l-2,1.5V22l3.5,-1 3.5,1v-1.5L13,19v-5.5l8,2.5z")
    val Sky = stroked("sky", "M12 3A9 9 0 1 1 12 21A9 9 0 1 1 12 3ZM12 8.5A3.5 3.5 0 1 1 12 15.5A3.5 3.5 0 1 1 12 8.5ZM12 3V5M12 19V21M3 12H5M19 12H21")
    val Track = stroked("track", "M4 18C8 18 8 6 12.500 6S16 14 20 14M4 18h0.010")
    val More = stroked("more", "M4 7H20M4 12H20M4 17H14")
    val Motion = stroked("motion", "M2.500 12H6L9 5L14 19L17 12H21.500")
    val Bars = stroked("bars", "M5 20V14M12 20V9M19 20V4")
    val Cell = stroked("cell", "M12 11V21M9 21H15M12 7.500A1.500 1.500 0 1 1 12 10.500A1.500 1.500 0 1 1 12 7.500ZM7.500 13.500A6.300 6.300 0 0 1 7.500 4.500M16.500 4.500A6.300 6.300 0 0 1 16.500 13.500M4.500 16A10 10 0 0 1 4.500 2M19.500 2A10 10 0 0 1 19.500 16")
    val Map = stroked("map", "M3 6L9 3.500L15 6L21 3.500V18L15 20.500L9 18L3 20.500ZM9 3.500V18M15 6V20.500")
    val Compass = stroked("compass", "M12 3A9 9 0 1 1 12 21A9 9 0 1 1 12 3ZM15.500 8.500L13.500 13.500L8.500 15.500L10.500 10.500Z")
    val Target = stroked("target", "M12 5.500A6.500 6.500 0 1 1 12 18.500A6.500 6.500 0 1 1 12 5.500ZM12 2V5.500M12 18.500V22M2 12H5.500M18.500 12H22")
    val Moon = stroked("moon", "M20 14.500A8.500 8.500 0 1 1 9.500 4A7 7 0 0 0 20 14.500Z")
    val Share = stroked("share", "M12 15V3.500M7.500 7.500L12 3L16.500 7.500M5 12V20H19V12")
    val Filter = stroked("filter", "M4 6H20M7 12H17M10 18H14")
    val Sort = stroked("sort", "M7 4V20M3.500 16.500L7 20L10.500 16.500M17 20V4M13.500 7.500L17 4L20.500 7.500")
    val Settings = stroked("settings", "M4 7H12M18 7H20M4 17H6M12 17H20M15 4.500A2.500 2.500 0 1 1 15 9.500A2.500 2.500 0 1 1 15 4.500ZM9 14.500A2.500 2.500 0 1 1 9 19.500A2.500 2.500 0 1 1 9 14.500Z")
    val Info = stroked("info", "M12 3A9 9 0 1 1 12 21A9 9 0 1 1 12 3ZM12 11V16.500M12 7.500V7.600")
    val Chat = stroked("chat", "M4 4H20V16.500H9L4 20.500ZM8 9H16M8 12.500H13")
    val Code = stroked("code", "M8.500 6.500L3 12L8.500 17.500M15.500 6.500L21 12L15.500 17.500")
    val Reset = stroked("reset", "M4.500 12A7.500 7.500 0 1 0 7 6.400L4.500 8.800M4.500 4V8.800H9.300")
    val Clear = stroked("clear", "M4 7H20M9.500 7V4H14.500V7M6 7L7 20H17L18 7M10 11V16M14 11V16")
    val Warning = stroked("warning", "M12 4L21 20H3ZM12 10V14.500M12 17.300V17.400")
    val Chevron = stroked("chevron", "M9 5L16 12L9 19")
    val Heading = filled("heading", "M12 2.500L19 21L12 16.800L5 21Z")
}

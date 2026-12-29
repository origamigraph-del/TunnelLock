package app.tunnellock.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** The app's line icons: 24x24, 1.8 stroke, round ends. */
object TunnelIcons {
    val Home = icon("home", "M5 20V11a7 7 0 0 1 14 0v9M3 20h18M12 13v3" + circle(12f, 11.5f, 1.5f))
    val Servers = icon("servers", box(4f, 4f, 16f, 6.5f, 2f) + box(4f, 13.5f, 16f, 6.5f, 2f) + "M8 7.2h.01M8 16.8h.01")
    val Apps = icon(
        "apps",
        box(4f, 4f, 6.5f, 6.5f, 1.8f) + box(13.5f, 4f, 6.5f, 6.5f, 1.8f) +
            box(4f, 13.5f, 6.5f, 6.5f, 1.8f) + box(13.5f, 13.5f, 6.5f, 6.5f, 1.8f),
    )
    val Settings = icon("settings", "M4 7h9M17 7h3M4 17h3M11 17h9" + circle(15f, 7f, 2f) + circle(9f, 17f, 2f))
    val Forward = icon("forward", "M9.5 6l6 6-6 6", mirror = true)
    val Back = icon("back", "M19 12H5M11 6l-6 6 6 6", mirror = true)
    val More = icon("more", "M12 5.5h.01M12 12h.01M12 18.5h.01", width = 2.6f)
    val Plus = icon("plus", "M12 5v14M5 12h14")
    val Minus = icon("minus", "M5 12h14")
    val Refresh = icon("refresh", "M19 12a7 7 0 1 1-2-4.9M19 4v4h-4")
    val Pulse = icon("pulse", "M3 12h4l3-7 4 14 3-7h4")
    val Check = icon("check", "M5 12.5l4.5 4.5L19 7.5", width = 2.4f)
    val Shield = icon("shield", "M12 3.5l7 2.5v5.5c0 4.3-2.9 7.5-7 9-4.1-1.5-7-4.7-7-9V6zM9 12l2.2 2.2L15.2 10")
    val Clipboard = icon("clipboard", box(6f, 5f, 12f, 16f, 2.5f) + "M9.5 5V3.5h5V5M9.5 11h5M9.5 15h5")
    val Qr = icon(
        "qr",
        box(4f, 4f, 6f, 6f, 1f) + box(14f, 4f, 6f, 6f, 1f) + box(4f, 14f, 6f, 6f, 1f) + "M14 14h2v2M20 14v2M14 20h2M20 20h-1.5",
    )
    val Link = icon("link", "M10 14a4 4 0 0 0 5.7 0l3-3A4 4 0 0 0 13 5.3l-1 1M14 10a4 4 0 0 0-5.7 0l-3 3A4 4 0 0 0 11 18.7l1-1")
    val File = icon("file", "M7 3.5h7l4 4V20.5H7zM14 3.5v4h4")
    val Terminal = icon("terminal", box(3.5f, 5f, 17f, 14f, 2.5f) + "M7.5 10l2.5 2-2.5 2M13 15h3.5")
    val Text = icon("text", "M5 7h14M5 12h14M5 17h8", mirror = true)
    val Pin = icon("pin", "M12 21s6.5-5.7 6.5-11a6.5 6.5 0 1 0-13 0C5.5 15.3 12 21 12 21z" + circle(12f, 10f, 2.3f))
    val PinOff = icon("pin-off", "M12 21s6.5-5.7 6.5-11a6.5 6.5 0 0 0-10.9-4.8M5.6 9.2C5 14.9 12 21 12 21M4 4l16 16")
    val Tile = icon("tile", box(3.5f, 6.5f, 17f, 11f, 5.5f) + circle(15f, 12f, 2.5f))
    val Log = icon("log", "M6 4h12v16H6zM9 9h6M9 13h6M9 17h3")
    val Alert = icon("alert", "M12 4l9 16H3zM12 10v4.5M12 17.3h.01")
    val Search = icon("search", circle(11f, 11f, 6f) + "M15.5 15.5L20 20")
    val Route = icon("route", circle(6f, 18f, 2f) + circle(18f, 6f, 2f) + "M8 18h6a3.5 3.5 0 0 0 0-7h-4a3.5 3.5 0 0 1 0-7h6")
    val Open = icon("open", "M13 5h6v6M19 5l-8 8M17 14v5H5V7h5")
    val Save = icon("save", "M7 4h10v16l-5-4-5 4z")
    val Trash = icon("trash", "M5 7h14M10 7V4.5h4V7M7 7l1 13h8l1-13")
    val Case = icon("case", box(3.5f, 8f, 17f, 11.5f, 2.5f) + "M9 8V5.5h6V8M3.5 13h17")
    val Close = icon("close", "M7 7l10 10M17 7L7 17")
    val Edit = icon("edit", "M5 19l1-4L16 5l3 3L9 18z")
    val Download = icon("download", "M12 4v11M7 11l5 5 5-5M5 20h14")

    private fun icon(name: String, path: String, width: Float = 1.8f, mirror: Boolean = false): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f, autoMirror = mirror).addPath(
            pathData = addPathNodes(path),
            stroke = SolidColor(Color.Black),
            strokeLineWidth = width,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ).build()

    private fun circle(x: Float, y: Float, r: Float) = "M${x - r} ${y}a$r $r 0 1 0 ${2 * r} 0a$r $r 0 1 0 ${-2 * r} 0z"

    private fun box(x: Float, y: Float, w: Float, h: Float, r: Float): String {
        val a = "a$r $r 0 0 1"
        return "M${x + r} ${y}h${w - 2 * r}$a $r ${r}v${h - 2 * r}$a ${-r} ${r}h${-(w - 2 * r)}$a ${-r} ${-r}v${-(h - 2 * r)}$a $r ${-r}z"
    }
}

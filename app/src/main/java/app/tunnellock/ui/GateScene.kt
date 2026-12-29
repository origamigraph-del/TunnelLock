package app.tunnellock.ui

import android.graphics.Matrix
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.tunnellock.R
import app.tunnellock.ui.theme.Mood
import app.tunnellock.ui.theme.MoodColors
import app.tunnellock.ui.theme.mood
import app.tunnellock.ui.theme.tl
import app.tunnellock.vpn.Phase
import kotlin.math.max

// The gate: a steel door at the end of nested arches. Closed while there is no tunnel,
// open with light behind it while connected. Everything is drawn; only the grain is an image.

val DOOR_WIDTH = 160.dp
private val Mint = Color(0xFFD6FFF4)

/** A door outline: a half circle on top of straight sides. */
val ArchShape = GenericShape { size, _ -> addPath(arch(size.width / 2, size.height, size.width, size.height)) }

private fun arch(cx: Float, bottom: Float, w: Float, h: Float) = Path().apply {
    val left = cx - w / 2
    val top = bottom - h
    moveTo(left, bottom)
    lineTo(left, top + w / 2)
    arcTo(Rect(left, top, left + w, top + w), 180f, 180f, false)
    lineTo(left + w, bottom)
    close()
}

/** Film grain over whatever is drawn below it. */
@Composable
fun Modifier.grain(): Modifier {
    val image = ImageBitmap.imageResource(R.drawable.grain)
    val tile = with(LocalDensity.current) { 120.dp.toPx() }
    val brush = remember(image, tile) {
        val shader = ImageShader(image, TileMode.Repeated, TileMode.Repeated)
        shader.setLocalMatrix(Matrix().apply { setScale(tile / image.width, tile / image.height) })
        ShaderBrush(shader)
    }
    return drawBehind { drawRect(brush, alpha = 0.4f) }
}

/** The mood's gradient as an ellipse: [at] and [reach] are fractions of the area. */
private fun DrawScope.moodGradient(colors: MoodColors, at: Offset, reach: Size, alpha: Float = 1f) {
    if (alpha <= 0f) return
    val center = Offset(size.width * at.x, size.height * at.y)
    val rx = size.width * reach.width
    val ry = size.height * reach.height
    ellipse(center, rx, ry, alpha, 0f to colors.center, 0.48f to colors.middle, 1f to colors.edge)
}

/** A radial gradient stretched to an ellipse, filling the whole area with its last colour. */
private fun DrawScope.ellipse(center: Offset, rx: Float, ry: Float, alpha: Float, vararg stops: Pair<Float, Color>) {
    if (rx <= 0f || ry <= 0f) return
    val stretch = ry / rx
    val far = 2 * max(size.width, size.height) / minOf(1f, stretch)
    scale(1f, stretch, center) {
        drawRect(
            Brush.radialGradient(*stops, center = center, radius = rx),
            topLeft = Offset(center.x - far, center.y - far),
            size = Size(2 * far, 2 * far),
            alpha = alpha,
        )
    }
}

/** A soft edge around an arch: its shadow, or its glow. */
private fun DrawScope.halo(cx: Float, bottom: Float, w: Float, h: Float, spread: Float, color: Color) {
    val r = w / 2
    val cy = bottom - h + r
    val outer = r + spread
    val clear = color.copy(alpha = 0f)
    clipRect(bottom = cy) {
        drawCircle(
            Brush.radialGradient(0f to clear, r / outer to clear, r / outer to color, 1f to clear, center = Offset(cx, cy), radius = outer),
            radius = outer,
            center = Offset(cx, cy),
        )
    }
    val side = Size(spread, bottom - cy)
    drawRect(Brush.horizontalGradient(listOf(clear, color), cx - outer, cx - r), Offset(cx - outer, cy), side)
    drawRect(Brush.horizontalGradient(listOf(color, clear), cx + r, cx + outer), Offset(cx + r, cy), side)
}

/** One arch of the tunnel: lit from above, with a bright rim and a shadow behind it. */
private fun DrawScope.ring(cx: Float, bottom: Float, w: Float, h: Float, light: Float) {
    val top = bottom - h
    val path = arch(cx, bottom, w, h)
    halo(cx, bottom, w, h, 30.dp.toPx(), Color.Black.copy(alpha = 0.17f))
    drawPath(path, Brush.verticalGradient(listOf(Color.White.copy(alpha = light), Color.White.copy(alpha = light / 4)), top, bottom))
    drawPath(
        path,
        Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.32f), Color.Transparent), top, top + w * 0.45f),
        style = Stroke(1.2.dp.toPx()),
    )
}

/** Width, height above the door, light: outermost first. */
private val Rings = listOf(
    Triple(452, 86, 0.05f),
    Triple(384, 68, 0.06f),
    Triple(316, 50, 0.08f),
    Triple(252, 32, 0.10f),
    Triple(200, 15, 0.13f),
)

private fun keyhole(x: Float, y: Float, unit: Float) = Path().apply {
    // Drawn on a 44x60 grid whose middle is (22, 29).
    fun px(v: Float) = x + (v - 22f) * unit
    fun py(v: Float) = y + (v - 29f) * unit
    addOval(Rect(px(7f), py(4f), px(37f), py(34f)))
    val foot = Path().apply {
        moveTo(px(16f), py(28f))
        lineTo(px(9f), py(54f))
        lineTo(px(35f), py(54f))
        lineTo(px(28f), py(28f))
        close()
    }
    addPath(foot)
}

/** A closed steel door with a lit keyhole, for places where nothing moves. */
private fun DrawScope.steelDoor(cx: Float, bottom: Float, w: Float, h: Float) {
    val path = arch(cx, bottom, w, h)
    val left = cx - w / 2
    halo(cx, bottom, w, h, 22.dp.toPx(), Color.Black.copy(alpha = 0.35f))
    drawPath(
        path,
        Brush.horizontalGradient(
            0f to Color(0xFF5F7883), 0.49f to Color(0xFFBACBD2), 0.5f to Color(0xFF7C949F), 1f to Color(0xFF4E656F),
            startX = left, endX = left + w,
        ),
    )
    val inset = w * 0.075f
    drawPath(arch(cx, bottom + inset, w - 2 * inset, h), Color.White.copy(alpha = 0.32f), style = Stroke(1.dp.toPx()))
    drawLine(Color.Black.copy(alpha = 0.45f), Offset(cx, bottom - h), Offset(cx, bottom), 1.3.dp.toPx())
    val key = Offset(cx, bottom - h * 0.46f)
    drawCircle(Brush.radialGradient(listOf(Mint.copy(alpha = 0.75f), Mint.copy(alpha = 0f)), key, w * 0.33f), w * 0.33f, key)
    drawPath(keyhole(key.x, key.y, w / 160f), Color(0xFFE9FFF9))
}

/** The still picture of the closed gate (welcome page, hub card): [cx] and [doorWidth] place the door. */
@Composable
fun Modifier.closedGate(mood: Mood, doorWidth: Dp, doorHeight: Dp, floor: Dp = 0.dp, fromEnd: Dp? = null): Modifier {
    val colors = tl.mood(mood)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    return clipToBounds()
        .drawBehind {
            val end = fromEnd?.toPx()
            val cx = if (end == null) size.width / 2 else if (rtl) end else size.width - end
            val bottom = size.height - floor.toPx()
            if (end == null) {
                moodGradient(colors, Offset(0.5f, 1f), Size(0.9f, 1.1f))
            } else {
                moodGradient(colors, Offset(cx / size.width, 0.9f), Size(0.95f, 1.1f))
            }
            Rings.forEach { (w, above, light) -> ring(cx, bottom, w.dp.toPx(), (doorHeight + above.dp).toPx(), light) }
            steelDoor(cx, bottom, doorWidth.toPx(), doorHeight.toPx())
        }
        .grain()
}

/** The dark band behind a screen's title, with small arches in its far corner. */
@Composable
fun Modifier.moodBand(mood: Mood): Modifier {
    val on by animateFloatAsState(if (mood == Mood.ON) 1f else 0f, tween(700), label = "on")
    val warn by animateFloatAsState(if (mood == Mood.WARN) 1f else 0f, tween(700), label = "warn")
    val c = tl
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    return clipToBounds()
        .drawBehind {
            val cx = if (rtl) 58.dp.toPx() else size.width - 58.dp.toPx()
            val at = Offset(cx / size.width, 1f)
            val reach = Size(1.2f, 1.3f)
            if (on < 1f) moodGradient(c.mood(Mood.LOCK), at, reach)
            moodGradient(c.mood(Mood.WARN), at, reach, warn)
            moodGradient(c.mood(Mood.ON), at, reach, on)
            val bottom = size.height + 6.dp.toPx()
            listOf(Triple(300, 190, 0.05f), Triple(230, 152, 0.07f), Triple(164, 114, 0.09f), Triple(102, 76, 0.13f))
                .forEach { (w, h, light) -> ring(cx, bottom, w.dp.toPx(), h.dp.toPx(), light) }
            // Darker under the title, so white text stays readable over the arches.
            val shade = listOf(Color.Black.copy(alpha = 0.30f), Color.Transparent)
            drawRect(Brush.horizontalGradient(if (rtl) shade.reversed() else shade))
        }
        .grain()
}

/**
 * The main screen's scene behind the text: [floor] is the height of the area below the
 * door's threshold (where the button is), [doorHeight] the height of the door.
 */
@Composable
fun GateScene(phase: Phase, doorHeight: Dp, floor: () -> Float, modifier: Modifier = Modifier) {
    val c = tl
    val mood = phase.mood()
    val connected = phase == Phase.CONNECTED
    val waiting = phase == Phase.CONNECTING || phase == Phase.RECONNECTING

    val on by animateFloatAsState(if (mood == Mood.ON) 1f else 0f, tween(700), label = "on")
    val warn by animateFloatAsState(if (mood == Mood.WARN) 1f else 0f, tween(700), label = "warn")
    val light by animateFloatAsState(
        when {
            connected -> 1f
            phase == Phase.CONNECTING -> 0.35f
            else -> 0f
        },
        tween(900, delayMillis = if (connected) 200 else 0),
        label = "light",
    )
    val open by animateFloatAsState(
        when {
            connected -> 1f
            phase == Phase.CONNECTING -> 0.16f
            else -> 0f
        },
        tween(800, easing = CubicBezierEasing(0.65f, 0f, 0.15f, 1f)),
        label = "open",
    )
    val key by animateFloatAsState(if (connected || phase == Phase.CONNECTING) 0f else 1f, tween(250), label = "key")
    val wave = if (waiting) {
        rememberInfiniteTransition(label = "wave").animateFloat(
            0f, 1f, infiniteRepeatable(tween(1500, easing = LinearEasing)), label = "wave",
        )
    } else {
        null
    }

    Box(modifier.clipToBounds()) {
        // Each layer is recorded on its own, so a moving one does not redraw the others.
        Canvas(Modifier.fillMaxSize().graphicsLayer { }) {
            val at = Offset(0.5f, 0.7f)
            val reach = Size(0.92f, 0.62f)
            if (on < 1f && warn < 1f) moodGradient(c.mood(Mood.LOCK), at, reach)
            moodGradient(c.mood(Mood.WARN), at, reach, warn)
            moodGradient(c.mood(Mood.ON), at, reach, on)
            val bottom = size.height - floor()
            Rings.forEachIndexed { i, (w, above, strength) ->
                val pulse = wave?.let { waveLight(it.value, Rings.lastIndex - i) } ?: 1f
                ring(size.width / 2, bottom, w.dp.toPx(), (doorHeight + above.dp).toPx(), strength * pulse)
            }
            val shade = listOf(Color.Black.copy(alpha = 0.34f), Color.Black.copy(alpha = 0.10f))
            drawRect(Brush.verticalGradient(shade, bottom, size.height), Offset(0f, bottom), Size(size.width, floor()))
        }
        if (light > 0f) GateLight({ light }, connected, floor)
        Door(phase, doorHeight, floor, { open }, { light }, { key }, pulse = phase == Phase.RECONNECTING)
        Box(Modifier.fillMaxSize().grain())
    }
}

/** While connecting, light runs outwards through the arches. */
private fun waveLight(t: Float, step: Int): Float {
    val p = (t - step * 0.13f + 1f) % 1f
    return 0.5f + 1.6f * (if (p < 0.5f) p else 1f - p)
}

private class Dust(val x: Float, val y: Float, val size: Float, val alpha: Float, val shift: Float)

private val Specks = listOf(
    Dust(-0.28f, 70f, 1.5f, 0.5f, 0f), Dust(-0.19f, 150f, 1f, 0.7f, 0.33f), Dust(-0.12f, 226f, 1.5f, 0.4f, 0.66f),
    Dust(-0.03f, 250f, 1f, 0.6f, 0.22f), Dust(0.08f, 236f, 1.5f, 0.5f, 0.55f), Dust(0.16f, 170f, 1f, 0.8f, 0.11f),
    Dust(0.23f, 96f, 2f, 0.35f, 0.44f), Dust(0.30f, 190f, 1f, 0.5f, 0.77f), Dust(-0.36f, 190f, 1f, 0.4f, 0.88f),
    Dust(0.10f, 300f, 1f, 0.35f, 0.99f),
)

/** The light coming out of the open door: glow, rays, a beam on the floor and drifting dust. */
@Composable
private fun GateLight(light: () -> Float, moving: Boolean, floor: () -> Float) {
    val drift = rememberInfiniteTransition(label = "light")
    val rays by drift.animateFloat(
        1f, 0.55f, infiniteRepeatable(tween(3000, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "rays",
    )
    val float by drift.animateFloat(
        0f, 1f, infiniteRepeatable(tween(9000, easing = LinearEasing), RepeatMode.Reverse), label = "dust",
    )
    Canvas(Modifier.fillMaxSize().graphicsLayer { alpha = light() }) {
        val cx = size.width / 2
        val bottom = size.height - floor()
        ellipse(
            Offset(cx, bottom - 96.dp.toPx()), 280.dp.toPx(), 273.dp.toPx(), 1f,
            0f to Mint.copy(alpha = 0.62f), 0.48f to Color(0xFF78EBD0).copy(alpha = 0.20f), 0.74f to Color(0xFF78EBD0).copy(alpha = 0f),
        )
        val depth = floor()
        val beam = Path().apply {
            moveTo(cx - 82.dp.toPx(), bottom)
            lineTo(cx + 82.dp.toPx(), bottom)
            lineTo(cx + 180.dp.toPx(), bottom + depth)
            lineTo(cx - 180.dp.toPx(), bottom + depth)
            close()
        }
        drawPath(beam, Brush.verticalGradient(listOf(Color(0xD9E2FFF7), Color(0x2E96F0D8)), bottom, bottom + depth))
    }
    // The rays fade out with distance: a mask on their own layer.
    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer {
                compositingStrategy = CompositingStrategy.Offscreen
                alpha = light() * rays
            }
            .drawWithCache {
                val center = Offset(size.width / 2, size.height - floor() - 92.dp.toPx())
                val reach = 300.dp.toPx()
                val sweep = Brush.sweepGradient(*rayStops(), center = center)
                val mask = Brush.radialGradient(0.2f to Color.Black, 1f to Color.Transparent, center = center, radius = reach)
                onDrawBehind {
                    clipRect(bottom = size.height - floor()) {
                        drawCircle(sweep, reach, center)
                        drawCircle(mask, reach, center, blendMode = BlendMode.DstIn)
                    }
                }
            },
    )
    if (moving) {
        Canvas(Modifier.fillMaxSize().graphicsLayer { alpha = light() }) {
            val bottom = size.height - floor()
            Specks.forEach { s ->
                val t = (float + s.shift).let { if (it > 1f) 2f - it else it }
                drawCircle(
                    Color(0xFFF2FFFB),
                    radius = s.size.dp.toPx(),
                    center = Offset(size.width * (0.5f + s.x) + 8.dp.toPx() * t, bottom - s.y.dp.toPx() + (30f - 100f * t).dp.toPx()),
                    alpha = s.alpha,
                )
            }
        }
    }
}

/** Soft beams in the upper half: angles clockwise from the right, 180..360 is above the floor. */
private fun rayStops(): Array<Pair<Float, Color>> {
    val beams = listOf(204f to 0.20f, 242f to 0.16f, 272f to 0.22f, 314f to 0.18f, 342f to 0.14f)
    val stops = mutableListOf(0f to Color.Transparent)
    beams.forEach { (angle, alpha) ->
        stops += (angle - 12f) / 360f to Color.White.copy(alpha = 0f)
        stops += angle / 360f to Color.White.copy(alpha = alpha)
        stops += (angle + 12f) / 360f to Color.White.copy(alpha = 0f)
    }
    stops += 1f to Color.Transparent
    return stops.toTypedArray()
}

/** The two steel leaves; they slide apart when the tunnel is up. */
@Composable
private fun Door(
    phase: Phase,
    height: Dp,
    floor: () -> Float,
    open: () -> Float,
    light: () -> Float,
    key: () -> Float,
    pulse: Boolean,
) {
    val steel = when (phase) {
        Phase.CONNECTED -> Triple(Color(0xFF0C5A50), Color(0xFF7FD3C1), Color(0xFFD9FFF5))
        Phase.RECONNECTING -> Triple(Color(0xFF7A3E08), Color(0xFFE9B06E), Color(0xFFA8641F))
        else -> Triple(Color(0xFF4E656F), Color(0xFFA9BDC6), Color(0xFF6D8590))
    }
    val outer by animateColorAsState(steel.first, tween(700), label = "outer")
    val shine by animateColorAsState(steel.second, tween(700), label = "shine")
    val edge by animateColorAsState(steel.third, tween(700), label = "edge")
    val keyGlow by animateColorAsState(if (phase == Phase.RECONNECTING) Color(0xFFFFECCD) else Color(0xFFC8FFF0), tween(700), label = "glow")
    val beat = if (pulse) {
        rememberInfiniteTransition(label = "key").animateFloat(
            1f, 1.25f, infiniteRepeatable(tween(700, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "beat",
        )
    } else {
        null
    }
    Canvas(Modifier.fillMaxSize().graphicsLayer { }) {
        val cx = size.width / 2
        val bottom = size.height - floor()
        val w = DOOR_WIDTH.toPx()
        val h = height.toPx()
        val top = bottom - h
        val glow = light()
        halo(cx, bottom, w, h, 26.dp.toPx(), Color.Black.copy(alpha = 0.40f * (1f - glow)))
        halo(cx, bottom, w, h, 64.dp.toPx(), Color(0xFFBEFFEE).copy(alpha = 0.50f * glow))
        clipPath(arch(cx, bottom, w, h)) {
            drawRect(
                Brush.radialGradient(0.3f to Color.White, 1f to Color(0xFFC9F7EA), center = Offset(cx, top + h * 0.7f), radius = h * 0.75f),
                Offset(cx - w / 2, top),
                Size(w, h),
            )
            val leaf = w / 2
            val shift = open() * 67.dp.toPx()
            val shade = 14.dp.toPx()
            translate(left = -shift) {
                if (shift > 0f) {
                    drawRect(
                        Brush.horizontalGradient(listOf(Color.Black.copy(alpha = 0.30f), Color.Transparent), cx, cx + shade),
                        Offset(cx, top), Size(shade, h),
                    )
                }
                drawRect(
                    Brush.horizontalGradient(0f to outer, 0.86f to shine, 1f to edge, startX = cx - leaf, endX = cx),
                    Offset(cx - leaf, top), Size(leaf, h),
                )
                drawRect(Color.Black.copy(alpha = 0.35f), Offset(cx - 1.2.dp.toPx(), top), Size(1.2.dp.toPx(), h))
            }
            translate(left = shift) {
                if (shift > 0f) {
                    drawRect(
                        Brush.horizontalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.30f)), cx - shade, cx),
                        Offset(cx - shade, top), Size(shade, h),
                    )
                }
                drawRect(
                    Brush.horizontalGradient(0f to edge, 0.14f to shine, 1f to outer, startX = cx, endX = cx + leaf),
                    Offset(cx, top), Size(leaf, h),
                )
                drawRect(Color.Black.copy(alpha = 0.35f), Offset(cx, top), Size(1.2.dp.toPx(), h))
            }
            val k = key()
            if (k > 0f) {
                val center = Offset(cx, top + h * 0.54f)
                val r = 50.dp.toPx() * (beat?.value ?: 1f)
                drawCircle(
                    Brush.radialGradient(listOf(keyGlow.copy(alpha = 0.8f), keyGlow.copy(alpha = 0f)), center, r),
                    r, center, alpha = k,
                )
                drawPath(keyhole(center.x, center.y, 1.dp.toPx()), Color(0xFFF3FFFB), alpha = k)
            }
        }
    }
}

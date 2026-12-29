package dev.gregory.lumenlive.ui

import androidx.compose.animation.core.*
import androidx.compose.ui.graphics.drawscope.scale
import kotlinx.coroutines.delay
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.gregory.lumenlive.R
import dev.hermes.tvui.*
import kotlin.math.sin

internal val Grid = staticCompositionLocalOf { 1f }
// Preserve the reference proportions without overriding Android density or accessibility font scale.
internal val Int.u @Composable get() = (this * Grid.current).dp
internal val Float.tsp @Composable get() = (this * Grid.current).sp
internal val Int.tsp @Composable get() = toFloat().tsp

internal val cream = Color(0xffffe582)
internal val ink = Color(0xff10191d)
internal val mint = Color(0xff00e6de)
internal val white = Color(0xfff3f7fa)
internal val dim = Color(0xffb0c1cb)
internal val line = Color(0xff343e43)
internal val panel = Color(0xff101519)
internal val clear = Color.Transparent
internal val surface = Brush.verticalGradient(listOf(Color(0xff181e22), Color(0xff0c1014)))

private val narrow = androidx.compose.ui.text.font.FontFamily(android.graphics.Typeface.create("sans-serif-condensed", 0))

@Composable internal fun Label(text: String, size: Int = 20, color: Color = white, bold: Boolean = false, spacing: Float = 0f) {
    BasicText(text, maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(
        fontFamily = if (size < 20) narrow else androidx.compose.ui.text.font.FontFamily.SansSerif, color = color, fontSize = size.tsp, letterSpacing = spacing.tsp,
        fontWeight = if (bold) FontWeight.Medium else FontWeight.Normal,
    ))
}

internal enum class Mark(val path: String) {
    Schedule("M2 4H22V20H2Z M2 9H22 M2 14H22 M8 4V20 M14 9V14 M17 14V20"),
    Home("M3 10L12 2L21 10V21H15V14H9V21H3Z"),
    Apps("M3 3H9V9H3Z M15 3H21V9H15Z M3 15H9V21H3Z M15 15H21V21H15Z"),
    Search("M17 10A7 7 0 1 1 3 10A7 7 0 1 1 17 10 M15 15L21 21"),
    Save("M5 3H19V22L12 17L5 22Z"), Plus("M12 4V20 M4 12H20"),
    Settings("M10 2H14L15 5L18 6L21 6L23 10L20 12L21 15L22 17L19 20L16 19L14 22H10L9 19L6 18L4 19L1 15L4 12L2 8L5 4L8 5Z M16 12A4 4 0 1 1 8 12A4 4 0 1 1 16 12"),
    Play("M6 3L21 12L6 21Z"), Pause("M5 3H10V21H5Z M14 3H19V21H14Z"),
    Next("M4 4L17 12L4 20Z M18 4H21V20H18Z"), Previous("M20 4L7 12L20 20Z M3 4H6V20H3Z"),
    Check("M4 12L10 18L21 6"), Right("M9 5L16 12L9 19"), Left("M15 5L8 12L15 19"),
    Down("M5 9L12 16L19 9"), Up("M5 15L12 8L19 15"), Close("M6 6L18 18 M6 18L18 6"),
    Volume("M2 9H6L11 5V19L6 15H2Z M15 8Q19 12 15 16 M18 4Q26 12 18 20"),
    Display("M2 4H22V18H2Z M8 21H16"), Audio("M3 6H10M14 6H21M10 4V8M3 12H16M20 12H21M16 10V14M3 18H6M10 18H21M6 16V20"),
    Folder("M2 5H9L12 8H22V20H2Z"), Download("M12 2V15M6 10L12 16L18 10M3 16V21H21V16"),
    Info("M22 12A10 10 0 1 1 2 12A10 10 0 1 1 22 12 M12 11V17M12 7V7.5"),
}

@Composable internal fun Icon(mark: Mark, size: Int = 24, color: Color = white, solid: Boolean = false) {
    val path = remember(mark) { PathParser().parsePathString(mark.path).toPath() }
    val filled = solid || when (mark) {
        Mark.Play, Mark.Pause, Mark.Next, Mark.Previous, Mark.Apps -> true
        else -> false
    }
    Canvas(Modifier.size(size.u)) {
        drawContext.canvas.save()
        drawContext.canvas.scale(this.size.width / 24, this.size.height / 24)
        if (filled) drawPath(path, color)
        else drawPath(path, color, style = Stroke(1.85f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawContext.canvas.restore()
    }
}

// Adapted from the native LUMEN sample: fixed focus geometry, animated visual child.
@Composable internal fun Spot(
    id: String, modifier: Modifier = Modifier, fill: Color = clear, radius: Int = 16,
    description: String = id, enabled: Boolean = true, action: () -> Unit,
    content: @Composable BoxScope.() -> Unit,
) {
    val curve = radius.u
    val padSize = 4.u
    val edge = 3.u
    val glow = 4.u
    TvMotionItem(id, modifier.testTag(id).semantics { contentDescription = description }, activationEnabled = enabled, onSelect = action) { motion ->
        val shape = RoundedCornerShape(curve)
        var mod = Modifier.fillMaxSize().tvFocusLift(motion, liftBy = if (radius <= 14) .006f else .022f)
        if (fill == panel) mod = mod.background(surface, shape).border(1.dp, line, shape)
        else if (fill != clear) mod = mod.background(fill, shape)
        Box(mod.drawWithCache {
                val rad = CornerRadius((curve + padSize).toPx().coerceAtMost(size.height / 2 + padSize.toPx()))
                val pad = padSize.toPx()
                val origin = Offset(-pad, -pad)
                val bounds = Size(size.width + pad * 2, size.height + pad * 2)
                val outer = Stroke((glow * 5).toPx())
                val inner = Stroke((glow * 2.5f).toPx())
                val rim = Stroke(edge.toPx())
                onDrawWithContent {
                    drawContent()
                    val amount = motion.lift
                    if (amount > 0f) {
                        drawRoundRect(cream, origin, bounds, rad, outer, .04f * amount)
                        drawRoundRect(cream, origin, bounds, rad, inner, .13f * amount)
                        drawRoundRect(cream, origin, bounds, rad, alpha = .13f * amount)
                    }
                    val pressure = motion.compression
                    if (pressure > 0f) drawRoundRect(Color(0xffff952f), origin, bounds, rad, alpha = .45f * pressure)
                    if (motion.focused) drawRoundRect(cream, origin, bounds, rad, rim)
                }
        }, contentAlignment = Alignment.Center, content = content)
    }
}

@Composable internal fun BrushPanel(modifier: Modifier = Modifier, radius: Int = 28): Modifier {
    val shape = RoundedCornerShape(radius.u)
    return modifier.background(surface, shape).border(1.dp, line, shape)
}

@Composable internal fun Heading(title: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(13.u)) {
        Box(Modifier.size(6.u).background(mint, CircleShape))
        Label(title, 19, white, true, 3f)
    }
}

internal val Ambient = compositionLocalOf<State<Float>?> { null }

@Composable internal fun ambientPhase(active: Boolean): State<Float>? {
    if (!active) return null
    return rememberInfiniteTransition(label = "Browse art").animateFloat(0f, 1f,
        infiniteRepeatable(tween(16000, easing = LinearEasing)), label = "Orbit and ribbon")
}

// SVG viewBox 0 0 64 64. Only the orbital glints rotate; the wordmark stays fixed.
@Composable private fun LumenOrbit() {
    val track = remember { PathParser().parsePathString("M6 32A26 26 0 0 1 32 6 M58 32A26 26 0 0 1 32 58").toPath() }
    val lens = remember { PathParser().parsePathString("M15 32A17 17 0 1 1 49 32A17 17 0 1 1 15 32Z").toPath() }
    val phase = Ambient.current
    Box(Modifier.size(61.u)) {
        Canvas(Modifier.matchParentSize().graphicsLayer { rotationZ = (phase?.value ?: 0f) * 360f }) {
            scale(size.width / 64f, size.height / 64f, Offset.Zero) {
                drawPath(track, mint, style = Stroke(3.6f, cap = StrokeCap.Round))
                drawCircle(cream, 3f, Offset(32f, 6f))
            }
        }
        Canvas(Modifier.matchParentSize()) {
            scale(size.width / 64f, size.height / 64f, Offset.Zero) {
                drawPath(lens, cream, style = Stroke(3.5f))
                drawCircle(cream, 6f, Offset(32f, 32f))
            }
        }
    }
}

@Composable internal fun Modifier.railSelection(selected: Boolean): Modifier {
    if (!selected) return this
    val bar = 4.u
    return drawWithCache {
        val wash = Brush.horizontalGradient(listOf(Color(0x61ffc935), Color(0x25eeb331), clear))
        onDrawBehind {
            drawRect(wash)
            drawRoundRect(cream, size = Size(bar.toPx(), size.height), cornerRadius = CornerRadius(bar.toPx()))
        }
    }
}

@Composable internal fun Masthead(destination: String, shortcuts: Boolean) {
    val phase = Ambient.current
    val guide = destination == "Programme Guide"
    // Only the narrow light strip moves. It never changes text or focus geometry.
    Image(painterResource(R.drawable.aurora), null,
        Modifier.fillMaxWidth().height(if (guide) 385.u else 320.u).graphicsLayer {
            val angle = (phase?.value ?: 0f) * 6.283185f
            scaleX = 1.045f
            scaleY = 1.06f + .05f * sin(angle)
            translationX = size.width * (.019f * sin(angle * 2f) + if (guide) .18f else 0f)
            alpha = .93f + .07f * sin(angle * 3f)
            compositingStrategy = CompositingStrategy.ModulateAlpha
        }, contentScale = ContentScale.FillBounds)
    Row(Modifier.fillMaxWidth().padding(horizontal = 50.u).height(84.u).drawWithCache {
        onDrawBehind { drawLine(Color(0x55c3cdd0), Offset(0f,size.height), Offset(size.width,size.height)) }
    }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.u)) {
        LumenOrbit()
        BasicText("LUMEN", style = TextStyle(color = white, fontSize = 35.tsp, letterSpacing = 6.tsp, fontWeight = FontWeight.Bold))
        Box(Modifier.size(1.u, 31.u).background(dim))
        Label(destination, 30, cream, true)
        Spacer(Modifier.weight(1f))
        if (shortcuts) {
            Label("OK  Select", 21, white, true)
            for ((name, color) in listOf("Guide" to Color(0xffff4559), "Search" to Color(0xff00e2a2),
                "Filters" to cream, "Settings" to Color(0xff559aff))) {
                if (name == "Guide" && destination != "Live TV") continue
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.u)) {
                    Box(Modifier.size(14.u).background(color, CircleShape))
                    Label(name, 21, white, true)
                }
            }
            Box(Modifier.size(1.u, 29.u).background(dim))
        }
        TvClock()
    }
}

@Composable internal fun NavPill(id: String, title: String, mark: Mark, selected: Boolean = false,
    outlined: Boolean = true, width: Int = 196, click: () -> Unit) {
    val phase = Ambient.current
    val shape = RoundedCornerShape(27.u)
    Box(Modifier.size(width.u, 52.u)) {
        if (selected) Canvas(Modifier.matchParentSize().graphicsLayer {
            alpha = .73f + .24f * sin((phase?.value ?: 0f) * 18.84956f)
            compositingStrategy = CompositingStrategy.ModulateAlpha
        }) {
            for (i in 1..8) drawRoundRect(cream, cornerRadius = CornerRadius(size.height/2),
                style = Stroke(size.height * i * .10f), alpha = .115f / i)
        }
        Spot(id, Modifier.fillMaxSize(), radius = 26, action = click) {
            val face = when {
                selected -> Modifier.background(Brush.verticalGradient(listOf(Color(0xfffff6af), Color(0xffffd74a))), shape).border(1.u, Color(0xfffff6ae), shape)
                outlined -> Modifier.background(Color(0xdf080b0d), shape).border(1.u, Color(0xff536066), shape)
                else -> Modifier
            }
            Row(face.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(13.u, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(mark, 27, if (selected) Color.Black else mint)
                Label(title, 24, if (selected) Color.Black else white, true)
            }
        }
    }
}

@Composable internal fun showTime(epoch: Long): String {
    val context = androidx.compose.ui.platform.LocalContext.current
    val config = androidx.compose.ui.platform.LocalConfiguration.current
    return remember(epoch, config) {
        android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(epoch * 1000L))
    }
}

@Composable private fun TvClock() {
    var instant by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(60000L - instant % 60000L)
            instant = System.currentTimeMillis()
        }
    }
    Label(showTime(instant / 1000L), 24, white, true)
}

// One cached SVG contour swept through a silk ribbon. Motion is confined to the art layer.
@Composable private fun Silk(modifier: Modifier) {
    val path = remember { PathParser().parsePathString("M-40 76C90 155 156 -40 306 54S492 100 681 -18").toPath() }
    val phase = Ambient.current
    Spacer(modifier.graphicsLayer {
        // Rasterise the vector once at native layer size; transforms reuse it.
        compositingStrategy = CompositingStrategy.Offscreen
        val drift = sin((phase?.value ?: 0f) * 6.2831855f)
        translationX = size.width * .052f * drift
        scaleX = 1.12f
        scaleY = 1.12f + .09f * drift
    }.drawWithCache {
        val silk = Brush.horizontalGradient(listOf(clear, mint, cream, mint), 0f, 610f)
        val pen = Stroke(1.15f)
        onDrawBehind {
            scale(size.width / 600f, size.height / 104f, Offset.Zero) {
                for (i in 0..14) {
                    drawContext.canvas.save()
                    drawContext.canvas.translate(3f * i, (i - 7) * 2.5f - 8f)
                    drawPath(path, silk, alpha = if (i == 0) .86f else .32f, style = pen)
                    drawContext.canvas.restore()
                }
            }
        }
    })
}

/** The title stays sharp; only the fixed, decorative art moves and changes focus. */
@Composable internal fun BrowseTitle(kicker: String, title: String, detail: String?, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(20.u)
    val motion = key(title) {
        var revealed by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { withFrameNanos { }; revealed = true }
        animateTvFloatAsState(if (revealed) 1f else .42f, TvMotionRole.Surface)
    }
    val travel = 22.u
    val artPaint = remember { Brush.horizontalGradient(listOf(Color(0xff111c24), Color(0xf5111c24), Color(0x33111c24))) }
    Box(modifier.fillMaxWidth().height(102.u).clip(shape).background(Color(0xff111c24)).border(1.dp, line, shape)) {
        Box(Modifier.align(Alignment.CenterEnd).fillMaxHeight().fillMaxWidth(.67f)) {
            Image(painterResource(R.drawable.lumen_tide_soft), null, Modifier.matchParentSize(), contentScale = ContentScale.Crop, alignment = Alignment.CenterEnd)
            Image(painterResource(R.drawable.lumen_tide), null, Modifier.matchParentSize().graphicsLayer {
                val p = motion.value
                compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha
                alpha = p * .82f
                translationX = (1f - p) * travel.toPx()
                scaleX = 1.04f
                scaleY = 1.04f
            }, contentScale = ContentScale.Crop, alignment = Alignment.CenterEnd)
        }
        Silk(Modifier.align(Alignment.CenterEnd).fillMaxHeight().fillMaxWidth(.55f))
        Box(Modifier.matchParentSize().background(artPaint))
        Column(Modifier.align(Alignment.CenterStart).fillMaxWidth(.76f).padding(start = 24.u, end = 12.u),
            verticalArrangement = Arrangement.spacedBy(3.u)) {
            Label(kicker, 17, mint, true, 2.5f)
            Label(title, 32, white, true)
            if (detail != null) Label(detail, 18, dim)
        }
    }
}

@Composable internal fun Action(id: String, title: String, primary: Boolean = false, enabled: Boolean = true,
    modifier: Modifier = Modifier, action: () -> Unit) {
    Spot(id, modifier.height(54.u).width(230.u), if (!enabled) Color(0xff10181c) else if (primary) cream else panel, 27, title, enabled, action) {
        val mark = when (title) {
            "Search" -> Mark.Search
            "Guide" -> Mark.Display
            "Filters", "Filter titles" -> Mark.Audio
            "Settings" -> Mark.Settings
            "Watch", "Watch live" -> Mark.Play
            "Live TV" -> Mark.Volume
            "Movies" -> Mark.Play
            "Series" -> Mark.Apps
            else -> null
        }
        val tint = if (!enabled) Color(0xff879499) else if (primary) ink else white
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(13.u)) {
            if (mark != null) Icon(mark, 24, if (primary) ink else mint)
            Label(title, 22, tint, primary)
        }
    }
}

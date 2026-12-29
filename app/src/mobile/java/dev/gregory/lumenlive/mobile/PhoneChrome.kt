package dev.gregory.lumenlive.mobile

import android.animation.ValueAnimator
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import dev.gregory.lumenlive.R
import dev.gregory.lumenlive.ui.Icon
import dev.gregory.lumenlive.ui.Mark
import dev.gregory.lumenlive.ui.ambientPhase
import dev.hermes.tvui.TvMotionRole
import dev.hermes.tvui.animateTvFloatAsState
import kotlin.math.sin

internal enum class PhoneTab(val title: String, val icon: Mark) {
    Live("Live", Mark.Display), Movies("Movies", Mark.Play), Series("Series", Mark.Apps),
    Guide("Guide", Mark.Schedule), Settings("Settings", Mark.Settings),
}

private val GlassEdge = Color(0xff264451)
private val Glass = Brush.verticalGradient(listOf(Color(0xff172831), Color(0xff0c171e)))
private val Champagne = Brush.verticalGradient(listOf(Color(0xffffe6aa), Color(0xffe9ad59)))
private val TabGlow = Brush.verticalGradient(listOf(Color(0xff393329), Color(0xff231f1a)))
private val TabEdge = Color(0xff82643c)
private val HeaderShade = Brush.verticalGradient(listOf(Color.Transparent, Ink))

@Composable internal fun PhoneControl(
    modifier: Modifier = Modifier, selected: Boolean, tab: Boolean = false, enabled: Boolean = true,
    onClick: () -> Unit, content: @Composable (Color) -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val focused by source.collectIsFocusedAsState()
    val pressure = animateTvFloatAsState(if (pressed) 1f else 0f, TvMotionRole.Press)
    val highlight = animateTvFloatAsState(if (selected) 1f else 0f, TvMotionRole.Control)
    val shape = RoundedCornerShape(if (tab) 19.dp else 14.dp)
    val input = if (tab) Modifier.selectable(selected, source, null, enabled = enabled, role = Role.Tab, onClick = onClick)
        else Modifier.clickable(source, null, enabled = enabled, role = Role.Button, onClick = onClick)
    Box(modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).clip(shape).then(input),
        contentAlignment = Alignment.Center) {
        Box(Modifier.matchParentSize().graphicsLayer {
            val scale = 1f - .055f * pressure.value.coerceIn(0f, 1f)
            scaleX = scale; scaleY = scale
            alpha = if (enabled) 1f else .72f
        }.clip(shape)) {
            if (!tab || focused) Box(Modifier.matchParentSize().background(Glass)
                .border(1.dp, GlassEdge, shape))
            Box(Modifier.matchParentSize().graphicsLayer {
                alpha = highlight.value.coerceIn(0f, 1f)
            }.background(if (tab) TabGlow else Champagne).border(1.dp, if (tab) TabEdge else Gold, shape))
            Box(Modifier.matchParentSize().graphicsLayer {
                alpha = .25f * pressure.value.coerceIn(0f, 1f)
            }.background(if (tab && selected) Gold else if (selected) Ink else Cyan))
        }
        Box(Modifier.graphicsLayer {
            val scale = 1f - .035f * pressure.value.coerceIn(0f, 1f)
            scaleX = scale; scaleY = scale
        }) { content(if (tab && selected) Gold else if (selected) Ink else Color.White) }
        if (focused) Box(Modifier.matchParentSize().border(1.dp, Cyan, shape))
    }
}

// Only the incoming screen is composed; the previous tab cannot handle input or load data.
@Composable internal fun phoneEnterMotion(): Modifier {
    val progress = remember { Animatable(if (ValueAnimator.areAnimatorsEnabled()) 0f else 1f) }
    LaunchedEffect(Unit) { progress.animateTo(1f, tween(160)) }
    return Modifier.graphicsLayer {
        alpha = .78f + .22f * progress.value
        translationY = 6.dp.toPx() * (1f - progress.value)
    }
}

internal enum class PhoneNoticeKind { Empty, Loading, Error }

@Composable internal fun PhoneNotice(
    kind: PhoneNoticeKind, title: String, modifier: Modifier = Modifier, detail: String? = null,
    action: (@Composable () -> Unit)? = null,
) {
    val accent = if (kind == PhoneNoticeKind.Error) Gold else Cyan
    val shape = RoundedCornerShape(16.dp)
    Column(modifier.background(Glass, shape).border(1.dp, if (kind == PhoneNoticeKind.Error) TabEdge else GlassEdge, shape)
        .padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.semantics(mergeDescendants = true) {
            if (kind != PhoneNoticeKind.Empty) liveRegion = LiveRegionMode.Polite
            if (kind == PhoneNoticeKind.Loading) progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate
        }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            when (kind) {
                PhoneNoticeKind.Empty -> Icon(Mark.Display, size = 22, color = accent)
                PhoneNoticeKind.Loading -> PhoneOrbit(phoneAmbientPhase())
                PhoneNoticeKind.Error -> Icon(Mark.Info, size = 22, color = accent)
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Label(title, size = if (kind == PhoneNoticeKind.Empty) 23 else 16, bold = true, lines = Int.MAX_VALUE)
                detail?.let { Label(it, size = 14, color = Muted, lines = Int.MAX_VALUE) }
            }
        }
        action?.invoke()
    }
}

@Composable internal fun PhoneTabButton(tab: PhoneTab, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    PhoneControl(modifier, selected, tab = true, onClick = onClick) { foreground ->
        Column(Modifier.padding(horizontal = 2.dp, vertical = 5.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Icon(tab.icon, size = 19, color = if (selected) foreground else Cyan)
            Label(tab.title, size = 11, color = if (selected) foreground else Muted, bold = selected)
        }
    }
}

@Composable internal fun phoneAmbientPhase(): State<Float>? {
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    return ambientPhase(lifecycle.isAtLeast(Lifecycle.State.RESUMED) && ValueAnimator.areAnimatorsEnabled())
}

@Composable internal fun PhoneOrbit(phase: State<Float>?, modifier: Modifier = Modifier) {
    Box(modifier.size(32.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.matchParentSize().graphicsLayer { rotationZ = (phase?.value ?: 0f) * 360f }) {
            val orbit = size.width * .81f
            val origin = center - androidx.compose.ui.geometry.Offset(orbit / 2, orbit / 2)
            val stroke = Stroke(1.75.dp.toPx(), cap = StrokeCap.Round)
            drawArc(Cyan, 206f, 92f, false, origin, Size(orbit, orbit), style = stroke)
            drawArc(Cyan, 26f, 92f, false, origin, Size(orbit, orbit), style = stroke)
        }
        Canvas(Modifier.matchParentSize()) {
            drawCircle(Gold, size.width * .245f, style = Stroke(1.5.dp.toPx()))
            drawCircle(Gold, size.width * .075f)
        }
    }
}

@Composable internal fun PhoneMasthead(tab: PhoneTab, phase: State<Float>?) {
    Box(Modifier.fillMaxWidth().height(62.dp).clip(RoundedCornerShape(0.dp))) {
        Image(painterResource(R.drawable.aurora), null, Modifier.matchParentSize().graphicsLayer {
            val wave = sin((phase?.value ?: 0f) * 2f * Math.PI).toFloat()
            scaleX = 1.13f; scaleY = 1.12f; translationX = wave * 14.dp.toPx()
        }, contentScale = ContentScale.Crop, alpha = .85f)
        Box(Modifier.matchParentSize().background(HeaderShade))
        Row(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PhoneOrbit(phase)
            Label("L U M E N", size = 16, color = Cyan, bold = true)
            Box(Modifier.padding(horizontal = 3.dp).width(1.dp).height(16.dp).background(GlassEdge))
            Label(tab.title, size = 20, bold = true)
        }
    }
}

package dev.gregory.lumenlive.ui

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalResources
import dev.gregory.lumenlive.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// All variants are lossless drawable-nodpi WebPs. Serialize cache misses so regional
// feeds entering the viewport together only decode their shared mark once.
private val markDecoder = Dispatchers.IO.limitedParallelism(1)
private val marks = object : LruCache<Int, ImageBitmap>(4 * 1024 * 1024) {
    override fun sizeOf(key: Int, value: ImageBitmap) = value.width * value.height * 4
}

@Composable internal fun ChannelBadge(name: String, active: State<Boolean>) {
    val artwork = remember(name) { channelArtwork(name) }
    val bounds = Modifier.size(118.u, 40.u)
    if (artwork != null) ChannelMark(artwork, bounds, active)
    else Box(bounds.background(line, RoundedCornerShape(9.u)), contentAlignment = Alignment.Center) {
        Label("LIVE", 16, mint, true, 1.5f)
    }
}

@Composable internal fun ChannelMark(artwork: Int, modifier: Modifier, active: State<Boolean>) {
    val backdrop = when (artwork) {
        R.drawable.channel_bbc_three,
        R.drawable.channel_cbbc,
        R.drawable.channel_cbeebies,
        R.drawable.channel_disney_xd,
        R.drawable.channel_five,
        R.drawable.channel_hulu,
        R.drawable.channel_itv1,
        R.drawable.channel_itv2,
        R.drawable.channel_itv3,
        R.drawable.channel_mtv -> Color(0xff16212f)
        else -> Color(0xfffafaf8)
    }
    val image = remember(artwork) { mutableStateOf(marks.get(artwork)) }
    val bitmap = image.value
    if (bitmap == null) {
        Spacer(modifier.background(line, RoundedCornerShape(9.u)))
        if (active.value) {
            val resources = LocalResources.current
            LaunchedEffect(artwork, resources) {
                image.value = withContext(markDecoder) {
                    marks.get(artwork) ?: BitmapFactory.decodeResource(resources, artwork)?.run {
                        prepareToDraw()
                        asImageBitmap().also { marks.put(artwork, it) }
                    }
                }
            }
        }
    } else {
        Image(
            bitmap, contentDescription = null,
            modifier = modifier.background(backdrop, RoundedCornerShape(9.u)).padding(horizontal = 6.u, vertical = 3.u),
        )
    }
}

package dev.gregory.lumenlive.playback

import android.content.Context
import dev.gregory.lumenlive.trakt.PlaybackSync
import dev.gregory.lumenlive.trakt.SyncTitle
import dev.gregory.lumenlive.trakt.Trakt
import android.os.SystemClock
import android.util.Log as AndroidLog
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.Log
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo
import dev.gregory.lumenlive.BuildConfig
import dev.gregory.lumenlive.xtream.MediaPolicyRejected
import okhttp3.HttpUrl
import okhttp3.OkHttpClient

internal enum class Phase { Tuning, Watching, Failed }

internal enum class PlaybackFailure(val viewerMessage: String) {
    Network("Could not connect to the stream."),
    Timeout("The stream connection timed out."),
    ProviderRefused("The provider refused this playback request."),
    ProviderResponse("The provider could not deliver this stream."),
    ConnectionBlocked("The stream requires an unsupported connection."),
    Format("The stream format could not be read."),
    Decoder("This TV could not decode the stream."),
    Unknown("Try again or return to the guide."),
}

@androidx.annotation.OptIn(UnstableApi::class)
internal fun classifyPlaybackFailure(code: Int, cause: Throwable?): PlaybackFailure {
    val policy = mediaRejection(cause)
    return when {
        policy != null -> PlaybackFailure.ConnectionBlocked
        else -> classifyCode(code, cause)
    }
}

private fun mediaRejection(cause: Throwable?): MediaPolicyRejected? =
    generateSequence(cause) { it.cause }.take(8).filterIsInstance<MediaPolicyRejected>().firstOrNull()

@androidx.annotation.OptIn(UnstableApi::class)
private class PlaybackLoadPolicy : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorInfo): Long =
        if (mediaRejection(loadErrorInfo.exception) != null) C.TIME_UNSET
        else super.getRetryDelayMsFor(loadErrorInfo)
}

@androidx.annotation.OptIn(UnstableApi::class)
private fun classifyCode(code: Int, cause: Throwable?): PlaybackFailure = when (code) {
    PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> {
        val response = generateSequence(cause) { it.cause }.take(8)
            .filterIsInstance<InvalidResponseCodeException>().firstOrNull()
        if (response?.responseCode in setOf(401, 403)) PlaybackFailure.ProviderRefused
        else PlaybackFailure.ProviderResponse
    }
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED -> PlaybackFailure.Network
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> PlaybackFailure.Timeout
    PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED -> PlaybackFailure.ConnectionBlocked
    PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
    PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
    PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED -> PlaybackFailure.Format
    PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
    PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
    PlaybackException.ERROR_CODE_DECODING_FAILED,
    PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
    PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED -> PlaybackFailure.Decoder
    else -> PlaybackFailure.Unknown
}

@androidx.annotation.OptIn(UnstableApi::class)
internal fun playbackDiagnostic(code: Int?, cause: Throwable?, route: String?): String {
    val chain = generateSequence(cause) { it.cause }.take(8).toList()
    val policy = chain.filterIsInstance<MediaPolicyRejected>().firstOrNull()
    val http = chain.filterIsInstance<InvalidResponseCodeException>().firstOrNull()?.responseCode ?: policy?.status
    val category = if (code == null) PlaybackFailure.Unknown else classifyPlaybackFailure(code, cause)
    val kind = chain.reversed().firstNotNullOfOrNull {
        when (it) {
            is MediaPolicyRejected -> "policy"
            is InvalidResponseCodeException -> "http"
            is javax.net.ssl.SSLException -> "tls"
            is java.net.UnknownHostException -> "dns"
            is java.net.SocketTimeoutException -> "timeout"
            is java.net.ConnectException -> "connect"
            is android.media.MediaCodec.CodecException -> "codec"
            else -> null
        }
    } ?: "other"
    val media = when (route) { "live", "movie", "series" -> route; else -> "other" }
    return "playback_failure stage=${if (code == null) "prepare" else "player"} route=$media code=${code ?: "none"} category=${category.name} http=${http?.takeIf { it in 100..599 } ?: "none"} cause=$kind policy=${policy?.reason?.name ?: "none"}"
}

@androidx.annotation.OptIn(UnstableApi::class)
internal class LivePlayback(private val context: Context, private val http: OkHttpClient) {
    var player by mutableStateOf<ExoPlayer?>(null)
        private set
    var phase by mutableStateOf(Phase.Tuning)
        private set
    var failure by mutableStateOf<PlaybackFailure?>(null)
        private set
    private var generation = 0L
    private var measurementRoute: String? = null
    private var firstFrameAt = 0L

    private var syncListener: TraktListener? = null

    fun tune(url: HttpUrl, sync: SyncTitle? = null, onFirstFrame: () -> Unit) {
        stop()
        val attempt = generation
        val requestedAt = SystemClock.elapsedRealtime()
        val route = url.pathSegments.dropLast(3).lastOrNull()?.takeIf { it in setOf("live", "movie", "series") } ?: "other"
        if (BuildConfig.DEBUG) measurementRoute = route
        // Media3's stock error text can contain a credential-bearing URI.
        Log.setLogLevel(Log.LOG_LEVEL_OFF)
        val renderers = DefaultRenderersFactory(context).setEnableDecoderFallback(true)
        val next = ExoPlayer.Builder(context, renderers)
            .setMediaSourceFactory(DefaultMediaSourceFactory(OkHttpDataSource.Factory(http))
                .setLoadErrorHandlingPolicy(PlaybackLoadPolicy()))
            .build()
        player = next
        next.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).build(), true)
        next.addListener(object : Player.Listener {
            override fun onRenderedFirstFrame() {
                if (generation != attempt || phase != Phase.Tuning) return
                phase = Phase.Watching
                if (BuildConfig.DEBUG) {
                    firstFrameAt = SystemClock.elapsedRealtime()
                    AndroidLog.i("LumenPlayback", "playback_first_frame route=$route elapsed_ms=${firstFrameAt - requestedAt}")
                }
                onFirstFrame()
            }
            override fun onPlayerError(error: PlaybackException) {
                if (generation != attempt) return
                // Never print the throwable, URI or body. Only bounded numbers and fixed labels.
                failure = classifyPlaybackFailure(error.errorCode, error.cause)
                AndroidLog.w("LumenPlayback", playbackDiagnostic(error.errorCode, error.cause, route))
                phase = Phase.Failed
            }
        })
        next.setMediaItem(MediaItem.fromUri(url.toString()))
        next.prepare()
        next.playWhenReady = true
        if (sync != null && sync.eligible && route == (if (sync.movie) "movie" else "series")) {
            val trakt = Trakt(context.applicationContext)
            if (trakt.configured && trakt.syncEnabled) {
                val enabled = { trakt.syncEnabled }
                syncListener = TraktListener(next, sync, PlaybackSync(enabled, trakt::authenticated), enabled)
            }
        }
    }

    fun failed() {
        stop()
        AndroidLog.w("LumenPlayback", playbackDiagnostic(null, null, null))
        failure = PlaybackFailure.Unknown
        phase = Phase.Failed
    }

    fun stop() {
        ++generation
        syncListener?.close()
        syncListener = null
        val previous = player
        player = null
        if (BuildConfig.DEBUG && previous != null && firstFrameAt != 0L) {
            val video = previous.videoDecoderCounters?.also { it.ensureUpdated() }?.renderedOutputBufferCount ?: 0
            val audio = previous.audioDecoderCounters?.also { it.ensureUpdated() }?.renderedOutputBufferCount ?: 0
            AndroidLog.i("LumenPlayback", "playback_stopped route=$measurementRoute active_ms=${SystemClock.elapsedRealtime() - firstFrameAt} playing=${previous.isPlaying} video_buffers=$video audio_buffers=$audio")
        }
        firstFrameAt = 0L
        measurementRoute = null
        previous?.release()
        failure = null
        phase = Phase.Tuning
    }
}

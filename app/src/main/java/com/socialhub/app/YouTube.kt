@file:OptIn(UnstableApi::class)

package com.socialhub.app

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.TextureView
import android.view.View
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.VideoStream
import java.util.concurrent.TimeUnit

// ---------------------------------------------------------------- Provider (NewPipe Extractor)

/** HTTP layer that NewPipe Extractor needs. The library does no networking by itself. */
class DownloaderImpl : Downloader() {
    private val client = OkHttpClient.Builder()
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    override fun execute(
        request: org.schabi.newpipe.extractor.downloader.Request,
    ): org.schabi.newpipe.extractor.downloader.Response {
        val body = request.dataToSend()?.toRequestBody(null)
        val builder = okhttp3.Request.Builder()
            .method(request.httpMethod(), body)
            .url(request.url())
            .header("User-Agent", USER_AGENT)
        request.headers().forEach { (name, values) ->
            builder.removeHeader(name)
            values.forEach { builder.addHeader(name, it) }
        }
        client.newCall(builder.build()).execute().use { response ->
            if (response.code == 429) {
                throw ReCaptchaException("reCaptcha challenge requested", request.url())
            }
            return org.schabi.newpipe.extractor.downloader.Response(
                response.code,
                response.message,
                response.headers.toMultimap(),
                response.body?.string(),
                response.request.url.toString(),
            )
        }
    }

    companion object {
        const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; rv:128.0) Gecko/20100101 Firefox/128.0"
    }
}

data class YtItem(
    val title: String,
    val url: String,
    val uploader: String,
    val durationSec: Long,
    val thumb: String?,
)

data class YtQuality(
    val height: Int,
    val label: String,
    val url: String,
    val needsAudio: Boolean,
)

data class YtStream(
    val videoUrl: String?,
    val hlsUrl: String?,
    val audioUrl: String?,
    val qualities: List<YtQuality> = emptyList(),
)

object Yt {
    private var ready = false

    private fun ensureInit() {
        if (!ready) {
            NewPipe.init(DownloaderImpl())
            ready = true
        }
    }

    suspend fun search(query: String): List<YtItem> = withContext(Dispatchers.IO) {
        ensureInit()
        val service = ServiceList.YouTube
        val info = SearchInfo.getInfo(service, service.searchQHFactory.fromQuery(query))
        info.relatedItems.filterIsInstance<StreamInfoItem>().map {
            YtItem(
                title = it.name,
                url = it.url,
                uploader = it.uploaderName ?: "",
                durationSec = it.duration,
                thumb = it.thumbnails.firstOrNull()?.url,
            )
        }
    }

    suspend fun resolve(url: String): YtStream = withContext(Dispatchers.IO) {
        ensureInit()
        val info = StreamInfo.getInfo(ServiceList.YouTube, url)
        // "videoStreams" are the streams that already include audio.
        val muxedStreams = info.videoStreams
            .filter { it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
        val muxed = muxedStreams.maxByOrNull { it.height }
        val audio = info.audioStreams
            .filter { it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
            .maxByOrNull { it.averageBitrate }
        val audioUrl = audio?.content

        val candidates = buildList {
            muxedStreams.forEach { s ->
                if (s.height > 0 && !s.content.isNullOrBlank()) {
                    add(Triple(s, false, streamRank(s, muxed = true)))
                }
            }
            if (audioUrl != null) {
                info.videoOnlyStreams
                    .filter { it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
                    .forEach { s ->
                        if (s.height > 0 && !s.content.isNullOrBlank()) {
                            add(Triple(s, true, streamRank(s, muxed = false)))
                        }
                    }
            }
        }
        val qualities = candidates
            .groupBy { it.first.height }
            .values
            .map { group -> group.maxBy { it.third } }
            .sortedByDescending { it.first.height }
            .map { (s, needsAudio, _) ->
                val label = s.resolution?.takeIf { it.isNotBlank() }
                    ?: if (s.fps > 30) "${s.height}p${s.fps}" else "${s.height}p"
                YtQuality(
                    height = s.height,
                    label = label,
                    url = s.content,
                    needsAudio = needsAudio,
                )
            }

        YtStream(
            videoUrl = muxed?.content,
            hlsUrl = info.hlsUrl?.takeIf { it.isNotBlank() },
            audioUrl = audioUrl,
            qualities = qualities,
        )
    }

    private fun streamRank(s: VideoStream, muxed: Boolean): Int {
        var score = 0
        if (muxed) score += 1000
        if (muxed && s.format == MediaFormat.MPEG_4) score += 100
        else if (!muxed && s.format == MediaFormat.WEBM) score += 100
        else if (s.format == MediaFormat.MPEG_4) score += 50
        score += s.fps.coerceAtMost(60)
        return score
    }
}

// ---------------------------------------------------------------- UI

class YtState {
    var query by mutableStateOf("")
    var results by mutableStateOf<List<YtItem>>(emptyList())
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var playing by mutableStateOf<YtItem?>(null)
    var stream by mutableStateOf<YtStream?>(null)
    var playError by mutableStateOf<String?>(null)
    var useWeb by mutableStateOf(false)
    var fullscreen by mutableStateOf(false)
}

@Composable
fun YouTubeScreen(state: YtState) {
    val scope = rememberCoroutineScope()

    fun runSearch() {
        val q = state.query.trim()
        if (q.isEmpty()) return
        scope.launch {
            state.loading = true
            state.error = null
            try {
                state.results = Yt.search(q)
                if (state.results.isEmpty()) state.error = "No results"
            } catch (e: Exception) {
                state.error = e.message ?: e.javaClass.simpleName
            } finally {
                state.loading = false
            }
        }
    }

    fun open(item: YtItem) {
        state.playing = item
        state.stream = null
        state.playError = null
        state.useWeb = false
        scope.launch {
            try {
                state.stream = Yt.resolve(item.url)
            } catch (e: Exception) {
                state.playError = e.message ?: e.javaClass.simpleName
            }
        }
    }

    BackHandler(enabled = state.playing != null) {
        if (state.fullscreen) state.fullscreen = false else state.playing = null
    }

    val playing = state.playing
    if (playing == null) {
        Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
            OutlinedTextField(
                value = state.query,
                onValueChange = { state.query = it },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                label = { Text("Search YouTube") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { runSearch() }),
            )
            if (state.loading) {
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
            }
            state.error?.let {
                Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(8.dp))
            }
            LazyColumn(Modifier.fillMaxSize()) {
                items(state.results) { item -> ResultRow(item) { open(item) } }
            }
        }
    } else {
        PlayerPane(state, playing)
    }
}

@Composable
private fun ResultRow(item: YtItem, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        AsyncImage(
            model = item.thumb,
            contentDescription = null,
            modifier = Modifier.width(140.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)),
            contentScale = ContentScale.Crop,
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                item.title,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                "${item.uploader} \u00B7 ${formatDuration(item.durationSec)}",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun PlayerPane(state: YtState, item: YtItem) {
    if (state.useWeb) {
        Column(Modifier.fillMaxSize()) {
            TextButton(onClick = { state.useWeb = false }) { Text("Close web player") }
            WebPlayer(item.url.replace("www.youtube.com", "m.youtube.com"))
        }
        return
    }

    val stream = state.stream
    val hasPlayable = stream != null &&
        (stream.videoUrl != null || stream.hlsUrl != null || stream.audioUrl != null || stream.qualities.isNotEmpty())
    val fullscreen = state.fullscreen
    val view = LocalView.current

    DisposableEffect(Unit) {
        onDispose { state.fullscreen = false }
    }
    DisposableEffect(fullscreen) {
        val window = view.context.findActivity()?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        if (fullscreen) {
            controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller?.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller?.show(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            if (fullscreen) controller?.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    Column(Modifier.fillMaxSize()) {
        Box(
            modifier = if (fullscreen) {
                Modifier.fillMaxSize().background(Color.Black)
            } else {
                Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color.Black)
            },
            contentAlignment = Alignment.Center,
        ) {
            when {
                hasPlayable && stream != null -> NativePlayer(
                    videoUrl = item.url,
                    stream = stream,
                    fullscreen = fullscreen,
                    onFullscreen = { state.fullscreen = it },
                ) { state.playError = it }
                stream == null && state.playError == null -> CircularProgressIndicator()
                else -> Text("No playable stream found", color = Color.White)
            }
        }
        if (!fullscreen) {
            Column(Modifier.padding(12.dp)) {
                Text(item.title, style = MaterialTheme.typography.titleMedium)
                Text(
                    item.uploader,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
                state.playError?.let {
                    Text(
                        "Playback problem: $it",
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
                Row(Modifier.padding(top = 8.dp)) {
                    TextButton(onClick = { state.playing = null }) { Text("Back to results") }
                    TextButton(onClick = { state.useWeb = true }) { Text("Open in web player") }
                }
            }
        }
    }
}

private data class TrackQuality(
    val label: String,
    val height: Int,
    val group: TrackGroup,
    val trackIndex: Int,
)

private enum class ResizeModeOption(val label: String, val mode: Int) {
    FIT("Fit", AspectRatioFrameLayout.RESIZE_MODE_FIT),
    ZOOM("Crop", AspectRatioFrameLayout.RESIZE_MODE_ZOOM),
    FILL("Fill", AspectRatioFrameLayout.RESIZE_MODE_FILL),
}

@Composable
private fun NativePlayer(
    videoUrl: String,
    stream: YtStream,
    fullscreen: Boolean,
    onFullscreen: (Boolean) -> Unit,
    onError: (String?) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var activeStream by remember(stream) { mutableStateOf(stream) }
    var selectedStreamHeight by remember(stream) { mutableStateOf<Int?>(null) }
    var selectedTrackLabel by remember(stream) { mutableStateOf<String?>(null) }
    var attempt by remember(stream) { mutableIntStateOf(0) }
    var retries by remember(stream) { mutableIntStateOf(0) }
    var resumeMs by remember(stream) { mutableLongStateOf(0L) }
    var resumePlayWhenReady by remember(stream) { mutableStateOf(true) }
    var zoom by remember(stream) { mutableFloatStateOf(1f) }
    var resizeMode by remember(stream) { mutableStateOf(ResizeModeOption.FIT) }
    var controlsVisible by remember(stream) { mutableStateOf(true) }
    var showQualityMenu by remember(stream) { mutableStateOf(false) }
    var trackQualities by remember(stream) { mutableStateOf<List<TrackQuality>>(emptyList()) }
    var activeVideoHeight by remember(stream) { mutableStateOf<Int?>(null) }

    val http = remember {
        DefaultHttpDataSource.Factory()
            .setUserAgent(DownloaderImpl.USER_AGENT)
            .setAllowCrossProtocolRedirects(true)
    }

    fun buildMediaSource(s: YtStream, height: Int?): MediaSource? {
        val picked = height?.let { h -> s.qualities.firstOrNull { it.height == h } }
        if (picked != null) {
            val videoSource = ProgressiveMediaSource.Factory(http)
                .createMediaSource(MediaItem.fromUri(picked.url))
            return if (picked.needsAudio && s.audioUrl != null) {
                val audioSource = ProgressiveMediaSource.Factory(http)
                    .createMediaSource(MediaItem.fromUri(s.audioUrl))
                MergingMediaSource(videoSource, audioSource)
            } else {
                videoSource
            }
        }
        val defaultUrl = s.videoUrl ?: s.hlsUrl ?: s.audioUrl
        if (defaultUrl != null) {
            return DefaultMediaSourceFactory(http).createMediaSource(MediaItem.fromUri(defaultUrl))
        }
        val fallback = s.qualities.firstOrNull() ?: return null
        val videoSource = ProgressiveMediaSource.Factory(http)
            .createMediaSource(MediaItem.fromUri(fallback.url))
        return if (fallback.needsAudio && s.audioUrl != null) {
            val audioSource = ProgressiveMediaSource.Factory(http)
                .createMediaSource(MediaItem.fromUri(s.audioUrl))
            MergingMediaSource(videoSource, audioSource)
        } else {
            videoSource
        }
    }

    val exo = remember(stream) {
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(http))
            .build()
            .apply {
                setHandleAudioBecomingNoisy(true)
            }
    }

    LaunchedEffect(exo, activeStream, selectedStreamHeight, attempt) {
        val source = buildMediaSource(activeStream, selectedStreamHeight)
        if (source == null) {
            onError("No playable stream found")
            return@LaunchedEffect
        }
        exo.trackSelectionParameters = exo.trackSelectionParameters
            .buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
            .setMaxVideoSize(Int.MAX_VALUE, Int.MAX_VALUE)
            .build()
        exo.setMediaSource(source)
        if (resumeMs > 0L) exo.seekTo(resumeMs)
        exo.prepare()
        exo.playWhenReady = resumePlayWhenReady
    }

    DisposableEffect(exo) {
        val listener = object : Player.Listener {
            override fun onTracksChanged(tracks: Tracks) {
                val options = mutableListOf<TrackQuality>()
                var currentH: Int? = null
                for (group in tracks.groups) {
                    if (group.type != C.TRACK_TYPE_VIDEO) continue
                    for (i in 0 until group.length) {
                        val fmt = group.getTrackFormat(i)
                        if (group.isTrackSelected(i) && fmt.height > 0) {
                            currentH = fmt.height
                        }
                        if (group.isTrackSupported(i) && fmt.height > 0) {
                            val lbl = if (fmt.frameRate > 30f) {
                                "${fmt.height}p${fmt.frameRate.toInt()}"
                            } else {
                                "${fmt.height}p"
                            }
                            options.add(
                                TrackQuality(
                                    label = lbl,
                                    height = fmt.height,
                                    group = group.mediaTrackGroup,
                                    trackIndex = i,
                                ),
                            )
                        }
                    }
                }
                trackQualities = options
                    .distinctBy { it.label }
                    .sortedByDescending { it.height }
                activeVideoHeight = currentH
            }

            override fun onPlayerError(error: PlaybackException) {
                if (retries < 1) {
                    retries++
                    resumeMs = exo.currentPosition.coerceAtLeast(0L)
                    resumePlayWhenReady = exo.playWhenReady
                    scope.launch {
                        try {
                            val fresh = Yt.resolve(videoUrl)
                            val hasFresh = fresh.videoUrl != null ||
                                fresh.hlsUrl != null ||
                                fresh.audioUrl != null ||
                                fresh.qualities.isNotEmpty()
                            if (hasFresh) {
                                activeStream = fresh
                                attempt++
                            } else {
                                onError(error.errorCodeName)
                            }
                        } catch (e: Exception) {
                            onError(e.message ?: error.errorCodeName)
                        }
                    }
                } else {
                    onError(error.errorCodeName)
                }
            }
        }
        exo.addListener(listener)
        onDispose {
            exo.removeListener(listener)
            exo.release()
        }
    }

    val useTrackSelection = trackQualities.size > 1
    val qualityLabel = if (useTrackSelection) {
        selectedTrackLabel ?: activeVideoHeight?.let { "Auto (${it}p)" } ?: "Auto"
    } else {
        val pickedLabel = selectedStreamHeight?.let { h ->
            activeStream.qualities.firstOrNull { it.height == h }?.label ?: "${h}p"
        }
        pickedLabel ?: activeVideoHeight?.let { "Auto (${it}p)" } ?: "Auto"
    }

    Box(Modifier.fillMaxSize().clipToBounds()) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                val detector = ScaleGestureDetector(
                    ctx,
                    object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                        override fun onScale(detector: ScaleGestureDetector): Boolean {
                            zoom = (zoom * detector.scaleFactor).coerceIn(1f, 3f)
                            return true
                        }
                    },
                )
                var pinching = false
                (LayoutInflater.from(ctx).inflate(R.layout.yt_player_view, null) as PlayerView).apply {
                    player = exo
                    setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                    setFullscreenButtonClickListener { onFullscreen(it) }
                    setControllerVisibilityListener(
                        PlayerView.ControllerVisibilityListener { visibility ->
                            controlsVisible = visibility == View.VISIBLE
                        },
                    )
                    videoSurfaceView?.setOnTouchListener { _, event ->
                        detector.onTouchEvent(event)
                        if (event.pointerCount > 1) pinching = true
                        val consumed = pinching || detector.isInProgress
                        if (event.actionMasked == MotionEvent.ACTION_UP ||
                            event.actionMasked == MotionEvent.ACTION_CANCEL
                        ) {
                            pinching = false
                        }
                        consumed
                    }
                }
            },
            update = { pv ->
                pv.player = exo
                pv.setFullscreenButtonState(fullscreen)
                pv.resizeMode = resizeMode.mode
                (pv.videoSurfaceView as? TextureView)?.let {
                    it.scaleX = zoom
                    it.scaleY = zoom
                }
            },
        )
        if (controlsVisible || showQualityMenu) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .then(if (fullscreen) Modifier.statusBarsPadding() else Modifier)
                    .padding(8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (zoom > 1.01f) {
                    PlayerChip("${"%.1f".format(zoom)}x Reset") { zoom = 1f }
                }
                PlayerChip(resizeMode.label) {
                    val entries = ResizeModeOption.entries
                    resizeMode = entries[(resizeMode.ordinal + 1) % entries.size]
                    zoom = 1f
                }
                Box {
                    PlayerChip(qualityLabel) { showQualityMenu = true }
                    DropdownMenu(
                        expanded = showQualityMenu,
                        onDismissRequest = { showQualityMenu = false },
                    ) {
                        if (useTrackSelection) {
                            DropdownMenuItem(
                                text = {
                                    val prefix = if (selectedTrackLabel == null) "\u2713 " else ""
                                    val suffix = activeVideoHeight?.let { " (${it}p)" } ?: ""
                                    Text("${prefix}Auto$suffix")
                                },
                                onClick = {
                                    showQualityMenu = false
                                    selectedTrackLabel = null
                                    exo.trackSelectionParameters = exo.trackSelectionParameters
                                        .buildUpon()
                                        .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                                        .build()
                                },
                            )
                            trackQualities.forEach { tq ->
                                DropdownMenuItem(
                                    text = {
                                        val prefix = if (selectedTrackLabel == tq.label) "\u2713 " else ""
                                        Text("$prefix${tq.label}")
                                    },
                                    onClick = {
                                        showQualityMenu = false
                                        selectedTrackLabel = tq.label
                                        exo.trackSelectionParameters = exo.trackSelectionParameters
                                            .buildUpon()
                                            .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                                            .addOverride(TrackSelectionOverride(tq.group, tq.trackIndex))
                                            .build()
                                    },
                                )
                            }
                        } else {
                            DropdownMenuItem(
                                text = {
                                    val prefix = if (selectedStreamHeight == null) "\u2713 " else ""
                                    val suffix = activeVideoHeight?.let { " (${it}p)" } ?: ""
                                    Text("${prefix}Auto$suffix")
                                },
                                onClick = {
                                    showQualityMenu = false
                                    if (selectedStreamHeight != null) {
                                        resumeMs = exo.currentPosition.coerceAtLeast(0L)
                                        resumePlayWhenReady = exo.playWhenReady
                                        retries = 0
                                        onError(null)
                                        selectedStreamHeight = null
                                    }
                                },
                            )
                            activeStream.qualities.forEach { q ->
                                DropdownMenuItem(
                                    text = {
                                        val prefix = if (selectedStreamHeight == q.height) "\u2713 " else ""
                                        Text("$prefix${q.label}")
                                    },
                                    onClick = {
                                        showQualityMenu = false
                                        if (selectedStreamHeight != q.height) {
                                            resumeMs = exo.currentPosition.coerceAtLeast(0L)
                                            resumePlayWhenReady = exo.playWhenReady
                                            retries = 0
                                            onError(null)
                                            selectedStreamHeight = q.height
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlayerChip(label: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = Color.Black.copy(alpha = 0.65f),
        contentColor = Color.White,
    ) {
        Text(
            label,
            fontSize = 12.sp,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
        )
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun WebPlayer(url: String) {
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            WebView(ctx).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.mediaPlaybackRequiresUserGesture = false
                webViewClient = WebViewClient()
                loadUrl(url)
            }
        },
    )
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private fun formatDuration(s: Long): String {
    if (s <= 0) return "live"
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

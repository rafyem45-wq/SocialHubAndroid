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
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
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
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.StreamingService
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.VideoStream
import java.util.Locale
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
    val uploaderUrl: String? = null,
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

    internal fun ensureInit() {
        if (!ready) {
            NewPipe.init(DownloaderImpl())
            ready = true
        }
    }

    suspend fun search(
        query: String,
        service: StreamingService = ServiceList.YouTube,
        contentFilter: String? = null,
    ): List<YtItem> = searchAll(query, service, contentFilter).videos

    suspend fun resolve(
        url: String,
        service: StreamingService = ServiceList.YouTube,
    ): YtStream = withContext(Dispatchers.IO) {
        ensureInit()
        val info = StreamInfo.getInfo(service, url)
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

class ChannelPageState(
    val url: String,
    initialChannel: YtChannel? = null,
) {
    var channel by mutableStateOf(initialChannel)
    var videos by mutableStateOf<List<YtItem>>(emptyList())
    var nextPage by mutableStateOf<Page?>(null)
    var loading by mutableStateOf(true)
    var loadingMore by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var loaded by mutableStateOf(false)
}

class PlayerPageState(val item: YtItem) {
    var stream by mutableStateOf<YtStream?>(null)
    var playError by mutableStateOf<String?>(null)
    var useWeb by mutableStateOf(false)
}

sealed interface YtRoute {
    data class Channel(val page: ChannelPageState) : YtRoute
    data class Player(val page: PlayerPageState) : YtRoute
}

class YtState(
    val service: StreamingService = ServiceList.YouTube,
    val serviceKey: String = "youtube",
) {
    var tab by mutableIntStateOf(0)
    var query by mutableStateOf("")
    var results by mutableStateOf<List<YtItem>>(emptyList())
    var channelResults by mutableStateOf<List<YtChannel>>(emptyList())
    var subs by mutableStateOf<List<YtChannel>>(emptyList())
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    val stack = mutableStateListOf<YtRoute>()
    var fullscreen by mutableStateOf(false)
}

private fun serviceDisplayName(serviceKey: String): String = when (serviceKey) {
    "youtube" -> "YouTube"
    "ytmusic" -> "YouTube Music"
    "peertube" -> "PeerTube"
    "soundcloud" -> "SoundCloud"
    "bandcamp" -> "Bandcamp"
    else -> "videos"
}

@Composable
fun YouTubeScreen(state: YtState) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        state.subs = YtSubs.list(context, state.serviceKey)
    }

    fun runSearch() {
        val q = state.query.trim()
        if (q.isEmpty()) return
        scope.launch {
            state.loading = true
            state.error = null
            try {
                val musicFilter = if (state.serviceKey == "ytmusic") {
                    YoutubeSearchQueryHandlerFactory.MUSIC_SONGS
                } else {
                    null
                }
                val res = Yt.searchAll(q, state.service, musicFilter)
                state.results = res.videos
                state.channelResults = res.channels
                if (state.results.isEmpty() && state.channelResults.isEmpty()) {
                    state.error = "No results"
                }
            } catch (e: Exception) {
                state.error = e.message ?: e.javaClass.simpleName
            } finally {
                state.loading = false
            }
        }
    }

    fun loadPlayer(player: PlayerPageState) {
        player.playError = null
        scope.launch {
            try {
                player.stream = Yt.resolve(player.item.url, state.service)
            } catch (e: Exception) {
                player.playError = e.message ?: e.javaClass.simpleName
            }
        }
    }

    fun open(item: YtItem) {
        val player = PlayerPageState(item)
        state.stack.add(YtRoute.Player(player))
        loadPlayer(player)
    }

    fun openChannel(url: String, initial: YtChannel? = null) {
        state.stack.add(YtRoute.Channel(ChannelPageState(url, initial)))
    }

    fun pop() {
        if (state.stack.isNotEmpty()) {
            state.stack.removeAt(state.stack.lastIndex)
        }
    }

    BackHandler(enabled = state.fullscreen || state.stack.isNotEmpty()) {
        if (state.fullscreen) state.fullscreen = false else pop()
    }

    when (val top = state.stack.lastOrNull()) {
        null -> {
            Column(Modifier.fillMaxSize()) {
                TabRow(selectedTabIndex = state.tab) {
                    Tab(
                        selected = state.tab == 0,
                        onClick = { state.tab = 0 },
                        text = { Text("Search") },
                    )
                    Tab(
                        selected = state.tab == 1,
                        onClick = { state.tab = 1 },
                        text = { Text("Channels") },
                    )
                }
                if (state.tab == 0) {
                    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
                        OutlinedTextField(
                            value = state.query,
                            onValueChange = { state.query = it },
                            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                            label = { Text("Search ${serviceDisplayName(state.serviceKey)}") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { runSearch() }),
                        )
                        if (state.loading) {
                            LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                        }
                        state.error?.let {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    it,
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.weight(1f).padding(8.dp),
                                )
                                TextButton(onClick = { runSearch() }) { Text("Retry") }
                            }
                        }
                        LazyColumn(Modifier.fillMaxSize()) {
                            if (state.channelResults.isNotEmpty()) {
                                item(key = "channel_results") {
                                    LazyRow(
                                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        items(state.channelResults, key = { it.url }) { ch ->
                                            Column(
                                                modifier = Modifier
                                                    .width(72.dp)
                                                    .clickable { openChannel(ch.url, ch) }
                                                    .padding(vertical = 4.dp),
                                                horizontalAlignment = Alignment.CenterHorizontally,
                                            ) {
                                                AsyncImage(
                                                    model = ch.avatar,
                                                    contentDescription = ch.name,
                                                    modifier = Modifier
                                                        .size(52.dp)
                                                        .clip(CircleShape)
                                                        .background(MaterialTheme.colorScheme.surfaceVariant),
                                                    contentScale = ContentScale.Crop,
                                                )
                                                Spacer(Modifier.height(4.dp))
                                                Text(
                                                    ch.name,
                                                    fontSize = 12.sp,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            items(state.results) { item -> ResultRow(item) { open(item) } }
                        }
                    }
                } else {
                    if (state.subs.isEmpty()) {
                        Box(
                            modifier = Modifier.fillMaxSize().padding(24.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                "Search for a channel and subscribe to it",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    } else {
                        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
                            items(state.subs, key = { it.url }) { ch ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { openChannel(ch.url, ch) }
                                        .padding(vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    AsyncImage(
                                        model = ch.avatar,
                                        contentDescription = ch.name,
                                        modifier = Modifier
                                            .size(48.dp)
                                            .clip(CircleShape)
                                            .background(MaterialTheme.colorScheme.surfaceVariant),
                                        contentScale = ContentScale.Crop,
                                    )
                                    Spacer(Modifier.width(12.dp))
                                    Text(
                                        ch.name,
                                        style = MaterialTheme.typography.bodyLarge,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        is YtRoute.Channel -> {
            key(top.page) {
                ChannelPage(
                    state = state,
                    page = top.page,
                    onOpenVideo = { open(it) },
                )
            }
        }
        is YtRoute.Player -> {
            key(top.page) {
                PlayerPane(
                    state = state,
                    playerState = top.page,
                    onBack = { pop() },
                    onRetry = { loadPlayer(top.page) },
                    onOpenChannel = { url, name ->
                        openChannel(url, YtChannel(url = url, name = name, avatar = null, subscribers = -1L))
                    },
                )
            }
        }
    }
}

@Composable
private fun ChannelPage(
    state: YtState,
    page: ChannelPageState,
    onOpenVideo: (YtItem) -> Unit,
) {
    val context = LocalContext.current
    val listState = rememberLazyListState()

    LaunchedEffect(page) {
        if (page.loaded) return@LaunchedEffect
        page.loading = true
        page.error = null
        try {
            val header = Yt.channelHeader(page.url, state.service)
            page.channel = header
            val first = Yt.channelVideos(header.url, null, state.service)
            page.videos = first.items
            page.nextPage = first.next
            page.loaded = true
        } catch (e: Exception) {
            page.error = e.message ?: e.javaClass.simpleName
        } finally {
            page.loading = false
        }
    }

    val shouldLoadMore by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            info.totalItemsCount > 0 && lastVisible >= info.totalItemsCount - 3
        }
    }

    LaunchedEffect(shouldLoadMore, page.nextPage, page.loading, page.loadingMore) {
        val next = page.nextPage
        if (shouldLoadMore && next != null && !page.loading && !page.loadingMore) {
            page.loadingMore = true
            try {
                val targetUrl = page.channel?.url ?: page.url
                val more = Yt.channelVideos(targetUrl, next, state.service)
                val seen = page.videos.mapTo(HashSet()) { it.url }
                page.videos = page.videos + more.items.filter { it.url !in seen }
                page.nextPage = more.next
            } catch (e: Exception) {
                page.error = e.message ?: e.javaClass.simpleName
            } finally {
                page.loadingMore = false
            }
        }
    }

    val ch = page.channel
    val subUrl = ch?.url ?: page.url
    val subscribed = state.subs.any { it.url == subUrl }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp),
    ) {
        item(key = "header") {
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AsyncImage(
                    model = ch?.avatar,
                    contentDescription = ch?.name,
                    modifier = Modifier
                        .size(64.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                    contentScale = ContentScale.Crop,
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        ch?.name ?: "",
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val subsText = ch?.subscribers?.let { formatSubscribers(it) }.orEmpty()
                    if (subsText.isNotEmpty()) {
                        Text(
                            subsText,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
                if (subscribed) {
                    OutlinedButton(
                        onClick = {
                            YtSubs.remove(context, subUrl, state.serviceKey)
                            state.subs = YtSubs.list(context, state.serviceKey)
                        },
                    ) { Text("Unsubscribe") }
                } else {
                    Button(
                        enabled = ch != null,
                        onClick = {
                            if (ch != null) {
                                YtSubs.add(context, ch, state.serviceKey)
                                state.subs = YtSubs.list(context, state.serviceKey)
                            }
                        },
                    ) { Text("Subscribe") }
                }
            }
            if (page.loading) {
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(bottom = 8.dp))
            }
            page.error?.let {
                Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(vertical = 8.dp))
            }
        }
        items(page.videos) { item -> ResultRow(item) { onOpenVideo(item) } }
        if (page.loadingMore) {
            item(key = "loading_more") {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp))
                }
            }
        }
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
private fun PlayerPane(
    state: YtState,
    playerState: PlayerPageState,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onOpenChannel: (String, String) -> Unit,
) {
    val item = playerState.item
    if (playerState.useWeb) {
        Column(Modifier.fillMaxSize()) {
            TextButton(onClick = { playerState.useWeb = false }) { Text("Close web player") }
            WebPlayer(item.url.replace("www.youtube.com", "m.youtube.com"))
        }
        return
    }

    val stream = playerState.stream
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
                    service = state.service,
                    poster = item.thumb,
                    fullscreen = fullscreen,
                    onFullscreen = { state.fullscreen = it },
                ) { playerState.playError = it }
                stream == null && playerState.playError == null -> CircularProgressIndicator()
                else -> Text("No playable stream found", color = Color.White)
            }
        }
        if (!fullscreen) {
            Column(Modifier.padding(12.dp)) {
                Text(item.title, style = MaterialTheme.typography.titleMedium)
                val uploaderUrl = item.uploaderUrl?.takeIf { it.isNotBlank() }
                Text(
                    text = item.uploader,
                    color = if (uploaderUrl != null) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .padding(top = 4.dp)
                        .then(
                            if (uploaderUrl != null) {
                                Modifier.clickable { onOpenChannel(uploaderUrl, item.uploader) }
                            } else {
                                Modifier
                            },
                        ),
                )
                playerState.playError?.let {
                    Text(
                        "Playback problem: $it",
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
                Row(Modifier.padding(top = 8.dp)) {
                    if (playerState.playError != null) {
                        TextButton(onClick = onRetry) { Text("Retry") }
                    }
                    TextButton(onClick = onBack) { Text("Back") }
                    TextButton(onClick = { playerState.useWeb = true }) { Text("Open in web player") }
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
    service: StreamingService,
    poster: String?,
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
                            val fresh = Yt.resolve(videoUrl, service)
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
    val hasVideo = activeStream.videoUrl != null ||
        activeStream.hlsUrl != null ||
        activeStream.qualities.isNotEmpty()
    val qualityLabel = if (useTrackSelection) {
        selectedTrackLabel ?: activeVideoHeight?.let { "Auto (${it}p)" } ?: "Auto"
    } else {
        val pickedLabel = selectedStreamHeight?.let { h ->
            activeStream.qualities.firstOrNull { it.height == h }?.label ?: "${h}p"
        }
        pickedLabel ?: activeVideoHeight?.let { "Auto (${it}p)" } ?: "Auto"
    }

    Box(Modifier.fillMaxSize().clipToBounds()) {
        if (!hasVideo && poster != null) {
            AsyncImage(
                model = poster,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        }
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
                    setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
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
                pv.setBackgroundColor(
                    if (hasVideo) android.graphics.Color.BLACK else android.graphics.Color.TRANSPARENT,
                )
                pv.videoSurfaceView?.visibility = if (hasVideo) View.VISIBLE else View.INVISIBLE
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
                webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(
                        view: WebView,
                        request: WebResourceRequest,
                    ): WebResourceResponse? =
                        if (!request.isForMainFrame && AdBlock.shouldBlock(request.url.host)) AdBlock.blockedResponse() else null
                }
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

private fun formatSubscribers(n: Long): String = when {
    n < 0 -> ""
    n >= 1_000_000_000 -> "${"%.1f".format(Locale.US, n / 1_000_000_000.0).removeSuffix(".0")}B subscribers"
    n >= 1_000_000 -> "${"%.1f".format(Locale.US, n / 1_000_000.0).removeSuffix(".0")}M subscribers"
    n >= 1_000 -> "${"%.1f".format(Locale.US, n / 1_000.0).removeSuffix(".0")}K subscribers"
    n == 1L -> "1 subscriber"
    else -> "$n subscribers"
}

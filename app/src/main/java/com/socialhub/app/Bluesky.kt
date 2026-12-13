@file:OptIn(UnstableApi::class)

package com.socialhub.app

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.time.Duration
import java.time.Instant
import java.util.Locale

// ---------------------------------------------------------------- Model

data class BskyAuthor(
    val did: String,
    val handle: String,
    val displayName: String,
    val avatar: String?,
)

data class BskyProfile(
    val did: String,
    val handle: String,
    val displayName: String,
    val description: String = "",
    val avatar: String? = null,
    val followersCount: Int = -1,
    val followsCount: Int = -1,
    val postsCount: Int = -1,
)

data class BskyFollow(
    val did: String,
    val handle: String,
    val displayName: String,
    val avatar: String?,
)

data class BskyImage(
    val thumb: String,
    val fullsize: String,
    val alt: String = "",
)

data class BskyExternal(
    val title: String,
    val uri: String,
    val thumb: String?,
    val description: String = "",
)

data class BskyVideo(
    val playlist: String,
    val thumbnail: String?,
)

data class BskyPost(
    val uri: String,
    val cid: String,
    val author: BskyAuthor,
    val text: String,
    val createdAt: String,
    val likeCount: Int,
    val repostCount: Int,
    val replyCount: Int,
    val images: List<BskyImage>,
    val external: BskyExternal?,
    val video: BskyVideo?,
)

data class BskyFeedPage(
    val posts: List<BskyPost>,
    val cursor: String?,
)

data class BskyThread(
    val post: BskyPost,
    val replies: List<BskyPost>,
)

private fun BskyProfile.toFollow(): BskyFollow = BskyFollow(
    did = did,
    handle = handle,
    displayName = displayName,
    avatar = avatar,
)

private fun JSONObject.toAuthor(): BskyAuthor {
    val handle = optString("handle", "")
    return BskyAuthor(
        did = optString("did", ""),
        handle = handle,
        displayName = optString("displayName", "").ifBlank { handle },
        avatar = optString("avatar", "").takeIf { it.isNotEmpty() },
    )
}

private fun JSONObject.toProfile(): BskyProfile {
    val handle = optString("handle", "")
    return BskyProfile(
        did = optString("did", ""),
        handle = handle,
        displayName = optString("displayName", "").ifBlank { handle },
        description = optString("description", ""),
        avatar = optString("avatar", "").takeIf { it.isNotEmpty() },
        followersCount = optInt("followersCount", -1),
        followsCount = optInt("followsCount", -1),
        postsCount = optInt("postsCount", -1),
    )
}

private fun JSONObject.toPost(): BskyPost {
    val record = optJSONObject("record")
    val author = optJSONObject("author")?.toAuthor()
        ?: BskyAuthor("", "", "", null)

    var images = emptyList<BskyImage>()
    var external: BskyExternal? = null
    var video: BskyVideo? = null

    var embed = optJSONObject("embed")
    if (embed != null && embed.optString("\$type") == "app.bsky.embed.recordWithMedia#view") {
        embed = embed.optJSONObject("media")
    }
    if (embed != null) {
        when (embed.optString("\$type")) {
            "app.bsky.embed.images#view" -> {
                val arr = embed.optJSONArray("images")
                if (arr != null) {
                    images = (0 until arr.length()).mapNotNull { i ->
                        val o = arr.optJSONObject(i) ?: return@mapNotNull null
                        val thumb = o.optString("thumb", "")
                        val full = o.optString("fullsize", "").ifBlank { thumb }
                        if (thumb.isEmpty() && full.isEmpty()) {
                            null
                        } else {
                            BskyImage(
                                thumb = thumb.ifEmpty { full },
                                fullsize = full,
                                alt = o.optString("alt", ""),
                            )
                        }
                    }
                }
            }
            "app.bsky.embed.external#view" -> {
                embed.optJSONObject("external")?.let { ext ->
                    external = BskyExternal(
                        title = ext.optString("title", ""),
                        uri = ext.optString("uri", ""),
                        thumb = ext.optString("thumb", "").takeIf { it.isNotEmpty() },
                        description = ext.optString("description", ""),
                    )
                }
            }
            "app.bsky.embed.video#view" -> {
                val playlist = embed.optString("playlist", "")
                if (playlist.isNotEmpty()) {
                    video = BskyVideo(
                        playlist = playlist,
                        thumbnail = embed.optString("thumbnail", "").takeIf { it.isNotEmpty() },
                    )
                }
            }
        }
    }

    return BskyPost(
        uri = optString("uri", ""),
        cid = optString("cid", ""),
        author = author,
        text = record?.optString("text", "").orEmpty(),
        createdAt = record?.optString("createdAt", "").orEmpty(),
        likeCount = optInt("likeCount", 0),
        repostCount = optInt("repostCount", 0),
        replyCount = optInt("replyCount", 0),
        images = images,
        external = external,
        video = video,
    )
}

private fun collectReplies(node: JSONObject, into: MutableList<BskyPost>) {
    val arr = node.optJSONArray("replies") ?: return
    for (i in 0 until arr.length()) {
        val reply = arr.optJSONObject(i) ?: continue
        reply.optJSONObject("post")?.let { into.add(it.toPost()) }
        collectReplies(reply, into)
    }
}

// ---------------------------------------------------------------- API

object BskyApi {
    private const val BASE = "https://public.api.bsky.app/xrpc/"
    private val client = OkHttpClient.Builder().build()

    private suspend fun get(path: String, vararg params: Pair<String, String>): JSONObject =
        withContext(Dispatchers.IO) {
            val builder = (BASE + path).toHttpUrl().newBuilder()
            params.forEach { builder.addQueryParameter(it.first, it.second) }
            val request = Request.Builder()
                .url(builder.build())
                .header("User-Agent", "SocialHub/1.0")
                .build()
            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw Exception("HTTP ${response.code}")
                }
                JSONObject(body)
            }
        }

    suspend fun getProfile(actor: String): BskyProfile =
        get("app.bsky.actor.getProfile", "actor" to actor).toProfile()

    suspend fun searchActors(query: String): List<BskyProfile> {
        if (query.isBlank()) return emptyList()
        val obj = get(
            "app.bsky.actor.searchActorsTypeahead",
            "q" to query,
            "limit" to "15",
        )
        val arr = obj.optJSONArray("actors") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.toProfile() }
    }

    suspend fun getAuthorFeed(actor: String, cursor: String? = null): BskyFeedPage {
        val params = mutableListOf<Pair<String, String>>("actor" to actor, "limit" to "30")
        if (cursor != null) params.add("cursor" to cursor)
        val obj = get("app.bsky.feed.getAuthorFeed", *params.toTypedArray())
        val arr = obj.optJSONArray("feed") ?: JSONArray()
        val posts = (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.optJSONObject("post")?.toPost()
        }
        return BskyFeedPage(
            posts = posts,
            cursor = obj.optString("cursor", "").takeIf { it.isNotEmpty() },
        )
    }

    suspend fun getPostThread(uri: String): BskyThread {
        val obj = get(
            "app.bsky.feed.getPostThread",
            "uri" to uri,
            "depth" to "6",
        )
        val thread = obj.optJSONObject("thread") ?: throw Exception("Post not available")
        val post = thread.optJSONObject("post")?.toPost()
            ?: throw Exception("Post not available")
        val replies = mutableListOf<BskyPost>()
        collectReplies(thread, replies)
        return BskyThread(post = post, replies = replies)
    }
}

// ---------------------------------------------------------------- Storage

object BskyFollows {
    private const val PREFS = "socialhub"
    private const val KEY = "bsky_follows"

    fun list(context: Context): List<BskyFollow> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val did = o.optString("did", "")
                if (did.isEmpty()) return@mapNotNull null
                BskyFollow(
                    did = did,
                    handle = o.optString("handle", ""),
                    displayName = o.optString("displayName", "").ifBlank { o.optString("handle", "") },
                    avatar = o.optString("avatar", "").takeIf { it.isNotEmpty() },
                )
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun add(context: Context, follow: BskyFollow) {
        val updated = list(context).filterNot { it.did == follow.did } + follow
        save(context, updated)
    }

    fun remove(context: Context, did: String) {
        save(context, list(context).filterNot { it.did == did })
    }

    private fun save(context: Context, follows: List<BskyFollow>) {
        val arr = JSONArray()
        follows.forEach { f ->
            arr.put(
                JSONObject()
                    .put("did", f.did)
                    .put("handle", f.handle)
                    .put("displayName", f.displayName)
                    .put("avatar", f.avatar ?: JSONObject.NULL),
            )
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY, arr.toString())
            .apply()
    }
}

// ---------------------------------------------------------------- UI state

class BskyProfileState(val actor: String) {
    var profile by mutableStateOf<BskyProfile?>(null)
    var posts by mutableStateOf<List<BskyPost>>(emptyList())
    var cursor by mutableStateOf<String?>(null)
    var loading by mutableStateOf(true)
    var loadingMore by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var loaded by mutableStateOf(false)
}

class BskyThreadState(val uri: String) {
    var thread by mutableStateOf<BskyThread?>(null)
    var loading by mutableStateOf(true)
    var error by mutableStateOf<String?>(null)
}

sealed interface BskyRoute {
    data class Profile(val page: BskyProfileState) : BskyRoute
    data class Thread(val page: BskyThreadState) : BskyRoute
}

class BskyState {
    var tab by mutableIntStateOf(0)
    var query by mutableStateOf("")
    var searchResults by mutableStateOf<List<BskyProfile>>(emptyList())
    var searchLoading by mutableStateOf(false)
    var searchError by mutableStateOf<String?>(null)
    var follows by mutableStateOf<List<BskyFollow>>(emptyList())
    var homePosts by mutableStateOf<List<BskyPost>>(emptyList())
    var homeLoading by mutableStateOf(false)
    var homeError by mutableStateOf<String?>(null)
    var homeLoaded by mutableStateOf(false)
    val stack = mutableStateListOf<BskyRoute>()
}

// ---------------------------------------------------------------- Screen

@Composable
fun BlueskyScreen(state: BskyState) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    fun loadHome() {
        if (state.homeLoading) return
        val follows = state.follows.take(25)
        if (follows.isEmpty()) {
            state.homePosts = emptyList()
            state.homeError = null
            state.homeLoaded = true
            return
        }
        scope.launch {
            state.homeLoading = true
            state.homeError = null
            try {
                val collected = mutableListOf<BskyPost>()
                follows.chunked(4).forEach { chunk ->
                    coroutineScope {
                        val results = chunk.map { follow ->
                            async {
                                try {
                                    BskyApi.getAuthorFeed(follow.did).posts
                                } catch (e: Exception) {
                                    emptyList()
                                }
                            }
                        }.awaitAll()
                        results.forEach { collected.addAll(it) }
                    }
                }
                state.homePosts = collected
                    .distinctBy { it.uri }
                    .sortedByDescending { it.createdAt }
            } catch (e: Exception) {
                state.homeError = e.message ?: e.javaClass.simpleName
            } finally {
                state.homeLoading = false
                state.homeLoaded = true
            }
        }
    }

    fun refreshFollows() {
        state.follows = BskyFollows.list(context)
    }

    fun pop() {
        if (state.stack.isNotEmpty()) state.stack.removeAt(state.stack.lastIndex)
    }

    fun openProfile(actor: String) {
        state.stack.add(BskyRoute.Profile(BskyProfileState(actor)))
    }

    fun openThread(uri: String) {
        state.stack.add(BskyRoute.Thread(BskyThreadState(uri)))
    }

    LaunchedEffect(Unit) {
        refreshFollows()
        if (!state.homeLoaded) loadHome()
    }

    LaunchedEffect(state.query) {
        val q = state.query.trim()
        if (q.isEmpty()) {
            state.searchResults = emptyList()
            state.searchError = null
            state.searchLoading = false
            return@LaunchedEffect
        }
        delay(350)
        state.searchLoading = true
        state.searchError = null
        try {
            state.searchResults = BskyApi.searchActors(q)
            if (state.searchResults.isEmpty()) state.searchError = "No accounts found"
        } catch (e: Exception) {
            state.searchError = e.message ?: e.javaClass.simpleName
        } finally {
            state.searchLoading = false
        }
    }

    BackHandler(enabled = state.stack.isNotEmpty()) { pop() }

    when (val top = state.stack.lastOrNull()) {
        null -> Column(Modifier.fillMaxSize()) {
            TabRow(selectedTabIndex = state.tab) {
                Tab(
                    selected = state.tab == 0,
                    onClick = { state.tab = 0 },
                    text = { Text("Home") },
                )
                Tab(
                    selected = state.tab == 1,
                    onClick = { state.tab = 1 },
                    text = { Text("Following") },
                )
            }
            OutlinedTextField(
                value = state.query,
                onValueChange = { state.query = it },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                label = { Text("Search accounts") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            )
            if (state.query.isNotBlank()) {
                SearchResults(
                    state = state,
                    onToggleFollow = { profile, follow ->
                        if (follow) {
                            BskyFollows.add(context, profile.toFollow())
                        } else {
                            BskyFollows.remove(context, profile.did)
                        }
                        refreshFollows()
                        loadHome()
                    },
                )
            } else if (state.tab == 0) {
                HomeTab(state = state, onRefresh = { loadHome() }, onOpenThread = { openThread(it) })
            } else {
                FollowingTab(state = state, onOpenProfile = { openProfile(it) })
            }
        }
        is BskyRoute.Profile -> key(top.page) {
            BskyProfileScreen(
                state = state,
                page = top.page,
                onOpenThread = { openThread(it) },
                onFollowsChanged = { refreshFollows() },
            )
        }
        is BskyRoute.Thread -> key(top.page) {
            BskyThreadScreen(
                page = top.page,
                onOpenThread = { openThread(it) },
            )
        }
    }
}

@Composable
private fun SearchResults(
    state: BskyState,
    onToggleFollow: (BskyProfile, Boolean) -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        if (state.searchLoading) {
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(bottom = 4.dp))
        }
        state.searchError?.let {
            Text(
                it,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
            items(state.searchResults, key = { it.did }) { profile ->
                val following = state.follows.any { it.did == profile.did }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AsyncImage(
                        model = profile.avatar,
                        contentDescription = profile.displayName,
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                        contentScale = ContentScale.Crop,
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            profile.displayName,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Text(
                            "@${profile.handle}",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    if (following) {
                        OutlinedButton(onClick = { onToggleFollow(profile, false) }) {
                            Text("Unfollow")
                        }
                    } else {
                        Button(onClick = { onToggleFollow(profile, true) }) {
                            Text("Follow")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeTab(
    state: BskyState,
    onRefresh: () -> Unit,
    onOpenThread: (String) -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Home", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = onRefresh, enabled = !state.homeLoading) { Text("Refresh") }
        }
        if (state.homeLoading) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        state.homeError?.let { message ->
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    message,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.weight(1f).padding(vertical = 8.dp),
                )
                TextButton(onClick = onRefresh) { Text("Retry") }
            }
        }
        val showEmpty = state.homePosts.isEmpty() && !state.homeLoading && state.homeError == null
        if (showEmpty) {
            Box(
                modifier = Modifier.fillMaxSize().padding(24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "Follow accounts and their latest posts will appear here",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
                items(state.homePosts, key = { it.uri }) { post ->
                    BskyPostCard(post = post, onOpenThread = { onOpenThread(post.uri) })
                    HorizontalDivider()
                }
            }
        }
    }
}

@Composable
private fun FollowingTab(
    state: BskyState,
    onOpenProfile: (String) -> Unit,
) {
    if (state.follows.isEmpty()) {
        Box(
            modifier = Modifier.fillMaxSize().padding(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "Search for accounts and follow them to see their posts here",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        items(state.follows, key = { it.did }) { follow ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onOpenProfile(follow.did) }
                    .padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AsyncImage(
                    model = follow.avatar,
                    contentDescription = follow.displayName,
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                    contentScale = ContentScale.Crop,
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        follow.displayName,
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "@${follow.handle}",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun BskyProfileScreen(
    state: BskyState,
    page: BskyProfileState,
    onOpenThread: (String) -> Unit,
    onFollowsChanged: () -> Unit,
) {
    val context = LocalContext.current
    val listState = rememberLazyListState()
    var attempt by remember(page) { mutableIntStateOf(0) }

    LaunchedEffect(page, attempt) {
        if (page.loaded) return@LaunchedEffect
        page.loading = true
        page.error = null
        try {
            val profile = BskyApi.getProfile(page.actor)
            page.profile = profile
            val feed = BskyApi.getAuthorFeed(profile.did)
            page.posts = feed.posts
            page.cursor = feed.cursor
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

    LaunchedEffect(shouldLoadMore, page.cursor, page.loading, page.loadingMore, attempt) {
        val cursor = page.cursor
        if (shouldLoadMore && cursor != null && !page.loading && !page.loadingMore) {
            page.loadingMore = true
            try {
                val more = BskyApi.getAuthorFeed(page.profile?.did ?: page.actor, cursor)
                val seen = page.posts.mapTo(HashSet()) { it.uri }
                page.posts = page.posts + more.posts.filter { it.uri !in seen }
                page.cursor = more.cursor
            } catch (e: Exception) {
                page.error = e.message ?: e.javaClass.simpleName
            } finally {
                page.loadingMore = false
            }
        }
    }

    val profile = page.profile
    val following = state.follows.any { it.did == (profile?.did ?: page.actor) }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp),
    ) {
        item(key = "header") {
            Column(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    AsyncImage(
                        model = profile?.avatar,
                        contentDescription = profile?.displayName,
                        modifier = Modifier
                            .size(68.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                        contentScale = ContentScale.Crop,
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            profile?.displayName ?: "",
                            style = MaterialTheme.typography.titleLarge,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "@${profile?.handle ?: ""}",
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    if (following) {
                        OutlinedButton(
                            onClick = {
                                BskyFollows.remove(context, profile?.did ?: page.actor)
                                onFollowsChanged()
                            },
                        ) { Text("Unfollow") }
                    } else {
                        Button(
                            enabled = profile != null,
                            onClick = {
                                if (profile != null) {
                                    BskyFollows.add(context, profile.toFollow())
                                    onFollowsChanged()
                                }
                            },
                        ) { Text("Follow") }
                    }
                }
                profile?.description?.takeIf { it.isNotBlank() }?.let {
                    Text(
                        it,
                        modifier = Modifier.padding(top = 8.dp),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                if (profile != null) {
                    Text(
                        "${bskyCount(profile.followersCount)} followers \u00B7 " +
                            "${bskyCount(profile.followsCount)} following \u00B7 " +
                            "${bskyCount(profile.postsCount)} posts",
                        modifier = Modifier.padding(top = 6.dp),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (page.loading) {
                    LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                }
                page.error?.let { message ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            message,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.weight(1f).padding(vertical = 6.dp),
                        )
                        TextButton(onClick = { attempt++ }) { Text("Retry") }
                    }
                }
            }
        }
        items(page.posts, key = { it.uri }) { post ->
            BskyPostCard(post = post, onOpenThread = { onOpenThread(post.uri) })
            HorizontalDivider()
        }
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
private fun BskyThreadScreen(
    page: BskyThreadState,
    onOpenThread: (String) -> Unit,
) {
    var attempt by remember(page) { mutableIntStateOf(0) }

    LaunchedEffect(page, attempt) {
        page.loading = true
        page.error = null
        try {
            page.thread = BskyApi.getPostThread(page.uri)
        } catch (e: Exception) {
            page.error = e.message ?: e.javaClass.simpleName
        } finally {
            page.loading = false
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        if (page.loading) {
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp))
        }
        page.error?.let { message ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    message,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.weight(1f).padding(vertical = 8.dp),
                )
                TextButton(onClick = { attempt++ }) { Text("Retry") }
            }
        }
        page.thread?.let { thread ->
            LazyColumn(Modifier.fillMaxSize()) {
                item(key = "root") {
                    BskyPostCard(post = thread.post, onOpenThread = {})
                    HorizontalDivider(Modifier.padding(vertical = 4.dp))
                }
                items(thread.replies, key = { it.uri }) { reply ->
                    BskyPostCard(post = reply, onOpenThread = { onOpenThread(reply.uri) })
                    HorizontalDivider()
                }
            }
        }
    }
}

@Composable
private fun BskyPostCard(
    post: BskyPost,
    onOpenThread: () -> Unit,
) {
    var fullImage by remember(post.uri) { mutableStateOf<String?>(null) }
    var showVideo by remember(post.uri) { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpenThread)
            .padding(vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AsyncImage(
                model = post.author.avatar,
                contentDescription = post.author.displayName,
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentScale = ContentScale.Crop,
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    post.author.displayName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "@${post.author.handle}",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
                relativeTime(post.createdAt),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (post.text.isNotBlank()) {
            Text(
                post.text,
                modifier = Modifier.padding(top = 8.dp),
                style = MaterialTheme.typography.bodyMedium,
            )
        }

        if (post.images.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            if (post.images.size == 1) {
                val img = post.images.first()
                AsyncImage(
                    model = img.thumb,
                    contentDescription = img.alt,
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 9f)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { fullImage = img.fullsize },
                    contentScale = ContentScale.Crop,
                )
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    post.images.take(4).forEach { img ->
                        AsyncImage(
                            model = img.thumb,
                            contentDescription = img.alt,
                            modifier = Modifier
                                .weight(1f)
                                .aspectRatio(1f)
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { fullImage = img.fullsize },
                            contentScale = ContentScale.Crop,
                        )
                    }
                }
            }
        }

        post.external?.let { ext ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                    .padding(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (ext.thumb != null) {
                    AsyncImage(
                        model = ext.thumb,
                        contentDescription = null,
                        modifier = Modifier.size(64.dp).clip(RoundedCornerShape(6.dp)),
                        contentScale = ContentScale.Crop,
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        ext.title,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        ext.uri,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        post.video?.let { video ->
            Spacer(Modifier.height(8.dp))
            if (video.thumbnail != null) {
                AsyncImage(
                    model = video.thumbnail,
                    contentDescription = null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 9f)
                        .clip(RoundedCornerShape(8.dp)),
                    contentScale = ContentScale.Crop,
                )
            }
            OutlinedButton(
                onClick = { showVideo = true },
                modifier = Modifier.padding(top = 6.dp),
            ) { Text("Play video") }
        }

        Text(
            "${bskyCount(post.likeCount)} likes \u00B7 " +
                "${bskyCount(post.repostCount)} reposts \u00B7 " +
                "${bskyCount(post.replyCount)} replies",
            modifier = Modifier.padding(top = 8.dp),
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    fullImage?.let { url ->
        FullScreenImageDialog(url = url, onDismiss = { fullImage = null })
    }
    val video = post.video
    if (showVideo && video != null) {
        BskyVideoDialog(url = video.playlist, onDismiss = { showVideo = false })
    }
}

@Composable
private fun FullScreenImageDialog(url: String, onDismiss: () -> Unit) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .clickable(onClick = onDismiss),
            contentAlignment = Alignment.Center,
        ) {
            AsyncImage(
                model = url,
                contentDescription = null,
                modifier = Modifier.fillMaxSize().padding(8.dp),
                contentScale = ContentScale.Fit,
            )
        }
    }
}

@Composable
private fun BskyVideoDialog(url: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val exo = remember(url) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(url))
            prepare()
            playWhenReady = true
        }
    }
    DisposableEffect(exo) {
        onDispose { exo.release() }
    }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier.fillMaxSize().background(Color.Black),
            contentAlignment = Alignment.Center,
        ) {
            AndroidView(
                modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f),
                factory = { ctx -> PlayerView(ctx).apply { player = exo } },
                update = { it.player = exo },
            )
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.align(Alignment.TopEnd),
            ) { Text("Close") }
        }
    }
}

// ---------------------------------------------------------------- Helpers

private fun bskyCount(n: Int): String = when {
    n < 0 -> "0"
    n >= 1_000_000 -> "${"%.1f".format(Locale.US, n / 1_000_000.0).removeSuffix(".0")}M"
    n >= 1_000 -> "${"%.1f".format(Locale.US, n / 1_000.0).removeSuffix(".0")}K"
    else -> n.toString()
}

private fun relativeTime(iso: String): String {
    if (iso.isBlank()) return ""
    return try {
        val then = Instant.parse(iso)
        val seconds = Duration.between(then, Instant.now()).seconds.coerceAtLeast(0)
        when {
            seconds < 60 -> "${seconds}s"
            seconds < 3_600 -> "${seconds / 60}m"
            seconds < 86_400 -> "${seconds / 3_600}h"
            seconds < 604_800 -> "${seconds / 86_400}d"
            else -> "${seconds / 604_800}w"
        }
    } catch (e: Exception) {
        ""
    }
}

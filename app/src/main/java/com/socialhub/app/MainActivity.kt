package com.socialhub.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.StreamingService

// ---------------------------------------------------------------- Model

data class PlatformDef(
    val id: String,
    val name: String,
    val letter: String,
    val color: Color,
    val url: String,
    val loginUrl: String? = null,
)

data class Account(
    val id: Long,
    val platformId: String,
    val name: String,
    val url: String,
)

private val catalog = listOf(
    PlatformDef("reddit", "Reddit", "R", Color(0xFFFF4500), "https://www.reddit.com", "https://www.reddit.com/login"),
    PlatformDef("instagram", "Instagram", "I", Color(0xFFC13584), "https://www.instagram.com", "https://www.instagram.com/accounts/login/"),
    PlatformDef("discord", "Discord", "D", Color(0xFF5865F2), "https://discord.com/app", "https://discord.com/login"),
    PlatformDef("facebook", "Facebook", "F", Color(0xFF1877F2), "https://m.facebook.com", "https://m.facebook.com/login"),
    PlatformDef("telegram", "Telegram", "T", Color(0xFF229ED9), "https://web.telegram.org/k/"),
    PlatformDef("x", "X (Twitter)", "X", Color(0xFF333333), "https://x.com", "https://x.com/i/flow/login"),
    PlatformDef("tiktok", "TikTok", "K", Color(0xFFFE2C55), "https://www.tiktok.com", "https://www.tiktok.com/login"),
    PlatformDef("youtube", "YouTube (web)", "Y", Color(0xFFFF0000), "https://m.youtube.com"),
    PlatformDef("yt_native", "YouTube (native, beta)", "\u25B6", Color(0xFFCC0000), "native://youtube"),
    PlatformDef("np_ytmusic", "YouTube Music (native)", "M", Color(0xFF990000), "native://np_ytmusic"),
    PlatformDef("np_peertube", "PeerTube (native)", "P", Color(0xFFF1680D), "native://np_peertube"),
    PlatformDef("np_soundcloud", "SoundCloud (native)", "S", Color(0xFFFF5500), "native://np_soundcloud"),
    PlatformDef("np_bandcamp", "Bandcamp (native)", "B", Color(0xFF1DA0C3), "native://np_bandcamp"),
    PlatformDef("bsky_native", "Bluesky (native)", "B", Color(0xFF1185FE), "native://bsky"),
    PlatformDef("linkedin", "LinkedIn", "L", Color(0xFF0A66C2), "https://www.linkedin.com", "https://www.linkedin.com/login"),
    PlatformDef("pinterest", "Pinterest", "P", Color(0xFFE60023), "https://www.pinterest.com", "https://www.pinterest.com/login/"),
    PlatformDef("twitch", "Twitch", "W", Color(0xFF9146FF), "https://m.twitch.tv"),
    PlatformDef("custom", "Custom website", "+", Color(0xFF607D8B), "https://"),
)

private fun platformOf(id: String): PlatformDef =
    catalog.firstOrNull { it.id == id } ?: catalog.last()

private fun normalizeUrl(raw: String): String {
    val t = raw.trim()
    return if (t.startsWith("http://") || t.startsWith("https://")) t else "https://$t"
}

private fun profileName(acc: Account) = "acc_${acc.id}"

private fun nativeServiceKey(platformId: String): String = when (platformId) {
    "np_ytmusic" -> "ytmusic"
    "np_peertube" -> "peertube"
    "np_soundcloud" -> "soundcloud"
    "np_bandcamp" -> "bandcamp"
    else -> "youtube"
}

private fun nativeService(platformId: String): StreamingService = when (nativeServiceKey(platformId)) {
    "peertube" -> ServiceList.PeerTube
    "soundcloud" -> ServiceList.SoundCloud
    "bandcamp" -> ServiceList.Bandcamp
    else -> ServiceList.YouTube
}

// ---------------------------------------------------------------- Storage

class Store(context: Context) {
    private val prefs = context.getSharedPreferences("socialhub", Context.MODE_PRIVATE)

    fun load(): List<Account> {
        val raw = prefs.getString("accounts", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Account(o.getLong("id"), o.getString("platformId"), o.getString("name"), o.getString("url"))
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun save(accounts: List<Account>) {
        val arr = JSONArray()
        accounts.forEach {
            arr.put(
                JSONObject()
                    .put("id", it.id)
                    .put("platformId", it.platformId)
                    .put("name", it.name)
                    .put("url", it.url),
            )
        }
        prefs.edit().putString("accounts", arr.toString()).apply()
    }

    fun loadSettings(): AppSettings = AppSettings(
        theme = prefs.getString("theme", "system") ?: "system",
        showLabels = prefs.getBoolean("showLabels", true),
        compactBar = prefs.getBoolean("compactBar", false),
        blockScreenshots = prefs.getBoolean("blockScreenshots", false),
        barExpanded = prefs.getBoolean("barExpanded", true),
        adBlock = prefs.getBoolean("adBlock", true),
    )

    fun saveSettings(s: AppSettings) {
        prefs.edit()
            .putString("theme", s.theme)
            .putBoolean("showLabels", s.showLabels)
            .putBoolean("compactBar", s.compactBar)
            .putBoolean("blockScreenshots", s.blockScreenshots)
            .putBoolean("barExpanded", s.barExpanded)
            .putBoolean("adBlock", s.adBlock)
            .apply()
    }
}

data class AppSettings(
    val theme: String = "system",
    val showLabels: Boolean = true,
    val compactBar: Boolean = false,
    val blockScreenshots: Boolean = false,
    val barExpanded: Boolean = true,
    val adBlock: Boolean = true,
)

// ---------------------------------------------------------------- Activity

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { SocialHubApp() }
    }
}

@Composable
fun SocialHubApp() {
    val context = LocalContext.current
    val store = remember { Store(context) }
    var settings by remember { mutableStateOf(store.loadSettings()) }

    val systemDark = isSystemInDarkTheme()
    val scheme = when (settings.theme) {
        "light" -> lightColorScheme()
        "dark" -> darkColorScheme()
        "amoled" -> darkColorScheme(
            background = Color.Black,
            surface = Color.Black,
            surfaceTint = Color.Transparent,
        )
        else -> if (systemDark) darkColorScheme() else lightColorScheme()
    }

    // "Hide from screenshots and recent apps"
    LaunchedEffect(settings.blockScreenshots) {
        val window = (context as? ComponentActivity)?.window
        if (settings.blockScreenshots) window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    MaterialTheme(colorScheme = scheme) {
        AppContent(
            store = store,
            settings = settings,
            onSettings = {
                settings = it
                store.saveSettings(it)
            },
        )
    }
}

@SuppressLint("SetJavaScriptEnabled")
private fun createWebView(
    ctx: Context,
    acc: Account,
    multiProfile: Boolean,
    onHistory: (Boolean) -> Unit,
): WebView = WebView(ctx).apply {
    // The profile (= isolated cookies/storage for this account) must be set BEFORE any load.
    if (multiProfile) {
        try {
            val name = profileName(acc)
            ProfileStore.getInstance().getOrCreateProfile(name)
            WebViewCompat.setProfile(this, name)
        } catch (e: Exception) {
            // fall back to the shared default profile
        }
    }
    settings.javaScriptEnabled = true
    settings.domStorageEnabled = true
    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
    webViewClient = object : WebViewClient() {
        override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
            onHistory(view.canGoBack())
        }

        // Ignore links that try to open other apps (intent://, fb://, ...) instead of showing an error page.
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val scheme = request.url.scheme ?: return false
            return scheme != "http" && scheme != "https"
        }

        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
            if (!request.isForMainFrame && AdBlock.shouldBlock(request.url.host)) AdBlock.blockedResponse() else null
    }
    webChromeClient = WebChromeClient()
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AppContent(store: Store, settings: AppSettings, onSettings: (AppSettings) -> Unit) {
    val context = LocalContext.current
    val multiProfile = remember { WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) }
    @Suppress("DEPRECATION")
    val build = remember {
        try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionCode
        } catch (e: Exception) {
            0
        }
    }

    val accounts = remember { mutableStateListOf<Account>().apply { addAll(store.load()) } }
    var selectedId by remember { mutableLongStateOf(accounts.firstOrNull()?.id ?: -1L) }

    val webViews = remember { mutableMapOf<Long, WebView>() }
    val canGoBack = remember { mutableStateMapOf<Long, Boolean>() }
    val loaded = remember { mutableSetOf<Long>() }
    val ytStates = remember { mutableMapOf<Long, YtState>() }
    val bskyStates = remember { mutableMapOf<Long, BskyState>() }
    val ytFullscreen = ytStates.values.any { it.fullscreen }

    var showPicker by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf<PlatformDef?>(null) }
    var nameText by remember { mutableStateOf("") }
    var urlText by remember { mutableStateOf("") }
    var menuFor by remember { mutableStateOf<Account?>(null) }
    var renaming by remember { mutableStateOf<Account?>(null) }
    var renameText by remember { mutableStateOf("") }
    var showSettings by remember { mutableStateOf(false) }
    var showAbout by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { AdBlock.load(context) }
    LaunchedEffect(settings.adBlock) { AdBlock.enabled = settings.adBlock }

    fun removeAccount(acc: Account) {
        webViews.remove(acc.id)?.let { wv ->
            (wv.parent as? ViewGroup)?.removeView(wv)
            wv.destroy()
        }
        loaded.remove(acc.id)
        canGoBack.remove(acc.id)
        accounts.removeAll { it.id == acc.id }
        store.save(accounts.toList())
        if (multiProfile) {
            try {
                ProfileStore.getInstance().deleteProfile(profileName(acc))
            } catch (e: Exception) {
                // profile may still be in use until the WebView is garbage collected
            }
        }
        if (selectedId == acc.id) selectedId = accounts.firstOrNull()?.id ?: -1L
    }

    BackHandler(enabled = canGoBack[selectedId] == true) {
        webViews[selectedId]?.goBack()
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        bottomBar = {
            if (settings.barExpanded && !ytFullscreen) Surface(tonalElevation = 3.dp) {
                Column(modifier = Modifier.fillMaxWidth().navigationBarsPadding()) {
                    // Handle: tap to collapse / expand the bar
                    Box(
                        modifier = Modifier.fillMaxWidth().height(24.dp)
                            .clickable { onSettings(settings.copy(barExpanded = !settings.barExpanded)) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier.width(40.dp).height(4.dp).clip(CircleShape)
                                .background(MaterialTheme.colorScheme.outline),
                        )
                    }
                    run {
                        Row(
                            modifier = Modifier.fillMaxWidth()
                                .height(if (settings.showLabels) 80.dp else 56.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            LazyRow(modifier = Modifier.weight(1f)) {
                                items(accounts, key = { it.id }) { acc ->
                                    AccountItem(
                                        acc = acc,
                                        selected = acc.id == selectedId,
                                        showLabel = settings.showLabels,
                                        avatarSize = if (settings.compactBar) 32.dp else 40.dp,
                                        onClick = { selectedId = acc.id },
                                        onLongClick = { menuFor = acc },
                                    )
                                }
                            }
                            BarButton("+", "Add", settings.showLabels) { showPicker = true }
                            BarButton("\u2699", "Settings", settings.showLabels) { showSettings = true }
                        }
                    }
                }
            }
        },
    ) { inner ->
        Box(Modifier.padding(inner).fillMaxSize()) {
            if (accounts.isEmpty()) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text("Welcome to SocialHub", style = MaterialTheme.typography.headlineSmall)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "All your social accounts in one place.\nAdd your first account to get started.",
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(24.dp))
                    Button(onClick = { showPicker = true }) { Text("Add account") }
                }
            }
            accounts.forEach { acc ->
                key(acc.id) {
                    if (acc.platformId == "bsky_native") {
                        if (selectedId == acc.id) {
                            BlueskyScreen(
                                bskyStates.getOrPut(acc.id) { BskyState() },
                            )
                        }
                    } else if (acc.platformId == "yt_native" || acc.platformId.startsWith("np_")) {
                        if (selectedId == acc.id) {
                            YouTubeScreen(
                                ytStates.getOrPut(acc.id) {
                                    YtState(
                                        service = nativeService(acc.platformId),
                                        serviceKey = nativeServiceKey(acc.platformId),
                                    )
                                },
                            )
                        }
                    } else AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            webViews.getOrPut(acc.id) {
                                createWebView(ctx, acc, multiProfile) { canGoBack[acc.id] = it }
                            }
                        },
                        update = { view ->
                            val visible = selectedId == acc.id
                            view.visibility = if (visible) View.VISIBLE else View.GONE
                            if (visible) view.onResume() else view.onPause()
                            // Load each account only the first time it is opened (saves data).
                            if (visible && loaded.add(acc.id)) view.loadUrl(acc.url)
                        },
                    )
                }
            }
            if (!settings.barExpanded && !ytFullscreen) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 6.dp)
                        .size(width = 64.dp, height = 28.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.85f))
                        .clickable { onSettings(settings.copy(barExpanded = true)) },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier.width(32.dp).height(4.dp).clip(CircleShape)
                            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)),
                    )
                }
            }
        }
    }

    // ---- Step 1: choose a platform
    if (showPicker) {
        AlertDialog(
            onDismissRequest = { showPicker = false },
            title = { Text("Add account") },
            text = {
                Column {
                    if (!multiProfile) {
                        Text(
                            "Note: this device's WebView does not support separate sessions, so accounts of the same platform will share their login.",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.error,
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                    LazyColumn(modifier = Modifier.heightIn(max = 400.dp)) {
                        items(catalog) { p ->
                            Row(
                                modifier = Modifier.fillMaxWidth().clickable {
                                    picked = p
                                    nameText = if (p.id == "custom") "" else p.name
                                    urlText = p.url
                                    showPicker = false
                                }.padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Avatar(p.color, p.letter, 36.dp)
                                Spacer(Modifier.width(14.dp))
                                Text(p.name, style = MaterialTheme.typography.bodyLarge)
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { showPicker = false }) { Text("Cancel") } },
        )
    }

    // ---- Step 2: name it
    picked?.let { p ->
        AlertDialog(
            onDismissRequest = { picked = null },
            title = { Text(p.name) },
            text = {
                Column {
                    OutlinedTextField(
                        value = nameText,
                        onValueChange = { nameText = it },
                        label = { Text("Account name") },
                        singleLine = true,
                    )
                    if (p.id == "custom") {
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = urlText,
                            onValueChange = { urlText = it },
                            label = { Text("Website address") },
                            singleLine = true,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val url = if (p.id == "custom") normalizeUrl(urlText) else p.url
                    val acc = Account(
                        id = System.currentTimeMillis(),
                        platformId = p.id,
                        name = nameText.trim().ifBlank { p.name },
                        url = url,
                    )
                    accounts.add(acc)
                    store.save(accounts.toList())
                    selectedId = acc.id
                    picked = null
                }) { Text("Add") }
            },
            dismissButton = { TextButton(onClick = { picked = null }) { Text("Cancel") } },
        )
    }

    // ---- Settings
    if (showSettings) {
        AlertDialog(
            onDismissRequest = { showSettings = false },
            title = { Text("Settings") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("Theme", style = MaterialTheme.typography.titleSmall)
                    listOf(
                        "system" to "Follow system",
                        "light" to "Light",
                        "dark" to "Dark",
                        "amoled" to "Pure black (AMOLED)",
                    ).forEach { (key, label) ->
                        Row(
                            modifier = Modifier.fillMaxWidth()
                                .clickable { onSettings(settings.copy(theme = key)) },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = settings.theme == key,
                                onClick = { onSettings(settings.copy(theme = key)) },
                            )
                            Text(label)
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    SettingSwitch("Show account names", settings.showLabels) {
                        onSettings(settings.copy(showLabels = it))
                    }
                    SettingSwitch("Compact bar", settings.compactBar) {
                        onSettings(settings.copy(compactBar = it))
                    }
                    SettingSwitch("Block ads and trackers", settings.adBlock) { onSettings(settings.copy(adBlock = it)) }
                    Text("Blocked so far: ${AdBlock.blocked.get()} requests", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    SettingSwitch("Hide content from screenshots and recent apps", settings.blockScreenshots) {
                        onSettings(settings.copy(blockScreenshots = it))
                    }
                    TextButton(onClick = {
                        showSettings = false
                        showAbout = true
                    }) { Text("About & privacy") }
                }
            },
            confirmButton = { TextButton(onClick = { showSettings = false }) { Text("Done") } },
        )
    }

    // ---- About & privacy
    if (showAbout) {
        AlertDialog(
            onDismissRequest = { showAbout = false },
            title = { Text("About & privacy") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        "Build $build\n\n" +
                        "SocialHub is open source. Every build is compiled by GitHub from the public code.\n\n" +
                            "\u2022 The only permission it asks for is Internet.\n" +
                            "\u2022 No servers, no analytics, no ads. Nothing is sent anywhere except to the websites you open.\n" +
                            "\u2022 You type your password into the real website, never into SocialHub. The app does not inject code into pages and does not read or store your passwords.\n" +
                            "\u2022 Ad blocking uses an on-device list of ad and tracker domains (StevenBlack hosts, MIT license). Nothing is sent anywhere.\n" +
                            "\u2022 Each account keeps its own separate login on this device.\n\n" +
                            "Like any app that shows websites, a modified version could in theory read what you type, so only install builds from the official repository.",
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    context.startActivity(
                        Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/rafyem45-wq/SocialHubAndroid")),
                    )
                }) { Text("View source code") }
            },
            dismissButton = { TextButton(onClick = { showAbout = false }) { Text("Close") } },
        )
    }

    // ---- Long-press menu
    menuFor?.let { acc ->
        AlertDialog(
            onDismissRequest = { menuFor = null },
            title = { Text(acc.name) },
            text = {
                Column {
                    TextButton(onClick = {
                        renaming = acc
                        renameText = acc.name
                        menuFor = null
                    }) { Text("Rename") }
                    platformOf(acc.platformId).loginUrl?.let { login ->
                        TextButton(onClick = {
                            loaded.add(acc.id)
                            selectedId = acc.id
                            webViews[acc.id]?.loadUrl(login)
                            menuFor = null
                        }) { Text("Open login page") }
                    }
                    TextButton(onClick = {
                        webViews[acc.id]?.reload()
                        menuFor = null
                    }) { Text("Reload") }
                    TextButton(onClick = {
                        removeAccount(acc)
                        menuFor = null
                    }) { Text("Remove", color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { menuFor = null }) { Text("Close") } },
        )
    }

    // ---- Rename
    renaming?.let { acc ->
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Rename account") },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val idx = accounts.indexOfFirst { it.id == acc.id }
                    if (idx >= 0) {
                        accounts[idx] = acc.copy(name = renameText.trim().ifBlank { acc.name })
                        store.save(accounts.toList())
                    }
                    renaming = null
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Cancel") } },
        )
    }
}

// ---------------------------------------------------------------- UI pieces

@Composable
private fun Avatar(color: Color, letter: String, size: Dp, selected: Boolean = false) {
    Box(
        modifier = Modifier
            .size(size + 6.dp)
            .then(
                if (selected) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, CircleShape)
                else Modifier,
            )
            .padding(3.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier.size(size).clip(CircleShape).background(color),
            contentAlignment = Alignment.Center,
        ) {
            Text(letter, color = Color.White, fontWeight = FontWeight.Bold)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AccountItem(
    acc: Account,
    selected: Boolean,
    showLabel: Boolean,
    avatarSize: Dp,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val p = platformOf(acc.platformId)
    Column(
        modifier = Modifier
            .width(68.dp)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Avatar(p.color, p.letter, avatarSize, selected)
        if (showLabel) {
            Text(
                acc.name,
                fontSize = 10.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = if (selected) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

@Composable
private fun BarButton(symbol: String, label: String, showLabel: Boolean, onClick: () -> Unit) {
    Column(
        modifier = Modifier.width(56.dp).clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier.size(36.dp).clip(CircleShape)
                .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape),
            contentAlignment = Alignment.Center,
        ) { Text(symbol, fontSize = 18.sp) }
        if (showLabel) {
            Text(label, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SettingSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

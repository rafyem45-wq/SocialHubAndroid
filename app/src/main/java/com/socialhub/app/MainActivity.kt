package com.socialhub.app

import android.annotation.SuppressLint
import android.content.Context
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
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
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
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

// ---------------------------------------------------------------- Model

data class PlatformDef(
    val id: String,
    val name: String,
    val letter: String,
    val color: Color,
    val url: String,
)

data class Account(
    val id: Long,
    val platformId: String,
    val name: String,
    val url: String,
)

private val catalog = listOf(
    PlatformDef("reddit", "Reddit", "R", Color(0xFFFF4500), "https://www.reddit.com"),
    PlatformDef("instagram", "Instagram", "I", Color(0xFFC13584), "https://www.instagram.com"),
    PlatformDef("discord", "Discord", "D", Color(0xFF5865F2), "https://discord.com/app"),
    PlatformDef("facebook", "Facebook", "F", Color(0xFF1877F2), "https://m.facebook.com"),
    PlatformDef("telegram", "Telegram", "T", Color(0xFF229ED9), "https://web.telegram.org/k/"),
    PlatformDef("x", "X (Twitter)", "X", Color(0xFF333333), "https://x.com"),
    PlatformDef("tiktok", "TikTok", "K", Color(0xFFFE2C55), "https://www.tiktok.com"),
    PlatformDef("youtube", "YouTube", "Y", Color(0xFFFF0000), "https://m.youtube.com"),
    PlatformDef("linkedin", "LinkedIn", "L", Color(0xFF0A66C2), "https://www.linkedin.com"),
    PlatformDef("pinterest", "Pinterest", "P", Color(0xFFE60023), "https://www.pinterest.com"),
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
}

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
    val dark = isSystemInDarkTheme()
    MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
        AppContent()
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
    }
    webChromeClient = WebChromeClient()
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AppContent() {
    val context = LocalContext.current
    val store = remember { Store(context) }
    val multiProfile = remember { WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) }

    val accounts = remember { mutableStateListOf<Account>().apply { addAll(store.load()) } }
    var selectedId by remember { mutableLongStateOf(accounts.firstOrNull()?.id ?: -1L) }

    val webViews = remember { mutableMapOf<Long, WebView>() }
    val canGoBack = remember { mutableStateMapOf<Long, Boolean>() }
    val loaded = remember { mutableSetOf<Long>() }

    var showPicker by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf<PlatformDef?>(null) }
    var nameText by remember { mutableStateOf("") }
    var urlText by remember { mutableStateOf("") }
    var menuFor by remember { mutableStateOf<Account?>(null) }
    var renaming by remember { mutableStateOf<Account?>(null) }
    var renameText by remember { mutableStateOf("") }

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
            Surface(tonalElevation = 3.dp) {
                Row(
                    modifier = Modifier.fillMaxWidth().navigationBarsPadding().height(72.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LazyRow(modifier = Modifier.weight(1f)) {
                        items(accounts, key = { it.id }) { acc ->
                            AccountItem(
                                acc = acc,
                                selected = acc.id == selectedId,
                                onClick = { selectedId = acc.id },
                                onLongClick = { menuFor = acc },
                            )
                        }
                    }
                    Column(
                        modifier = Modifier.width(64.dp).clickable { showPicker = true },
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(
                            modifier = Modifier.size(40.dp).clip(CircleShape)
                                .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) { Text("+", fontSize = 22.sp) }
                        Text("Add", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            webViews.getOrPut(acc.id) {
                                createWebView(ctx, acc, multiProfile) { canGoBack[acc.id] = it }
                            }
                        },
                        update = { view ->
                            val visible = selectedId == acc.id
                            view.visibility = if (visible) View.VISIBLE else View.GONE
                            // Load each account only the first time it is opened (saves data).
                            if (visible && loaded.add(acc.id)) view.loadUrl(acc.url)
                        },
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
        Avatar(p.color, p.letter, 40.dp, selected)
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

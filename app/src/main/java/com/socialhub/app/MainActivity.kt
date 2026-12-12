package com.socialhub.app

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.View
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView

data class Platform(val name: String, val icon: String, val url: String)

private val platforms = listOf(
    Platform("Reddit", "◉", "https://www.reddit.com"),
    Platform("Instagram", "◎", "https://www.instagram.com"),
    Platform("Discord", "◈", "https://discord.com/app"),
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { SocialHubApp() }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun SocialHubApp() {
    val context = LocalContext.current
    var selected by remember { mutableIntStateOf(0) }
    val canGoBack = remember { mutableStateMapOf<Int, Boolean>() }
    val loaded = remember { mutableSetOf<Int>() }

    // One WebView per platform, created once and kept alive for the whole session.
    val webViews = remember {
        platforms.mapIndexed { index, _ ->
            WebView(context).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                webViewClient = object : WebViewClient() {
                    override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                        canGoBack[index] = view.canGoBack()
                    }
                }
                webChromeClient = WebChromeClient()
            }
        }
    }

    BackHandler(enabled = canGoBack[selected] == true) {
        webViews[selected].goBack()
    }

    MaterialTheme {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            bottomBar = {
                NavigationBar {
                    platforms.forEachIndexed { i, p ->
                        NavigationBarItem(
                            selected = selected == i,
                            onClick = { selected = i },
                            icon = { Text(p.icon) },
                            label = { Text(p.name) },
                        )
                    }
                }
            },
        ) { inner ->
            Box(Modifier.padding(inner).fillMaxSize()) {
                platforms.forEachIndexed { i, p ->
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { webViews[i] },
                        update = { view ->
                            val visible = selected == i
                            view.visibility = if (visible) View.VISIBLE else View.GONE
                            // Load each platform only the first time it is opened (saves data).
                            if (visible && loaded.add(i)) view.loadUrl(p.url)
                        },
                    )
                }
            }
        }
    }
}

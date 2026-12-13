package com.socialhub.app

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.channel.ChannelInfo
import org.schabi.newpipe.extractor.channel.ChannelInfoItem
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabs
import org.schabi.newpipe.extractor.linkhandler.ListLinkHandler
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.util.concurrent.ConcurrentHashMap

data class YtChannel(
    val url: String,
    val name: String,
    val avatar: String?,
    val subscribers: Long = -1L,
)

data class YtPage(
    val items: List<YtItem>,
    val next: Page?,
)

data class YtSearchResult(
    val videos: List<YtItem>,
    val channels: List<YtChannel>,
)

object YtSubs {
    private const val PREFS = "socialhub"
    private const val KEY = "yt_subs"

    fun list(context: Context): List<YtChannel> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
            ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.getJSONObject(i)
                val url = o.optString("url", "")
                if (url.isEmpty()) return@mapNotNull null
                YtChannel(
                    url = url,
                    name = o.optString("name", ""),
                    avatar = if (o.isNull("avatar")) null else o.optString("avatar", "").takeIf { it.isNotEmpty() },
                    subscribers = -1L,
                )
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun add(context: Context, channel: YtChannel) {
        val updated = list(context).filterNot { it.url == channel.url } + channel
        save(context, updated)
    }

    fun remove(context: Context, url: String) {
        val updated = list(context).filterNot { it.url == url }
        save(context, updated)
    }

    fun isSubscribed(context: Context, url: String): Boolean =
        list(context).any { it.url == url }

    private fun save(context: Context, channels: List<YtChannel>) {
        val arr = JSONArray()
        channels.forEach { ch ->
            arr.put(
                JSONObject()
                    .put("url", ch.url)
                    .put("name", ch.name)
                    .put("avatar", ch.avatar ?: JSONObject.NULL),
            )
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY, arr.toString())
            .apply()
    }
}

private val videosTabCache = ConcurrentHashMap<String, ListLinkHandler>()

internal fun StreamInfoItem.toYtItem(): YtItem = YtItem(
    title = name ?: "",
    url = url,
    uploader = uploaderName ?: "",
    uploaderUrl = uploaderUrl,
    durationSec = duration,
    thumb = thumbnails.firstOrNull()?.url,
)

suspend fun Yt.searchAll(query: String): YtSearchResult = withContext(Dispatchers.IO) {
    ensureInit()
    val service = ServiceList.YouTube
    val info = SearchInfo.getInfo(service, service.searchQHFactory.fromQuery(query))
    val videos = info.relatedItems.filterIsInstance<StreamInfoItem>().map { it.toYtItem() }
    val channels = info.relatedItems.filterIsInstance<ChannelInfoItem>().map {
        YtChannel(
            url = it.url,
            name = it.name ?: "",
            avatar = it.thumbnails.firstOrNull()?.url,
            subscribers = it.subscriberCount,
        )
    }
    YtSearchResult(videos = videos, channels = channels)
}

suspend fun Yt.channelHeader(url: String): YtChannel = withContext(Dispatchers.IO) {
    ensureInit()
    val info = ChannelInfo.getInfo(ServiceList.YouTube, url)
    val tab = info.tabs.firstOrNull { ChannelTabs.VIDEOS in it.contentFilters }
    if (tab != null) {
        videosTabCache[url] = tab
        if (!info.url.isNullOrBlank()) videosTabCache[info.url] = tab
    }
    YtChannel(
        url = info.url ?: url,
        name = info.name ?: "",
        avatar = info.avatars.firstOrNull()?.url,
        subscribers = info.subscriberCount,
    )
}

suspend fun Yt.channelVideos(url: String, page: Page? = null): YtPage = withContext(Dispatchers.IO) {
    ensureInit()
    val service = ServiceList.YouTube
    val tab = videosTabCache[url] ?: run {
        val info = ChannelInfo.getInfo(service, url)
        val found = info.tabs.firstOrNull { ChannelTabs.VIDEOS in it.contentFilters }
            ?: return@withContext YtPage(emptyList(), null)
        videosTabCache[url] = found
        if (!info.url.isNullOrBlank()) videosTabCache[info.url] = found
        found
    }
    if (page == null) {
        val info = ChannelTabInfo.getInfo(service, tab)
        val items = info.relatedItems.filterIsInstance<StreamInfoItem>().map { it.toYtItem() }
        YtPage(items = items, next = info.nextPage?.takeIf { Page.isValid(it) })
    } else {
        val more = ChannelTabInfo.getMoreItems(service, tab, page)
        val items = more.items.filterIsInstance<StreamInfoItem>().map { it.toYtItem() }
        YtPage(items = items, next = more.nextPage?.takeIf { Page.isValid(it) })
    }
}

package com.socialhub.app

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.StreamingService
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
    private const val YOUTUBE_KEY = "yt_subs"

    private fun key(serviceKey: String): String =
        if (serviceKey == "youtube") YOUTUBE_KEY else "np_subs_$serviceKey"

    fun list(context: Context, serviceKey: String = "youtube"): List<YtChannel> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(key(serviceKey), null) ?: return emptyList()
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

    fun add(context: Context, channel: YtChannel, serviceKey: String = "youtube") {
        val updated = list(context, serviceKey).filterNot { it.url == channel.url } + channel
        save(context, updated, serviceKey)
    }

    fun remove(context: Context, url: String, serviceKey: String = "youtube") {
        val updated = list(context, serviceKey).filterNot { it.url == url }
        save(context, updated, serviceKey)
    }

    fun isSubscribed(context: Context, url: String, serviceKey: String = "youtube"): Boolean =
        list(context, serviceKey).any { it.url == url }

    private fun save(context: Context, channels: List<YtChannel>, serviceKey: String) {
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
            .putString(key(serviceKey), arr.toString())
            .apply()
    }
}

private val videosTabCache = ConcurrentHashMap<String, ListLinkHandler>()

private fun tabCacheKey(service: StreamingService, url: String): String =
    "${service.serviceId}|$url"

private val contentTabFilters = setOf(ChannelTabs.VIDEOS, ChannelTabs.TRACKS)

private fun pickContentTab(tabs: List<ListLinkHandler>): ListLinkHandler? =
    tabs.firstOrNull { tab -> tab.contentFilters.any { it in contentTabFilters } }
        ?: tabs.firstOrNull()

internal fun StreamInfoItem.toYtItem(): YtItem = YtItem(
    title = name ?: "",
    url = url,
    uploader = uploaderName ?: "",
    uploaderUrl = uploaderUrl,
    durationSec = duration,
    thumb = thumbnails.firstOrNull()?.url,
)

suspend fun Yt.searchAll(
    query: String,
    service: StreamingService = ServiceList.YouTube,
    contentFilter: String? = null,
): YtSearchResult = withContext(Dispatchers.IO) {
    ensureInit()
    val queryHandler = if (contentFilter == null || contentFilter.isBlank()) {
        service.searchQHFactory.fromQuery(query)
    } else {
        service.searchQHFactory.fromQuery(query, listOf(contentFilter), "")
    }
    val info = SearchInfo.getInfo(service, queryHandler)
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

suspend fun Yt.channelHeader(
    url: String,
    service: StreamingService = ServiceList.YouTube,
): YtChannel = withContext(Dispatchers.IO) {
    ensureInit()
    val info = ChannelInfo.getInfo(service, url)
    val tab = pickContentTab(info.tabs)
    if (tab != null) {
        videosTabCache[tabCacheKey(service, url)] = tab
        if (!info.url.isNullOrBlank()) videosTabCache[tabCacheKey(service, info.url)] = tab
    }
    YtChannel(
        url = info.url ?: url,
        name = info.name ?: "",
        avatar = info.avatars.firstOrNull()?.url,
        subscribers = info.subscriberCount,
    )
}

suspend fun Yt.channelVideos(
    url: String,
    page: Page? = null,
    service: StreamingService = ServiceList.YouTube,
): YtPage = withContext(Dispatchers.IO) {
    ensureInit()
    val tab = videosTabCache[tabCacheKey(service, url)] ?: run {
        val info = ChannelInfo.getInfo(service, url)
        val found = pickContentTab(info.tabs)
            ?: return@withContext YtPage(emptyList(), null)
        videosTabCache[tabCacheKey(service, url)] = found
        if (!info.url.isNullOrBlank()) videosTabCache[tabCacheKey(service, info.url)] = found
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

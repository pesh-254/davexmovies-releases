package com.davex.movies.data.repository

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

data class IptvChannel(
    val id: String,
    val name: String,
    val logo: String?,
    val url: String,
    val group: String?,
)

/**
 * Live TV channel list from the same public index the website uses
 * (iptv-org). Kenya loads first — the site's curated channels are Kenyan —
 * then a bounded slice of the global index.
 */
class IptvRepository {
    private val client = OkHttpClient()

    suspend fun channels(): List<IptvChannel> = withContext(Dispatchers.IO) {
        val result = mutableListOf<IptvChannel>()
        val seen = mutableSetOf<String>()
        fun addAll(list: List<IptvChannel>) {
            for (channel in list) {
                if (seen.add(channel.url)) result += channel
            }
        }
        runCatching { fetchPlaylist("https://iptv-org.github.io/iptv/countries/ke.m3u", limit = 200) }
            .getOrNull()?.let { addAll(it) }
        runCatching { fetchPlaylist("https://iptv-org.github.io/iptv/index.m3u", limit = 800) }
            .getOrNull()?.let { addAll(it) }
        result
    }

    private fun fetchPlaylist(url: String, limit: Int): List<IptvChannel> {
        val request = Request.Builder().url(url).build()
        val channels = mutableListOf<IptvChannel>()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return emptyList()
            val reader = response.body?.byteStream()?.bufferedReader() ?: return emptyList()
            var pendingName: String? = null
            var pendingLogo: String? = null
            var pendingGroup: String? = null
            reader.useLines { lines ->
                for (line in lines) {
                    if (channels.size >= limit) break
                    when {
                        line.startsWith("#EXTINF") -> {
                            pendingName = line.substringAfterLast(",").trim().ifBlank { null }
                            pendingLogo = Regex("""tvg-logo="([^"]*)"""").find(line)?.groupValues?.get(1)
                                ?.ifBlank { null }
                            pendingGroup = Regex("""group-title="([^"]*)"""").find(line)?.groupValues?.get(1)
                                ?.ifBlank { null }
                        }
                        line.startsWith("http") -> {
                            val name = pendingName
                            if (name != null) {
                                channels += IptvChannel(
                                    id = line.hashCode().toString(),
                                    name = name,
                                    logo = pendingLogo,
                                    url = line.trim(),
                                    group = pendingGroup,
                                )
                            }
                            pendingName = null
                        }
                    }
                }
            }
        }
        return channels
    }
}

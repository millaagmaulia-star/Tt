package com.rsp.live

import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class KaraokeTrackItem(
    val title: String,
    val subtitle: String,
    val videoId: String,
    val tag: String
)

/**
 * Lightweight YouTube search helper for karaoke tracks without requiring a separate API key.
 * Parses public ytInitialData videoRenderer entries safely and gracefully falls back on offline devices.
 */
object YouTubeSearchHelper {

    fun searchTracks(query: String, maxResults: Int = 10): List<KaraokeTrackItem> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()

        return try {
            val encoded = URLEncoder.encode(trimmed, "UTF-8")
            val url = URL("https://www.youtube.com/results?search_query=$encoded")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 5000
                setRequestProperty(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
                )
                setRequestProperty("Accept-Language", "id-ID,id;q=0.9,en-US;q=0.8")
            }

            val html = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()

            val results = mutableListOf<KaraokeTrackItem>()
            val seenIds = HashSet<String>()
            val regex = Regex("\"videoRenderer\":\\{\"videoId\":\"([A-Za-z0-9_-]{11})\".*?\"title\":\\{\"runs\":\\[\\{\"text\":\"(.*?)\"")
            for (match in regex.findAll(html)) {
                val vid = match.groupValues[1]
                if (!seenIds.add(vid)) continue
                val rawTitle = match.groupValues[2]
                    .replace("\\u0026", "&")
                    .replace("\\\"", "\"")
                results.add(
                    KaraokeTrackItem(
                        title = rawTitle,
                        subtitle = "YouTube Karaoke",
                        videoId = vid,
                        tag = "YT"
                    )
                )
                if (results.size >= maxResults) break
            }
            results
        } catch (_: Throwable) {
            emptyList()
        }
    }
}

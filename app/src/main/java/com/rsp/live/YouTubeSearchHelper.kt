package com.rsp.live

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors

data class KaraokeTrackItem(
    val title: String,
    val subtitle: String,
    val videoId: String,
    val duration: String = "Karaoke",
    val thumbnailUrl: String = "https://i.ytimg.com/vi/$videoId/mqdefault.jpg",
    val tag: String = "YT"
)

/**
 * YouTube Search Helper & Thumbnail Cache for rsp/live TC-FX.
 * Parses public ytInitialData JSON from YouTube search results (title, channel,
 * duration, and mqdefault thumbnail) without requiring an API key, with
 * regex fallback and fast in-memory Bitmap LruCache for smooth vertical lists.
 */
object YouTubeSearchHelper {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val thumbExecutor = Executors.newFixedThreadPool(3)
    private val thumbCache = object : LruCache<String, Bitmap>(32) {}

    fun defaultKaraokeTracks(): List<KaraokeTrackItem> = listOf(
        KaraokeTrackItem(
            title = "Acoustic Karaoke Backing Track (Embed Ready)",
            subtitle = "YouTube Studio Backing",
            videoId = "M7lc1UVf-VE",
            duration = "04:12"
        ),
        KaraokeTrackItem(
            title = "Slow Pop Ballad Karaoke Instrumental Piano",
            subtitle = "Karaoke Backing",
            videoId = "jfKfPfyJRdk",
            duration = "LIVE"
        ),
        KaraokeTrackItem(
            title = "Warm Acoustic Guitar Karaoke Track in G Major",
            subtitle = "Instrumental Jam",
            videoId = "5yx6BWlEVcY",
            duration = "03:48"
        )
    )

    fun loadThumbnail(url: String, onLoaded: (Bitmap?) -> Unit) {
        if (url.isBlank()) {
            onLoaded(null)
            return
        }
        thumbCache.get(url)?.let { cached ->
            onLoaded(cached)
            return
        }
        thumbExecutor.execute {
            val bmp = try {
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 4000
                    readTimeout = 4000
                    setRequestProperty("User-Agent", CHROME_MOBILE_UA)
                }
                conn.inputStream.use { stream ->
                    BitmapFactory.decodeStream(stream)
                }.also {
                    conn.disconnect()
                }
            } catch (_: Throwable) {
                null
            }
            if (bmp != null) {
                thumbCache.put(url, bmp)
            }
            mainHandler.post { onLoaded(bmp) }
        }
    }

    fun searchTracks(query: String, maxResults: Int = 12): List<KaraokeTrackItem> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()

        return try {
            val encoded = URLEncoder.encode(trimmed, "UTF-8")
            val url = URL("https://www.youtube.com/results?search_query=$encoded")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 6000
                readTimeout = 6000
                setRequestProperty("User-Agent", CHROME_MOBILE_UA)
                setRequestProperty("Accept-Language", "id-ID,id;q=0.9,en-US;q=0.8")
            }

            val html = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()

            val jsonParsed = parseFromYtInitialData(html, maxResults)
            if (jsonParsed.isNotEmpty()) {
                return jsonParsed
            }
            parseWithRegexFallback(html, maxResults)
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun parseFromYtInitialData(html: String, maxResults: Int): List<KaraokeTrackItem> {
        val markers = listOf("var ytInitialData = ", "window[\"ytInitialData\"] = ")
        var jsonStart = -1
        for (marker in markers) {
            val idx = html.indexOf(marker)
            if (idx >= 0) {
                jsonStart = idx + marker.length
                break
            }
        }
        if (jsonStart < 0) return emptyList()

        val braceStart = html.indexOf('{', jsonStart)
        if (braceStart < 0) return emptyList()

        val jsonStr = extractBalancedJson(html, braceStart) ?: return emptyList()
        val root = JSONObject(jsonStr)
        val results = mutableListOf<KaraokeTrackItem>()
        val seenIds = HashSet<String>()
        collectVideoRenderers(root, results, seenIds, maxResults)
        return results
    }

    private fun extractBalancedJson(src: String, startIdx: Int): String? {
        var depth = 0
        var inString = false
        var escaped = false
        val limit = (startIdx + 900_000).coerceAtMost(src.length)
        for (i in startIdx until limit) {
            val c = src[i]
            if (escaped) {
                escaped = false
                continue
            }
            if (c == '\\' && inString) {
                escaped = true
                continue
            }
            if (c == '"') {
                inString = !inString
                continue
            }
            if (!inString) {
                if (c == '{') depth++
                else if (c == '}') {
                    depth--
                    if (depth == 0) {
                        return src.substring(startIdx, i + 1)
                    }
                }
            }
        }
        return null
    }

    private fun collectVideoRenderers(
        node: Any?,
        out: MutableList<KaraokeTrackItem>,
        seenIds: HashSet<String>,
        maxResults: Int
    ) {
        if (out.size >= maxResults || node == null) return
        when (node) {
            is JSONObject -> {
                val vr = node.optJSONObject("videoRenderer")
                if (vr != null) {
                    val vid = vr.optString("videoId", "")
                    if (vid.length == 11 && seenIds.add(vid)) {
                        val title = extractTextField(vr.optJSONObject("title")) ?: "Karaoke Track"
                        val channel = extractTextField(vr.optJSONObject("ownerText"))
                            ?: extractTextField(vr.optJSONObject("longBylineText"))
                            ?: "YouTube Karaoke"
                        val duration = extractTextField(vr.optJSONObject("lengthText")) ?: "LIVE"
                        val thumb = extractThumbUrl(vr.optJSONObject("thumbnail"), vid)
                        out.add(
                            KaraokeTrackItem(
                                title = title,
                                subtitle = channel,
                                videoId = vid,
                                duration = duration,
                                thumbnailUrl = thumb
                            )
                        )
                    }
                }
                val keys = node.keys()
                while (keys.hasNext() && out.size < maxResults) {
                    val key = keys.next()
                    collectVideoRenderers(node.opt(key), out, seenIds, maxResults)
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    if (out.size >= maxResults) break
                    collectVideoRenderers(node.opt(i), out, seenIds, maxResults)
                }
            }
        }
    }

    private fun extractTextField(obj: JSONObject?): String? {
        if (obj == null) return null
        val simple = obj.optString("simpleText", "")
        if (simple.isNotBlank()) return simple
        val runs = obj.optJSONArray("runs") ?: return null
        val sb = StringBuilder()
        for (i in 0 until runs.length()) {
            sb.append(runs.optJSONObject(i)?.optString("text", "").orEmpty())
        }
        val joined = sb.toString().trim()
        return joined.ifEmpty { null }
    }

    private fun extractThumbUrl(thumbObj: JSONObject?, videoId: String): String {
        val list = thumbObj?.optJSONArray("thumbnails")
        if (list != null && list.length() > 0) {
            val url = list.optJSONObject(list.length() - 1)?.optString("url", "").orEmpty()
            if (url.startsWith("http")) return url
        }
        return "https://i.ytimg.com/vi/$videoId/mqdefault.jpg"
    }

    private fun parseWithRegexFallback(html: String, maxResults: Int): List<KaraokeTrackItem> {
        val results = mutableListOf<KaraokeTrackItem>()
        val seenIds = HashSet<String>()
        val regex = Regex(
            "\"videoRenderer\":\\{\"videoId\":\"([A-Za-z0-9_-]{11})\".*?\"title\":\\{\"runs\":\\[\\{\"text\":\"(.*?)\""
        )
        for (match in regex.findAll(html)) {
            val vid = match.groupValues[1]
            if (!seenIds.add(vid)) continue
            val rawTitle = match.groupValues[2]
                .replace("\\u0026", "&")
                .replace("\\\"", "\"")
            val chunkEnd = (match.range.last + 1800).coerceAtMost(html.length)
            val chunk = html.substring(match.range.first, chunkEnd)
            val durMatch = Regex("\"lengthText\":\\{.*?\"simpleText\":\"([^\"]+)\"").find(chunk)
            val duration = durMatch?.groupValues?.getOrNull(1) ?: "Karaoke"
            results.add(
                KaraokeTrackItem(
                    title = rawTitle,
                    subtitle = "YouTube Karaoke",
                    videoId = vid,
                    duration = duration,
                    thumbnailUrl = "https://i.ytimg.com/vi/$vid/mqdefault.jpg"
                )
            )
            if (results.size >= maxResults) break
        }
        return results
    }

    const val CHROME_MOBILE_UA =
        "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
}

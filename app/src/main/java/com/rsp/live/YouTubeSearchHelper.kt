package com.rsp.live

import com.rsp.live.ui.KaraokeTrackItem
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Lightweight live YouTube karaoke search helper using public YouTube search pages
 * so users can type song titles directly in the left search bar without needing a separate API key.
 */
object YouTubeSearchHelper {

    fun searchTracks(query: String, maxResults: Int = 12): List<KaraokeTrackItem> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()

        val encoded = URLEncoder.encode(trimmed, "UTF-8")
        val url = URL("https://www.youtube.com/results?search_query=$encoded")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 6000
            readTimeout = 6000
            setRequestProperty(
                "User-Agent",
                "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
            )
            setRequestProperty("Accept-Language", "id-ID,id;q=0.9,en-US;q=0.8,en;q=0.7")
        }

        return try {
            if (conn.responseCode !in 200..299) {
                return emptyList()
            }
            val html = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            parseYtInitialData(html, maxResults)
        } catch (_: Throwable) {
            emptyList()
        } finally {
            conn.disconnect()
        }
    }

    private fun parseYtInitialData(html: String, maxResults: Int): List<KaraokeTrackItem> {
        val marker = "var ytInitialData = "
        val start = html.indexOf(marker)
        if (start < 0) return emptyList()
        val jsonStart = start + marker.length
        val jsonEnd = html.indexOf(";</script>", jsonStart).takeIf { it > jsonStart }
            ?: html.indexOf(";\n", jsonStart).takeIf { it > jsonStart }
            ?: return emptyList()

        val jsonText = html.substring(jsonStart, jsonEnd).trim()
        val results = mutableListOf<KaraokeTrackItem>()
        val seenIds = HashSet<String>()

        return try {
            val root = JSONObject(jsonText)
            collectVideoRenderers(root, results, seenIds, maxResults)
            results
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun collectVideoRenderers(
        node: Any?,
        out: MutableList<KaraokeTrackItem>,
        seenIds: MutableSet<String>,
        maxResults: Int
    ) {
        if (out.size >= maxResults || node == null) return

        when (node) {
            is JSONObject -> {
                if (node.has("videoRenderer")) {
                    val vr = node.optJSONObject("videoRenderer")
                    if (vr != null) {
                        val videoId = vr.optString("videoId", "")
                        if (videoId.length == 11 && seenIds.add(videoId)) {
                            val title = extractRunsText(vr.optJSONObject("title"))
                                .ifBlank { "YouTube Video ($videoId)" }
                            val owner = extractRunsText(vr.optJSONObject("ownerText"))
                                .ifBlank { "YouTube" }
                            val duration = vr.optJSONObject("lengthText")
                                ?.optString("simpleText", "YT")
                                ?.ifBlank { "YT" } ?: "YT"
                            out.add(KaraokeTrackItem(title, owner, videoId, duration))
                        }
                    }
                }
                val keys = node.keys()
                while (keys.hasNext() && out.size < maxResults) {
                    collectVideoRenderers(node.opt(keys.next()), out, seenIds, maxResults)
                }
            }
            is org.json.JSONArray -> {
                for (i in 0 until node.length()) {
                    if (out.size >= maxResults) break
                    collectVideoRenderers(node.opt(i), out, seenIds, maxResults)
                }
            }
        }
    }

    private fun extractRunsText(obj: JSONObject?): String {
        if (obj == null) return ""
        val simple = obj.optString("simpleText", "")
        if (simple.isNotBlank()) return simple
        val runs = obj.optJSONArray("runs") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until runs.length()) {
            sb.append(runs.optJSONObject(i)?.optString("text", "").orEmpty())
        }
        return sb.toString().trim()
    }
}

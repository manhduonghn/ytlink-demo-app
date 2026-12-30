package io.ytlink.core

import okhttp3.OkHttpClient
import java.util.concurrent.ConcurrentHashMap
import java.util.regex.Pattern

/** Fetches and caches the YouTube web player base.js. */
internal class PlayerJsFetcher(
    private val http: OkHttpClient
) {
    private val cache = ConcurrentHashMap<String, String>() // url -> js
    @Volatile private var lastPlayerUrl: String? = null

    fun getPlayerJs(playerUrl: String): String {
        val normalized = normalizePlayerUrl(playerUrl)
        cache[normalized]?.let { return it }
        val js = Http.get(http, normalized, mapOf(
            "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36",
            "Accept-Language" to "en-US,en;q=0.9"
        ))
        if (js.length < 100_000) throw YtLinkException.Extraction("Player JS too small (${js.length}) from $normalized")
        cache[normalized] = js
        lastPlayerUrl = normalized
        return js
    }

    fun resolvePlayerUrlFromEmbed(videoId: String): PlayerInfo {
        val embedUrl = "https://www.youtube.com/embed/$videoId?hl=en"
        val html = Http.get(http, embedUrl, mapOf(
            "User-Agent" to "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36",
            "Accept-Language" to "en-US,en;q=0.9",
            "Referer" to "https://www.google.com/"
        ))
        val playerUrl = extractPlayerUrl(html) ?: throw YtLinkException.Extraction("Could not find player JS URL in embed page")
        val sts = extractSts(html)
        val visitorData = extractVisitorData(html)
        val clientVersion = extractInnertubeClientVersion(html)
        return PlayerInfo(playerUrl = normalizePlayerUrl(playerUrl), signatureTimestamp = sts, visitorData = visitorData, clientVersion = clientVersion)
    }

    fun resolvePlayerUrlFromWatch(videoId: String): PlayerInfo {
        val watchUrl = "https://www.youtube.com/watch?v=$videoId&hl=en"
        val html = Http.get(http, watchUrl, mapOf(
            "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36",
            "Accept-Language" to "en-US,en;q=0.9"
        ))
        val playerUrl = extractPlayerUrl(html) ?: throw YtLinkException.Extraction("Could not find player JS URL in watch page")
        val sts = extractSts(html)
        val visitorData = extractVisitorData(html)
        val clientVersion = extractInnertubeClientVersion(html)
        return PlayerInfo(playerUrl = normalizePlayerUrl(playerUrl), signatureTimestamp = sts, visitorData = visitorData, clientVersion = clientVersion)
    }

    fun extractPlayerUrl(html: String): String? {
        // "jsUrl":"/s/player/xxxx/player_ias.vflset/en_US/base.js"
        val p1 = Pattern.compile("\"jsUrl\"\\s*:\\s*\"(/s/player/[^\"]+base\\.js)\"")
        val m1 = p1.matcher(html)
        if (m1.find()) return m1.group(1)
        val p2 = Pattern.compile("(/s/player/[a-zA-Z0-9_/-]+/base\\.js)")
        val m2 = p2.matcher(html)
        if (m2.find()) return m2.group(1)
        return null
    }

    fun extractSts(html: String): Int? {
        // "signatureTimestamp":20348 or "sts":20348
        val p = Pattern.compile("\"(?:signatureTimestamp|sts)\"\\s*:\\s*(\\d{5})")
        val m = p.matcher(html)
        if (m.find()) return m.group(1)?.toIntOrNull()
        return null
    }

    fun extractVisitorData(html: String): String? {
        val p = Pattern.compile("\"visitorData\"\\s*:\\s*\"([^\"]+)\"")
        val m = p.matcher(html)
        return if (m.find()) m.group(1) else null
    }

    fun extractInnertubeClientVersion(html: String): String? {
        val p = Pattern.compile("\"INNERTUBE_CLIENT_VERSION\"\\s*:\\s*\"([^\"]+)\"")
        val m = p.matcher(html)
        return if (m.find()) m.group(1) else null
    }

    private fun normalizePlayerUrl(url: String): String {
        var u = url.trim()
        if (u.startsWith("//")) u = "https:$u"
        if (u.startsWith("/")) u = "https://www.youtube.com$u"
        return u
    }

    data class PlayerInfo(
        val playerUrl: String,
        val signatureTimestamp: Int?,
        val visitorData: String?,
        val clientVersion: String?
    )
}

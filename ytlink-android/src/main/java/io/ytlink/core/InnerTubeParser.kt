package io.ytlink.core

import org.json.JSONArray
import org.json.JSONObject

internal object InnerTubeParser {

    data class PlayerResponse(
        val playabilityStatus: String?,
        val playabilityReason: String?,
        val isPlayable: Boolean,
        val title: String?,
        val author: String?,
        val channelId: String?,
        val lengthSeconds: Long?,
        val viewCount: Long?,
        val isLive: Boolean,
        val description: String?,
        val thumbnailUrl: String?,
        val formats: List<Cipher.MutableFormat>,
        val adaptiveFormats: List<Cipher.MutableFormat>,
        val captions: List<CaptionTrack>,
        val serverAbrStreamingUrl: String?,
        val hlsManifestUrl: String?,
        val visitorData: String?
    )

    fun parse(body: String): PlayerResponse {
        val root = JSONObject(body)
        val playability = root.optJSONObject("playabilityStatus")
        val status = playability?.optString("status", null)
        val reason = playability?.optString("reason", null)
            ?: playability?.optJSONArray("messages")?.optString(0)

        val vd = root.optJSONObject("responseContext")
            ?.optJSONArray("serviceTrackingParams")
            ?.let { findVisitorData(it) }
            ?: root.optJSONObject("responseContext")?.optString("visitorData", null)

        val videoDetails = root.optJSONObject("videoDetails")
        val micro = root.optJSONObject("microformat")
            ?.optJSONObject("playerMicroformatRenderer")

        val title = videoDetails?.optString("title", null) ?: micro?.optJSONObject("title")?.optString("simpleText", null)
        val author = videoDetails?.optString("author", null) ?: micro?.optString("ownerChannelName", null)
        val channelId = videoDetails?.optString("channelId", null) ?: micro?.optString("externalChannelId", null)
        val lengthSeconds = videoDetails?.optString("lengthSeconds", null)?.toLongOrNull()
            ?: micro?.optJSONObject("lengthSeconds")?.optString("simpleText", null)?.toLongOrNull()
        val viewCount = videoDetails?.optString("viewCount", null)?.toLongOrNull()
        val isLive = videoDetails?.optBoolean("isLive", false) ?: false
        val desc = videoDetails?.optString("shortDescription", null)
            ?: micro?.optJSONObject("description")?.optString("simpleText", null)
        val thumb = pickThumb(videoDetails?.optJSONObject("thumbnail")?.optJSONArray("thumbnails"))
            ?: pickThumb(micro?.optJSONObject("thumbnail")?.optJSONArray("thumbnails"))

        val streamingData = root.optJSONObject("streamingData")
        val formats = parseFormats(streamingData?.optJSONArray("formats"))
        val adaptive = parseFormats(streamingData?.optJSONArray("adaptiveFormats"))
        val hls = streamingData?.optString("hlsManifestUrl", null)?.takeIf { it.isNotBlank() }
        val serverAbr = streamingData?.optString("serverAbrStreamingUrl", null)?.takeIf { it.isNotBlank() }

        val captions = parseCaptions(root)

        val playable = status == "OK" && (formats.isNotEmpty() || adaptive.isNotEmpty() || !hls.isNullOrBlank() || !serverAbr.isNullOrBlank())
        return PlayerResponse(
            playabilityStatus = status,
            playabilityReason = reason,
            isPlayable = playable,
            title = title,
            author = author,
            channelId = channelId,
            lengthSeconds = lengthSeconds,
            viewCount = viewCount,
            isLive = isLive,
            description = desc,
            thumbnailUrl = thumb,
            formats = formats,
            adaptiveFormats = adaptive,
            captions = captions,
            serverAbrStreamingUrl = serverAbr,
            hlsManifestUrl = hls,
            visitorData = vd
        )
    }

    private fun parseFormats(arr: JSONArray?): List<Cipher.MutableFormat> {
        if (arr == null) return emptyList()
        val out = ArrayList<Cipher.MutableFormat>(arr.length())
        for (i in 0 until arr.length()) {
            val f = arr.optJSONObject(i) ?: continue
            val url = extractUrl(f) ?: continue
            val mime = f.optString("mimeType", null)
            val itag = f.optInt("itag").takeIf { f.has("itag") }
            val width = f.optInt("width").takeIf { f.has("width") }
            val height = f.optInt("height").takeIf { f.has("height") }
            val fps = f.optInt("fps").takeIf { f.has("fps") }
            val bitrate = f.optInt("bitrate").takeIf { f.has("bitrate") }
            val contentLength = f.optString("contentLength", null)?.toLongOrNull()
            val qualityLabel = f.optString("qualityLabel", null)
            val audioQuality = f.optString("audioQuality", null)
            val hasVideo = mime?.startsWith("video/") == true && (height != null || qualityLabel != null)
            val hasAudio = mime?.startsWith("audio/") == true || audioQuality != null
            val isAudioOnly = hasAudio && !hasVideo && (height == null)
            val isVideoOnly = hasVideo && !hasAudio && audioQuality == null && (mime?.contains("audio") != true)
            out += Cipher.MutableFormat(
                itag = itag,
                url = url,
                mimeType = mime,
                qualityLabel = qualityLabel,
                audioQuality = audioQuality,
                bitrate = bitrate,
                width = width,
                height = height,
                fps = fps,
                contentLength = contentLength,
                isAudioOnly = isAudioOnly,
                isVideoOnly = isVideoOnly
            )
        }
        return out
    }

    private fun extractUrl(f: JSONObject): String? {
        val url = f.optString("url", null)
        if (!url.isNullOrBlank()) return url
        // cipher/signatureCipher
        val cipher = f.optString("signatureCipher", null)?.takeIf { it.isNotBlank() }
            ?: f.optString("cipher", null)?.takeIf { it.isNotBlank() }
        if (cipher != null) {
            val params = parseQueryString(cipher)
            val u = params["url"] ?: return null
            // rebuild url with s/sp if present
            var parsed = UrlTools.parse(u)
            params["s"]?.let { parsed = parsed.setParam("s", it) }
            params["sp"]?.let { parsed = parsed.setParam("sp", it) }
            // n may already be in url
            return parsed.build()
        }
        return null
    }

    private fun parseQueryString(q: String): Map<String, String> {
        val out = mutableMapOf<String, String>()
        for (part in q.split("&")) {
            val idx = part.indexOf('=')
            if (idx <= 0) continue
            val k = decode(part.substring(0, idx))
            val v = decode(part.substring(idx + 1))
            out[k] = v
        }
        return out
    }

    private fun decode(s: String): String = try {
        java.net.URLDecoder.decode(s, "UTF-8")
    } catch (_: Throwable) { s }

    private fun parseCaptions(root: JSONObject): List<CaptionTrack> {
        val tracks = root.optJSONObject("captions")
            ?.optJSONObject("playerCaptionsTracklistRenderer")
            ?.optJSONArray("captionTracks") ?: return emptyList()
        val out = ArrayList<CaptionTrack>(tracks.length())
        for (i in 0 until tracks.length()) {
            val t = tracks.optJSONObject(i) ?: continue
            out += CaptionTrack(
                baseUrl = t.optString("baseUrl", ""),
                languageCode = t.optString("languageCode", null),
                name = t.optJSONObject("name")?.optString("simpleText", null),
                kind = t.optString("kind", null)
            )
        }
        return out.filter { it.baseUrl.isNotBlank() }
    }

    private fun pickThumb(arr: JSONArray?): String? {
        if (arr == null || arr.length() == 0) return null
        var best: String? = null
        var bestW = -1
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val u = o.optString("url", null) ?: continue
            val w = o.optInt("width", 0)
            if (w >= bestW) { bestW = w; best = u }
        }
        return best
    }

    private fun findVisitorData(serviceTrackingParams: JSONArray): String? {
        for (i in 0 until serviceTrackingParams.length()) {
            val s = serviceTrackingParams.optJSONObject(i) ?: continue
            val params = s.optJSONArray("params") ?: continue
            for (j in 0 until params.length()) {
                val p = params.optJSONObject(j) ?: continue
                if (p.optString("key") == "visitor_data") return p.optString("value", null)
            }
        }
        return null
    }
}

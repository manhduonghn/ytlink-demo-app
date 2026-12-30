package io.ytlink.core

import java.net.URI
import java.net.URLDecoder
import java.util.regex.Pattern

/** Resolves a user-supplied YouTube URL into a video id. */
object YouTubeUrlResolver {

    private val ID_RE = Pattern.compile("^[a-zA-Z0-9_-]{11}$")

    fun resolve(input: String): VideoRef {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) throw YtLinkException.BadUrl("Empty URL")
        // raw id
        if (ID_RE.matcher(trimmed).matches()) return VideoRef(trimmed, "https://www.youtube.com/watch?v=$trimmed")

        val uri = runCatching { URI(trimmed) }.getOrNull()
            ?: throw YtLinkException.BadUrl("Invalid URL: $trimmed")
        val host = (uri.host ?: "").lowercase()
        val path = uri.path ?: ""
        val query = parseQuery(uri.rawQuery)

        // youtu.be/<id>
        if (host == "youtu.be" || host.endsWith(".youtu.be")) {
            val id = path.trim('/').substringBefore('/')
            return ref(id, trimmed)
        }

        if (!isYouTubeHost(host)) throw YtLinkException.BadUrl("Not a YouTube URL: $trimmed")

        // /watch?v=
        query["v"]?.let { if (isId(it)) return ref(it, trimmed) }

        // /shorts/<id>, /embed/<id>, /live/<id>, /v/<id>, /e/<id>
        val segments = path.trim('/').split('/').filter { it.isNotEmpty() }
        if (segments.size >= 2) {
            val head = segments[0].lowercase()
            if (head == "shorts" || head == "embed" || head == "live" || head == "v" || head == "e") {
                if (isId(segments[1])) return ref(segments[1], trimmed)
            }
        }
        // last resort
        for (seg in segments.asReversed()) {
            if (isId(seg) && (path.contains("/shorts/") || path.contains("/embed/") || path.contains("/live/"))) return ref(seg, trimmed)
        }

        throw YtLinkException.BadUrl("Could not extract video id from: $trimmed")
    }

    fun isId(s: String): Boolean = ID_RE.matcher(s).matches()

    private fun ref(id: String, original: String): VideoRef {
        if (!isId(id)) throw YtLinkException.BadUrl("Bad video id: $id")
        return VideoRef(id, original)
    }

    private fun isYouTubeHost(host: String): Boolean {
        return host == "youtube.com" || host == "www.youtube.com" ||
                host == "m.youtube.com" || host == "music.youtube.com" ||
                host.endsWith(".youtube.com") || host == "youtube-nocookie.com" ||
                host == "www.youtube-nocookie.com"
    }

    private fun parseQuery(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        val out = mutableMapOf<String, String>()
        for (part in raw.split("&")) {
            if (part.isEmpty()) continue
            val idx = part.indexOf('=')
            val k = if (idx >= 0) decode(part.substring(0, idx)) else decode(part)
            val v = if (idx >= 0) decode(part.substring(idx + 1)) else ""
            if (k.isNotEmpty()) out[k] = v
        }
        return out
    }

    private fun decode(s: String): String = try { URLDecoder.decode(s, "UTF-8") } catch (_: Throwable) { s }
}

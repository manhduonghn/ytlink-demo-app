package io.ytlink.core

/** A resolved YouTube video reference. */
data class VideoRef(
    val videoId: String,
    val originalUrl: String
)

/** A single playable/downloadable stream. */
data class Stream(
    val url: String,
    val itag: Int?,
    val mimeType: String?,
    val qualityLabel: String?,      // e.g. "720p" (video)
    val audioQuality: String?,      // e.g. "AUDIO_QUALITY_MEDIUM"
    val bitrate: Int?,
    val width: Int?,
    val height: Int?,
    val fps: Int?,
    val contentLength: Long?,
    val isAudioOnly: Boolean,
    val isVideoOnly: Boolean,
    val isMuxed: Boolean,
    val codec: String? = null
) {
    val isProgressive: Boolean get() = isMuxed
}

/** Caption/subtitle track. */
data class CaptionTrack(
    val baseUrl: String,
    val languageCode: String?,
    val name: String?,
    val kind: String?
)

/** Full video metadata + streams. */
data class VideoInfo(
    val id: String,
    val title: String?,
    val author: String?,
    val channelId: String?,
    val lengthSeconds: Long?,
    val viewCount: Long?,
    val isLive: Boolean,
    val description: String?,
    val thumbnailUrl: String?,
    val streams: List<Stream>,
    val captions: List<CaptionTrack>,
    val clientUsed: String,
    val usedPoToken: Boolean
)

/** Which client to use. */
enum class ClientId(val label: String) {
    VISIONOS("VISIONOS"),
    WEB_EMBEDDED("WEB_EMBEDDED_PLAYER"),
    TVHTML5_DOWNGRADED("TVHTML5_DOWNGRADED"),
    MWEB("MWEB"),
    WEB("WEB")
}

/** PO token type. */
enum class PoTokenType { CONTENT, SESSION }

/** Result of a PO token mint. */
data class PoToken(
    val token: String,
    val type: PoTokenType,
    val binding: String,      // videoId or visitorData
    val client: ClientId,
    val expiresAtMs: Long
) {
    fun isExpired(nowMs: Long = System.currentTimeMillis()) = nowMs >= expiresAtMs
}

/** Errors with classification for fallback decisions. */
sealed class YtLinkException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class BadUrl(msg: String) : YtLinkException(msg)
    class Network(msg: String, cause: Throwable? = null) : YtLinkException(msg, cause)
    class Extraction(msg: String, cause: Throwable? = null) : YtLinkException(msg, cause)
    class Playability(val status: String, val reason: String?) : YtLinkException("Playability $status: $reason")
    class BotCheck(reason: String?) : YtLinkException("Bot/attestation check: $reason")
    class AgeRestricted(reason: String?) : YtLinkException("Age restricted: $reason")
    class LoginRequired(reason: String?) : YtLinkException("Login required: $reason")
    class JsChallenge(msg: String, cause: Throwable? = null) : YtLinkException(msg, cause)
    class PoTokenError(msg: String, cause: Throwable? = null) : YtLinkException(msg, cause)
    class NotFound(msg: String) : YtLinkException(msg)
}

data class YtLinkOptions(
    /** Try to mint a PO token locally via hidden WebView when needed. */
    val enablePoToken: Boolean = true,
    /** Preferred client order. Default is the safe ladder (no-POT first). */
    val clientLadder: List<ClientId> = listOf(
        ClientId.VISIONOS,
        ClientId.WEB_EMBEDDED,
        ClientId.TVHTML5_DOWNGRADED,
        ClientId.MWEB,
        ClientId.WEB
    ),
    /** Connect/read timeout ms for HTTP. */
    val timeoutMs: Long = 20_000,
    /** Optional proxy host:port not handled here; configure OkHttp externally if needed. */
    val userAgentOverride: String? = null,
    /** Cache the preprocessed player for this many ms (default 6h). */
    val playerCacheTtlMs: Long = 6 * 60 * 60 * 1000L,
    /** Po token TTL fallback ms (default 10h; server may report shorter). */
    val poTokenTtlMs: Long = 10 * 60 * 60 * 1000L,
    /** When true, only return formats that already have a usable URL. */
    val decipherUrls: Boolean = true
)

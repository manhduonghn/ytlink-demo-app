package io.ytlink.core

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * YtLink - a no-self-hosted-server YouTube link parser for 3rd-party Android apps.
 *
 * What it does:
 *  - Resolves YouTube URLs to video IDs.
 *  - Calls YouTube InnerTube endpoints directly (no intermediary server).
 *  - Deciphers `sig` and solves `n` throttling using yt-dlp/ejs (Unlicense) in a hidden WebView.
 *  - Optionally mints a WEB PO token locally via hidden WebView (BotGuard) for WEB/MWEB clients.
 *
 * Strategy (2026):
 *  1. VISIONOS - no JS, no PO token (normal VOD). Fast path.
 *  2. WEB_EMBEDDED - JS required, no PO token (needs embed identity / sts).
 *  3. TVHTML5_DOWNGRADED - JS required, usually no PO token.
 *  4. MWEB/WEB - JS required, may need content-bound PO token.
 *
 * Usage:
 *   val yt = YtLink(context)
 *   val info = yt.video("https://www.youtube.com/watch?v=dQw4w9WgXcQ")
 *   val best = info.streams.filter { it.isMuxed }.maxByOrNull { it.height ?: 0 }
 *   // play best.url
 *   yt.release()
 */
class YtLink(
    private val context: Context,
    private val options: YtLinkOptions = YtLinkOptions(),
    private val httpClient: OkHttpClient = Http.client(options.timeoutMs)
) {
    private val playerJsFetcher = PlayerJsFetcher(httpClient)

    // Lazy WebView-backed evaluator/solver (created on demand, main thread)
    private val evalLock = Any()
    @Volatile private var evaluator: WebViewJsEvaluator? = null
    @Volatile private var solver: JsSolver? = null
    @Volatile private var minter: PoTokenMinter? = null

    private val poTokenCache = ConcurrentHashMap<String, PoToken>() // key: type|client|binding

    /** Resolve a URL or raw id to a [VideoRef]. */
    fun resolve(input: String): VideoRef = YouTubeUrlResolver.resolve(input)

    /** Fetch metadata + playable streams for a video URL or id. */
    suspend fun video(urlOrId: String): VideoInfo = withContext(Dispatchers.IO) {
        val ref = resolve(urlOrId)
        videoById(ref.videoId)
    }

    /** Fetch metadata + playable streams for a video id. */
    suspend fun videoById(videoId: String): VideoInfo = withContext(Dispatchers.IO) {
        var lastErr: Throwable? = null
        val visitor = fetchVisitorData() // best-effort

        for (clientId in options.clientLadder) {
            val def = Clients.defOf(clientId)
            try {
                val info = tryClient(videoId, def, visitor)
                if (info.streams.isNotEmpty() || info.clientUsed.isNotEmpty()) return@withContext info
            } catch (t: Throwable) {
                lastErr = t
                // fall through to next client on recoverable errors
                when (t) {
                    is YtLinkException.BadUrl -> throw t
                    is YtLinkException.BotCheck,
                    is YtLinkException.AgeRestricted,
                    is YtLinkException.LoginRequired,
                    is YtLinkException.Playability,
                    is YtLinkException.Extraction,
                    is YtLinkException.JsChallenge,
                    is YtLinkException.PoTokenError,
                    is YtLinkException.Network -> {
                        // try next
                    }
                    else -> {
                        // unknown; try next but remember
                    }
                }
            }
        }
        throw lastErr ?: YtLinkException.Extraction("No playable streams found for $videoId")
    }

    private suspend fun tryClient(videoId: String, def: Clients.ClientDef, visitorData: String?): VideoInfo {
        // 1. get player context (sts / player url) for clients that need JS
        val needsJs = def.id != ClientId.VISIONOS
        var playerInfo: PlayerJsFetcher.PlayerInfo? = null
        if (needsJs) {
            playerInfo = runCatching { playerJsFetcher.resolvePlayerUrlFromEmbed(videoId) }.getOrElse {
                runCatching { playerJsFetcher.resolvePlayerUrlFromWatch(videoId) }.getOrNull()
            }
        }

        val sts = playerInfo?.signatureTimestamp
        val effectiveVisitor = visitorData ?: playerInfo?.visitorData

        // 2. PO token if needed
        var contentPoToken: String? = null
        var usedPo = false
        if (def.needsPoToken && options.enablePoToken) {
            contentPoToken = runCatching {
                getOrMintPoToken(videoId = videoId, visitorData = effectiveVisitor, client = def.id).token
            }.getOrNull()
            usedPo = contentPoToken != null
        }

        // 3. build body and call /player
        val body = Clients.buildPlayerBody(
            videoId = videoId,
            def = def,
            visitorData = effectiveVisitor,
            signatureTimestamp = sts,
            contentPoToken = contentPoToken
        )
        // WEB_EMBEDDED needs embedUrl in context
        if (def.id == ClientId.WEB_EMBEDDED) {
            val ctx = body.getJSONObject("context")
            val thirdParty = JSONObject().put("embedUrl", "https://www.youtube.com/embed/$videoId")
            ctx.put("thirdParty", thirdParty)
        }

        val headers = Clients.headers(def, visitorData = effectiveVisitor)
        val responseBody = Http.postJson(httpClient, Clients.playerUrl(def), body.toString(), headers)
        val parsed = InnerTubeParser.parse(responseBody)

        // 4. playability handling
        if (parsed.playabilityStatus != "OK") {
            val reason = parsed.playabilityReason ?: ""
            val s = (parsed.playabilityStatus ?: "").uppercase()
            when {
                s.contains("LOGIN") -> throw YtLinkException.LoginRequired(reason)
                s.contains("AGE") || reason.contains("age", true) -> throw YtLinkException.AgeRestricted(reason)
                reason.contains("bot", true) || reason.contains("Sign in to confirm", true) -> throw YtLinkException.BotCheck(reason)
                parsed.formats.isEmpty() && parsed.adaptiveFormats.isEmpty() && parsed.hlsManifestUrl.isNullOrBlank() ->
                    throw YtLinkException.Playability(s, reason)
            }
            // else continue and try to parse whatever we got
        }

        // 5. gather formats
        val allFormats = (parsed.formats + parsed.adaptiveFormats).toMutableList()

        // Live HLS shortcut
        if (allFormats.isEmpty() && !parsed.hlsManifestUrl.isNullOrBlank()) {
            val hlsStream = Stream(
                url = parsed.hlsManifestUrl,
                itag = null,
                mimeType = "application/vnd.apple.mpegurl",
                qualityLabel = "live",
                audioQuality = null,
                bitrate = null,
                width = null,
                height = null,
                fps = null,
                contentLength = null,
                isAudioOnly = false,
                isVideoOnly = false,
                isMuxed = true,
                codec = null
            )
            return toVideoInfo(videoId, parsed, listOf(hlsStream), def, usedPo)
        }

        if (allFormats.isEmpty()) {
            // serverAbrStreamingUrl present but no direct formats: we can't do SABR in this minimal impl.
            if (!parsed.serverAbrStreamingUrl.isNullOrBlank()) {
                throw YtLinkException.Extraction("SABR-only response (serverAbrStreamingUrl) for ${def.id}; SABR not implemented in this build")
            }
            throw YtLinkException.Extraction("No formats returned by ${def.id} (${parsed.playabilityStatus}: ${parsed.playabilityReason})")
        }

        // 6. decipher/unscramble if needed
        val finalStreams: List<Stream> = if (needsJs && options.decipherUrls) {
            val playerUrl = playerInfo?.playerUrl
                ?: throw YtLinkException.Extraction("No player JS URL available for ${def.id}")
            ensureSolver()
            val cipher = Cipher(solver!!, playerJsFetcher)
            cipher.decipherFormats(allFormats, playerUrl).filter { it.url.isNotBlank() }
        } else {
            allFormats.map { it.toStream(resolvedUrl = it.url) }.filter { it.url.isNotBlank() }
        }

        if (finalStreams.isEmpty()) {
            throw YtLinkException.Extraction("All formats lost after decipher for ${def.id}")
        }

        return toVideoInfo(videoId, parsed, finalStreams, def, usedPo)
    }

    private fun toVideoInfo(
        videoId: String,
        parsed: InnerTubeParser.PlayerResponse,
        streams: List<Stream>,
        def: Clients.ClientDef,
        usedPo: Boolean
    ): VideoInfo {
        return VideoInfo(
            id = videoId,
            title = parsed.title,
            author = parsed.author,
            channelId = parsed.channelId,
            lengthSeconds = parsed.lengthSeconds,
            viewCount = parsed.viewCount,
            isLive = parsed.isLive,
            description = parsed.description,
            thumbnailUrl = parsed.thumbnailUrl,
            streams = streams.sortedByDescending { (it.height ?: 0) * 1000 + (it.bitrate ?: 0) },
            captions = parsed.captions,
            clientUsed = def.id.label,
            usedPoToken = usedPo
        )
    }

    private fun ensureSolver() {
        if (solver != null) return
        synchronized(evalLock) {
            if (solver != null) return
            val eval = WebViewJsEvaluator(context.applicationContext)
            evaluator = eval
            val bundle = loadAsset("yt.solver.core.min.js")
            solver = JsSolver(eval, bundle)
        }
    }

    private fun ensureMinter() {
        if (minter != null) return
        synchronized(evalLock) {
            if (minter != null) return
            minter = PoTokenMinter(context.applicationContext)
        }
    }

    private fun loadAsset(name: String): String {
        return context.assets.open(name).bufferedReader().use { it.readText() }
    }

    private suspend fun getOrMintPoToken(videoId: String, visitorData: String?, client: ClientId): PoToken {
        val binding = videoId // content-bound for GVS
        val key = "CONTENT|${client.label}|$binding"
        val cached = poTokenCache[key]
        if (cached != null && !cached.isExpired()) return cached

        ensureMinter()
        val token = minter!!.mint(
            contentBinding = binding,
            visitorData = visitorData,
            ttlMs = options.poTokenTtlMs,
            type = PoTokenType.CONTENT,
            client = client
        )
        poTokenCache[key] = token
        return token
    }

    private fun fetchVisitorData(): String? {
        return runCatching {
            val body = Http.postJson(
                httpClient,
                "https://www.youtube.com/youtubei/v1/visitor_id?prettyPrint=false&key=AIzaSyAO_FJ2SlqU8Q4STEHLGCilw_Y9_11qcW8",
                """{"context":{"client":{"clientName":"WEB","clientVersion":"2.20260310.01.00","hl":"en","gl":"US"}}}""",
                mapOf("Content-Type" to "application/json", "User-Agent" to "Mozilla/5.0")
            )
            val json = JSONObject(body)
            // response: { "responseContext": { "visitorData": "..." } } or similar
            json.optJSONObject("responseContext")?.optString("visitorData", null)
                ?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    /** Release WebView resources. Call when done. */
    fun release() {
        evaluator?.release()
        evaluator = null
        solver = null
        minter?.release()
        minter = null
    }

    companion object {
        /** Convenience: quick check whether a URL looks like YouTube. */
        fun isYouTubeUrl(url: String): Boolean = runCatching { YouTubeUrlResolver.resolve(url) }.isSuccess
    }
}

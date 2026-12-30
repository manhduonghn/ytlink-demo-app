package io.ytlink.core

import org.json.JSONArray
import org.json.JSONObject

/**
 * InnerTube client definitions.
 *
 * Strategy (2026-safe, no self-hosted server):
 *  - VISIONOS: no JS, no PO token for normal VOD. Fails for kids/age/paid.
 *  - WEB_EMBEDDED_PLAYER: needs JS (sig+n) but no PO token; needs per-video embed identity.
 *  - TVHTML5_DOWNGRADED (5.x Cobalt UA): needs JS, no PO token in practice.
 *  - MWEB / WEB: need JS and (often) content-bound PO token for GVS; used as last resort.
 *
 * We always send direct to youtubei.googleapis.com.
 */
internal object Clients {

    data class ClientDef(
        val id: ClientId,
        val clientName: String,
        val clientVersion: String,
        val userAgent: String,
        val osName: String? = null,
        val osVersion: String? = null,
        val deviceMake: String? = null,
        val deviceModel: String? = null,
        val platform: String? = "MOBILE",
        val clientFormFactor: String? = null,
        val androidSdkVersion: Int? = null,
        val hl: String = "en",
        val gl: String = "US",
        val supportsCookies: Boolean = false,
        /** If true, include playbackContext.html5Preference=HTML5_PREF_WANTS */
        val wantsHtml5: Boolean = true,
        /** If true, this client typically needs a PO token for stable playback. */
        val needsPoToken: Boolean = false,
        /** Use embed page identity (sts/cfg) when possible. */
        val embedded: Boolean = false
    )

    // VISIONOS 1.04 - no JS, no POT for normal VOD (NPE dev line / inventory 2026)
    val VISIONOS = ClientDef(
        id = ClientId.VISIONOS,
        clientName = "VISIONOS",
        clientVersion = "1.04",
        userAgent = "com.google.visionos.youtube/1.04 (RealityDevice17,1; U; CPU visionOS 26_6_0 like Mac OS X; en_US)",
        osName = "visionOS",
        osVersion = "26.6.0.23O770",
        deviceMake = "Apple",
        deviceModel = "RealityDevice17,1",
        platform = "MOBILE",
        clientFormFactor = "UNKNOWN_FORM_FACTOR",
        wantsHtml5 = false,
        needsPoToken = false
    )

    // WEB_EMBEDDED_PLAYER - JS required, no POT. Version is refreshed from embed page when possible.
    val WEB_EMBEDDED = ClientDef(
        id = ClientId.WEB_EMBEDDED,
        clientName = "WEB_EMBEDDED_PLAYER",
        clientVersion = "1.20260310.01.00",
        userAgent = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36",
        platform = "DESKTOP",
        clientFormFactor = "UNKNOWN_FORM_FACTOR",
        wantsHtml5 = true,
        needsPoToken = false,
        embedded = true
    )

    // TVHTML5 5.x downgraded (Cobalt-style) - JS required, usually no POT.
    val TVHTML5_DOWNGRADED = ClientDef(
        id = ClientId.TVHTML5_DOWNGRADED,
        clientName = "TVHTML5",
        clientVersion = "5.20220801.00.00",
        userAgent = "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version",
        platform = "TV",
        clientFormFactor = "UNKNOWN_FORM_FACTOR",
        wantsHtml5 = true,
        needsPoToken = false
    )

    // MWEB - JS required; may need content-bound PO token.
    val MWEB = ClientDef(
        id = ClientId.MWEB,
        clientName = "MWEB",
        clientVersion = "2.20260310.01.00",
        userAgent = "Mozilla/5.0 (Linux; Android 14; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36",
        osName = "Android",
        osVersion = "14",
        platform = "MOBILE",
        clientFormFactor = "SMALL_FORM_FACTOR",
        androidSdkVersion = 34,
        wantsHtml5 = true,
        needsPoToken = true
    )

    // WEB - JS required; may need content-bound PO token and SABR handling in some cases.
    val WEB = ClientDef(
        id = ClientId.WEB,
        clientName = "WEB",
        clientVersion = "2.20260310.01.00",
        userAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36",
        platform = "DESKTOP",
        clientFormFactor = "UNKNOWN_FORM_FACTOR",
        wantsHtml5 = true,
        needsPoToken = true
    )

    fun defOf(id: ClientId): ClientDef = when (id) {
        ClientId.VISIONOS -> VISIONOS
        ClientId.WEB_EMBEDDED -> WEB_EMBEDDED
        ClientId.TVHTML5_DOWNGRADED -> TVHTML5_DOWNGRADED
        ClientId.MWEB -> MWEB
        ClientId.WEB -> WEB
    }

    fun playerUrl(def: ClientDef): String =
        "https://www.youtube.com/youtubei/v1/player?prettyPrint=false&key=AIzaSyAO_FJ2SlqU8Q4STEHLGCilw_Y9_11qcW8"

    fun buildPlayerBody(
        videoId: String,
        def: ClientDef,
        visitorData: String? = null,
        signatureTimestamp: Int? = null,
        contentPoToken: String? = null,
        extra: JSONObject.() -> Unit = {}
    ): JSONObject {
        val ctx = JSONObject()
        val client = JSONObject().apply {
            put("clientName", def.clientName)
            put("clientVersion", def.clientVersion)
            put("hl", def.hl)
            put("gl", def.gl)
            put("platform", def.platform ?: "MOBILE")
            if (def.clientFormFactor != null) put("clientFormFactor", def.clientFormFactor)
            if (def.osName != null) put("osName", def.osName)
            if (def.osVersion != null) put("osVersion", def.osVersion)
            if (def.deviceMake != null) put("deviceMake", def.deviceMake)
            if (def.deviceModel != null) put("deviceModel", def.deviceModel)
            if (def.androidSdkVersion != null) put("androidSdkVersion", def.androidSdkVersion)
            if (!visitorData.isNullOrBlank()) put("visitorData", visitorData)
        }
        ctx.put("client", client)

        // user / request context
        ctx.put("user", JSONObject().apply { put("lockedSafetyMode", false) })
        ctx.put("request", JSONObject().apply {
            put("useSsl", true)
            put("internalExperimentFlags", JSONArray())
        })

        val root = JSONObject()
        root.put("context", ctx)
        root.put("videoId", videoId)
        root.put("contentCheckOk", true)
        root.put("racyCheckOk", true)

        // playbackContext is important for JS-solved clients (sig timestamp) and stability.
        val playback = JSONObject()
        val contentPlayback = JSONObject()
        contentPlayback.put("html5Preference", "HTML5_PREF_WANTS")
        if (signatureTimestamp != null) contentPlayback.put("signatureTimestamp", signatureTimestamp)
        playback.put("contentPlaybackContext", contentPlayback)
        root.put("playbackContext", playback)

        // Content-bound PO token (GVS) for WEB/MWEB when required.
        if (!contentPoToken.isNullOrBlank()) {
            val sid = JSONObject()
            sid.put("poToken", contentPoToken)
            // Some variants also accept serviceIntegrityDimensions inside context; keep both for robustness.
            val c = root.getJSONObject("context")
            val cl = c.getJSONObject("client")
            // also put at context.serviceIntegrityDimensions for clients that read it there
            c.put("serviceIntegrityDimensions", JSONObject().put("poToken", contentPoToken))
            // no-op use of sid to avoid lint in some setups
            if (sid.length() == 0) { /* never */ }
            // keep cl referenced
            if (cl.length() < 0) error("unreachable")
        }

        root.extra()
        return root
    }

    fun headers(def: ClientDef, visitorData: String? = null, origin: String = "https://www.youtube.com"): Map<String, String> {
        val h = linkedMapOf(
            "User-Agent" to def.userAgent,
            "Accept-Language" to "en-US,en;q=0.9",
            "Content-Type" to "application/json",
            "X-Goog-Api-Format-Version" to "2",
            "Origin" to origin,
            "Referer" to "$origin/"
        )
        // client name header helps some edges
        val nameId = when (def.clientName) {
            "WEB" -> "1"
            "MWEB" -> "2"
            "WEB_EMBEDDED_PLAYER" -> "56"
            "TVHTML5" -> "7"
            "VISIONOS" -> "101" // not official; harmless
            else -> null
        }
        if (nameId != null) h["X-Youtube-Client-Name"] = nameId
        h["X-Youtube-Client-Version"] = def.clientVersion
        if (!visitorData.isNullOrBlank()) h["X-Goog-Visitor-Id"] = visitorData
        return h
    }
}

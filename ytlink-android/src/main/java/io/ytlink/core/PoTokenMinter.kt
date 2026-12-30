package io.ytlink.core

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Local PO token minter using a hidden WebView (real browser env for BotGuard).
 *
 * This avoids any self-hosted server: the WebView talks directly to YouTube/Google endpoints
 * (att/get, /api/jnn/v1/GenerateIT) and runs BotGuard JS locally.
 *
 * Minting is bound to a contentBinding:
 *  - for WEB/MWEB GVS content-bound tokens: contentBinding = videoId
 *  - for session/cold-start tokens: contentBinding = visitorData
 *
 * NOTE: Web PoToken is only meaningful for WEB/MWEB clients. Do not use it for ANDROID/IOS.
 */
class PoTokenMinter(
    private val context: Context,
    private val htmlAssetName: String = "po_token_minter.html"
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val webViewRef = AtomicReference<WebView?>(null)
    private val ready = AtomicBoolean(false)
    private val readyLatch = CountDownLatch(1)
    @Volatile private var initError: Throwable? = null

    /** Public bridge so WebView reflection can access annotated methods. */
    class PoTokenBridge(
        private val onOk: (String) -> Unit,
        private val onErr: (String) -> Unit
    ) {
        private val done = AtomicBoolean(false)
        @JavascriptInterface
        fun onResult(json: String) { if (done.compareAndSet(false, true)) onOk(json) }
        @JavascriptInterface
        fun onError(json: String) { if (done.compareAndSet(false, true)) onErr(json) }
    }

    private suspend fun ensureInit() {
        if (webViewRef.get() != null) {
            if (!ready.get()) {
                withContext(Dispatchers.IO) { readyLatch.await(15, TimeUnit.SECONDS) }
            }
            initError?.let { throw YtLinkException.PoTokenError("WebView init failed", it) }
            return
        }
        suspendCancellableCoroutine<Unit> { cont ->
            val runnable = Runnable {
                try {
                    val wv = WebView(context.applicationContext)
                    val s: WebSettings = wv.settings
                    @Suppress("SetJavaScriptEnabled")
                    s.javaScriptEnabled = true
                    s.domStorageEnabled = true
                    s.allowFileAccess = false
                    s.allowContentAccess = false
                    wv.webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView?, url: String?) {
                            if (ready.compareAndSet(false, true)) {
                                readyLatch.countDown()
                                if (cont.isActive) cont.resume(Unit) {}
                            }
                        }
                    }
                    val html = context.assets.open(htmlAssetName).bufferedReader().use { it.readText() }
                    webViewRef.set(wv)
                    wv.loadDataWithBaseURL("https://www.youtube.com/", html, "text/html", "utf-8", null)
                } catch (t: Throwable) {
                    initError = t
                    readyLatch.countDown()
                    if (cont.isActive) cont.resumeWithException(YtLinkException.PoTokenError("WebView init failed", t))
                }
            }
            if (Looper.myLooper() == Looper.getMainLooper()) runnable.run() else mainHandler.post(runnable)
        }
        initError?.let { throw YtLinkException.PoTokenError("WebView init failed", it) }
        if (webViewRef.get() == null) throw YtLinkException.PoTokenError("WebView not created")
    }

    /**
     * Mint a PO token. Must be called from a coroutine; uses main thread for WebView.
     */
    suspend fun mint(
        contentBinding: String,
        visitorData: String? = null,
        ttlMs: Long = 10 * 60 * 60 * 1000L,
        type: PoTokenType = PoTokenType.CONTENT,
        client: ClientId = ClientId.WEB
    ): PoToken = withTimeout(60_000) {
        withContext(Dispatchers.Main) {
            ensureInit()
            val wv = webViewRef.get() ?: throw YtLinkException.PoTokenError("WebView missing")
            val cfg = JSONObject().apply {
                put("contentBinding", contentBinding)
                if (!visitorData.isNullOrBlank()) put("visitorData", visitorData)
                put("requestKey", "O43z0dpjhgX20SCx4KAo")
                put("descramble", true)
            }
            val resultJson = suspendCancellableCoroutine<String> { cont ->
                val bridge = PoTokenBridge(
                    onOk = { json -> if (cont.isActive) cont.resume(json) },
                    onErr = { json -> if (cont.isActive) cont.resume(json) }
                )
                wv.addJavascriptInterface(bridge, "YtlinkPoTokenBridge")
                // Pass config as a JS string literal, then parse inside the page.
                val script = "window.YtlinkPoToken.mint(${JSONObject.quote(cfg.toString())});"
                wv.evaluateJavascript(script) { value ->
                    // Fallback: if bridge wasn't called, use the returned string.
                    if (cont.isActive) {
                        val decoded = try {
                            if (value != null && value.startsWith("\"")) {
                                org.json.JSONArray("[$value]").getString(0)
                            } else null
                        } catch (_: Throwable) { null }
                        if (decoded != null && decoded.contains("\"ok\"")) {
                            cont.resume(decoded)
                        }
                        // Otherwise wait for bridge callback.
                    }
                }
                cont.invokeOnCancellation { runCatching { wv.removeJavascriptInterface("YtlinkPoTokenBridge") } }
            }
            val obj = runCatching { JSONObject(resultJson) }.getOrElse {
                throw YtLinkException.PoTokenError("Bad mint result: ${resultJson.take(400)}")
            }
            if (!obj.optBoolean("ok", false)) {
                throw YtLinkException.PoTokenError("Mint failed: ${obj.optString("error").take(800)}")
            }
            val res = obj.getJSONObject("result")
            val token = res.getString("poToken")
            val ttlSecs = res.optLong("integrityTokenTtlSecs", ttlMs / 1000)
            val expiresAt = System.currentTimeMillis() + (ttlSecs.coerceAtLeast(60) * 1000L) - 60_000L
            PoToken(
                token = token,
                type = type,
                binding = contentBinding,
                client = client,
                expiresAtMs = expiresAt
            )
        }
    }

    fun release() {
        val wv = webViewRef.getAndSet(null) ?: return
        mainHandler.post {
            try {
                wv.stopLoading()
                wv.removeJavascriptInterface("YtlinkPoTokenBridge")
                wv.destroy()
            } catch (_: Throwable) {}
        }
    }
}

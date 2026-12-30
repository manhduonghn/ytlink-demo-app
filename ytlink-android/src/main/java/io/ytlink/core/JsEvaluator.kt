package io.ytlink.core

import android.os.Handler
import android.os.Looper
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Abstraction for evaluating JavaScript. On Android use [WebViewJsEvaluator].
 * This lets the core be tested with a fake evaluator on JVM.
 */
interface JsEvaluator {
    /** Evaluate [script] and return the string result (JSON/string). */
    suspend fun evaluate(script: String): String
    fun release()
}

/**
 * Evaluates JS using a hidden Android WebView. Must be created on the main thread.
 *
 * The EJS solver bundle (yt.solver.core.min.js) is loaded once; then [evaluate] runs
 * arbitrary JS in that context.
 */
class WebViewJsEvaluator(
    private val context: android.content.Context,
    private val baseHtml: String = DEFAULT_BASE_HTML
) : JsEvaluator {

    private val ready = AtomicBoolean(false)
    private val readyLatch = CountDownLatch(1)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val webViewRef = AtomicReference<WebView?>(null)
    @Volatile private var initError: Throwable? = null

    init {
        val initRunnable = Runnable {
            try {
                val wv = WebView(context.applicationContext)
                val s: WebSettings = wv.settings
                @Suppress("SetJavaScriptEnabled")
                s.javaScriptEnabled = true
                s.domStorageEnabled = false
                s.allowFileAccess = false
                s.allowContentAccess = false
                wv.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, url: String?) {
                        if (ready.compareAndSet(false, true)) readyLatch.countDown()
                    }
                }
                wv.loadDataWithBaseURL("https://www.youtube.com/", baseHtml, "text/html", "utf-8", null)
                webViewRef.set(wv)
            } catch (t: Throwable) {
                initError = t
                readyLatch.countDown()
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) initRunnable.run() else mainHandler.post(initRunnable)
    }

    private fun ensureReady(timeoutMs: Long = 10_000) {
        if (!ready.get()) {
            readyLatch.await(timeoutMs, TimeUnit.MILLISECONDS)
        }
        initError?.let { throw YtLinkException.JsChallenge("WebView init failed", it) }
        if (webViewRef.get() == null) throw YtLinkException.JsChallenge("WebView not ready")
    }

    override suspend fun evaluate(script: String): String = suspendCancellableCoroutine { cont ->
        try {
            ensureReady()
        } catch (t: Throwable) {
            cont.resumeWithException(t); return@suspendCancellableCoroutine
        }
        val wv = webViewRef.get()!!
        // Use indirect eval so top-level var/function declarations land in global scope.
        // The script's completion value is returned.
        val wrapped = """
            (function(){
              try {
                var __r = (0,eval)(${JSONObject.quote(script)});
                if (typeof __r === 'string') return __r;
                return JSON.stringify(__r);
              } catch(e) {
                return JSON.stringify({__ytlink_error: String(e), __stack: String(e && e.stack || '')});
              }
            })();
        """.trimIndent()
        mainHandler.post {
            try {
                wv.evaluateJavascript(wrapped) { value ->
                    val unwrapped = decodeJsStringResult(value)
                    val err = try {
                        val o = JSONObject(unwrapped)
                        if (o.has("__ytlink_error")) o.optString("__ytlink_error") + "\n" + o.optString("__stack") else null
                    } catch (_: Throwable) { null }
                    if (err != null) {
                        if (cont.isActive) cont.resumeWithException(YtLinkException.JsChallenge(err))
                    } else {
                        if (cont.isActive) cont.resume(unwrapped)
                    }
                }
            } catch (t: Throwable) {
                if (cont.isActive) cont.resumeWithException(YtLinkException.JsChallenge("evaluateJavascript failed", t))
            }
        }
    }

    override fun release() {
        val wv = webViewRef.getAndSet(null) ?: return
        mainHandler.post {
            try { wv.stopLoading(); wv.destroy() } catch (_: Throwable) {}
        }
    }

    companion object {
        /** Minimal page with a real origin; solver bundle is injected separately. */
        const val DEFAULT_BASE_HTML = """<!DOCTYPE html><html><head><meta charset="utf-8"><title>ytlink</title></head><body></body></html>"""

        internal fun decodeJsStringResult(value: String?): String {
            if (value == null || value == "null") return "null"
            // value is a JSON string literal when returning a string, or raw JSON/object literal otherwise
            return try {
                if (value.length >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
                    JSONArray("[$value]").getString(0)
                } else {
                    value
                }
            } catch (_: Throwable) {
                value
            }
        }
    }
}

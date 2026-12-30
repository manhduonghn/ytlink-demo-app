package io.ytlink.core

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * Solves YouTube `n` throttling and `sig` cipher challenges using the yt-dlp/ejs
 * core solver bundle (Unlicense) executed inside a [JsEvaluator] (WebView on Android).
 *
 * Contract (ejs main):
 *   input:  { type:"player", player:"<base.js>", requests:[{type:"n"|"sig", challenges:[...]}] }
 *   output: { responses:[{type:"result", data:{...}} | {type:"error", error:"..."}] }
 */
class JsSolver(
    private val evaluator: JsEvaluator,
    private val solverBundleJs: String
) {
    private val mutex = Mutex()
    @Volatile private var bundleLoaded = false

    // cache preprocessed player by hash(url or content) to avoid re-parsing base.js
    private val preprocessedCache = ConcurrentHashMap<String, String>()

    private suspend fun ensureBundle() {
        if (bundleLoaded) return
        mutex.withLock {
            if (bundleLoaded) return
            // The bundle defines `var jsc = (()=>{ ... return {default: main}; })()` in global scope.
            val loadScript = """
                (function(){
                  $solverBundleJs
                  ;
                  if (typeof jsc === 'undefined' || !jsc || typeof jsc.default !== 'function') {
                    throw new Error('yt-dlp ejs solver bundle did not expose jsc.default');
                  }
                  return true;
                })();
            """.trimIndent()
            evaluator.evaluate(loadScript)
            bundleLoaded = true
        }
    }

    suspend fun solveNAndSig(
        playerJs: String,
        playerCacheKey: String,
        nChallenges: List<String>,
        sigChallenges: List<String>
    ): Pair<Map<String, String>, Map<String, String>> {
        if (nChallenges.isEmpty() && sigChallenges.isEmpty()) return emptyMap<String, String>() to emptyMap()
        ensureBundle()
        val reqs = JSONArray()
        val indexN = if (nChallenges.isNotEmpty()) {
            reqs.length().also {
                reqs.put(JSONObject().apply { put("type", "n"); put("challenges", JSONArray(nChallenges.distinct())) })
            }
        } else -1
        val indexSig = if (sigChallenges.isNotEmpty()) {
            reqs.length().also {
                reqs.put(JSONObject().apply { put("type", "sig"); put("challenges", JSONArray(sigChallenges.distinct())) })
            }
        } else -1
        val obj = request(playerJs, playerCacheKey, reqs)
        val n = if (indexN >= 0) extractResponseMap(obj, indexN) else emptyMap()
        val sig = if (indexSig >= 0) extractResponseMap(obj, indexSig) else emptyMap()
        val pre = obj.optString("preprocessed_player", null)
        if (!pre.isNullOrEmpty()) preprocessedCache[playerCacheKey] = pre
        return n to sig
    }

    private suspend fun request(playerJs: String, playerCacheKey: String, reqs: JSONArray): JSONObject {
        val cached = preprocessedCache[playerCacheKey]
        val input = JSONObject().apply {
            if (cached != null) {
                put("type", "preprocessed")
                put("preprocessed_player", cached)
            } else {
                put("type", "player")
                put("player", playerJs)
            }
            put("requests", reqs)
        }
        val raw = runSolver(input)
        val obj = runCatching { JSONObject(raw) }.getOrElse {
            throw YtLinkException.JsChallenge("Solver returned non-JSON: ${raw.take(300)}")
        }
        // retry on preprocessed failure
        if (obj.optString("type") == "error" && cached != null) {
            preprocessedCache.remove(playerCacheKey)
            val input2 = JSONObject().apply {
                put("type", "player")
                put("player", playerJs)
                put("requests", reqs)
            }
            val raw2 = runSolver(input2)
            return runCatching { JSONObject(raw2) }.getOrElse {
                throw YtLinkException.JsChallenge("Solver returned non-JSON: ${raw2.take(300)}")
            }
        }
        val pre = obj.optString("preprocessed_player", null)
        if (!pre.isNullOrEmpty()) preprocessedCache[playerCacheKey] = pre
        return obj
    }

    private suspend fun runSolver(input: JSONObject): String {
        // Pass input as a JSON string literal to avoid injection issues.
        val inputJson = JSONObject.quote(input.toString())
        val script = """
            (function(){
              var __input = JSON.parse($inputJson);
              var __out = jsc.default(__input);
              return JSON.stringify(__out);
            })();
        """.trimIndent()
        return evaluator.evaluate(script)
    }

    private fun extractResponseMap(obj: JSONObject, index: Int): Map<String, String> {
        if (obj.optString("type") == "error") {
            throw YtLinkException.JsChallenge("Solver error: ${obj.optString("error")}")
        }
        val responses = obj.optJSONArray("responses") ?: return emptyMap()
        if (index >= responses.length()) return emptyMap()
        val r = responses.optJSONObject(index) ?: return emptyMap()
        if (r.optString("type") == "error") {
            throw YtLinkException.JsChallenge("Solver response error: ${r.optString("error")}")
        }
        val data = r.optJSONObject("data") ?: return emptyMap()
        val out = mutableMapOf<String, String>()
        for (k in data.keys()) {
            val v = data.optString(k, null)
            if (v != null) out[k] = v
        }
        return out
    }
}

package io.ytlink.core

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Applies YouTube URL signature/n transformations.
 *
 * - "sig" cipher: sometimes the URL contains `s=` and a `sp` (usually "sig" or "lsig").
 *   We must decipher `s` using base.js "sig" function and set `sp=deciphered`.
 * - "n" throttling: URLs contain `n=` parameter; we must transform it with base.js "n" function
 *   and replace `n` to avoid throttling/403.
 */
internal class Cipher(
    private val solver: JsSolver,
    private val playerJsFetcher: PlayerJsFetcher
) {

    suspend fun decipherFormats(
        formats: List<MutableFormat>,
        playerJsUrl: String
    ): List<MutableFormat> {
        if (formats.isEmpty()) return emptyList()
        val needsN = mutableListOf<Pair<Int, String>>() // index to n
        val needsSig = mutableListOf<Triple<Int, String, String>>() // index, s, sp
        val parsed = formats.map { UrlTools.parse(it.url) }

        parsed.forEachIndexed { i, u ->
            val n = u.param("n")
            if (!n.isNullOrEmpty()) needsN += i to n
            val s = u.param("s")
            if (!s.isNullOrEmpty()) {
                val sp = u.param("sp") ?: "sig"
                needsSig += Triple(i, s, sp)
            }
        }

        if (needsN.isEmpty() && needsSig.isEmpty()) {
            return formats.map { it.toStream(resolvedUrl = it.url) }
        }

        val playerJs = playerJsFetcher.getPlayerJs(playerJsUrl)
        val cacheKey = playerJsUrl

        val (nMap, sigMap) = solver.solveNAndSig(
            playerJs = playerJs,
            playerCacheKey = cacheKey,
            nChallenges = needsN.map { it.second },
            sigChallenges = needsSig.map { it.second }
        )

        return formats.mapIndexed { i, f ->
            var u = UrlTools.parse(f.url)
            // apply n
            val nOrig = u.param("n")
            if (!nOrig.isNullOrEmpty()) {
                val solved = nMap[nOrig]
                if (!solved.isNullOrEmpty() && solved != nOrig) {
                    u = u.setParam("n", solved)
                }
            }
            // apply sig
            val s = u.param("s")
            if (!s.isNullOrEmpty()) {
                val sp = u.param("sp") ?: "sig"
                val solvedSig = sigMap[s]
                if (!solvedSig.isNullOrEmpty()) {
                    u = u.removeParam("s").removeParam("sp").setParam(sp, solvedSig)
                } else {
                    return@mapIndexed f.toStream(resolvedUrl = null, error = "sig_not_solved")
                }
            }
            f.toStream(resolvedUrl = u.build())
        }
    }

    internal data class MutableFormat(
        val itag: Int?,
        val url: String,
        val mimeType: String?,
        val qualityLabel: String?,
        val audioQuality: String?,
        val bitrate: Int?,
        val width: Int?,
        val height: Int?,
        val fps: Int?,
        val contentLength: Long?,
        val isAudioOnly: Boolean,
        val isVideoOnly: Boolean
    ) {
        fun toStream(resolvedUrl: String?, error: String? = null): Stream {
            val codec = mimeType?.let { extractCodec(it) }
            return Stream(
                url = resolvedUrl ?: "",
                itag = itag,
                mimeType = mimeType,
                qualityLabel = qualityLabel,
                audioQuality = audioQuality,
                bitrate = bitrate,
                width = width,
                height = height,
                fps = fps,
                contentLength = contentLength,
                isAudioOnly = isAudioOnly,
                isVideoOnly = isVideoOnly,
                isMuxed = !isAudioOnly && !isVideoOnly,
                codec = codec
            )
        }
    }
}

internal fun extractCodec(mimeType: String): String? {
    val m = Regex("codecs=\"([^\"]+)\"").find(mimeType) ?: return null
    return m.groupValues.getOrNull(1)
}

/** Minimal URL query manipulator (keeps base intact, preserves other params). */
internal object UrlTools {
    data class ParsedUrl(
        val base: String,
        val params: MutableList<Pair<String, String>>
    ) {
        fun param(name: String): String? = params.lastOrNull { it.first == name }?.second
        fun setParam(name: String, value: String): ParsedUrl {
            val out = params.filter { it.first != name }.toMutableList()
            out += name to value
            return copy(params = out)
        }
        fun removeParam(name: String): ParsedUrl = copy(params = params.filter { it.first != name }.toMutableList())
        fun build(): String {
            if (params.isEmpty()) return base
            val q = params.joinToString("&") { (k, v) -> enc(k) + "=" + enc(v) }
            return "$base?$q"
        }
    }

    fun parse(url: String): ParsedUrl {
        val idx = url.indexOf('?')
        if (idx < 0) return ParsedUrl(url, mutableListOf())
        val base = url.substring(0, idx)
        val q = url.substring(idx + 1)
        val params = mutableListOf<Pair<String, String>>()
        if (q.isNotEmpty()) {
            for (part in q.split("&")) {
                if (part.isEmpty()) continue
                val eq = part.indexOf('=')
                if (eq < 0) {
                    params += dec(part) to ""
                } else {
                    params += dec(part.substring(0, eq)) to dec(part.substring(eq + 1))
                }
            }
        }
        return ParsedUrl(base, params)
    }

    private fun dec(s: String): String = try { URLDecoder.decode(s, "UTF-8") } catch (_: Throwable) { s }
    private fun enc(s: String): String = try { URLEncoder.encode(s, "UTF-8").replace("+", "%20") } catch (_: Throwable) { s }
}

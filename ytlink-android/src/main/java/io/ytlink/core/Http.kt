package io.ytlink.core

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

internal object Http {
    private val JSON = "application/json; charset=utf-8".toMediaType()

    fun client(timeoutMs: Long): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
        .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
        .writeTimeout(timeoutMs, TimeUnit.MILLISECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    fun get(client: OkHttpClient, url: String, headers: Map<String, String> = emptyMap()): String {
        val req = Request.Builder().url(url).apply {
            headers.forEach { (k, v) -> addHeader(k, v) }
        }.get().build()
        client.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw YtLinkException.Network("HTTP ${resp.code} for $url: ${body.take(300)}")
            return body
        }
    }

    fun getBytes(client: OkHttpClient, url: String, headers: Map<String, String> = emptyMap()): Pair<Int, ByteArray> {
        val req = Request.Builder().url(url).apply {
            headers.forEach { (k, v) -> addHeader(k, v) }
        }.get().build()
        client.newCall(req).execute().use { resp ->
            val body = resp.body?.bytes() ?: ByteArray(0)
            return resp.code to body
        }
    }

    fun postJson(client: OkHttpClient, url: String, jsonBody: String, headers: Map<String, String> = emptyMap()): String {
        val req = Request.Builder().url(url).apply {
            headers.forEach { (k, v) -> addHeader(k, v) }
        }.post(jsonBody.toRequestBody(JSON)).build()
        client.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw YtLinkException.Network("HTTP ${resp.code} for $url: ${body.take(300)}")
            return body
        }
    }
}

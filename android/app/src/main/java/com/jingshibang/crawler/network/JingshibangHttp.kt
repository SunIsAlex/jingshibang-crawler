package com.jingshibang.crawler.network

import com.jingshibang.crawler.model.NetworkStats
import com.jingshibang.crawler.pdf.CapturedPdf
import com.jingshibang.crawler.pdf.PdfBytes
import com.jingshibang.crawler.util.AppLogger
import com.jingshibang.crawler.util.Redactor
import com.jingshibang.crawler.util.sha256Hex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

class JingshibangHttp(
    private val token: String,
    private val guard: RequestSafetyGuard,
    private val scheduler: RequestScheduler = RequestScheduler(),
    val stats: NetworkStats = NetworkStats(),
    baseClient: OkHttpClient = defaultNoRedirectClient(),
    private val timeoutMs: Long = 60_000L,
    private val maxPdfBytes: Long = 100L * 1024 * 1024,
) {
    private val client: OkHttpClient = baseClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
        .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
        .writeTimeout(timeoutMs, TimeUnit.MILLISECONDS)
        .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
        .build()

    suspend fun getJson(rawUrl: String): String {
        return request(rawUrl, RequestPurpose.API, "application/json, text/plain, */*") { response, url ->
            val text = readLimited(response, 20L * 1024 * 1024).toString(Charsets.UTF_8)
            val payload = try {
                JSONObject(text)
            } catch (_: Exception) {
                val ct = response.header("Content-Type") ?: "unknown type"
                throw IOException("Non-JSON response from ${url.encodedPath} ($ct)")
            }
            if (isLoginRequired(payload)) {
                val msg = payload.optString("msg", "").ifBlank { "login required" }
                throw StopCrawlError("登录状态已失效（$msg），请重新扫码登录", 401)
            }
            text
        }
    }

    suspend fun getPreviewPdf(rawUrl: String): CapturedPdf {
        val baseUrl = guard.assertAllowedRequest(rawUrl, RequestPurpose.PREVIEW)
        val withToken = baseUrl.newBuilder()
            .setQueryParameter("token", token)
            .build()
            .toString()
        return request(withToken, RequestPurpose.PREVIEW, "application/pdf, */*") { response, url ->
            val bytes = readLimited(response, maxPdfBytes)
            if (PdfBytes.isPdfBuffer(bytes)) {
                return@request CapturedPdf(
                    bytes = bytes,
                    sha256 = sha256Hex(bytes),
                    sourceUrl = PdfBytes.safeSourceUrl(url.toString()),
                )
            }
            val payload = try {
                JSONObject(bytes.toString(Charsets.UTF_8))
            } catch (_: Exception) {
                null
            }
            if (payload != null && isLoginRequired(payload)) {
                throw StopCrawlError("预览请求被拒绝：登录状态已失效，请重新扫码登录", 401)
            }
            val ct = response.header("Content-Type") ?: "unknown type"
            val msg = payload?.optString("msg")?.takeIf { it.isNotBlank() }
            throw IOException("预览未返回 PDF（$ct, ${bytes.size} bytes${if (msg != null) ", msg=$msg" else ""}）")
        }
    }

    private suspend fun <T> request(
        rawUrl: String,
        purpose: RequestPurpose,
        accept: String,
        reader: (Response, HttpUrl) -> T,
    ): T {
        val url = guard.assertAllowedRequest(rawUrl, purpose)
        val safeUrl = Redactor.redactText(PdfBytes.safeSourceUrl(url.toString()))
        return scheduler.run {
            stats.requests += 1
            withContext(Dispatchers.IO) {
                val req = Request.Builder()
                    .url(url)
                    .get()
                    .header("Accept", accept)
                    .header("Authori-zation", "Bearer $token")
                    .header("Authorization", "Bearer $token")
                    .build()
                val response = try {
                    client.newCall(req).execute()
                } catch (error: Throwable) {
                    stats.failed += 1
                    AppLogger.warn("HTTP", mapOf("url" to safeUrl, "error" to (error.message ?: error.toString())))
                    throw error
                }
                response.use { res ->
                    val status = res.code
                    if (status in REDIRECT_CODES) {
                        stats.failed += 1
                        throw IOException("Unexpected redirect HTTP $status from ${url.encodedPath}")
                    }
                    if (status == 401 || status == 403 || status == 429) {
                        stats.failed += 1
                        if (status == 429) stats.rateLimited = true
                        val retryAfter = res.header("Retry-After")?.toLongOrNull()?.takeIf { it > 0 }
                        AppLogger.warn(
                            if (status == 429) "RATE_LIMIT" else "HTTP_STOP",
                            mapOf("status" to status, "url" to safeUrl),
                        )
                        throw StopCrawlError("HTTP $status received from ${url.encodedPath}; crawl stopped", status, retryAfter)
                    }
                    if (!res.isSuccessful) {
                        stats.failed += 1
                        throw HttpStatusError("HTTP $status from ${url.encodedPath}", status)
                    }
                    try {
                        val result = reader(res, url)
                        AppLogger.debug("HTTP", mapOf("status" to status, "url" to safeUrl))
                        result
                    } catch (error: Throwable) {
                        if (error !is StopCrawlError) stats.failed += 1
                        throw error
                    }
                }
            }
        }
    }

    private fun readLimited(response: Response, maxBytes: Long): ByteArray {
        val body = response.body ?: return ByteArray(0)
        val declared = body.contentLength()
        if (declared > maxBytes) {
            throw IOException("Response is $declared bytes, above the $maxBytes-byte limit")
        }
        val source = body.source()
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16_384)
        var total = 0L
        while (true) {
            val read = source.read(buffer, 0, buffer.size)
            if (read == -1) break
            total += read
            if (total > maxBytes) {
                throw IOException("Response exceeded the $maxBytes-byte limit")
            }
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    companion object {
        private val REDIRECT_CODES = setOf(300, 301, 302, 303, 307, 308)
        private val LOGIN_MSG_REGEX = Regex("""登录|token""", RegexOption.IGNORE_CASE)

        fun defaultNoRedirectClient(): OkHttpClient = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build()

        fun isLoginRequired(payload: JSONObject?): Boolean {
            if (payload == null) return false
            val status = payload.optInt("status", -1)
            if (status == 200) return false
            if (status == 401 || status == 410000 || status == 410001 || status == 410002) return true
            val msg = payload.opt("msg") as? String ?: return false
            return LOGIN_MSG_REGEX.containsMatchIn(msg)
        }
    }
}

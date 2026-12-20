package com.jingshibang.crawler.auth

import com.jingshibang.crawler.network.HttpStatusError
import com.jingshibang.crawler.network.JingshibangRoutes
import com.jingshibang.crawler.network.StopCrawlError
import com.jingshibang.crawler.util.AppLogger
import com.jingshibang.crawler.util.Redactor
import com.jingshibang.crawler.util.atomicWriteText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit

data class AuthStateStatus(
    val exists: Boolean,
    val valid: Boolean,
    val expired: Boolean,
    val tokenExpiresAtMs: Long? = null,
    val nickname: String? = null,
)

data class QrLoginSession(
    val weChatFlag: String,
    val qrUrl: String,
    val qrPngBytes: ByteArray,
    val createdAt: Long,
)

class AuthManager(
    private val authStateFile: File,
    private val pendingQrFile: File,
    private val origin: String = JingshibangRoutes.BASE,
    baseClient: OkHttpClient = OkHttpClient(),
) {
    private val apiClient: OkHttpClient = baseClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(15_000, TimeUnit.MILLISECONDS)
        .readTimeout(20_000, TimeUnit.MILLISECONDS)
        .build()

    private val qrImageClient: OkHttpClient = baseClient.newBuilder()
        .followRedirects(true)
        .followSslRedirects(false)
        .connectTimeout(15_000, TimeUnit.MILLISECONDS)
        .readTimeout(20_000, TimeUnit.MILLISECONDS)
        .build()

    fun ensureFreshAuthState(): AuthStateStatus {
        if (!authStateFile.exists()) {
            return AuthStateStatus(exists = false, valid = false, expired = false)
        }
        val state = readAuthState(authStateFile)
        val token = extractToken(state)
            ?: return AuthStateStatus(exists = true, valid = false, expired = false)

        val jwtExpMs = decodeJwtExpMs(token)
        if (jwtExpMs != null && jwtExpMs <= System.currentTimeMillis()) {
            return AuthStateStatus(
                exists = true,
                valid = false,
                expired = true,
                tokenExpiresAtMs = jwtExpMs,
                nickname = extractNickname(state),
            )
        }

        val ls = findLocalStorage(state)
        if (ls != null && jwtExpMs != null && jwtExpMs > System.currentTimeMillis() + 60_000L) {
            var changed = false
            val expStr = jwtExpMs.toString()
            var expItem: JSONObject? = null
            for (i in 0 until ls.length()) {
                val item = ls.optJSONObject(i) ?: continue
                if (item.optString("name") == "tokenExpiresAt") {
                    expItem = item
                    break
                }
            }
            if (expItem == null) {
                ls.put(JSONObject().put("name", "tokenExpiresAt").put("value", expStr))
                changed = true
            } else if ((expItem.optString("value").toLongOrNull() ?: 0L) < jwtExpMs) {
                expItem.put("value", expStr)
                changed = true
            }

            val cookies = state.optJSONArray("cookies")
            if (cookies != null) {
                var existingCookie: JSONObject? = null
                for (i in 0 until cookies.length()) {
                    val c = cookies.optJSONObject(i) ?: continue
                    if (c.optString("name") == "token") {
                        existingCookie = c
                        break
                    }
                }
                if (existingCookie == null) {
                    cookies.put(
                        JSONObject().apply {
                            put("name", "token")
                            put("value", token)
                            put("domain", "www.jingshibang.com")
                            put("path", "/")
                            put("expires", -1)
                            put("httpOnly", false)
                            put("secure", true)
                            put("sameSite", "Lax")
                        },
                    )
                    changed = true
                } else if (!existingCookie.optBoolean("secure", false)) {
                    existingCookie.put("secure", true)
                    changed = true
                }
            }

            if (changed) {
                atomicWriteText(authStateFile, state.toString(2))
            }
        }

        return AuthStateStatus(
            exists = true,
            valid = true,
            expired = false,
            tokenExpiresAtMs = jwtExpMs,
            nickname = extractNickname(state),
        )
    }

    suspend fun requireAuthToken(): String {
        var status = ensureFreshAuthState()
        if (!status.valid) {
            checkPendingQrAuth()
            status = ensureFreshAuthState()
        }
        if (!status.exists) {
            throw IllegalStateException("尚未登录菁师帮，请前往「设置」扫码登录")
        }
        if (!status.valid && status.expired) {
            val existingToken = extractToken(readAuthState(authStateFile))
            if (!existingToken.isNullOrBlank()) {
                try {
                    val res = fetchJson(
                        "$origin/api/user",
                        headers = mapOf(
                            "Authori-zation" to "Bearer $existingToken",
                            "Authorization" to "Bearer $existingToken",
                        ),
                    )
                    val uid = res.optJSONObject("data")?.optLong("uid", 0L) ?: 0L
                    if (res.optInt("status", 0) == 200 && uid > 0L) {
                        AppLogger.info("AUTH", mapOf("serverVerified" to true, "jwtExpPassed" to true))
                        return existingToken
                    }
                } catch (e: Throwable) {
                    AppLogger.debug("AUTH", mapOf("step" to "verify-expired-token", "message" to (e.message ?: "")))
                }
            }
        }
        if (!status.valid) {
            throw IllegalStateException(
                if (status.expired) "登录凭证已过期，请前往「设置」重新扫码登录"
                else "登录状态无效，请前往「设置」重新扫码登录",
            )
        }
        return extractToken(readAuthState(authStateFile))
            ?: throw IllegalStateException("登录状态缺少 token，请重新登录")
    }

    suspend fun checkPendingQrAuth(): Boolean {
        if (!pendingQrFile.exists()) return false
        return try {
            val pending = JSONObject(pendingQrFile.readText(Charsets.UTF_8))
            val weChatFlag = pending.optString("weChatFlag", "")
            val createdAt = pending.optLong("createdAt", 0L)
            if (weChatFlag.isBlank() || createdAt <= 0L || System.currentTimeMillis() - createdAt > PENDING_QR_MAX_AGE_MS) {
                pendingQrFile.delete()
                return false
            }
            val encodedFlag = java.net.URLEncoder.encode(weChatFlag, "UTF-8")
            val res = fetchJson("$origin/api/wechat/pcauth2?wechat_flag=$encodedFlag")
            val token = res.optJSONObject("data")?.optString("token", "")?.takeIf { it.isNotBlank() }
            if (res.optInt("status", 0) == 200 && token != null) {
                saveWeChatTokenToAuthState(token, method = "qr-api")
                true
            } else {
                false
            }
        } catch (e: Throwable) {
            AppLogger.debug("AUTH", mapOf("step" to "check-pending-qr", "message" to (e.message ?: "")))
            false
        }
    }

    suspend fun startOrResumeQrLogin(forceRefresh: Boolean = false): QrLoginSession {
        if (!forceRefresh && pendingQrFile.exists()) {
            try {
                val existing = JSONObject(pendingQrFile.readText(Charsets.UTF_8))
                val flag = existing.optString("weChatFlag", "")
                val qrUrl = existing.optString("qrUrl", "")
                val createdAt = existing.optLong("createdAt", 0L)
                if (flag.isNotBlank() && qrUrl.isNotBlank() && System.currentTimeMillis() - createdAt < PENDING_QR_REFRESH_MS) {
                    assertValidQrUrl(qrUrl)
                    val bytes = downloadQrImage(qrUrl)
                    return QrLoginSession(flag, qrUrl, bytes, createdAt)
                }
            } catch (_: Throwable) {
                pendingQrFile.delete()
            }
        }

        val res = fetchJson("$origin/api/getwxpic", method = "POST")
        val data = res.optJSONObject("data")
        val qrUrl = data?.optString("url", "").orEmpty()
        val weChatFlag = data?.optString("weChatFlag", "").orEmpty()
        if (qrUrl.isBlank() || weChatFlag.isBlank()) {
            throw IOException("获取微信登录二维码失败：${Redactor.redactText(res.toString())}")
        }
        assertValidQrUrl(qrUrl)
        val createdAt = System.currentTimeMillis()
        val pendingJson = JSONObject().apply {
            put("weChatFlag", weChatFlag)
            put("qrUrl", qrUrl)
            put("createdAt", createdAt)
        }
        atomicWriteText(pendingQrFile, pendingJson.toString(2))
        val pngBytes = downloadQrImage(qrUrl)
        return QrLoginSession(weChatFlag, qrUrl, pngBytes, createdAt)
    }

    suspend fun pollQrOnce(weChatFlag: String): Boolean {
        val encodedFlag = java.net.URLEncoder.encode(weChatFlag, "UTF-8")
        return try {
            val res = fetchJson("$origin/api/wechat/pcauth2?wechat_flag=$encodedFlag")
            val token = res.optJSONObject("data")?.optString("token", "")?.takeIf { it.isNotBlank() }
            if (res.optInt("status", 0) == 200 && token != null) {
                saveWeChatTokenToAuthState(token, method = "qr-api")
                true
            } else {
                false
            }
        } catch (error: HttpStatusError) {
            if (error.status == 403 || error.status == 429) {
                throw StopCrawlError("扫码登录被限流或拒绝（HTTP ${error.status}）", error.status, error.retryAfterSeconds)
            }
            AppLogger.debug("AUTH", mapOf("step" to "poll-qr", "status" to error.status))
            false
        }
    }

    suspend fun importToken(rawToken: String): AuthStateStatus {
        val cleaned = rawToken.trim().removePrefix("Bearer ").removePrefix("bearer ").trim()
        if (cleaned.isBlank()) {
            throw IllegalArgumentException("Token 不能为空")
        }
        saveWeChatTokenToAuthState(cleaned, method = "manual-token")
        return ensureFreshAuthState()
    }

    fun importAuthStateJson(rawJson: String): AuthStateStatus {
        val parsed = try {
            JSONObject(rawJson)
        } catch (e: Exception) {
            throw IllegalArgumentException("无效的 JSON 格式：${e.message}")
        }
        val token = extractToken(parsed)
            ?: throw IllegalArgumentException("JSON 中未找到有效的 Jingshibang token")
        if (token.isBlank()) throw IllegalArgumentException("Token 为空")
        atomicWriteText(authStateFile, parsed.toString(2))
        if (pendingQrFile.exists()) pendingQrFile.delete()
        return ensureFreshAuthState()
    }

    fun exportAuthStateJson(): String? {
        return if (authStateFile.exists()) authStateFile.readText(Charsets.UTF_8) else null
    }

    fun logout() {
        if (authStateFile.exists()) authStateFile.delete()
        if (pendingQrFile.exists()) pendingQrFile.delete()
        AppLogger.info("AUTH", mapOf("loggedOut" to true))
    }

    private suspend fun saveWeChatTokenToAuthState(token: String, method: String) {
        var userInfo = JSONObject()
        try {
            val userRes = fetchJson(
                "$origin/api/user",
                headers = mapOf(
                    "Authori-zation" to "Bearer $token",
                    "Authorization" to "Bearer $token",
                ),
            )
            val data = userRes.optJSONObject("data")
            if (data != null) userInfo = data
        } catch (e: Throwable) {
            AppLogger.debug("AUTH", mapOf("step" to "fetch-user", "message" to (e.message ?: "")))
        }

        val jwtExpMs = decodeJwtExpMs(token) ?: (System.currentTimeMillis() + 7L * 24 * 3600 * 1000)
        val authState = JSONObject().apply {
            put(
                "cookies",
                JSONArray().put(
                    JSONObject().apply {
                        put("name", "token")
                        put("value", token)
                        put("domain", "www.jingshibang.com")
                        put("path", "/")
                        put("expires", -1)
                        put("httpOnly", false)
                        put("secure", true)
                        put("sameSite", "Lax")
                    },
                ),
            )
            put(
                "origins",
                JSONArray().put(
                    JSONObject().apply {
                        put("origin", origin)
                        put(
                            "localStorage",
                            JSONArray().apply {
                                put(JSONObject().put("name", "token").put("value", token))
                                put(JSONObject().put("name", "tabCount").put("value", "1"))
                                put(JSONObject().put("name", "userInfo").put("value", userInfo.toString()))
                                put(JSONObject().put("name", "tokenExpiresAt").put("value", jwtExpMs.toString()))
                            },
                        )
                    },
                ),
            )
        }
        atomicWriteText(authStateFile, authState.toString(2))
        if (pendingQrFile.exists()) pendingQrFile.delete()
        AppLogger.info("AUTH", mapOf("saved" to true, "method" to method))
    }

    private suspend fun fetchJson(
        url: String,
        method: String = "GET",
        headers: Map<String, String> = emptyMap(),
    ): JSONObject = withContext(Dispatchers.IO) {
        val builder = Request.Builder().url(url)
        if (method.equals("POST", ignoreCase = true)) {
            builder.post("".toRequestBody("application/json".toMediaType()))
        } else {
            builder.get()
        }
        for ((k, v) in headers) builder.header(k, v)
        apiClient.newCall(builder.build()).execute().use { res ->
            if (!res.isSuccessful) {
                val retryAfter = res.header("Retry-After")?.toLongOrNull()
                throw HttpStatusError("HTTP ${res.code} from ${Redactor.redactText(url)}", res.code, retryAfter)
            }
            val bodyStr = res.body?.string().orEmpty()
            JSONObject(bodyStr)
        }
    }

    private suspend fun downloadQrImage(rawUrl: String): ByteArray = withContext(Dispatchers.IO) {
        assertValidQrUrl(rawUrl)
        val req = Request.Builder().url(rawUrl).get().build()
        qrImageClient.newCall(req).execute().use { res ->
            val finalUrl = res.request.url.toString()
            assertValidQrUrl(finalUrl)
            if (!res.isSuccessful) {
                throw IOException("下载二维码失败：HTTP ${res.code}")
            }
            val contentType = res.header("Content-Type").orEmpty()
            if (contentType.isNotBlank() && !contentType.startsWith("image/", ignoreCase = true)) {
                throw IOException("二维码响应类型异常：$contentType")
            }
            val bytes = res.body?.bytes() ?: ByteArray(0)
            if (bytes.isEmpty()) {
                throw IOException("下载的二维码图片为空")
            }
            bytes
        }
    }

    private fun readAuthState(file: File): JSONObject {
        val raw = file.readText(Charsets.UTF_8)
        return try {
            JSONObject(raw)
        } catch (e: Exception) {
            throw IllegalStateException("登录凭证文件已损坏（${e.message}），请重新扫码登录")
        }
    }

    private fun findLocalStorage(state: JSONObject): JSONArray? {
        val origins = state.optJSONArray("origins") ?: return null
        for (i in 0 until origins.length()) {
            val item = origins.optJSONObject(i) ?: continue
            if (item.optString("origin") == origin) {
                return item.optJSONArray("localStorage")
            }
        }
        return null
    }

    private fun extractNickname(state: JSONObject): String? {
        val ls = findLocalStorage(state) ?: return null
        for (i in 0 until ls.length()) {
            val item = ls.optJSONObject(i) ?: continue
            if (item.optString("name") == "userInfo") {
                return try {
                    val info = JSONObject(item.optString("value"))
                    info.optString("nickname", "").ifBlank { info.optString("account", "").ifBlank { null } }
                } catch (_: Exception) {
                    null
                }
            }
        }
        return null
    }

    companion object {
        const val PENDING_QR_REFRESH_MS = 4 * 60_000L
        const val PENDING_QR_MAX_AGE_MS = 10 * 60_000L

        fun decodeJwtExpMs(token: String): Long? {
            return try {
                val parts = token.split('.')
                if (parts.size < 2 || parts[1].isBlank()) return null
                val decoded = Base64.getUrlDecoder().decode(parts[1])
                val payload = JSONObject(String(decoded, Charsets.UTF_8))
                val exp = payload.optDouble("exp", Double.NaN)
                if (exp.isFinite() && exp > 0.0) (exp * 1000.0).toLong() else null
            } catch (_: Throwable) {
                null
            }
        }

        fun extractToken(state: JSONObject): String? {
            val origins = state.optJSONArray("origins")
            if (origins != null) {
                for (i in 0 until origins.length()) {
                    val item = origins.optJSONObject(i) ?: continue
                    if (item.optString("origin") == JingshibangRoutes.BASE || origins.length() == 1) {
                        val ls = item.optJSONArray("localStorage")
                        if (ls != null) {
                            for (j in 0 until ls.length()) {
                                val entry = ls.optJSONObject(j) ?: continue
                                if (entry.optString("name") == "token") {
                                    val v = entry.optString("value", "")
                                    if (v.isNotBlank()) return v
                                }
                            }
                        }
                    }
                }
            }
            val cookies = state.optJSONArray("cookies")
            if (cookies != null) {
                for (i in 0 until cookies.length()) {
                    val c = cookies.optJSONObject(i) ?: continue
                    if (c.optString("name") == "token") {
                        val v = c.optString("value", "")
                        if (v.isNotBlank()) return v
                    }
                }
            }
            return null
        }

        fun assertValidQrUrl(rawUrl: String) {
            val parsed = rawUrl.toHttpUrlOrNull()
                ?: throw IllegalArgumentException("Invalid QR code URL: $rawUrl")
            if (parsed.scheme != "https") {
                throw SecurityException("Refusing non-HTTPS QR code URL protocol: ${parsed.scheme}")
            }
        }
    }
}

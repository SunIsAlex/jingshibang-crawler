package com.jingshibang.crawler

import com.jingshibang.crawler.auth.AuthManager
import com.jingshibang.crawler.util.Redactor
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Base64

class AuthAndRedactorTest {

    private fun makeJwt(expSeconds: Long): String {
        val header = Base64.getUrlEncoder().withoutPadding().encodeToString("""{"alg":"HS256","typ":"JWT"}""".toByteArray())
        val body = Base64.getUrlEncoder().withoutPadding().encodeToString("""{"exp":$expSeconds}""".toByteArray())
        return "$header.$body.sig"
    }

    @Test
    fun `decodeJwtExpMs decodes valid JWT exp claims in milliseconds`() {
        val token = makeJwt(1_900_000_000L)
        assertEquals(1_900_000_000_000L, AuthManager.decodeJwtExpMs(token))
        assertNull(AuthManager.decodeJwtExpMs("not-a-jwt"))
        assertNull(AuthManager.decodeJwtExpMs(makeJwt(-1L)))
    }

    @Test
    fun `ensureFreshAuthState aligns tokenExpiresAt and detects expired tokens`() {
        val dir = Files.createTempDirectory("jsb-auth-test-").toFile()
        try {
            val authFile = File(dir, "auth-state.json")
            val pendingFile = File(dir, "pending-qr.json")
            val futureExpSec = System.currentTimeMillis() / 1000L + 86_400L
            val token = makeJwt(futureExpSec)

            authFile.writeText(
                """
                {
                  "cookies": [],
                  "origins": [{
                    "origin": "https://www.jingshibang.com",
                    "localStorage": [
                      {"name": "token", "value": "$token"},
                      {"name": "tokenExpiresAt", "value": "${System.currentTimeMillis() + 3_600_000L}"}
                    ]
                  }]
                }
                """.trimIndent(),
            )

            val manager = AuthManager(authFile, pendingFile)
            val status = manager.ensureFreshAuthState()
            assertTrue(status.exists)
            assertTrue(status.valid)
            assertFalse(status.expired)

            val updated = JSONObject(authFile.readText())
            val ls = updated.getJSONArray("origins").getJSONObject(0).getJSONArray("localStorage")
            val expValue = (0 until ls.length())
                .map { ls.getJSONObject(it) }
                .first { it.getString("name") == "tokenExpiresAt" }
                .getString("value")
            assertEquals((futureExpSec * 1000L).toString(), expValue)

            val cookie = updated.getJSONArray("cookies").getJSONObject(0)
            assertEquals("token", cookie.getString("name"))
            assertEquals(token, cookie.getString("value"))
            assertTrue(cookie.getBoolean("secure"))

            val expiredFile = File(dir, "expired.json")
            val expiredToken = makeJwt(System.currentTimeMillis() / 1000L - 60L)
            expiredFile.writeText(
                """
                {
                  "cookies": [],
                  "origins": [{"origin": "https://www.jingshibang.com", "localStorage": [{"name": "token", "value": "$expiredToken"}]}]
                }
                """.trimIndent(),
            )
            val expiredStatus = AuthManager(expiredFile, pendingFile).ensureFreshAuthState()
            assertTrue(expiredStatus.exists)
            assertFalse(expiredStatus.valid)
            assertTrue(expiredStatus.expired)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `redactor masks tokens, wechat_flag, api keys and phone numbers`() {
        assertEquals(
            "https://www.jingshibang.com/api/wechat/pcauth2?wechat_flag=[REDACTED]&token=[REDACTED]",
            Redactor.redactText("https://www.jingshibang.com/api/wechat/pcauth2?wechat_flag=secret123&token=jwt456"),
        )
        assertEquals("Bearer [REDACTED]", Redactor.redactText("Bearer abc.def.ghi"))
        assertEquals("key=[REDACTED_API_KEY]", Redactor.redactText("key=sk-abcdefghijklmnop"))
        assertEquals("tel=[REDACTED_PHONE]", Redactor.redactText("tel=13800138000"))

        val redactedJson = Redactor.redactMetaToJson(
            mapOf("uid" to 42, "weChatFlag" to "flag-1", "token" to "jwt-1", "ok" to true),
        )
        val obj = JSONObject(redactedJson)
        assertEquals("[REDACTED]", obj.getString("uid"))
        assertEquals("[REDACTED]", obj.getString("weChatFlag"))
        assertEquals("[REDACTED]", obj.getString("token"))
        assertTrue(obj.getBoolean("ok"))
    }
}

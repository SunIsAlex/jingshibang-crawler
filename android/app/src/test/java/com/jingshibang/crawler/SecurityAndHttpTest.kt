package com.jingshibang.crawler

import com.jingshibang.crawler.model.JsonSchemas
import com.jingshibang.crawler.model.SearchOptions
import com.jingshibang.crawler.model.StoreInfo
import com.jingshibang.crawler.network.JingshibangClient
import com.jingshibang.crawler.network.JingshibangHttp
import com.jingshibang.crawler.network.RequestPurpose
import com.jingshibang.crawler.network.RequestSafetyGuard
import com.jingshibang.crawler.network.RequestScheduler
import com.jingshibang.crawler.network.StopCrawlError
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SecurityAndHttpTest {

    private fun originOf(server: MockWebServer): String {
        val base = server.url("/")
        return "${base.scheme}://${base.host}:${base.port}"
    }

    @Test
    fun `request safety guard blocks cross-origin, forbidden download paths and undiscovered papers`() {
        val guard = RequestSafetyGuard()
        assertThrows(SecurityException::class.java) {
            guard.assertAllowedRequest("https://www.jingshibang.com/api/download/1", RequestPurpose.API)
        }
        assertThrows(SecurityException::class.java) {
            guard.assertAllowedRequest("https://evil.example.com/api/products", RequestPurpose.API)
        }
        assertThrows(SecurityException::class.java) {
            guard.assertAllowedRequest("https://www.jingshibang.com/api/products", RequestPurpose.PREVIEW)
        }
        assertThrows(SecurityException::class.java) {
            guard.assertKnownPaperId("999", explicitlyRequested = false)
        }
        guard.registerPaperId("123456")
        guard.assertKnownPaperId("123456", explicitlyRequested = false)
        guard.assertKnownPaperId("999", explicitlyRequested = true)
    }

    @Test
    fun `buildProductsUrl uses search-page and list-page query shapes`() {
        val searchUrl = JingshibangClient.buildProductsUrl(SearchOptions(keyword = "对数函数", page = 2)).toHttpUrl()
        assertEquals("/api/products", searchUrl.encodedPath)
        assertEquals("2", searchUrl.queryParameter("page"))
        assertEquals("20", searchUrl.queryParameter("limit"))
        assertEquals("对数函数", searchUrl.queryParameter("keyword"))
        assertEquals("", searchUrl.queryParameter("tab_type"))
        assertEquals("", searchUrl.queryParameter("selectOrder"))

        val filterUrl = JingshibangClient.buildProductsUrl(
            SearchOptions(subject = "英语", grade = "高三", year = 2026, region = "海淀"),
        ).toHttpUrl()
        assertEquals("英语", filterUrl.queryParameter("store_subject"))
        assertEquals("高三", filterUrl.queryParameter("store_grade"))
        assertEquals("2026", filterUrl.queryParameter("store_year"))
        assertEquals("海淀", filterUrl.queryParameter("district"))
        assertEquals("1", filterUrl.queryParameter("include_assembly"))
        assertEquals("1", filterUrl.queryParameter("page"))
    }

    @Test
    fun `buildPreviewUrl prefers answer PDF over paper PDF without leaking token`() {
        val preview = JingshibangClient.buildPreviewUrl(
            "123",
            StoreInfo(id = "123", storeName = "test", pdfAnswer = "/a b.pdf", pdfPaper = "/p.pdf"),
        )!!.toHttpUrl()
        assertEquals("answer", preview.queryParameter("type"))
        assertEquals("/a b.pdf", preview.queryParameter("filepath"))
        assertNull(preview.queryParameter("token"))

        val paperOnly = JingshibangClient.buildPreviewUrl(
            "123",
            StoreInfo(id = "123", storeName = "test", pdfAnswer = "", pdfPaper = "/p.pdf"),
        )!!
        assertTrue(paperOnly.contains("type=paper"))

        assertNull(
            JingshibangClient.buildPreviewUrl(
                "123",
                StoreInfo(id = "123", storeName = "test", pdfAnswer = "", pdfPaper = ""),
            ),
        )
    }

    @Test
    fun `parseProductsResponse handles empty placeholder row and null string fields`() {
        val emptySentinel = """{"status":200,"msg":"ok","data":[{"count":0,"productid_str":"","knowledge_points":[{"id":1,"store_name":"x"}]}]}"""
        val (status1, _, items1) = JsonSchemas.parseProductsResponse(emptySentinel)
        assertEquals(200, status1)
        assertTrue(items1.isEmpty())

        val nullFieldRow = """{"status":200,"msg":"ok","data":[{"id":195074,"store_name":"语法填空","store_grade":null,"district":null,"count":null}]}"""
        val (status2, _, items2) = JsonSchemas.parseProductsResponse(nullFieldRow)
        assertEquals(200, status2)
        assertEquals(1, items2.size)
        assertEquals("", items2[0].storeGrade)
        assertEquals("", items2[0].district)
        assertNull(items2[0].count)
    }

    @Test
    fun `isLoginRequired detects wrapped CRMEB login errors`() {
        assertTrue(JingshibangHttp.isLoginRequired(JSONObject("""{"status":400,"msg":"请先登录"}""")))
        assertTrue(JingshibangHttp.isLoginRequired(JSONObject("""{"status":410000,"msg":"x"}""")))
        assertFalse(JingshibangHttp.isLoginRequired(JSONObject("""{"status":200,"msg":"ok"}""")))
        assertFalse(JingshibangHttp.isLoginRequired(JSONObject("""{"status":400,"msg":"参数错误"}""")))
    }

    @Test
    fun `http sends dual auth headers and refuses redirects`() = runTest {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":200,"msg":"ok","data":[]}"""))
        server.start()
        try {
            val guard = RequestSafetyGuard(originOf(server))
            val http = JingshibangHttp(
                token = "secret-token",
                guard = guard,
                scheduler = RequestScheduler(0, 0, 0),
            )
            http.getJson(server.url("/api/products?page=1").toString())
            val recorded = server.takeRequest()
            assertEquals("Bearer secret-token", recorded.getHeader("Authori-zation"))
            assertEquals("Bearer secret-token", recorded.getHeader("Authorization"))
            assertEquals(1, http.stats.requests)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `http stops immediately on 401 403 429 without retrying`() = runTest {
        for (status in listOf(401, 403, 429)) {
            val server = MockWebServer()
            server.enqueue(MockResponse().setResponseCode(status).addHeader("Retry-After", "30"))
            server.start()
            try {
                val guard = RequestSafetyGuard(originOf(server))
                val http = JingshibangHttp(
                    token = "t",
                    guard = guard,
                    scheduler = RequestScheduler(0, 0, 3),
                )
                var thrown: StopCrawlError? = null
                try {
                    http.getJson(server.url("/api/products").toString())
                } catch (e: StopCrawlError) {
                    thrown = e
                }
                assertEquals(status, thrown?.status)
                assertEquals(1, server.requestCount)
                assertEquals(status == 429, http.stats.rateLimited)
            } finally {
                server.shutdown()
            }
        }
    }

    @Test
    fun `http stops on wrapped login payload and redirect`() = runTest {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":400,"msg":"请先登录"}"""))
        server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", "https://evil.example.com/"))
        server.start()
        try {
            val guard = RequestSafetyGuard(originOf(server))
            val http = JingshibangHttp(token = "t", guard = guard, scheduler = RequestScheduler(0, 0, 0))
            var err: StopCrawlError? = null
            try {
                http.getJson(server.url("/api/products").toString())
            } catch (e: StopCrawlError) {
                err = e
            }
            assertEquals(401, err?.status)

            assertThrows(Exception::class.java) {
                kotlinx.coroutines.runBlocking {
                    http.getJson(server.url("/api/products").toString())
                }
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `getPreviewPdf appends token, verifies pdf header, redacts url and rejects oversize or json`() = runTest {
        val server = MockWebServer()
        val pdfBytes = "%PDF-1.7\n%%EOF".toByteArray(Charsets.US_ASCII)
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(pdfBytes)))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":400,"msg":"文件不存在"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(ByteArray(4096) { 0x25 })))
        server.start()
        try {
            val guard = RequestSafetyGuard(originOf(server))
            val http = JingshibangHttp(token = "secret-token", guard = guard, scheduler = RequestScheduler(0, 0, 0))
            val url = server.url("/api/public/filepreview?product_id=1&type=answer&filepath=%2Fa.pdf").toString()

            val result = http.getPreviewPdf(url)
            val req = server.takeRequest()
            assertEquals("secret-token", req.requestUrl?.queryParameter("token"))
            assertArrayEquals(pdfBytes, result.bytes)
            assertFalse(result.sourceUrl.contains("secret-token"))

            var msg1 = ""
            try {
                http.getPreviewPdf(url)
            } catch (e: Exception) {
                msg1 = e.message.orEmpty()
            }
            assertTrue(msg1.contains("PDF"))

            val smallLimitHttp = JingshibangHttp(
                token = "t",
                guard = guard,
                scheduler = RequestScheduler(0, 0, 0),
                maxPdfBytes = 1024L,
            )
            var msg2 = ""
            try {
                smallLimitHttp.getPreviewPdf(url)
            } catch (e: Exception) {
                msg2 = e.message.orEmpty()
            }
            assertTrue(msg2.contains("limit"))
        } finally {
            server.shutdown()
        }
    }

    private fun <T : Throwable> assertThrows(cls: Class<T>, block: () -> Unit) {
        try {
            block()
            throw AssertionError("Expected ${cls.simpleName} to be thrown")
        } catch (t: Throwable) {
            if (!cls.isInstance(t)) {
                throw AssertionError("Expected ${cls.simpleName}, got ${t::class.java.simpleName}: ${t.message}", t)
            }
        }
    }
}

package com.jingshibang.crawler.network

import com.jingshibang.crawler.config.AppDirs
import com.jingshibang.crawler.model.CapturedPage
import com.jingshibang.crawler.model.JsonSchemas
import com.jingshibang.crawler.model.OpenedPaper
import com.jingshibang.crawler.model.PaperListItem
import com.jingshibang.crawler.model.PdfPageText
import com.jingshibang.crawler.model.SavedPdf
import com.jingshibang.crawler.model.SearchOptions
import com.jingshibang.crawler.model.StoreInfo
import com.jingshibang.crawler.pdf.CapturedPdf
import com.jingshibang.crawler.util.AppLogger
import com.jingshibang.crawler.util.atomicWriteBytes
import com.jingshibang.crawler.util.sha256Hex
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.Closeable
import java.io.File
import java.io.IOException
import kotlin.math.max

data class RenderedPagePng(
    val pngBytes: ByteArray,
    val width: Int,
    val height: Int,
)

interface PdfDocumentHandle : Closeable {
    val pageCount: Int
    fun extractText(pageNo: Int, scale: Float): PdfPageText
    fun renderPage(pageNo: Int, scale: Float): RenderedPagePng
}

fun interface PdfDocumentOpener {
    fun open(pdfFile: File): PdfDocumentHandle
}

class JingshibangClient(
    private val http: JingshibangHttp,
    private val guard: RequestSafetyGuard,
    private val dirs: AppDirs,
    private val renderScale: Float = 2.5f,
    private val pdfOpener: PdfDocumentOpener,
) {
    suspend fun discover(options: SearchOptions): List<PaperListItem> {
        val url = buildProductsUrl(options)
        val raw = http.getJson(url)
        val (status, msg, items) = JsonSchemas.parseProductsResponse(raw)
        if (status != 200) {
            throw IOException("/api/products returned status $status: $msg")
        }
        for (item in items) {
            guard.registerPaperId(item.id)
        }
        AppLogger.info("DISCOVER", mapOf("page" to options.page, "papers" to items.size))
        return items
    }

    suspend fun getDetail(paperId: String, explicitlyRequested: Boolean = false): StoreInfo {
        guard.assertKnownPaperId(paperId, explicitlyRequested)
        val raw = http.getJson(JingshibangRoutes.productDetailApi(paperId))
        val (status, msg, pair) = JsonSchemas.parseProductDetailResponse(raw)
        if (status != 200) {
            throw IOException("/api/product/detail/$paperId returned status $status: $msg")
        }
        val (uid, detail) = pair
        if (uid == 0 && detail.pdfPaper.isBlank() && detail.pdfAnswer.isBlank()) {
            throw StopCrawlError("登录已失效（uid=0），请重新扫码登录", 401)
        }
        return detail
    }

    suspend fun openPaper(paperId: String, title: String, explicitlyRequested: Boolean = false): OpenedPaper {
        val detail = getDetail(paperId, explicitlyRequested)
        val pdf = downloadPreviewPdf(paperId, detail)
        val (saved, pages) = processPdf(paperId, pdf, render = true)
        AppLogger.info(
            "PREVIEW",
            mapOf("paper" to paperId, "source" to "pdf", "pages" to pages.size, "textLayerPages" to saved.textLayerPages),
        )
        return OpenedPaper(detail = detail, pages = pages, pdf = saved)
    }

    suspend fun fetchPdf(paperId: String, title: String, explicitlyRequested: Boolean = false): Pair<StoreInfo, SavedPdf> {
        val detail = getDetail(paperId, explicitlyRequested)
        val pdf = downloadPreviewPdf(paperId, detail)
        val (saved, _) = processPdf(paperId, pdf, render = false)
        return detail to saved
    }

    private suspend fun downloadPreviewPdf(paperId: String, detail: StoreInfo): CapturedPdf {
        val url = buildPreviewUrl(paperId, detail)
            ?: throw IOException("试卷 $paperId 没有可用的预览 PDF（pdf_answer 与 pdf_paper 均为空）")
        val captured = http.getPreviewPdf(url)
        AppLogger.info("PDF", mapOf("paper" to paperId, "fetched" to true, "bytes" to captured.bytes.size))
        return captured
    }

    private fun processPdf(paperId: String, pdf: CapturedPdf, render: Boolean): Pair<SavedPdf, List<CapturedPage>> {
        val localFile = File(dirs.pdfDir, "$paperId.pdf")
        val unchanged = localFile.exists() && sha256Hex(localFile.readBytes()) == pdf.sha256
        if (!unchanged) {
            atomicWriteBytes(localFile, pdf.bytes)
        }
        val pageDir = File(dirs.rawPagesDir, paperId)
        if (render && !pageDir.exists()) pageDir.mkdirs()

        val pages = mutableListOf<CapturedPage>()
        var textLayerPages = 0
        val pageCount: Int
        pdfOpener.open(localFile).use { doc ->
            pageCount = doc.pageCount
            for (pageNo in 1..pageCount) {
                val text = doc.extractText(pageNo, renderScale)
                if (text.reliable) textLayerPages += 1
                if (!render) continue
                val rendered = doc.renderPage(pageNo, renderScale)
                val pageFile = File(pageDir, "page-${pageNo.toString().padStart(3, '0')}.png")
                val pageHash = sha256Hex(rendered.pngBytes)
                val cacheHit = pageFile.exists() && sha256Hex(pageFile.readBytes()) == pageHash
                if (!cacheHit) {
                    atomicWriteBytes(pageFile, rendered.pngBytes)
                }
                pages.add(
                    CapturedPage(
                        pageNo = pageNo,
                        localPath = pageFile.absolutePath,
                        sha256 = pageHash,
                        width = rendered.width,
                        height = rendered.height,
                        cached = cacheHit,
                        text = text,
                    ),
                )
                AppLogger.info("PAGE", mapOf("page" to pageNo, "source" to "pdf", "cached" to cacheHit, "textLayer" to text.reliable))
            }
        }
        val saved = SavedPdf(
            localPath = localFile.absolutePath,
            sha256 = pdf.sha256,
            byteSize = pdf.bytes.size,
            pageCount = pageCount,
            textLayerPages = textLayerPages,
            sourceUrl = pdf.sourceUrl,
        )
        AppLogger.info(
            "PDF",
            mapOf(
                "paper" to paperId,
                "saved" to true,
                "cached" to unchanged,
                "pages" to saved.pageCount,
                "textLayerPages" to textLayerPages,
                "bytes" to saved.byteSize,
            ),
        )
        return saved to pages
    }

    companion object {
        const val PAGE_SIZE = 20

        fun buildProductsUrl(options: SearchOptions): String {
            val page = max(1, options.page).toString()
            val filtered = !options.subject.isNullOrBlank() ||
                !options.grade.isNullOrBlank() ||
                options.year != null ||
                !options.region.isNullOrBlank()
            val builder = JingshibangRoutes.PRODUCTS_API.toHttpUrl().newBuilder()
                .addQueryParameter("page", page)
                .addQueryParameter("limit", PAGE_SIZE.toString())
            if (!options.keyword.isNullOrBlank() && !filtered) {
                builder
                    .addQueryParameter("keyword", options.keyword)
                    .addQueryParameter("tab_type", "")
                    .addQueryParameter("selectOrder", "")
            } else {
                builder
                    .addQueryParameter("keyword", options.keyword.orEmpty())
                    .addQueryParameter("store_subject", options.subject.orEmpty())
                    .addQueryParameter("store_grade", options.grade.orEmpty())
                    .addQueryParameter("store_type", "")
                    .addQueryParameter("store_year", options.year?.toString().orEmpty())
                    .addQueryParameter("sort", "")
                    .addQueryParameter("selectOrder", "")
                    .addQueryParameter("district", options.region.orEmpty())
                    .addQueryParameter("include_assembly", "1")
            }
            return builder.build().toString()
        }

        fun buildPreviewUrl(paperId: String, detail: StoreInfo): String? {
            val type = if (detail.pdfAnswer.isNotBlank()) "answer" else "paper"
            val filepath = detail.pdfAnswer.ifBlank { detail.pdfPaper }
            if (filepath.isBlank()) return null
            return JingshibangRoutes.FILE_PREVIEW_API.toHttpUrl().newBuilder()
                .addQueryParameter("product_id", paperId)
                .addQueryParameter("type", type)
                .addQueryParameter("filepath", filepath)
                .build()
                .toString()
        }
    }
}

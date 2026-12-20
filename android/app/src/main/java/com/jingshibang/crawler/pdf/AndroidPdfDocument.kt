package com.jingshibang.crawler.pdf

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.jingshibang.crawler.model.PdfPageText
import com.jingshibang.crawler.model.PdfTextItem
import com.jingshibang.crawler.network.PdfDocumentHandle
import com.jingshibang.crawler.network.PdfDocumentOpener
import com.jingshibang.crawler.network.RenderedPagePng
import com.jingshibang.crawler.util.AppLogger
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.StringWriter
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

class AndroidPdfDocument private constructor(
    private val pfd: ParcelFileDescriptor,
    private val renderer: PdfRenderer,
    private val pdDocument: PDDocument?,
    private val pageSizesPt: List<Pair<Int, Int>>,
) : PdfDocumentHandle {

    override val pageCount: Int = renderer.pageCount

    @Synchronized
    override fun renderPage(pageNo: Int, scale: Float): RenderedPagePng {
        require(pageNo in 1..pageCount) { "Invalid page number $pageNo (total $pageCount)" }
        val (ptW, ptH) = pageSizesPt[pageNo - 1]
        val effScale = computeEffectiveScale(ptW, ptH, scale)
        val width = max(1, ceil(ptW * effScale).toInt())
        val height = max(1, ceil(ptH * effScale).toInt())

        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.WHITE)
            renderer.openPage(pageNo - 1).use { page ->
                val matrix = Matrix().apply { setScale(effScale, effScale) }
                page.render(bitmap, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            }
            val out = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            return RenderedPagePng(pngBytes = out.toByteArray(), width = width, height = height)
        } finally {
            bitmap.recycle()
        }
    }

    @Synchronized
    override fun extractText(pageNo: Int, scale: Float): PdfPageText {
        require(pageNo in 1..pageCount) { "Invalid page number $pageNo (total $pageCount)" }
        val (ptW, ptH) = pageSizesPt[pageNo - 1]
        val effScale = computeEffectiveScale(ptW, ptH, scale)
        val pixelW = max(1, ceil(ptW * effScale).toInt())
        val pixelH = max(1, ceil(ptH * effScale).toInt())

        val doc = pdDocument ?: return PdfPageText(
            pageNo = pageNo,
            width = pixelW,
            height = pixelH,
            lines = emptyList(),
            reliable = false,
        )

        val collected = mutableListOf<PdfTextItem>()
        try {
            val stripper = object : PDFTextStripper() {
                init {
                    sortByPosition = true
                    startPage = pageNo
                    endPage = pageNo
                }

                override fun writeString(text: String?, textPositions: MutableList<TextPosition>?) {
                    if (textPositions.isNullOrEmpty()) return
                    // Split into smaller items when fontSize jumps (e.g. sub/superscripts) or large horizontal gap occurs
                    val run = mutableListOf<TextPosition>()
                    fun flushRun() {
                        if (run.isEmpty()) return
                        val rawStr = buildString {
                            for (tp in run) {
                                val u = tp.unicode
                                if (u != null) append(u)
                            }
                        }
                        val repaired = TextLayout.repairPdfText(rawStr)
                        if (repaired.isNotEmpty()) {
                            val first = run.first()
                            val last = run.last()
                            val fontSize = run.maxOf { max(it.fontSizeInPt, it.heightDir) }.toDouble() * effScale.toDouble()
                            val effectiveFs = if (fontSize > 0.0) fontSize else 12.0 * effScale.toDouble()
                            val left = first.xDirAdj * effScale.toDouble()
                            val right = (last.xDirAdj + last.widthDirAdj) * effScale.toDouble()
                            val baseline = run.map { it.yDirAdj }.average() * effScale.toDouble()
                            collected.add(
                                PdfTextItem(
                                    text = repaired,
                                    left = left,
                                    right = max(left, right),
                                    top = baseline - effectiveFs,
                                    bottom = baseline + effectiveFs * 0.25,
                                    fontSize = effectiveFs,
                                ),
                            )
                        }
                        run.clear()
                    }

                    var prev: TextPosition? = null
                    for (tp in textPositions) {
                        val u = tp.unicode
                        if (u.isNullOrEmpty()) continue
                        val fs = max(tp.fontSizeInPt, tp.heightDir)
                        val prevFs = prev?.let { max(it.fontSizeInPt, it.heightDir) } ?: fs
                        val gap = prev?.let { tp.xDirAdj - (it.xDirAdj + it.widthDirAdj) } ?: 0f
                        val fontChanged = prev != null && kotlin.math.abs(fs - prevFs) > max(1.0f, prevFs * 0.15f)
                        val bigGap = prev != null && gap > max(2.0f, prevFs * 0.3f)
                        if (fontChanged || bigGap) {
                            flushRun()
                        }
                        run.add(tp)
                        prev = tp
                    }
                    flushRun()
                }
            }
            stripper.writeText(doc, StringWriter())
        } catch (e: Throwable) {
            AppLogger.warn("PDF_TEXT", mapOf("page" to pageNo, "error" to (e.message ?: e.toString())))
            return PdfPageText(
                pageNo = pageNo,
                width = pixelW,
                height = pixelH,
                lines = emptyList(),
                reliable = false,
            )
        }

        val lines = TextLayout.groupTextLines(collected)
        val joined = lines.joinToString("") { it.text }
        val reliable = TextLayout.textQuality(joined).reliable
        return PdfPageText(
            pageNo = pageNo,
            width = pixelW,
            height = pixelH,
            lines = lines,
            reliable = reliable,
        )
    }

    @Synchronized
    override fun close() {
        try {
            pdDocument?.close()
        } catch (_: Throwable) {
        }
        try {
            renderer.close()
        } catch (_: Throwable) {
        }
        try {
            pfd.close()
        } catch (_: Throwable) {
        }
    }

    companion object : PdfDocumentOpener {
        const val MAX_RENDER_DIMENSION = 4096

        fun computeEffectiveScale(pageWidthPt: Int, pageHeightPt: Int, requestedScale: Float): Float {
            val maxDim = max(1, max(pageWidthPt, pageHeightPt))
            val maxAllowedScale = MAX_RENDER_DIMENSION.toFloat() / maxDim.toFloat()
            return min(requestedScale.coerceAtLeast(0.5f), maxAllowedScale)
        }

        override fun open(pdfFile: File): AndroidPdfDocument {
            val pfd = ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY)
            val renderer = try {
                PdfRenderer(pfd)
            } catch (e: Throwable) {
                pfd.close()
                throw e
            }

            val sizes = try {
                val list = ArrayList<Pair<Int, Int>>(renderer.pageCount)
                for (i in 0 until renderer.pageCount) {
                    renderer.openPage(i).use { p ->
                        list.add(p.width to p.height)
                    }
                }
                list
            } catch (e: Throwable) {
                renderer.close()
                pfd.close()
                throw e
            }

            val pdDoc = try {
                PDDocument.load(pdfFile)
            } catch (e: Throwable) {
                AppLogger.warn("PDFBOX", mapOf("file" to pdfFile.name, "loadFailed" to (e.message ?: e.toString())))
                null
            }
            return AndroidPdfDocument(pfd, renderer, pdDoc, sizes)
        }
    }
}

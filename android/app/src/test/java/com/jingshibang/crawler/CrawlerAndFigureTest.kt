package com.jingshibang.crawler

import com.jingshibang.crawler.crawler.CrawlerEngine
import com.jingshibang.crawler.model.ExtractedOption
import com.jingshibang.crawler.model.ExtractedQuestion
import com.jingshibang.crawler.model.PdfTextItem
import com.jingshibang.crawler.model.PixelBox
import com.jingshibang.crawler.model.QuestionType
import com.jingshibang.crawler.model.ScoredQuestion
import com.jingshibang.crawler.pdf.GreyRaster
import com.jingshibang.crawler.pdf.RegionRaster
import com.jingshibang.crawler.vision.FigureAssetRefiner
import com.jingshibang.crawler.vision.VisionExtractor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrawlerAndFigureTest {

    private fun q(
        number: String,
        stem: String,
        from: Boolean = false,
        next: Boolean = false,
        type: QuestionType = QuestionType.SHORT_ANSWER,
        options: List<ExtractedOption> = emptyList(),
    ) = ExtractedQuestion(
        number = number,
        type = type,
        stemMarkdown = stem,
        options = options,
        confidence = 0.95,
        continuesFromPreviousPage = from,
        continuesOnNextPage = next,
    )

    private fun scored(value: ExtractedQuestion) = ScoredQuestion(value, 0.95, emptyList())

    @Test
    fun `looksLikeAnswerMaterial classifies answer pages without false positives`() {
        assertTrue(
            CrawlerEngine.looksLikeAnswerMaterial(
                listOf(
                    scored(q("1", "【详解】由条件可得……")),
                    scored(q("2", "【分析】先考察定义域……")),
                    scored(q("3", "普通题干")),
                ),
            ),
        )
        assertFalse(
            CrawlerEngine.looksLikeAnswerMaterial(
                listOf(
                    scored(q("1", "已知函数 \$f(x)\$，求其定义域。")),
                    scored(q("2", "如图，证明两直线平行。")),
                ),
            ),
        )
    }

    @Test
    fun `mergePendingQuestions respects question numbering across pages`() {
        val distinct = VisionExtractor.mergePendingQuestions(
            listOf(q("17", "第 17 题", next = true), q("18", "第 18 题", from = true)),
        )
        assertEquals(listOf("17", "18"), distinct.map { it.number })

        val merged = VisionExtractor.mergePendingQuestions(
            listOf(q("15", "上半部分", next = true), q("15", "下半部分", from = true)),
        )
        assertEquals(1, merged.size)
        assertTrue(merged[0].stemMarkdown.contains("下半部分"))
    }

    @Test
    fun `assertCompleteNumericSequence and assertChoiceOptionsComplete validate paper integrity`() {
        CrawlerEngine.assertCompleteNumericSequence(listOf("1", "2", "3"))

        val missingErr = runCatching {
            CrawlerEngine.assertCompleteNumericSequence(listOf("1", "2", "4"))
        }.exceptionOrNull()
        assertTrue(missingErr?.message?.contains("missing=[3]") == true)

        val dupErr = runCatching {
            CrawlerEngine.assertCompleteNumericSequence(listOf("1", "2", "2"))
        }.exceptionOrNull()
        assertTrue(dupErr?.message?.contains("duplicates=[2]") == true)

        val badChoice = q("3", "题干", type = QuestionType.SINGLE_CHOICE)
        val choiceErr = runCatching {
            CrawlerEngine.assertChoiceOptionsComplete(listOf(badChoice))
        }.exceptionOrNull()
        assertTrue(choiceErr?.message?.contains("[3]") == true)

        val goodChoice = badChoice.copy(options = listOf(ExtractedOption("A", "1"), ExtractedOption("B", "2")))
        CrawlerEngine.assertChoiceOptionsComplete(listOf(goodChoice))
    }

    @Test
    fun `continuationTextSimilarity matches paraphrased repeated stem`() {
        val previous = "如图，在三棱柱 ABC-A_1B_1C_1 中，三角形 ABC 为正三角形，D 是 AB 的中点"
        val continuation = "如图所示，三棱柱 ABC-A_1B_1C_1 中，点 D 为棱 AB 的中点"
        assertTrue(CrawlerEngine.continuationTextSimilarity(previous, continuation) >= 0.2)
        assertTrue(CrawlerEngine.continuationTextSimilarity(previous, "在三角形中求角 B") < 0.2)
    }

    @Test
    fun `findInkSnappedBox selects figure band intersecting seed and excludes text`() {
        val width = 100
        val height = 200
        val pixels = ByteArray(width * height) { 255.toByte() }
        fun inkRow(y: Int, from: Int, to: Int) {
            for (x in from..to) pixels[y * width + x] = 0
        }
        for (y in 20..30) inkRow(y, 10, 90)
        for (y in 70..130) {
            pixels[y * width + 20] = 0
            pixels[y * width + 80] = 0
        }
        inkRow(70, 20, 80)
        inkRow(130, 20, 80)
        for (y in 155..165) inkRow(y, 5, 95)

        assertEquals(
            PixelBox(left = 20, top = 70, right = 81, bottom = 131),
            FigureAssetRefiner.findInkSnappedBox(pixels, width, height, 75, 140),
        )
    }

    @Test
    fun `analyzeRegion detects non-text graphic and skips masked text`() {
        val width = 200
        val height = 200
        val pixels = ByteArray(width * height) { 255.toByte() }
        // Masked text box at y=20..40, x=20..120
        for (y in 22..36) {
            for (x in 22..118) pixels[y * width + x] = 0
        }
        // Unmasked figure box at y=80..140, x=50..130
        for (y in 80..140) {
            for (x in 50..130) pixels[y * width + x] = 0
        }
        val raster = GreyRaster(pixels, width, height)
        val textItem = PdfTextItem("已知如图", left = 20.0, top = 20.0, right = 120.0, bottom = 40.0, fontSize = 18.0)

        val analysis = RegionRaster.analyzeRegion(raster, 0.0, 200.0, listOf(textItem))
        assertFalse(analysis.empty)
        assertTrue(analysis.residualInkRatio > 0.0008)
        assertEquals(1, analysis.figures.size)
        assertEquals(PixelBox(left = 40, top = 70, right = 141, bottom = 151), analysis.figures[0])
    }
}

package com.jingshibang.crawler

import com.jingshibang.crawler.model.PdfPageText
import com.jingshibang.crawler.model.PdfTextItem
import com.jingshibang.crawler.model.PdfTextLine
import com.jingshibang.crawler.model.QuestionType
import com.jingshibang.crawler.pdf.TextLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TextLayoutTest {

    private fun makePage(
        pageNo: Int,
        texts: List<String>,
        fontSizes: Map<Int, Double> = emptyMap(),
        reliable: Boolean = true,
    ): PdfPageText {
        val lineHeight = 40.0
        val lines = texts.mapIndexed { idx, text ->
            val top = 100.0 + idx * lineHeight
            val fs = fontSizes[idx] ?: 27.0
            val item = PdfTextItem(
                text = text,
                left = 100.0,
                right = 100.0 + text.length * 27.0,
                top = top,
                bottom = top + 34.0,
                fontSize = fs,
            )
            PdfTextLine(
                text = text,
                items = listOf(item),
                left = item.left,
                top = item.top,
                right = item.right,
                bottom = item.bottom,
                fontSize = item.fontSize,
            )
        }
        return PdfPageText(pageNo = pageNo, width = 1500, height = 2100, lines = lines, reliable = reliable)
    }

    @Test
    fun `repairPdfText maps radical code points and surrogate math letters without folding Chinese punctuation`() {
        assertEquals("本试卷共 4 页，高一（下）f(x)", TextLayout.repairPdfText("本试卷共 4 ⻚，⾼⼀（下）𝑓(𝑥)"))
    }

    @Test
    fun `textQuality flags garbled text layers`() {
        assertTrue(TextLayout.textQuality("已知函数的定义域为全体实数，求函数的值域与单调区间。").reliable)
        assertFalse(TextLayout.textQuality("\uE001\uE002\uE003\uE004已知函数的定义域为全体实数求函数的值").reliable)
    }

    @Test
    fun `groupTextLines merges items on one baseline in left-to-right order`() {
        val lines = TextLayout.groupTextLines(
            listOf(
                PdfTextItem("B. 2", left = 400.0, right = 450.0, top = 100.0, bottom = 134.0, fontSize = 27.0),
                PdfTextItem("A. 1", left = 100.0, right = 150.0, top = 101.0, bottom = 135.0, fontSize = 27.0),
                PdfTextItem("2", left = 160.0, right = 170.0, top = 92.0, bottom = 112.0, fontSize = 16.0),
                PdfTextItem("下一行", left = 100.0, right = 180.0, top = 150.0, bottom = 184.0, fontSize = 27.0),
            ),
        )
        assertEquals(listOf("A. 1 2 B. 2", "下一行"), lines.map { it.text })
    }

    @Test
    fun `planQuestionRegions splits strictly, tracks continuations and stops at answer heading`() {
        val plan = TextLayout.planQuestionRegions(
            listOf(
                makePage(
                    1,
                    listOf(
                        "2026 期末试卷",
                        "一、选择题共 2 小题",
                        "1. 下列说法正确的是（ ）",
                        "A. 甲 B. 乙 C. 丙 D. 丁",
                        "2. 第二题题干",
                        "A. 一 B. 二",
                        "二、解答题",
                        "3. 简述丝绸之路的影响。",
                        "（1）列举两种物产；",
                    ),
                ),
                makePage(2, listOf("（2）说明其历史意义。", "参考答案", "1. A 2. B")),
            ),
        )
        assertEquals(4, plan.regions.size)
        assertEquals(listOf(1, 1, 1, 2), plan.regions.map { it.pageNo })
        assertEquals(listOf("1", "2", "3", "3"), plan.regions.map { it.questionNo })
        assertEquals(
            listOf(QuestionType.SINGLE_CHOICE, QuestionType.SINGLE_CHOICE, QuestionType.SHORT_ANSWER, QuestionType.SHORT_ANSWER),
            plan.regions.map { it.section },
        )
        assertEquals(listOf(false, false, false, true), plan.regions.map { it.continuesFromPreviousPage })
        assertTrue(plan.regions[2].continuesOnNextPage)
        assertEquals(2, plan.answerBoundary?.pageNo)
        assertEquals("answer-heading", plan.answerBoundary?.reason)
        assertTrue(plan.regions[3].bottom <= plan.answerBoundary!!.top)
    }

    @Test
    fun `planQuestionRegions cuts inline answer and analysis blocks`() {
        val plan = TextLayout.planQuestionRegions(
            listOf(makePage(1, listOf("1. 第一题题干内容", "【答案】B", "【解析】因为……", "2. 第二题题干内容"))),
        )
        assertEquals(
            listOf(listOf("1. 第一题题干内容"), listOf("2. 第二题题干内容")),
            plan.regions.map { r -> r.lines.map { it.text } },
        )
        assertEquals(140.0, plan.regions[0].bottom, 0.01)
    }

    @Test
    fun `planQuestionRegions treats numbering restart as answer key`() {
        val plan = TextLayout.planQuestionRegions(
            listOf(makePage(1, listOf("1. 第一题题干内容很长", "2. 第二题题干内容很长", "1. C 2. D"))),
        )
        assertEquals(2, plan.regions.size)
        assertEquals("numbering-restart", plan.answerBoundary?.reason)
    }

    @Test
    fun `planQuestionRegions ignores unreliable pages`() {
        val bad = makePage(2, listOf("乱码"), reliable = false)
        val plan = TextLayout.planQuestionRegions(listOf(makePage(1, listOf("1. 第一题题干内容很长很长")), bad))
        assertEquals(setOf(1), plan.plannedPages)
        assertFalse(plan.regions[0].continuesOnNextPage)
    }

    @Test
    fun `planQuestionRegions resyncs numbers and preserves top continuation after unreliable middle page`() {
        val p1 = makePage(
            1,
            listOf(
                "一、选择题",
                "1. 第一题",
                "A. 甲 B. 乙 C. 丙 D. 丁",
                "2. 第二题",
                "A. 甲 B. 乙 C. 丙 D. 丁",
            ),
        )
        val p2Unreliable = makePage(2, listOf("3. 第三题", "4. 第四题题干"), reliable = false)
        val p3 = makePage(
            3,
            listOf(
                "A. 选项A B. 选项B",
                "C. 选项C D. 选项D",
                "5. 第五题题干",
                "A. 甲 B. 乙 C. 丙 D. 丁",
                "6. 第六题题干",
                "A. 甲 B. 乙 C. 丙 D. 丁",
            ),
        )
        val p4Ans = makePage(4, listOf("参考答案", "题号 1 2 3 4 5 6", "答案 A B C D A B"), reliable = false)

        val plan = TextLayout.planQuestionRegions(listOf(p1, p2Unreliable, p3, p4Ans))
        assertEquals(setOf(1, 3), plan.plannedPages)
        assertEquals(listOf("1", "2", "4", "5", "6"), plan.regions.map { it.questionNo })
        assertTrue(plan.regions[2].continuesFromPreviousPage)
        assertEquals(4, plan.answerBoundary?.pageNo)
        assertEquals("answer-heading", plan.answerBoundary?.reason)
    }

    @Test
    fun `CrawlerEngine merges uncertain continuation fragments and deduplicates options`() {
        assertTrue(com.jingshibang.crawler.crawler.CrawlerEngine.isContinuationOrUncertainNumber("[UNCERTAIN: 题号未在图中显示]"))
        assertTrue(com.jingshibang.crawler.crawler.CrawlerEngine.isUncertainPlaceholderStem("[UNCERTAIN: 题干未在图中显示，仅见选项图示]"))
        val merged = com.jingshibang.crawler.crawler.CrawlerEngine.mergeOptionsByLabel(
            listOf(
                com.jingshibang.crawler.model.ExtractedOption("A", "真实选项A"),
                com.jingshibang.crawler.model.ExtractedOption("B", "真实选项B"),
            ),
            listOf(
                com.jingshibang.crawler.model.ExtractedOption("A", "[UNCERTAIN: 选项文字未显示]"),
                com.jingshibang.crawler.model.ExtractedOption("C", "制作简单的氢氧燃料电池"),
                com.jingshibang.crawler.model.ExtractedOption("D", "检验乙烯具有还原性"),
            ),
        )
        assertEquals(listOf("A", "B", "C", "D"), merged.map { it.label })
        assertEquals("真实选项A", merged[0].markdown)
        assertEquals("制作简单的氢氧燃料电池", merged[2].markdown)
    }

    @Test
    fun `VisionExtractor detects missing choice options when C and D are dropped`() {
        val incomplete = listOf(
            com.jingshibang.crawler.model.ExtractedQuestion(
                number = "2",
                type = QuestionType.SINGLE_CHOICE,
                stemMarkdown = "下列化学用语或图示表达正确的是",
                options = listOf(
                    com.jingshibang.crawler.model.ExtractedOption("A", "顺-2-丁烯"),
                    com.jingshibang.crawler.model.ExtractedOption("B", "乙醇球棍模型"),
                ),
                confidence = 0.98,
            ),
        )
        val hint = "2. 下列化学用语或图示表达正确的是\nA. 顺-2-丁烯\nB. 乙醇的球棍模型\nC. Mg 和 Cl 形成 MgCl2 的过程\nD. H2SO3 在水中电离"
        val missing = com.jingshibang.crawler.vision.VisionExtractor.findMissingChoiceLabels(incomplete, hint, 1)
        assertEquals(listOf("第2题-C", "第2题-D"), missing)
    }

    @Test
    fun `parseTextQuestion and isTextOnlyEligible behave accurately`() {
        fun regionFor(texts: List<String>, section: QuestionType? = QuestionType.SINGLE_CHOICE) =
            TextLayout.planQuestionRegions(listOf(makePage(1, texts))).regions[0].copy(section = section)

        val choice = regionFor(listOf("1. 下列关于古代科技的说法，正确的是（ ）", "A. 指南针 B. 造纸术", "C. 印刷术 D. 火药"))
        val parsed = TextLayout.parseTextQuestion(choice)
        assertNotNull(parsed)
        assertEquals("1", parsed!!.number)
        assertEquals(QuestionType.SINGLE_CHOICE, parsed.type)
        assertEquals(listOf("A:指南针", "B:造纸术", "C:印刷术", "D:火药"), parsed.options.map { "${it.label}:${it.markdown}" })

        assertNull(TextLayout.parseTextQuestion(regionFor(listOf("1. 选出正确的一项（ ）"))))

        val plain = regionFor(listOf("1. 我国古代四大发明中，最早传入欧洲的是________。"), QuestionType.FILL_BLANK)
        assertTrue(TextLayout.isTextOnlyEligible(plain, 0.0, TextLayout.parseTextQuestion(plain)))
        assertFalse(TextLayout.isTextOnlyEligible(plain, 0.01, TextLayout.parseTextQuestion(plain)))

        val math = regionFor(listOf("1. 已知函数 f(x)=x2+1，则 f(2) 的值为________。"), QuestionType.FILL_BLANK)
        assertFalse(TextLayout.isTextOnlyEligible(math, 0.0, TextLayout.parseTextQuestion(math)))

        val base = plain.lines[0]
        val exponent = PdfTextItem("2", base.right, base.top - 8.0, base.right + 14.0, base.top + 12.0, 14.0)
        val superscriptRegion = plain.copy(lines = mutableListOf(base.copy(items = base.items + exponent)))
        assertFalse(TextLayout.isTextOnlyEligible(superscriptRegion, 0.0, TextLayout.parseTextQuestion(superscriptRegion)))
    }
}

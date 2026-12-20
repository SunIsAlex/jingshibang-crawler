package com.jingshibang.crawler.pdf

import com.jingshibang.crawler.model.ExtractedOption
import com.jingshibang.crawler.model.ExtractedQuestion
import com.jingshibang.crawler.model.PdfPageText
import com.jingshibang.crawler.model.PdfTextItem
import com.jingshibang.crawler.model.PdfTextLine
import com.jingshibang.crawler.model.QuestionType
import java.text.Normalizer
import kotlin.math.max
import kotlin.math.min

data class TextQualityResult(
    val characters: Int,
    val garbled: Int,
    val reliable: Boolean,
)

data class QuestionRegion(
    val pageNo: Int,
    var top: Double,
    var bottom: Double,
    val questionNo: String,
    val continuesFromPreviousPage: Boolean,
    var continuesOnNextPage: Boolean,
    val section: QuestionType?,
    val lines: MutableList<PdfTextLine>,
)

data class AnswerBoundary(
    val pageNo: Int,
    val top: Double,
    val reason: String,
)

data class RegionPlan(
    val regions: MutableList<QuestionRegion>,
    val plannedPages: MutableSet<Int>,
    var answerBoundary: AnswerBoundary?,
)

object TextLayout {
    private val radicalSupplement: Map<String, String> = mapOf(
        "⺟" to "母", "⺠" to "民", "⻄" to "西", "⻅" to "见", "⻆" to "角", "⻈" to "讠", "⻉" to "贝",
        "⻋" to "车", "⻐" to "钅", "⻑" to "長", "⻓" to "长", "⻔" to "门", "⻗" to "雨", "⻘" to "青",
        "⻙" to "韦", "⻚" to "页", "⻛" to "风", "⻜" to "飞", "⻝" to "食", "⻠" to "饣", "⻢" to "马",
        "⻣" to "骨", "⻤" to "鬼", "⻥" to "鱼", "⻦" to "鸟", "⻧" to "卤", "⻨" to "麦", "⻩" to "黄",
        "⻪" to "黾", "⻬" to "齐", "⻮" to "齿", "⻰" to "龙", "⻳" to "龟",
    )

    private val multiSpaces = Regex("""\s+""")
    private val questionStart = Regex("""^\s*(\d{1,3})\s*[.．、](?!\d)\s*""")
    private val sectionHeading = Regex("""^\s*[一二三四五六七八九十]{1,3}\s*[、.．]""")
    private val pageFurniture = Regex("""第\s*\d+\s*页|共\s*\d+\s*页|^\s*[-—]?\s*\d{1,3}\s*[-—]?\s*$""")
    private val answerHeading = Regex("""^(?:参考答案|答案|答案(?:与|及)(?:解析|详解|评分标准)|参考答案(?:与|及)(?:解析|详解|评分标准)|试题解析|评分标准)$""")
    private val inlineAnswer = Regex("""^\s*(?:【\s*(?:答案|解析|详解|分析|点睛|解答|考点|评析|点评)\s*】|(?:答案|解析|详解)\s*[:：])""")
    private val answerHeadingStrip = Regex("""[\s:：【】\[\]()（）]""")
    private val optionMarkerRegex = Regex("""(?:^|[\s\n])([A-H])\s*[.．、]\s*""")
    private val blankRegex = Regex("""_{3,}|＿{2,}""")
    private val mathLikeRegex = Regex("""[A-Za-z=+−<>≤≥≠≈±×÷·∶∵∴√∑∏∫∞∈∉⊂⊃⊆⊇∪∩∠⊥∥△▱⊙πθαβγδλμσφωΔΩ′″^/|{}\\]""")

    /** Repair PDF ToUnicode artifacts without NFKC-folding ordinary full-width Chinese punctuation. */
    fun repairPdfText(input: String): String {
        val output = StringBuilder(input.length)
        var i = 0
        while (i < input.length) {
            val cp = input.codePointAt(i)
            val charCount = Character.charCount(cp)
            val glyph = input.substring(i, i + charCount)
            val replacement = radicalSupplement[glyph]
            if (replacement != null) {
                output.append(replacement)
            } else if (cp in 0x2F00..0x2FDF || cp in 0xF900..0xFAFF || cp in 0x1D400..0x1D7FF) {
                output.append(Normalizer.normalize(glyph, Normalizer.Form.NFKC))
            } else {
                output.append(glyph)
            }
            i += charCount
        }
        return output.toString()
    }

    fun textQuality(text: String): TextQualityResult {
        var characters = 0
        var garbled = 0
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val charCount = Character.charCount(cp)
            i += charCount
            if (Character.isWhitespace(cp) || Character.isSpaceChar(cp)) continue
            characters += 1
            if (cp == 0xFFFD || cp in 0xE000..0xF8FF || cp >= 0xF0000 || cp < 0x20) {
                garbled += 1
            }
        }
        val reliable = characters >= 20 && garbled.toDouble() / max(1, characters) < 0.10
        return TextQualityResult(characters = characters, garbled = garbled, reliable = reliable)
    }

    private data class MutableLine(
        val items: MutableList<PdfTextItem>,
        var left: Double,
        var top: Double,
        var right: Double,
        var bottom: Double,
        var fontSize: Double,
    )

    fun groupTextLines(items: List<PdfTextItem>): List<PdfTextLine> {
        val sorted = items
            .filter { it.text.isNotEmpty() && it.right >= it.left }
            .sortedWith(compareBy<PdfTextItem> { it.top }.thenBy { it.left })
        val lines = mutableListOf<MutableLine>()
        for (item in sorted) {
            val height = item.bottom - item.top
            val recentStart = max(0, lines.size - 4)
            var matched: MutableLine? = null
            for (idx in recentStart until lines.size) {
                val candidate = lines[idx]
                val overlap = min(candidate.bottom, item.bottom) - max(candidate.top, item.top)
                if (overlap >= 0.5 * min(height, candidate.bottom - candidate.top)) {
                    matched = candidate
                    break
                }
            }
            if (matched != null) {
                matched.items.add(item)
                matched.top = min(matched.top, item.top)
                matched.bottom = max(matched.bottom, item.bottom)
                matched.left = min(matched.left, item.left)
                matched.right = max(matched.right, item.right)
                matched.fontSize = max(matched.fontSize, item.fontSize)
            } else {
                lines.add(
                    MutableLine(
                        items = mutableListOf(item),
                        left = item.left,
                        top = item.top,
                        right = item.right,
                        bottom = item.bottom,
                        fontSize = item.fontSize,
                    ),
                )
            }
        }

        val built = mutableListOf<PdfTextLine>()
        for (line in lines) {
            line.items.sortBy { it.left }
            val sb = StringBuilder()
            var previous: PdfTextItem? = null
            for (item in line.items) {
                if (previous != null &&
                    item.left - previous.right > 0.3 * max(item.fontSize, previous.fontSize) &&
                    (sb.isEmpty() || !Character.isWhitespace(sb.last()))
                ) {
                    sb.append(' ')
                }
                sb.append(item.text)
                previous = item
            }
            val text = sb.toString().replace(multiSpaces, " ").trim()
            if (text.isNotEmpty()) {
                built.add(
                    PdfTextLine(
                        text = text,
                        items = line.items.toList(),
                        left = line.left,
                        top = line.top,
                        right = line.right,
                        bottom = line.bottom,
                        fontSize = line.fontSize,
                    ),
                )
            }
        }
        return built.sortedBy { it.top }
    }

    fun isAnswerHeading(text: String): Boolean {
        val stripped = text.replace(answerHeadingStrip, "")
        return answerHeading.matches(stripped)
    }

    fun sectionTypeFromHeading(text: String): QuestionType? {
        return when {
            Regex("""多选|多项选择|不定项""").containsMatchIn(text) -> QuestionType.MULTIPLE_CHOICE
            Regex("""选择题""").containsMatchIn(text) -> QuestionType.SINGLE_CHOICE
            Regex("""填空题""").containsMatchIn(text) -> QuestionType.FILL_BLANK
            Regex("""判断题""").containsMatchIn(text) -> QuestionType.TRUE_FALSE
            Regex("""证明题""").containsMatchIn(text) -> QuestionType.PROOF
            Regex("""解答题|计算题|简答题|论述题|材料|综合题|探究题|应用题""").containsMatchIn(text) -> QuestionType.SHORT_ANSWER
            else -> null
        }
    }

    fun planQuestionRegions(pages: List<PdfPageText>): RegionPlan {
        val plan = RegionPlan(regions = mutableListOf(), plannedPages = mutableSetOf(), answerBoundary = null)
        var lastNo = 0
        var section: QuestionType? = null
        var open: QuestionRegion? = null
        var skippedUnreliablePage = false

        for (page in pages) {
            if (!page.reliable) {
                // Even on a noisy/unreliable page, still check if an explicit answer heading starts here.
                val ansLine = page.lines.firstOrNull { isAnswerHeading(it.text) }
                if (ansLine != null && lastNo >= 2) {
                    plan.answerBoundary = AnswerBoundary(
                        pageNo = page.pageNo,
                        top = ansLine.top,
                        reason = "answer-heading",
                    )
                    return plan
                }
                open = null
                skippedUnreliablePage = true
                continue
            }
            val regionsBeforePage = plan.regions.size
            val content = page.lines.filter { line ->
                !(pageFurniture.containsMatchIn(line.text) && (line.top < page.height * 0.08 || line.bottom > page.height * 0.92))
            }
            val contentSet = content.toHashSet()
            val minLineTop = content.minOfOrNull { it.top } ?: page.height.toDouble()
            val contentTop = max(0.0, min(page.height.toDouble(), minLineTop) - 4.0)
            val footer = page.lines.filter { line -> line.top >= page.height * 0.92 && line !in contentSet }
            val pageBottom = footer.minOfOrNull { it.top } ?: page.height.toDouble()

            var current: QuestionRegion? = null
            var skipping = false
            var continuedFrom: QuestionRegion? = open
            val leadingLinesAfterGap = mutableListOf<PdfTextLine>()

            fun close(bottom: Double, reachedPageEnd: Boolean = false) {
                val region = current
                current = null
                open = null
                if (region == null) return
                region.bottom = max(region.top + 1.0, bottom)
                val keep = region.lines.isNotEmpty() ||
                    (region.continuesFromPreviousPage && region.bottom - region.top >= page.height * 0.03)
                if (keep) plan.regions.add(region)
                if (region.continuesFromPreviousPage && continuedFrom != null) {
                    continuedFrom!!.continuesOnNextPage = keep
                }
                if (keep && reachedPageEnd) {
                    open = region
                }
            }

            if (continuedFrom != null) {
                current = QuestionRegion(
                    pageNo = page.pageNo,
                    top = contentTop,
                    bottom = pageBottom,
                    questionNo = continuedFrom.questionNo,
                    continuesFromPreviousPage = true,
                    continuesOnNextPage = false,
                    section = continuedFrom.section,
                    lines = mutableListOf(),
                )
            }

            for (line in content) {
                val number = questionStart.find(line.text)?.groupValues?.get(1)
                val numInt = number?.toIntOrNull()
                val heading = isAnswerHeading(line.text)
                if (heading || (number == "1" && lastNo >= 2)) {
                    close(line.top)
                    if (plan.regions.size > regionsBeforePage) {
                        plan.plannedPages.add(page.pageNo)
                    }
                    plan.answerBoundary = AnswerBoundary(
                        pageNo = page.pageNo,
                        top = line.top,
                        reason = if (heading) "answer-heading" else "numbering-restart",
                    )
                    return plan
                }
                if (inlineAnswer.containsMatchIn(line.text)) {
                    close(line.top)
                    skipping = true
                    continue
                }
                if (sectionHeading.containsMatchIn(line.text)) {
                    close(line.top)
                    skipping = false
                    section = sectionTypeFromHeading(line.text) ?: section
                    continue
                }
                val isExpectedNext = numInt != null && (
                    numInt == lastNo + 1 ||
                        (skippedUnreliablePage && numInt > lastNo && numInt <= lastNo + 15)
                    )
                if (isExpectedNext && number != null && numInt != null) {
                    if (skippedUnreliablePage && current == null && leadingLinesAfterGap.isNotEmpty() && numInt > 1) {
                        // Preserve options/figures at top of this page belonging to the previous question across an unreliable page!
                        val prevNo = (numInt - 1).toString()
                        plan.regions.add(
                            QuestionRegion(
                                pageNo = page.pageNo,
                                top = contentTop,
                                bottom = max(contentTop + 1.0, line.top),
                                questionNo = prevNo,
                                continuesFromPreviousPage = true,
                                continuesOnNextPage = false,
                                section = section,
                                lines = leadingLinesAfterGap.toMutableList(),
                            ),
                        )
                    }
                    leadingLinesAfterGap.clear()
                    skippedUnreliablePage = false
                    close(line.top)
                    skipping = false
                    lastNo = numInt
                    continuedFrom = null
                    current = QuestionRegion(
                        pageNo = page.pageNo,
                        top = line.top,
                        bottom = pageBottom,
                        questionNo = number,
                        continuesFromPreviousPage = false,
                        continuesOnNextPage = false,
                        section = section,
                        lines = mutableListOf(line),
                    )
                    continue
                }
                if (current != null && !skipping) {
                    current!!.lines.add(line)
                } else if (skippedUnreliablePage && current == null && !skipping) {
                    leadingLinesAfterGap.add(line)
                }
            }
            close(pageBottom, reachedPageEnd = true)
            if (plan.regions.size > regionsBeforePage) {
                plan.plannedPages.add(page.pageNo)
            } else {
                // Do NOT trap a page with 0 planned regions in plannedPages; let Vision fallback handle it!
                open = null
                skippedUnreliablePage = true
            }
        }
        return plan
    }

    fun regionText(region: QuestionRegion): String = region.lines.joinToString("\n") { it.text }

    fun linesInBand(lines: List<PdfTextLine>, top: Double, bottom: Double): List<PdfTextLine> {
        return lines.filter { it.bottom > top && it.top < bottom }
    }

    private data class OptionMarker(val label: String, val index: Int, val end: Int)

    private fun splitOptions(text: String, anyStart: Boolean): Pair<String, List<ExtractedOption>> {
        val markers = optionMarkerRegex.findAll(text).map { match ->
            OptionMarker(
                label = match.groupValues[1],
                index = match.range.first,
                end = match.range.last + 1,
            )
        }.toList()

        var best = emptyList<OptionMarker>()
        for (start in markers.indices) {
            if (!anyStart && markers[start].label != "A") continue
            val chain = mutableListOf(markers[start])
            for (marker in markers.subList(start + 1, markers.size)) {
                if (marker.label[0].code == chain.last().label[0].code + 1) {
                    chain.add(marker)
                }
            }
            if (chain.size > best.size) best = chain
        }
        if (best.size < if (anyStart) 1 else 2) {
            return text.trim() to emptyList()
        }
        val options = best.mapIndexed { idx, marker ->
            val nextIdx = best.getOrNull(idx + 1)?.index ?: text.length
            ExtractedOption(
                label = marker.label,
                markdown = text.substring(marker.end, nextIdx).replace(multiSpaces, " ").trim(),
            )
        }
        return text.substring(0, best.first().index).trim() to options
    }

    fun parseTextQuestion(region: QuestionRegion): ExtractedQuestion? {
        var text = regionText(region)
        if (!region.continuesFromPreviousPage) {
            text = text.replaceFirst(questionStart, "")
        }
        val (stem, options) = splitOptions(text, region.continuesFromPreviousPage)
        val choice = region.section == QuestionType.SINGLE_CHOICE || region.section == QuestionType.MULTIPLE_CHOICE
        if (choice && options.size < 2 && !region.continuesFromPreviousPage && !region.continuesOnNextPage) {
            return null
        }
        if (stem.isEmpty() && options.isEmpty()) return null
        val type = when {
            options.size >= 2 -> {
                if (region.section == QuestionType.MULTIPLE_CHOICE || Regex("""多选|多项|不定项""").containsMatchIn(stem)) {
                    QuestionType.MULTIPLE_CHOICE
                } else {
                    QuestionType.SINGLE_CHOICE
                }
            }
            region.section != null -> region.section
            blankRegex.containsMatchIn(stem) -> QuestionType.FILL_BLANK
            else -> QuestionType.SHORT_ANSWER
        }
        return ExtractedQuestion(
            number = region.questionNo,
            type = type,
            stemMarkdown = stem.ifEmpty { "（续）" },
            options = options,
            images = emptyList(),
            confidence = 0.97,
            uncertainRegions = emptyList(),
            continuesFromPreviousPage = region.continuesFromPreviousPage,
            continuesOnNextPage = region.continuesOnNextPage,
        )
    }

    fun isTextOnlyEligible(region: QuestionRegion, residualInkRatio: Double, question: ExtractedQuestion?): Boolean {
        if (question == null || region.lines.isEmpty()) return false
        val content = buildString {
            append(question.stemMarkdown)
            for (opt in question.options) {
                append('\n')
                append(opt.markdown)
            }
        }
        if (mathLikeRegex.containsMatchIn(content)) return false
        val sizes = region.lines
            .flatMap { it.items }
            .filter { it.text.trim().isNotEmpty() }
            .map { it.fontSize }
            .sorted()
        val median = sizes.getOrNull(sizes.size / 2) ?: 0.0
        if (sizes.any { it < median * 0.8 }) return false
        return residualInkRatio < 0.0008
    }
}

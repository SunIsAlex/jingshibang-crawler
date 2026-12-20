package com.jingshibang.crawler.pdf

import com.jingshibang.crawler.model.ExtractedOption
import com.jingshibang.crawler.model.ExtractedQuestion
import com.jingshibang.crawler.model.PdfPageText
import com.jingshibang.crawler.model.QuestionType
import com.jingshibang.crawler.model.SubQuestionType

data class ParsedEnglishPassage(
    val sectionType: String, // "cloze" | "grammar_cloze" | "reading"
    val label: String,
    val title: String?,
    val paragraphs: List<String>,
    val passageText: String,
    val questions: List<ParsedEnglishQuestion>,
)

data class ParsedEnglishQuestion(
    val question: ExtractedQuestion,
    val subType: SubQuestionType,
    val subIndex: Int,
    val blankHint: String? = null,
    val answer: String? = null,
    val analysis: String? = null,
)

/**
 * Native Kotlin port of Beijing High School English PDF parsing (adapted from
 * src/english/reading-extractor.ts and scripts/extract-grammar-cloze.mjs).
 * Extracts Cloze, Grammar Cloze (A/B/C passages with inline hints), and Reading A/B/C/D
 * passages directly from embedded PDF text layers with zero Vision API calls.
 */
object EnglishPaperParser {
    private val pageFurniture = Regex("""第\s*\d+\s*页|共\s*\d+\s*页|^\s*[-—]?\s*\d{1,3}\s*[-—]?\s*$""")
    private val clozeStartRegex = Regex("""^(?:第一节\s*[（(]?完[形型]填空|一、\s*完[形型]填空|完[形型]填空)""")
    private val grammarStartRegex = Regex("""(?:^(?:二、\s*语法填空|第二节\s*语法填空|语法填空$)|阅读下[列面](?:短文|材料)[，,]\s*(?:根据短文内容填空|在空白处填入))""")
    private val readingStartRegex = Regex("""^(?:第二部分\s*[：:_—\s]*阅读|第三部分\s*[：:_—\s]*阅读|第一节\s*阅读|三、\s*阅读理解|阅读理解\s*$)""")
    private val writingOrStopRegex = Regex("""^(?:第[三四五]部分\s*[：:_—\s]*(?:书面表达|写作)|第二节\s*[（(]\s*(?:共\s*5\s*小题|七选五)|七选五|书面表达|阅读表达)""")

    private val passageLabelOnlyRegex = Regex("""^([A-D])$""")
    private val blankWithNumberRegex = Regex("""(\d{1,2})\s*_{2,}(?:\s*[（(]\s*([A-Za-z][A-Za-z\s'-]{0,24})\s*[）)])?""")
    private val blankUnderscoreFirstRegex = Regex("""_{2,}\s*(\d{1,2})\s*_{0,}(?:\s*[（(]\s*([A-Za-z][A-Za-z\s'-]{0,24})\s*[）)])?""")
    private val numberedStemRegex = Regex("""^(\d{1,2})\s*[.．、]\s*(.+)$""")
    private val optionMarkerRegex = Regex("""(?:^|\s)([A-D])\s*[.．、]\s*""")
    private val mainIdeaStemRegex = Regex("""best\s+title|main\s+(?:idea|theme|topic|purpose)|mainly\s+(?:about|discuss|tell|focus)|author(?:'s)?\s+purpose|主旨|最佳标题""", RegexOption.IGNORE_CASE)

    fun parse(pages: List<PdfPageText>): List<ParsedEnglishPassage> {
        val reliablePages = pages.filter { it.reliable }
        if (reliablePages.isEmpty()) return emptyList()

        val allLines = reliablePages.flatMap { page ->
            page.lines.filter { line ->
                !(pageFurniture.containsMatchIn(line.text) && (line.top < page.height * 0.08 || line.bottom > page.height * 0.92))
            }.map { it.text.trim() }.filter { it.isNotEmpty() }
        }
        if (allLines.isEmpty()) return emptyList()

        // Find answer section boundary
        val answerIdx = allLines.indexOfFirst { TextLayout.isAnswerHeading(it) }
        val examLines = if (answerIdx > 0) allLines.subList(0, answerIdx) else allLines
        val answerMap = AnswerExtractor.extract(pages)

        val result = mutableListOf<ParsedEnglishPassage>()
        result.addAll(parseGrammarCloze(examLines, answerMap))
        result.addAll(parseCloze(examLines, answerMap))
        result.addAll(parseReading(examLines, answerMap))
        return result.filter { it.questions.isNotEmpty() }
    }

    private fun parseGrammarCloze(
        lines: List<String>,
        answerMap: Map<String, ExtractedPaperAnswer>,
    ): List<ParsedEnglishPassage> {
        val start = lines.indexOfFirst { grammarStartRegex.containsMatchIn(it) }
        if (start < 0) return emptyList()
        var end = lines.size
        for (i in (start + 1) until lines.size) {
            if (readingStartRegex.containsMatchIn(lines[i]) || writingOrStopRegex.containsMatchIn(lines[i])) {
                end = i
                break
            }
        }
        val slice = lines.subList(start, end)
        // Split by sub-passage labels A / B / C (Beijing style) or keep single passage
        val buckets = mutableListOf<Pair<String, MutableList<String>>>()
        var currentLabel = "语法填空"
        var currentLines = mutableListOf<String>()

        fun flush() {
            val cleaned = currentLines.filterNot { isGrammarInstruction(it) }
            if (cleaned.isNotEmpty()) {
                buckets.add(currentLabel to cleaned.toMutableList())
            }
            currentLines = mutableListOf()
        }

        for (line in slice) {
            val lbl = passageLabelOnlyRegex.matchEntire(line)?.groupValues?.get(1)
            if (lbl != null && lbl in setOf("A", "B", "C")) {
                flush()
                currentLabel = "语法填空 $lbl"
            } else {
                currentLines.add(line)
            }
        }
        flush()

        val passages = mutableListOf<ParsedEnglishPassage>()
        for ((label, pLines) in buckets) {
            val joined = pLines.joinToString(" ").replace(Regex("""\s+"""), " ").trim()
            val found = linkedMapOf<Int, Pair<String, String?>>() // qNo -> (context, hint)

            for (m in blankWithNumberRegex.findAll(joined)) {
                val qNo = m.groupValues[1].toIntOrNull() ?: continue
                val hint = m.groupValues[2].trim().ifBlank { null }
                found[qNo] = extractBlankSnippet(joined, m.range) to hint
            }
            for (m in blankUnderscoreFirstRegex.findAll(joined)) {
                val qNo = m.groupValues[1].toIntOrNull() ?: continue
                if (qNo !in found) {
                    val hint = m.groupValues[2].trim().ifBlank { null }
                    found[qNo] = extractBlankSnippet(joined, m.range) to hint
                }
            }

            if (found.isEmpty()) continue
            val sortedNos = found.keys.sorted()
            val qs = sortedNos.mapIndexed { idx, qNo ->
                val (snippet, hint) = found[qNo]!!
                val ansData = answerMap[qNo.toString()]
                val hintSuffix = if (hint != null) "（提示词：$hint）" else "（无提示词，填 1 个词）"
                ParsedEnglishQuestion(
                    question = ExtractedQuestion(
                        number = qNo.toString(),
                        type = QuestionType.FILL_BLANK,
                        stemMarkdown = "第 $qNo 空$hintSuffix：$snippet",
                        options = emptyList(),
                        confidence = 0.96,
                    ),
                    subType = SubQuestionType.GRAMMAR_CLOZE,
                    subIndex = idx + 1,
                    blankHint = hint,
                    answer = ansData?.answer?.takeIf { it.isNotBlank() },
                    analysis = ansData?.analysis,
                )
            }
            passages.add(
                ParsedEnglishPassage(
                    sectionType = "grammar_cloze",
                    label = label,
                    title = label,
                    paragraphs = listOf(joined),
                    passageText = joined,
                    questions = qs,
                ),
            )
        }
        return passages
    }

    private fun parseCloze(
        lines: List<String>,
        answerMap: Map<String, ExtractedPaperAnswer>,
    ): List<ParsedEnglishPassage> {
        val start = lines.indexOfFirst { clozeStartRegex.containsMatchIn(it) }
        if (start < 0) return emptyList()
        var end = lines.size
        for (i in (start + 1) until lines.size) {
            if (grammarStartRegex.containsMatchIn(lines[i]) || readingStartRegex.containsMatchIn(lines[i])) {
                end = i
                break
            }
        }
        val slice = lines.subList(start + 1, end)
        val passageLines = mutableListOf<String>()
        val optionLines = mutableListOf<String>()
        var inOptions = false

        for (line in slice) {
            if (!inOptions && numberedStemRegex.matches(line) && optionMarkerRegex.containsMatchIn(line)) {
                inOptions = true
            }
            if (inOptions) optionLines.add(line) else passageLines.add(line)
        }

        val passageText = passageLines
            .filterNot { Regex("""阅读下面短文|从每题所给|共\s*\d+\s*小题|答题卡""").containsMatchIn(it) }
            .joinToString(" ")
            .replace(Regex("""\s+"""), " ")
            .trim()
        if (passageText.length < 80 || optionLines.isEmpty()) return emptyList()

        val parsedQs = parseNumberedChoiceQuestions(optionLines, SubQuestionType.CLOZE, answerMap)
        if (parsedQs.size < 5) return emptyList()

        return listOf(
            ParsedEnglishPassage(
                sectionType = "cloze",
                label = "完形填空",
                title = "完形填空",
                paragraphs = listOf(passageText),
                passageText = passageText,
                questions = parsedQs,
            ),
        )
    }

    private fun parseReading(
        lines: List<String>,
        answerMap: Map<String, ExtractedPaperAnswer>,
    ): List<ParsedEnglishPassage> {
        val start = lines.indexOfFirst { readingStartRegex.containsMatchIn(it) }
        if (start < 0) return emptyList()
        var end = lines.size
        for (i in (start + 1) until lines.size) {
            if (writingOrStopRegex.containsMatchIn(lines[i])) {
                end = i
                break
            }
        }
        val slice = lines.subList(start + 1, end)
        val buckets = mutableListOf<Pair<String, MutableList<String>>>()
        var currentLabel: String? = null
        var currentLines = mutableListOf<String>()

        fun flush() {
            if (currentLabel != null && currentLines.isNotEmpty()) {
                buckets.add(currentLabel!! to currentLines)
            }
            currentLines = mutableListOf()
        }

        for (line in slice) {
            val lbl = passageLabelOnlyRegex.matchEntire(line)?.groupValues?.get(1)
            if (lbl != null) {
                flush()
                currentLabel = lbl
            } else if (currentLabel != null) {
                currentLines.add(line)
            }
        }
        flush()

        val passages = mutableListOf<ParsedEnglishPassage>()
        for ((label, pLines) in buckets) {
            val firstQIdx = pLines.indexOfFirst { line ->
                val m = numberedStemRegex.matchEntire(line)
                m != null && (m.groupValues[1].toIntOrNull() ?: 0) >= 15 && m.groupValues[2].length >= 12
            }
            if (firstQIdx <= 0) continue
            val proseLines = pLines.subList(0, firstQIdx)
            val qLines = pLines.subList(firstQIdx, pLines.size)

            val proseText = proseLines.joinToString(" ").replace(Regex("""\s+"""), " ").trim()
            if (proseText.length < 100) continue

            val parsedQs = parseNumberedChoiceQuestions(qLines, SubQuestionType.READING_DETAIL, answerMap)
                .map { pq ->
                    val isMain = mainIdeaStemRegex.containsMatchIn(pq.question.stemMarkdown)
                    if (isMain) pq.copy(subType = SubQuestionType.READING_MAIN) else pq
                }
            if (parsedQs.isEmpty()) continue

            passages.add(
                ParsedEnglishPassage(
                    sectionType = "reading",
                    label = "阅读 $label 篇",
                    title = "Passage $label",
                    paragraphs = listOf(proseText),
                    passageText = proseText,
                    questions = parsedQs,
                ),
            )
        }
        return passages
    }

    private fun parseNumberedChoiceQuestions(
        lines: List<String>,
        defaultSubType: SubQuestionType,
        answerMap: Map<String, ExtractedPaperAnswer>,
    ): List<ParsedEnglishQuestion> {
        val rawBlocks = mutableListOf<Pair<String, StringBuilder>>()
        for (line in lines) {
            val m = numberedStemRegex.matchEntire(line)
            if (m != null) {
                rawBlocks.add(m.groupValues[1] to StringBuilder(m.groupValues[2]))
            } else if (rawBlocks.isNotEmpty()) {
                rawBlocks.last().second.append(' ').append(line)
            }
        }

        val out = mutableListOf<ParsedEnglishQuestion>()
        rawBlocks.forEachIndexed { idx, (qNo, sb) ->
            val full = sb.toString().replace(Regex("""\s+"""), " ").trim()
            val markers = optionMarkerRegex.findAll(full).toList()
            val chain = mutableListOf<MatchResult>()
            for (m in markers) {
                val letter = m.groupValues[1]
                if (chain.isEmpty()) {
                    if (letter == "A") chain.add(m)
                } else if (letter[0] == chain.last().groupValues[1][0] + 1) {
                    chain.add(m)
                }
            }
            if (chain.size < 2) return@forEachIndexed
            val stem = full.substring(0, chain.first().range.first).trim().ifBlank { "第 $qNo 空选择最佳选项" }
            val opts = chain.mapIndexed { oIdx, m ->
                val contentStart = m.range.last + 1
                val contentEnd = chain.getOrNull(oIdx + 1)?.range?.first ?: full.length
                ExtractedOption(
                    label = m.groupValues[1],
                    markdown = full.substring(contentStart, contentEnd).trim(),
                )
            }
            val ansData = answerMap[qNo]
            out.add(
                ParsedEnglishQuestion(
                    question = ExtractedQuestion(
                        number = qNo,
                        type = QuestionType.SINGLE_CHOICE,
                        stemMarkdown = stem,
                        options = opts,
                        confidence = 0.96,
                    ),
                    subType = defaultSubType,
                    subIndex = idx + 1,
                    answer = ansData?.answer?.takeIf { it.isNotBlank() },
                    analysis = ansData?.analysis,
                ),
            )
        }
        return out
    }

    private fun extractBlankSnippet(passage: String, range: IntRange): String {
        val start = (range.first - 55).coerceAtLeast(0)
        val end = (range.last + 60).coerceAtMost(passage.length)
        val prefix = if (start > 0) "…" else ""
        val suffix = if (end < passage.length) "…" else ""
        return "$prefix${passage.substring(start, end).trim()}$suffix"
    }

    private fun isGrammarInstruction(line: String): Boolean {
        if (Regex("""_{2,}|[（(]\s*[A-Za-z]{2,}\s*[）)]""").containsMatchIn(line)) return false
        return Regex("""^(?:二、\s*语法填空|第二节|语法填空$|阅读下[列面](?:短文|材料)|在未给提示词|在给出提示词|请在答题|（?\s*共\s*\d+\s*小题)""").containsMatchIn(line)
    }
}

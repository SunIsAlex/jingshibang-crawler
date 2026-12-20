package com.jingshibang.crawler.pdf

import com.jingshibang.crawler.model.PdfPageText

data class ExtractedPaperAnswer(
    val questionNo: String,
    val answer: String,
    val analysis: String? = null,
)

/**
 * Extracts original reference answers and explanations from a PDF's text layer:
 * 1) Interleaved 【答案】/【解析】 blocks between questions.
 * 2) Dedicated "参考答案 / 答案与解析" section (tables, compact ranges, numbered answers, detailed analysis).
 * Answers are stored separately and remain hidden during practice until submission.
 */
object AnswerExtractor {
    private val questionStart = Regex("""^\s*(\d{1,3})\s*[.．、](?!\d)\s*""")
    private val inlineAnswerTag = Regex("""^\s*(?:【\s*答案\s*】|答案\s*[:：])\s*(.*)""")
    private val inlineAnalysisTag = Regex("""^\s*(?:【\s*(?:解析|详解|分析|点睛|解答|评析)\s*】|(?:解析|详解|分析)\s*[:：])\s*(.*)""")
    private val sectionHeader = Regex("""^\s*(?:第[一二三四五六]部分|[一二三四五六七八九十]{1,3}\s*[、.．])""")
    private val pageFurniture = Regex("""第\s*\d+\s*页|共\s*\d+\s*页|^\s*[-—]?\s*\d{1,3}\s*[-—]?\s*$""")

    private val rangeChoiceRegex = Regex("""(\d{1,2})\s*[-—~～至]\s*(\d{1,2})\s*[:：.\s]\s*([A-G]{2,15})\b""")
    private val numberedChoiceRegex = Regex("""(?:^|\s|】)(\d{1,3})\s*[.．、]\s*(?:【\s*答案\s*】\s*|答案\s*[:：]\s*)?([A-G]{1,4})(?=\s|$|[.．,，;；(（\u4e00-\u9fff])""")
    private val numberedWordAnswerRegex = Regex("""^\s*(\d{1,3})\s*[.．、]\s*(?:【\s*答案\s*】\s*|答案\s*[:：]\s*)?(.+)$""")
    private val detailHeadingRegex = Regex("""^\s*【\s*(\d{1,3})\s*题(?:详解|解析)\s*】\s*(.*)$""")
    private val trailingParenNoteRegex = Regex("""^(.+?)\s*[（(]([^）)]*[\u4e00-\u9fff][^）)]*)[）)]\s*$""")

    fun extract(pages: List<PdfPageText>): Map<String, ExtractedPaperAnswer> {
        val allLines = pages.filter { it.reliable }.flatMap { page ->
            page.lines.filter { line ->
                !(pageFurniture.containsMatchIn(line.text) && (line.top < page.height * 0.08 || line.bottom > page.height * 0.92))
            }.map { it.text.trim() }.filter { it.isNotEmpty() }
        }
        if (allLines.isEmpty()) return emptyMap()

        val answers = linkedMapOf<String, String>()
        val analyses = linkedMapOf<String, StringBuilder>()

        // Pass 1: Detect interleaved 【答案】/【解析】 before any back-of-paper answer heading
        var answerSectionIdx = -1
        var currentQ: String? = null
        var lastQNum = 0
        var inAnalysis = false

        for (i in allLines.indices) {
            val line = allLines[i]
            val qNoStr = questionStart.find(line)?.groupValues?.get(1)
            val qNoInt = qNoStr?.toIntOrNull()
            if (TextLayout.isAnswerHeading(line) || (qNoInt == 1 && lastQNum >= 2)) {
                answerSectionIdx = i
                break
            }
            val ansMatch = inlineAnswerTag.find(line)
            if (ansMatch != null && currentQ != null) {
                val content = ansMatch.groupValues[1].trim()
                if (content.isNotEmpty()) answers[currentQ] = content
                inAnalysis = false
                continue
            }
            val anaMatch = inlineAnalysisTag.find(line)
            if (anaMatch != null && currentQ != null) {
                val sb = analyses.getOrPut(currentQ) { StringBuilder() }
                val content = anaMatch.groupValues[1].trim()
                if (content.isNotEmpty()) {
                    if (sb.isNotEmpty()) sb.append('\n')
                    sb.append(content)
                }
                inAnalysis = true
                continue
            }
            if (qNoInt != null && qNoInt == lastQNum + 1) {
                currentQ = qNoStr
                lastQNum = qNoInt
                inAnalysis = false
                continue
            }
            if (sectionHeader.containsMatchIn(line)) {
                inAnalysis = false
                continue
            }
            if (inAnalysis && currentQ != null) {
                val sb = analyses.getOrPut(currentQ) { StringBuilder() }
                if (sb.isNotEmpty()) sb.append('\n')
                sb.append(line)
            }
        }

        // Pass 2: Parse dedicated back-of-paper answer section if present
        if (answerSectionIdx >= 0) {
            val ansLines = allLines.subList(answerSectionIdx, allLines.size)
            parseAnswerSection(ansLines, answers, analyses)
        }

        val result = linkedMapOf<String, ExtractedPaperAnswer>()
        val allKeys = (answers.keys + analyses.keys).distinct()
        for (key in allKeys) {
            val rawAns = answers[key]?.trim().orEmpty()
            var cleanAns = rawAns
            val parenMatch = trailingParenNoteRegex.matchEntire(rawAns)
            var extractedNote: String? = null
            if (parenMatch != null) {
                cleanAns = parenMatch.groupValues[1].trim()
                extractedNote = parenMatch.groupValues[2].trim().takeIf { it.isNotEmpty() }
            }
            val existingAna = analyses[key]?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            val finalAna = when {
                extractedNote != null && existingAna != null -> "$extractedNote\n$existingAna"
                extractedNote != null -> extractedNote
                else -> existingAna
            }
            if (cleanAns.isNotEmpty() || finalAna != null) {
                result[key] = ExtractedPaperAnswer(
                    questionNo = key,
                    answer = cleanAns,
                    analysis = finalAna,
                )
            }
        }
        return result
    }

    private fun parseAnswerSection(
        lines: List<String>,
        answers: MutableMap<String, String>,
        analyses: MutableMap<String, StringBuilder>,
    ) {
        // 1. Table grids: "题号 1 2 3 ..." followed by "答案 A B C ..."
        for (i in 0 until lines.size - 1) {
            val t1 = lines[i]
            val t2 = lines[i + 1]
            if (t1.startsWith("题号") && t2.startsWith("答案")) {
                val nums = t1.removePrefix("题号").trim().split(Regex("""\s+""")).mapNotNull { it.toIntOrNull() }
                val vals = t2.removePrefix("答案").trim().split(Regex("""\s+"""))
                if (nums.isNotEmpty() && nums.size == vals.size) {
                    for (k in nums.indices) {
                        val v = vals[k].trim()
                        if (v.isNotEmpty()) answers[nums[k].toString()] = v
                    }
                }
            }
        }

        val combined = lines.joinToString(" ")

        // 2. Range compact answers: e.g. "1-5 ABCDA" or "21-25 CBADB"
        for (m in rangeChoiceRegex.findAll(combined)) {
            val s = m.groupValues[1].toIntOrNull() ?: continue
            val e = m.groupValues[2].toIntOrNull() ?: continue
            val letters = m.groupValues[3]
            if (e >= s && letters.length == e - s + 1) {
                for (k in letters.indices) {
                    val key = (s + k).toString()
                    if (key !in answers) answers[key] = letters[k].toString()
                }
            }
        }

        // 3. Inline numbered choice answers: e.g. "1. A 2. B 3. CD"
        for (m in numberedChoiceRegex.findAll(combined)) {
            val key = m.groupValues[1]
            val ans = m.groupValues[2]
            if (key !in answers) answers[key] = ans
        }

        // 4. Line-by-line numbered fill-blank / subjective answers & detailed explanations
        var activeQ: String? = null
        var capturingAnalysis = false
        for (line in lines) {
            if (TextLayout.isAnswerHeading(line)) {
                activeQ = null
                capturingAnalysis = false
                continue
            }
            val detailHeading = detailHeadingRegex.find(line)
            if (detailHeading != null) {
                activeQ = detailHeading.groupValues[1]
                capturingAnalysis = true
                val rest = detailHeading.groupValues[2].trim()
                if (rest.isNotEmpty()) {
                    val sb = analyses.getOrPut(activeQ) { StringBuilder() }
                    if (sb.isNotEmpty()) sb.append('\n')
                    sb.append(rest)
                }
                continue
            }

            val inlineAns = inlineAnswerTag.find(line)
            if (inlineAns != null && activeQ != null) {
                val content = inlineAns.groupValues[1].trim()
                if (content.isNotEmpty()) answers[activeQ] = content
                capturingAnalysis = false
                continue
            }

            val inlineAna = inlineAnalysisTag.find(line)
            if (inlineAna != null && activeQ != null) {
                val content = inlineAna.groupValues[1].trim()
                val sb = analyses.getOrPut(activeQ) { StringBuilder() }
                if (content.isNotEmpty()) {
                    if (sb.isNotEmpty()) sb.append('\n')
                    sb.append(content)
                }
                capturingAnalysis = true
                continue
            }

            if (sectionHeader.containsMatchIn(line)) {
                activeQ = null
                capturingAnalysis = false
                continue
            }

            val numMatch = numberedWordAnswerRegex.find(line)
            if (numMatch != null) {
                val qNo = numMatch.groupValues[1]
                val body = numMatch.groupValues[2].trim()
                activeQ = qNo
                capturingAnalysis = false
                // Check if line contains multiple numbered items like "11. to make 12. which"
                val multiParts = splitInlineNumberedItems(line)
                if (multiParts.size >= 2) {
                    for ((k, v) in multiParts) {
                        if (k !in answers && v.isNotBlank()) answers[k] = v
                    }
                } else if (body.isNotBlank()) {
                    // If line has "答案 ... 【解析】..." split them
                    val splitIdx = body.indexOf("【解析】").takeIf { it >= 0 }
                        ?: body.indexOf("【详解】").takeIf { it >= 0 }
                        ?: body.indexOf("解析：").takeIf { it >= 0 }
                    if (splitIdx != null && splitIdx > 0) {
                        val ansPart = body.substring(0, splitIdx).trim()
                        val anaPart = body.substring(splitIdx).replaceFirst(inlineAnalysisTag, "$1").trim()
                        if (ansPart.isNotEmpty() && qNo !in answers) answers[qNo] = ansPart
                        if (anaPart.isNotEmpty()) {
                            analyses.getOrPut(qNo) { StringBuilder() }.append(anaPart)
                        }
                        capturingAnalysis = true
                    } else if (qNo !in answers && body.length <= 160) {
                        answers[qNo] = body
                    } else if (body.length > 160) {
                        analyses.getOrPut(qNo) { StringBuilder() }.append(body)
                        capturingAnalysis = true
                    }
                }
                continue
            }

            if (capturingAnalysis && activeQ != null) {
                val sb = analyses.getOrPut(activeQ) { StringBuilder() }
                if (sb.length < 1500) {
                    if (sb.isNotEmpty()) sb.append('\n')
                    sb.append(line)
                }
            }
        }
    }

    private fun splitInlineNumberedItems(line: String): List<Pair<String, String>> {
        val matches = Regex("""(?:^|\s)(\d{1,3})\s*[.．、]\s*""").findAll(line).toList()
        if (matches.size < 2) return emptyList()
        val out = mutableListOf<Pair<String, String>>()
        for (i in matches.indices) {
            val qNo = matches[i].groupValues[1]
            val start = matches[i].range.last + 1
            val end = if (i + 1 < matches.size) matches[i + 1].range.first else line.length
            val value = line.substring(start, end).trim().trimEnd(';', '；', ',', '，')
            if (value.isNotEmpty()) out.add(qNo to value)
        }
        return out
    }
}

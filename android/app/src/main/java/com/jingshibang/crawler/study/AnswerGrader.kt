package com.jingshibang.crawler.study

import com.jingshibang.crawler.model.QuestionType
import java.util.Locale

data class GradeResult(
    val isCorrect: Boolean,
    val normalizedExpected: String,
    val message: String,
)

object AnswerGrader {
    private val choiceLettersOnly = Regex("""[^A-H]""")
    private val pureChoiceLettersRegex = Regex("""^[A-Ha-h\s,，、/]+$""")
    private val subPartSplitRegex = Regex("""[;；\n]+""")
    private val subPartPrefixRegex = Regex("""^\s*(?:[（(]\s*\d+\s*[）)]|[①②③④⑤⑥⑦⑧⑨⑩]|\d+\s*[.、．])\s*""")
    private val multiChoiceCueRegex = Regex("""多选|多项选择|不定项|不止一个|不止一项|至少两|两个及以上|填字母|选填字母|字母序号|所有正确|哪几项|双选""")
    private val variantSplit = Regex("""\s*(?:/|或|\|\|)\s*""")
    private val multiSpace = Regex("""\s+""")
    private val chineseParenNote = Regex("""\s*[（(][^）)]*[\u4e00-\u9fff][^）)]*[）)]""")
    private val trailingBracketNote = Regex("""\s*【[^】]*】.*$""")
    private val trailingNoteSuffix = Regex("""\s*(?:解析|详解|注|说明|考点)\s*[:：].*$""")

    fun stripExplanatoryNotes(raw: String): String {
        val cleaned = raw.trim()
            .replace(chineseParenNote, "")
            .replace(trailingBracketNote, "")
            .replace(trailingNoteSuffix, "")
            .trim()
            .trimEnd('。', '；', ';', '，', ',')
            .trim()
        return cleaned.ifEmpty { raw.trim() }
    }

    /**
     * Extracts normalized choice letters (e.g. "B", "AC", "ABC") from either a pure choice answer
     * or an embedded choice sub-question inside a multi-part answer like "(1) O2; ... (7) ABC".
     */
    fun extractChoiceAnswer(
        questionType: QuestionType,
        expectedAnswer: String?,
        hasOptions: Boolean = false,
    ): String? {
        val raw = expectedAnswer?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val cleaned = stripExplanatoryNotes(raw)
        if (questionType == QuestionType.SINGLE_CHOICE || questionType == QuestionType.MULTIPLE_CHOICE) {
            val letters = cleaned.uppercase(Locale.ROOT)
                .replace(choiceLettersOnly, "")
                .toCharArray().distinct().sorted().joinToString("")
            return letters.takeIf { it.isNotEmpty() }
        }
        if (!hasOptions) return null
        if (pureChoiceLettersRegex.matches(cleaned)) {
            val letters = cleaned.uppercase(Locale.ROOT)
                .replace(choiceLettersOnly, "")
                .toCharArray().distinct().sorted().joinToString("")
            if (letters.isNotEmpty()) return letters
        }
        // Scan multi-part sub-answers (e.g. "（2）CD", "（4）AD", "（7）ABC")
        val subCandidates = mutableListOf<String>()
        for (part in raw.split(subPartSplitRegex)) {
            val stripped = stripExplanatoryNotes(part).replace(subPartPrefixRegex, "").trim()
            if (stripped.isNotEmpty() && pureChoiceLettersRegex.matches(stripped)) {
                val letters = stripped.uppercase(Locale.ROOT)
                    .replace(choiceLettersOnly, "")
                    .toCharArray().distinct().sorted().joinToString("")
                if (letters.isNotEmpty()) subCandidates.add(letters)
            }
        }
        // Prefer multi-letter choice sub-answer (e.g. "ABC", "CD", "AD"), else last single-letter match
        return subCandidates.lastOrNull { it.length >= 2 } ?: subCandidates.lastOrNull()
    }

    /**
     * Determines whether a question with options should default to multi-select mode.
     */
    fun isMultipleChoice(
        questionType: QuestionType,
        stemMarkdown: String,
        expectedAnswer: String?,
        hasOptions: Boolean = true,
    ): Boolean {
        if (!hasOptions) return false
        if (questionType == QuestionType.MULTIPLE_CHOICE) return true
        val extracted = extractChoiceAnswer(questionType, expectedAnswer, hasOptions = true)
        if (extracted != null && extracted.length >= 2) return true
        if (multiChoiceCueRegex.containsMatchIn(stemMarkdown)) return true
        return false
    }

    fun grade(
        questionType: QuestionType,
        expectedAnswer: String?,
        userAnswer: String,
        hasOptions: Boolean = false,
    ): GradeResult {
        val rawExpected = expectedAnswer?.trim().orEmpty()
        val expected = stripExplanatoryNotes(rawExpected)
        val actual = userAnswer.trim()
        if (expected.isEmpty()) {
            return GradeResult(
                isCorrect = false,
                normalizedExpected = "",
                message = "该题暂无标准答案，可点击「AI 生成参考解析」核对",
            )
        }
        if (actual.isEmpty()) {
            return GradeResult(
                isCorrect = false,
                normalizedExpected = expected,
                message = "未作答，正确答案：$expected",
            )
        }

        // Handle pure choice questions AND multi-part questions whose embedded choice options were answered
        if (questionType == QuestionType.SINGLE_CHOICE ||
            questionType == QuestionType.MULTIPLE_CHOICE ||
            (hasOptions && pureChoiceLettersRegex.matches(actual))
        ) {
            val expLetters = extractChoiceAnswer(questionType, rawExpected, hasOptions = true)
            if (!expLetters.isNullOrEmpty()) {
                val usrLetters = actual.uppercase(Locale.ROOT)
                    .replace(choiceLettersOnly, "")
                    .toCharArray().distinct().sorted().joinToString("")
                val ok = expLetters == usrLetters
                return GradeResult(
                    isCorrect = ok,
                    normalizedExpected = expLetters,
                    message = if (ok) "回答正确！" else "回答错误，你的选择：$usrLetters，正确答案：$expLetters",
                )
            }
        }

        return when (questionType) {
            QuestionType.SINGLE_CHOICE, QuestionType.MULTIPLE_CHOICE -> {
                val expLetters = expected.uppercase(Locale.ROOT)
                    .replace(choiceLettersOnly, "")
                    .toCharArray().distinct().sorted().joinToString("")
                val usrLetters = actual.uppercase(Locale.ROOT)
                    .replace(choiceLettersOnly, "")
                    .toCharArray().distinct().sorted().joinToString("")
                val ok = expLetters.isNotEmpty() && expLetters == usrLetters
                GradeResult(
                    isCorrect = ok,
                    normalizedExpected = expLetters.ifEmpty { expected },
                    message = if (ok) "回答正确！" else "回答错误，你的选择：$usrLetters，正确答案：$expLetters",
                )
            }
            QuestionType.TRUE_FALSE -> {
                val expBool = parseTrueFalse(expected)
                val usrBool = parseTrueFalse(actual)
                val ok = expBool != null && expBool == usrBool
                GradeResult(
                    isCorrect = ok,
                    normalizedExpected = expected,
                    message = if (ok) "判断正确！" else "判断错误，正确答案：$expected",
                )
            }
            QuestionType.FILL_BLANK -> {
                val variants = buildSet {
                    expected.split(variantSplit).map { normalizeFill(it) }.filter { it.isNotEmpty() }.forEach { add(it) }
                    if (rawExpected != expected) {
                        add(normalizeFill(rawExpected))
                    }
                }
                val normActual = normalizeFill(actual)
                val ok = variants.any { it == normActual }
                GradeResult(
                    isCorrect = ok,
                    normalizedExpected = expected,
                    message = if (ok) "填空正确！" else "填空不匹配，参考答案：$expected",
                )
            }
            else -> {
                // Subjective questions default to self-check or vision photo grading
                val ok = normalizeFill(actual) == normalizeFill(expected)
                GradeResult(
                    isCorrect = ok,
                    normalizedExpected = expected,
                    message = if (ok) "答案匹配！" else "请对照参考解析自评或拍照由 AI 逐步骤批改",
                )
            }
        }
    }

    private fun normalizeFill(raw: String): String {
        return raw.trim()
            .lowercase(Locale.ROOT)
            .replace(multiSpace, " ")
            .trimEnd('.', '。', ';', '；', ',', '，')
    }

    private fun parseTrueFalse(raw: String): Boolean? {
        val s = raw.trim().lowercase(Locale.ROOT)
        return when {
            s in setOf("t", "true", "对", "正确", "√", "yes", "1") -> true
            s in setOf("f", "false", "错", "错误", "×", "no", "0") -> false
            else -> null
        }
    }
}

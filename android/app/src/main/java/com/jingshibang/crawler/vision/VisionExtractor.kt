package com.jingshibang.crawler.vision

import com.jingshibang.crawler.model.ExtractedQuestion
import com.jingshibang.crawler.model.JsonSchemas
import com.jingshibang.crawler.model.QuestionType
import com.jingshibang.crawler.model.ScoredQuestion
import com.jingshibang.crawler.parsing.FormulaValidator
import com.jingshibang.crawler.util.AppLogger
import com.jingshibang.crawler.util.sha256Hex
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.min

interface VisionCacheStore {
    fun getVisionCache(imageHash: String, model: String, promptVersion: String): List<ExtractedQuestion>?
    fun putVisionCache(imageHash: String, model: String, promptVersion: String, result: List<ExtractedQuestion>)
}

class VisionExtractor(
    private val provider: VisionProvider,
    private val cache: VisionCacheStore,
    private val budget: VisionBudgetGuard,
    private val promptVersion: String = "v1",
) {
    private val formulaValidator = FormulaValidator()

    suspend fun extract(
        images: List<ByteArray>,
        paperId: String,
        page: Int,
        textHint: String? = null,
    ): List<ScoredQuestion> {
        val imageHash = concatSha256(images)
        val cacheVersion = withHintVersion(promptVersion, textHint)
        var questions = cache.getVisionCache(imageHash, provider.model, cacheVersion)
        val cachedMissing = questions?.let { findMissingChoiceLabels(it, textHint, images.size) }.orEmpty()
        if (questions != null && cachedMissing.isEmpty()) {
            budget.recordCacheHit()
            AppLogger.info("VISION", mapOf("page" to page, "cache" to "hit"))
        } else {
            if (questions != null && cachedMissing.isNotEmpty()) {
                AppLogger.warn("VISION", mapOf("page" to page, "cache" to "invalidated_incomplete_options", "missing" to cachedMissing.joinToString(",")))
            }
            questions = requestWithSchemaRetry(
                images,
                VisionExtractOptions(
                    paperId = paperId,
                    page = page,
                    promptVersion = promptVersion,
                    textHint = textHint,
                ),
            )
            val missingAfterFirst = findMissingChoiceLabels(questions, textHint, images.size)
            if (missingAfterFirst.isNotEmpty()) {
                val nudge = buildString {
                    if (!textHint.isNullOrBlank()) {
                        append(textHint)
                        append("\n\n")
                    }
                    append("【完整性强校验重试】刚才的转录遗漏了选择题选项：")
                    append(missingAfterFirst.joinToString("、"))
                    append("。请重新仔细查看整张图片，务必完整输出 A、B、C、D 全部选项（包含电子式、结构简式、球棍模型或装置图时也必须保留该选项标签并用文字/LaTeX 描述，严禁省略任何选项）！")
                }
                val retried = runCatching {
                    requestWithSchemaRetry(
                        images,
                        VisionExtractOptions(
                            paperId = paperId,
                            page = page,
                            promptVersion = promptVersion,
                            textHint = nudge,
                        ),
                    )
                }.getOrNull()
                if (retried != null) {
                    val oldOpts = questions.sumOf { it.options.size }
                    val newOpts = retried.sumOf { it.options.size }
                    if (newOpts > oldOpts) {
                        AppLogger.info("VISION", mapOf("page" to page, "optionCompletenessRetry" to "recovered", "before" to oldOpts, "after" to newOpts))
                        questions = retried
                    }
                }
            }
            cache.putVisionCache(imageHash, provider.model, cacheVersion, questions)
            AppLogger.info("VISION", mapOf("page" to page, "cache" to "miss", "questions" to questions.size))
        }
        return questions.map { score(it) }
    }

    suspend fun verifyLowConfidence(
        images: List<ByteArray>,
        paperId: String,
        page: Int,
        first: List<ScoredQuestion>,
        textHint: String? = null,
    ): List<ScoredQuestion> {
        if (first.all { it.finalConfidence >= 0.95 }) return first
        val imageHash = concatSha256(images)
        val firstHash = sha256Hex(JsonSchemas.extractedQuestionsToJsonArray(first.map { it.question })).take(16)
        val cacheVersion = withHintVersion("$promptVersion:verify:$firstHash", textHint)
        var verified = cache.getVisionCache(imageHash, provider.model, cacheVersion)
        if (verified != null) {
            budget.recordCacheHit()
            return verified.map { score(it) }
        }
        verified = try {
            val res = requestWithSchemaRetry(
                images,
                VisionExtractOptions(
                    paperId = paperId,
                    page = page,
                    promptVersion = promptVersion,
                    mode = VisionMode.VERIFY,
                    firstResult = first.map { it.question },
                    textHint = textHint,
                ),
            )
            if (res.size != first.size) {
                throw IllegalStateException("Verification changed the question count")
            }
            res
        } catch (_: Throwable) {
            AppLogger.warn("VISION", mapOf("page" to page, "verify" to "failed", "action" to "retain-first-result-needs-review"))
            return first.map { item ->
                item.copy(
                    question = item.question.copy(
                        uncertainRegions = item.question.uncertainRegions + "secondary verification failed",
                    ),
                    finalConfidence = min(item.finalConfidence, 0.79),
                )
            }
        }
        budget.usage.verifications += 1
        cache.putVisionCache(imageHash, provider.model, cacheVersion, verified)
        return verified.map { score(it) }
    }

    suspend fun verifyFormula(image: ByteArray, paperId: String, page: Int): ExtractedQuestion {
        val imageHash = sha256Hex(image)
        val cacheVersion = "$promptVersion:formula"
        var result = cache.getVisionCache(imageHash, provider.model, cacheVersion)
        if (result != null) {
            budget.recordCacheHit()
        } else {
            result = requestWithSchemaRetry(
                listOf(image),
                VisionExtractOptions(
                    paperId = paperId,
                    page = page,
                    promptVersion = promptVersion,
                    mode = VisionMode.FORMULA,
                ),
            )
            cache.putVisionCache(imageHash, provider.model, cacheVersion, result)
        }
        budget.usage.formulaReviews += 1
        return result.firstOrNull() ?: ExtractedQuestion(
            number = "formula",
            type = QuestionType.UNKNOWN,
            stemMarkdown = "[UNCERTAIN: formula]",
            options = emptyList(),
            images = emptyList(),
            confidence = 0.0,
            uncertainRegions = listOf("empty formula verification"),
            continuesFromPreviousPage = false,
            continuesOnNextPage = false,
        )
    }

    private suspend fun requestWithSchemaRetry(
        images: List<ByteArray>,
        options: VisionExtractOptions,
    ): List<ExtractedQuestion> {
        var lastError: Throwable? = null
        repeat(2) { attempt ->
            budget.assertCanRequest(images.size)
            budget.recordRequest(images.size)
            try {
                return provider.extractQuestion(images, options)
            } catch (error: Throwable) {
                lastError = error
                budget.usage.failed += 1
                AppLogger.warn(
                    "VISION",
                    mapOf(
                        "page" to options.page,
                        "mode" to options.mode.name.lowercase(),
                        "attempt" to attempt + 1,
                        "failed" to true,
                        "error" to (error.message ?: error.toString()),
                    ),
                )
            }
        }
        throw lastError ?: IllegalStateException("Vision request failed")
    }

    fun score(question: ExtractedQuestion): ScoredQuestion {
        val combined = buildString {
            append(question.stemMarkdown)
            for (opt in question.options) {
                append('\n')
                append(opt.markdown)
            }
        }
        val formula = formulaValidator.validate(combined)
        var confidence = question.confidence - formula.confidencePenalty
        confidence -= min(0.3, question.uncertainRegions.size * 0.05)
        if ((question.type == QuestionType.SINGLE_CHOICE || question.type == QuestionType.MULTIPLE_CHOICE) &&
            question.options.size < 2
        ) {
            confidence -= 0.2
        }
        if (UNCERTAIN_TAG_REGEX.containsMatchIn(combined)) {
            confidence -= 0.1
        }
        return ScoredQuestion(
            question = question,
            finalConfidence = max(0.0, min(1.0, confidence)),
            formulaIssues = formula.issues.map { it.code },
        )
    }

    companion object {
        private val UNCERTAIN_TAG_REGEX = Regex("""\[UNCERTAIN:""", RegexOption.IGNORE_CASE)
        private val CONTINUATION_NUMBER_REGEX = Regex("""^(?:continuation|continued|unknown|续|接上页|\?)$""", RegexOption.IGNORE_CASE)
        private val HINT_OPTION_LABEL_REGEX = Regex("""(?:^|[\s\n])([A-D])\s*[.．、]""")

        fun findMissingChoiceLabels(
            questions: List<ExtractedQuestion>,
            textHint: String?,
            imageCount: Int,
        ): List<String> {
            val hintLabels = if (!textHint.isNullOrBlank()) {
                HINT_OPTION_LABEL_REGEX.findAll(textHint).map { it.groupValues[1].uppercase() }.toSet()
            } else {
                emptySet()
            }
            val missing = linkedSetOf<String>()
            for (q in questions) {
                if (q.type != QuestionType.SINGLE_CHOICE && q.type != QuestionType.MULTIPLE_CHOICE) continue
                if (q.continuesOnNextPage || q.continuesFromPreviousPage) continue
                if (q.options.size !in 1..3) continue
                val present = q.options.map { it.label.trim().uppercase() }.toSet()
                val expected = when {
                    hintLabels.size >= 4 -> hintLabels
                    hintLabels.any { it !in present } -> hintLabels
                    imageCount == 1 && questions.size == 1 && "A" in present && "B" in present -> setOf("A", "B", "C", "D")
                    else -> emptySet()
                }
                for (lbl in listOf("A", "B", "C", "D")) {
                    if (lbl in expected && lbl !in present) {
                        missing.add("第${q.number}题-$lbl")
                    }
                }
            }
            return missing.toList()
        }

        fun concatSha256(images: List<ByteArray>): String {
            val out = ByteArrayOutputStream()
            for (img in images) out.write(img)
            return sha256Hex(out.toByteArray())
        }

        fun withHintVersion(version: String, textHint: String?): String {
            return if (!textHint.isNullOrEmpty()) {
                "$version:pdftext:${sha256Hex(textHint).take(16)}"
            } else {
                version
            }
        }

        fun mergePendingQuestions(questions: List<ExtractedQuestion>): List<ExtractedQuestion> {
            val output = mutableListOf<ExtractedQuestion>()
            for (current in questions) {
                val previous = output.lastOrNull()
                val sameNumber = previous?.number == current.number
                val continuationNumber = CONTINUATION_NUMBER_REGEX.matches(current.number.trim())
                val shouldMerge = previous != null && (
                    (sameNumber && (current.continuesFromPreviousPage || previous.continuesOnNextPage)) ||
                        (current.continuesFromPreviousPage && continuationNumber)
                    )
                if (shouldMerge) {
                    val idx = output.lastIndex
                    output[idx] = previous.copy(
                        stemMarkdown = "${previous.stemMarkdown}\n${current.stemMarkdown}".trim(),
                        options = previous.options + current.options,
                        images = previous.images + current.images,
                        confidence = min(previous.confidence, current.confidence),
                        uncertainRegions = previous.uncertainRegions + current.uncertainRegions,
                        continuesOnNextPage = current.continuesOnNextPage,
                    )
                } else {
                    output.add(current.copy())
                }
            }
            return output
        }
    }
}

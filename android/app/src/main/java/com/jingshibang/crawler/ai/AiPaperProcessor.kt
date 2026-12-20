package com.jingshibang.crawler.ai

import com.jingshibang.crawler.config.CrawlerConfig
import com.jingshibang.crawler.model.AnswerSource
import com.jingshibang.crawler.model.ExtractedOption
import com.jingshibang.crawler.model.ExtractedQuestion
import com.jingshibang.crawler.model.KnowledgeNode
import com.jingshibang.crawler.model.PdfPageText
import com.jingshibang.crawler.model.QuestionType
import com.jingshibang.crawler.model.ScratchpadLevel
import com.jingshibang.crawler.model.SubQuestionType
import com.jingshibang.crawler.pdf.AnswerExtractor
import com.jingshibang.crawler.pdf.TextLayout
import com.jingshibang.crawler.study.AnswerGrader
import com.jingshibang.crawler.study.BeijingSyllabus
import com.jingshibang.crawler.util.AppLogger
import com.jingshibang.crawler.util.Redactor
import com.jingshibang.crawler.vision.OpenAiVisionProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

data class AiCleanedPassage(
    val refId: String,
    val sectionType: String, // "cloze" | "grammar_cloze" | "reading" | "reading_7choose5"
    val label: String,
    val title: String?,
    val passageText: String,
)

data class AiCleanedQuestion(
    val number: String,
    val passageRef: String?,
    val questionType: QuestionType,
    val subType: SubQuestionType,
    val stemMarkdown: String,
    val blankHint: String?,
    val options: List<ExtractedOption>,
    val answer: String?,
    val analysis: String?,
    val answerSource: AnswerSource,
    val difficultyLevel: Int,
    val scratchpadLevel: ScratchpadLevel,
    val estimatedSec: Int,
    val nodeCodes: List<String>,
    val sourcePage: Int? = null,
    val hasImage: Boolean = false,
)

data class AiProcessedPaper(
    val passages: List<AiCleanedPassage>,
    val questions: List<AiCleanedQuestion>,
    val aiRequests: Int,
)

data class AiAnswerEntry(
    val answer: String,
    val analysis: String?,
)

/**
 * AI-first exam paper cleaner and structured extractor backed by DeepSeek.
 * Replaces brittle regex parsing for Beijing high school exams and compilations:
 * - Strips page furniture, watermarks, section instructions bleeding into options, and clipped fragments.
 * - Extracts full, clean passages and complete-sentence grammar cloze stems with blank hints.
 * - Separates pure standard answers from explanations (zero Chinese commentary pollution inside `answer`).
 * - Matches back-of-paper answer sections (tables, compact ranges, A/B/C/D reading keys, compilations).
 * - Tags difficulty (1..5), sub_type, scratchpad_level (commute-friendly vs paper), and Beijing syllabus nodes.
 */
class AiPaperProcessor(
    private val config: CrawlerConfig,
    baseClient: OkHttpClient = OkHttpClient(),
) {
    private val endpoint = OpenAiVisionProvider.chatCompletionsUrl(config.aiApiUrl)
    private val client = baseClient.newBuilder()
        .connectTimeout(30_000, TimeUnit.MILLISECONDS)
        .readTimeout(120_000, TimeUnit.MILLISECONDS)
        .writeTimeout(30_000, TimeUnit.MILLISECONDS)
        .callTimeout(130_000, TimeUnit.MILLISECONDS)
        .build()

    suspend fun processPages(
        paperTitle: String,
        subject: String,
        pages: List<PdfPageText>,
        syllabusNodes: List<KnowledgeNode>,
        onProgress: (String) -> Unit = {},
    ): AiProcessedPaper {
        config.assertAiConfigured()
        val reliablePages = pages.filter { it.reliable && it.lines.isNotEmpty() }
        if (reliablePages.isEmpty()) {
            return AiProcessedPaper(emptyList(), emptyList(), 0)
        }

        // 1. Build clean page text list (strip top/bottom page number furniture only)
        val pageBlocks = reliablePages.map { page ->
            val cleanedLines = page.lines.filter { line ->
                val isFurniture = PAGE_FURNITURE_REGEX.containsMatchIn(line.text) &&
                    (line.top < page.height * 0.08 || line.bottom > page.height * 0.92)
                !isFurniture
            }.map { it.text.trim() }.filter { it.isNotEmpty() }
            page.pageNo to cleanedLines
        }.filter { it.second.isNotEmpty() }

        // 2. Detect dedicated back-of-paper answer section boundary
        val (examPageBlocks, answerSectionText) = splitExamAndAnswerPages(pageBlocks)
        var aiCalls = 0

        // 3. Parse back-of-paper answer section with AI (plus regex fallback)
        val answerMap = linkedMapOf<String, AiAnswerEntry>()
        val regexAnswers = AnswerExtractor.extract(reliablePages)
        for ((k, v) in regexAnswers) {
            val (pureAns, note) = splitPureAnswerAndNote(v.answer)
            val mergedAna = mergeAnalysis(note, v.analysis)
            if (pureAns.isNotBlank() || !mergedAna.isNullOrBlank()) {
                answerMap[k] = AiAnswerEntry(pureAns, mergedAna)
            }
        }
        if (answerSectionText.length >= 25) {
            val ansChunks = chunkText(answerSectionText, maxChars = 7_500)
            ansChunks.forEachIndexed { idx, chunk ->
                currentCoroutineContext().ensureActive()
                onProgress("AI 正在提取参考答案与解析 (${idx + 1}/${ansChunks.size})...")
                try {
                    val parsed = parseAnswersWithAi(paperTitle, subject, chunk)
                    aiCalls += 1
                    for ((k, entry) in parsed) {
                        // AI answer extraction overrides noisy regex answer
                        answerMap[k] = entry
                    }
                } catch (e: Throwable) {
                    AppLogger.warn("AI_PAPER_ANS", mapOf("chunk" to idx, "error" to (e.message ?: e.toString())))
                }
            }
        }

        // 4. Chunk exam body by page boundaries and extract clean passages + questions with AI
        val examChunks = buildExamChunks(examPageBlocks, maxChars = 5_800)
        val allPassages = linkedMapOf<String, AiCleanedPassage>()
        val allQuestions = mutableListOf<AiCleanedQuestion>()
        val seenKeys = hashSetOf<String>()
        val validNodeCodes = syllabusNodes.map { it.code }.toSet()

        examChunks.forEachIndexed { chunkIdx, chunkText ->
            currentCoroutineContext().ensureActive()
            onProgress("AI 正在深度清洗与结构化试卷 (${chunkIdx + 1}/${examChunks.size})...")
            val (passages, questions) = extractChunkWithAi(
                paperTitle = paperTitle,
                subject = subject,
                chunkIndex = chunkIdx + 1,
                totalChunks = examChunks.size,
                chunkText = chunkText,
                syllabusNodes = syllabusNodes,
                validNodeCodes = validNodeCodes,
                answerMap = answerMap,
            )
            aiCalls += 1

            for (p in passages) {
                val uniqueRef = "c${chunkIdx + 1}_${p.refId}"
                allPassages[uniqueRef] = p.copy(refId = uniqueRef)
            }
            for (q in questions) {
                val mappedRef = q.passageRef?.let { "c${chunkIdx + 1}_$it" }?.takeIf { it in allPassages }
                val dedupKey = "${q.number}|${q.stemMarkdown.take(60).lowercase()}"
                if (dedupKey in seenKeys) continue
                seenKeys.add(dedupKey)
                allQuestions.add(q.copy(passageRef = mappedRef))
            }
        }

        return AiProcessedPaper(
            passages = allPassages.values.toList(),
            questions = allQuestions,
            aiRequests = aiCalls,
        )
    }

    /**
     * Extracts clean (pure answer, analysis) map from PDF pages (combines regex + AI answer-section parser).
     */
    suspend fun extractAnswersFromPages(
        paperTitle: String,
        subject: String,
        pages: List<PdfPageText>,
        onProgress: (String) -> Unit = {},
    ): Map<String, AiAnswerEntry> {
        val answerHintRegex = Regex("""参考答案|【\s*(?:答案|解析|详解|小问\d+详解)\s*】|题号\s+1|答案\s*[:：]""")
        val usablePages = pages.filter { page ->
            page.lines.isNotEmpty() && (
                page.reliable ||
                    page.lines.any { answerHintRegex.containsMatchIn(it.text) }
                )
        }
        if (usablePages.isEmpty()) return emptyMap()
        val pageBlocks = usablePages.map { page ->
            val cleanedLines = page.lines.filter { line ->
                val isFurniture = PAGE_FURNITURE_REGEX.containsMatchIn(line.text) &&
                    (line.top < page.height * 0.08 || line.bottom > page.height * 0.92)
                !isFurniture
            }.map { it.text.trim() }.filter { it.isNotEmpty() }
            page.pageNo to cleanedLines
        }.filter { it.second.isNotEmpty() }

        val (_, answerSectionText) = splitExamAndAnswerPages(pageBlocks)
        val answerMap = linkedMapOf<String, AiAnswerEntry>()
        val regexAnswers = AnswerExtractor.extract(usablePages)
        for ((k, v) in regexAnswers) {
            val (pureAns, note) = splitPureAnswerAndNote(v.answer)
            val mergedAna = mergeAnalysis(note, v.analysis)
            if (pureAns.isNotBlank() || !mergedAna.isNullOrBlank()) {
                answerMap[k] = AiAnswerEntry(pureAns, mergedAna)
            }
        }
        if (config.isAiConfigured && answerSectionText.length >= 25) {
            val ansChunks = chunkText(answerSectionText, maxChars = 7_500)
            ansChunks.forEachIndexed { idx, chunk ->
                currentCoroutineContext().ensureActive()
                onProgress("AI 正在清洗参考答案与解析 (${idx + 1}/${ansChunks.size})...")
                try {
                    val parsed = parseAnswersWithAi(paperTitle, subject, chunk)
                    for ((k, entry) in parsed) {
                        answerMap[k] = entry
                    }
                } catch (e: Throwable) {
                    AppLogger.warn("AI_PAPER_ANS", mapOf("chunk" to idx, "error" to (e.message ?: e.toString())))
                }
            }
        }
        return answerMap
    }

    /**
     * Post-cleans a batch of Vision-extracted questions (for science/math/scanned PDFs):
     * - Strips trailing junk from options/stems without ever altering or hallucinating formulas.
     * - Verifies question <-> candidate answer/analysis consistency (drops mismatched analyses).
     * - Tags difficulty, sub_type, scratchpad_level, estimated_sec, and Beijing syllabus nodes.
     */
    suspend fun cleanVisionQuestions(
        paperTitle: String,
        subject: String,
        questions: List<ExtractedQuestion>,
        syllabusNodes: List<KnowledgeNode>,
        candidateAnswers: Map<String, AiAnswerEntry> = emptyMap(),
    ): Map<String, AiCleanedQuestion> {
        if (questions.isEmpty() || !config.isAiConfigured) return emptyMap()
        val validCodes = syllabusNodes.map { it.code }.toSet()
        val nodeListText = syllabusNodes.joinToString("\n") { "- ${it.code}: ${it.name}" }
        val subTypesText = SubQuestionType.forSubject(subject).joinToString(", ") { "${it.wire}(${it.zhName})" }
        val result = linkedMapOf<String, AiCleanedQuestion>()

        for (batch in questions.chunked(6)) {
            currentCoroutineContext().ensureActive()
            val inputArr = JSONArray().apply {
                for (q in batch) {
                    val cand = candidateAnswers[q.number]
                    put(
                        JSONObject().apply {
                            put("number", q.number)
                            put("type", q.type.wire)
                            put("stem", q.stemMarkdown)
                            put(
                                "options",
                                JSONArray().apply {
                                    for (o in q.options) {
                                        put(JSONObject().put("label", o.label).put("markdown", o.markdown))
                                    }
                                },
                            )
                            if (cand != null) {
                                put("candidate_answer", cand.answer)
                                if (!cand.analysis.isNullOrBlank()) {
                                    put("candidate_analysis", cand.analysis.take(500))
                                }
                            }
                        },
                    )
                }
            }
            val prompt = """你是北京高中${subject}题库数据清洗与一致性核验专家。请清洗下面由多模态视觉模型精确转录的题目，核验其候选答案/解析是否与本题一致，并补充精准标签。
试卷：$paperTitle
可用题型 sub_type：$subTypesText
可用考纲节点：
$nodeListText

严格规则：
1. **100% 忠实视觉转录**：严禁篡改、替换或凭空编造题干与选项中的任何化学式、离子符号、数字或条件！只做格式清理（删除题干/选项末尾误混入的页码、下一大题说明、水印）。
2. **题干↔解析一致性强校验（极其重要）**：对照每道题的 `stem`+`options` 与 `candidate_answer`/`candidate_analysis`：
   - 如果 `candidate_answer` 存在但 `candidate_analysis` 为空（例如卷末纯客观题答案表，或表格/图示题选项仅为 A/B/C/D），必须直接保留原卷标准答案 `candidate_answer`，绝不可因为看不到题图或缺少解析而把原卷答案置空！
   - 如果 `candidate_analysis` 存在且讨论的化学物质/物理模型/对象与本题明显一致，保留纯净 `answer`（不含括号中文注释）与 `analysis`；
   - 仅当 `candidate_analysis` 明确存在且明显在讲另一道完全不同的题（例如题干考硫的化合物而解析在讲铵盐/氮元素）时，才把 `answer` 和 `analysis` 均置为 `null`（绝不允许张冠李戴！）。
3. 数学/物理公式用标准 LaTeX ${'$'}...${'$'}，化学式/方程式用 ${'$'}\\ce{...}${'$'}。
4. `blank_hint` 仅英语语法填空可填，其他学科与所有选择题必须填 `null`。
5. 精准评估 `has_image`、`difficulty_level`(1-5)、`scratchpad_level`(0免草稿/1轻草稿/2需纸笔)、`estimated_sec`、`node_codes`。

只输出严格 JSON：
{"questions":[{"number":"1","type":"single_choice","sub_type":"...","stem_markdown":"...","blank_hint":null,"has_image":false,"options":[{"label":"A","markdown":"..."}],"answer":"B","analysis":"...","difficulty_level":2,"scratchpad_level":0,"estimated_sec":60,"node_codes":["CODE"]}]}

待清洗核验题目：
$inputArr"""
            try {
                val raw = callAiJson(
                    systemPrompt = "你是严谨的高考题库清洗与一致性核验引擎，只输出合法 JSON。",
                    userPrompt = prompt,
                    maxTokens = 7_500,
                )
                val obj = JSONObject(OpenAiVisionProvider.stripCodeFence(raw))
                val arr = obj.optJSONArray("questions") ?: continue
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    // Do NOT blindly fallback to candidateAnswers here: if AI nulled a mismatched answer/analysis, honor null!
                    val parsed = parseQuestionObject(
                        item = item,
                        subject = subject,
                        paperTitle = paperTitle,
                        validNodeCodes = validCodes,
                        answerMap = emptyMap(),
                    ) ?: continue
                    result[parsed.number] = parsed
                }
            } catch (e: Throwable) {
                AppLogger.warn("AI_CLEAN_VISION", mapOf("error" to (e.message ?: e.toString())))
            }
        }
        return result
    }

    private suspend fun parseAnswersWithAi(
        paperTitle: String,
        subject: String,
        answerChunk: String,
    ): Map<String, AiAnswerEntry> {
        val prompt = """你是北京高中${subject}试卷「参考答案与解析」清洗提取器。
请从下面的参考答案文本中，提取每一道题的**纯净标准答案**和**解析说明**。
试卷：$paperTitle

严格要求：
1. `answer` 字段**只能**放纯净标准答案（如 "B"、"AC"、"has served"、"who/that"、"to awaken"、"2.5 m/s"），**绝对不能**包含括号里的中文解释（如把 "has served（现在完成时，so far 标志）" 拆成 answer="has served", analysis="现在完成时，so far 标志"）。
2. 如果答案区按 A/B/C/D 篇或 "21-25 CBADB" 紧凑排列，请逐题展开为 "21":"C", "22":"B"...，绝不遗漏每篇第一题！
3. 如果是汇编卷包含多套题号重复（例如多篇都从 11 开始），请按出现顺序保持文本中的原始题号或加篇号前缀如 "P1-11"、"P2-11"（与正文对应）。
4. 忽略纯开放作文范文（书面表达/应用文范文），只保留客观题、语法填空、填空题、计算/实验简答题答案。
5. 只输出严格 JSON：
{"answers":[{"number":"11","answer":"had left","analysis":"过去完成时，动作发生在 searched 之前"}]}

参考答案原文：
<<<
$answerChunk
>>>"""
        val raw = callAiJson(
            systemPrompt = "你是精确的试卷答案结构化清洗引擎，只输出合法 JSON。",
            userPrompt = prompt,
            maxTokens = 6_000,
        )
        val obj = JSONObject(OpenAiVisionProvider.stripCodeFence(raw))
        val arr = obj.optJSONArray("answers") ?: return emptyMap()
        val out = linkedMapOf<String, AiAnswerEntry>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val num = item.optString("number", "").trim()
            if (num.isBlank()) continue
            val rawAns = if (item.isNull("answer")) "" else item.optString("answer", "").trim()
            val rawAna = if (item.isNull("analysis")) null else item.optString("analysis", "").trim().takeIf { it.isNotBlank() && it != "null" }
            val (pureAns, extraNote) = splitPureAnswerAndNote(rawAns)
            val finalAna = mergeAnalysis(extraNote, rawAna)
            if (pureAns.isNotBlank() || !finalAna.isNullOrBlank()) {
                out[num] = AiAnswerEntry(answer = pureAns, analysis = finalAna)
            }
        }
        return out
    }

    private suspend fun extractChunkWithAi(
        paperTitle: String,
        subject: String,
        chunkIndex: Int,
        totalChunks: Int,
        chunkText: String,
        syllabusNodes: List<KnowledgeNode>,
        validNodeCodes: Set<String>,
        answerMap: Map<String, AiAnswerEntry>,
    ): Pair<List<AiCleanedPassage>, List<AiCleanedQuestion>> {
        val nodeListText = syllabusNodes.joinToString("\n") { "- ${it.code}: ${it.name}" }
        val subTypesText = SubQuestionType.forSubject(subject).joinToString(", ") { "${it.wire}(${it.zhName})" }
        val subjectRules = when (subject) {
            "英语" -> """英语试卷专项清洗规则：
- 完整提取：完形填空(cloze)、语法填空(grammar_cloze)、阅读理解 A/B/C/D(reading_detail/reading_main)、七选五(reading_7choose5)。跳过纯开放书面表达/作文题。
- 每篇短文放进 `passages` 数组（含干净无水印、无页码、无指令废话的 `passage_text`），旗下所有小题通过 `passage_ref` 关联该短文的 `ref_id`。
- **语法填空(grammar_cloze)必守规范**：
  - `type` 必须是 `"fill_blank"`，`sub_type` 必须是 `"grammar_cloze"`；
  - `stem_markdown` 必须是包含该空的**完整自然英文句子**（例如：`Up to now, this classic pattern ____19____ (serve) readers well for centuries.`），**严禁**出现 `...turn, Mum...` 这类前后截断残句，也不要在题干开头加 `第 11 空(提示词:...)`；
  - 括号内的提示词原词单独填入 `blank_hint`（如 `"serve"`），无提示词填 `null`；
  - 如果文本中同一汇编卷有多篇语法填空（如海淀卷、西城卷），每篇独立一个 passage，题号可用 `海淀-11` 或 `P1-11` 避免冲突。
- **完形填空 / 阅读理解选项必守规范**：
  - 每个选项 `markdown` 只包含纯选项内容，**绝对不能**把“第二节：根据短文内容…”、下一页页眉、或下一题题干粘在 D 选项末尾！
- **考纲节点规范**：阅读理解只用 `ENG_READ_*`，完形只用 `ENG_CLOZE_*`，语法填空只用 `ENG_GRAM_*`，禁止交叉误标！"""
            else -> """理化生/数学试卷专项清洗规则：
- 提取全部选择题、多选题、填空题、实验题与计算/简答题。
- 彻底剔除页眉、页脚、密封装订线、试卷总分说明、答题卡提示。
- 数学/物理公式规范使用 LaTeX ${'$'}...${'$'}，化学方程式用 ${'$'}\\ce{...}${'$'}。
- 明确区分 `scratchpad_level`：概念定性/图像直判选 `0`（免草稿，适合通勤刷）；简单心算或简画选 `1`；复杂多步计算/大题/遗传概率推导选 `2`（需纸笔）。"""
        }

        val prompt = """你是北京高中${subject}试卷数据清洗与结构化专家。
请把下面试卷第 $chunkIndex/$totalChunks 片段的原始 PDF 文本，清洗并提取为**极其干净、可直接用于刷题 App 的标准 JSON**。
试卷标题：$paperTitle

$subjectRules

通用强制清洗规则：
1. 彻底清除页码、水印、答题卡提示、大题作答须知、分值声明；严禁把下一节标题或下一题混入上一题的选项或题干末尾。
2. 如果正文里穿插了【答案】或【解析】，请把纯净答案提取到 `answer`（不含括号中文注释），解析放到 `analysis`，并从题干和选项中彻底删除【答案】【解析】字样！如果正文无答案，`answer` 和 `analysis` 填 `null`。
3. `blank_hint` 仅用于英语语法填空有括号提示词时填写，**其他学科和所有选择题必须填 `null`**！
4. `source_page` 填写该题所在 `=== Page N ===` 的整数页码 `N`；`has_image` 在该题原卷包含实验装置图、选项配图、函数/物理/化学曲线、工艺流程图、有机结构简式、电路图、几何图或表格时填 `true`，纯文字题填 `false`。
5. 可用题型 `sub_type`：$subTypesText
6. 可用考纲节点 `node_codes`（选 1~2 个最精准的）：
$nodeListText

只输出严格合法的 JSON（不要 Markdown 围栏，不要解释）：
{
  "passages": [
    {"ref_id":"p1","section_type":"grammar_cloze|cloze|reading|reading_7choose5","label":"可选短文标签","title":"可选标题","passage_text":"干净完整原文"}
  ],
  "questions": [
    {
      "number": "1",
      "passage_ref": null,
      "source_page": 1,
      "has_image": false,
      "type": "single_choice|multiple_choice|fill_blank|true_false|short_answer|proof",
      "sub_type": "chem_concept",
      "stem_markdown": "干净完整的题干",
      "blank_hint": null,
      "options": [{"label":"A","markdown":"干净选项"}],
      "answer": null,
      "analysis": null,
      "difficulty_level": 2,
      "scratchpad_level": 0,
      "estimated_sec": 45,
      "node_codes": ["CODE"]
    }
  ]
}

原始 PDF 文本片段：
<<<
$chunkText
>>>"""

        val raw = callAiJson(
            systemPrompt = "你是高精度的北京高考真题清洗与结构化引擎。只输出严格合法的 JSON 对象。",
            userPrompt = prompt,
            maxTokens = 8_192,
        )
        val obj = JSONObject(OpenAiVisionProvider.stripCodeFence(raw))

        val passages = mutableListOf<AiCleanedPassage>()
        val pArr = obj.optJSONArray("passages")
        if (pArr != null) {
            for (i in 0 until pArr.length()) {
                val p = pArr.optJSONObject(i) ?: continue
                val refId = p.optString("ref_id", "").trim().ifBlank { "p${i + 1}" }
                val text = p.optString("passage_text", "").trim()
                if (text.length < 30) continue
                passages.add(
                    AiCleanedPassage(
                        refId = refId,
                        sectionType = p.optString("section_type", "reading").trim().ifBlank { "reading" },
                        label = p.optString("label", "阅读短文").trim().ifBlank { "阅读短文" },
                        title = if (p.isNull("title")) null else p.optString("title", "").trim().takeIf { it.isNotBlank() && it != "null" },
                        passageText = text,
                    ),
                )
            }
        }

        val questions = mutableListOf<AiCleanedQuestion>()
        val qArr = obj.optJSONArray("questions")
        if (qArr != null) {
            for (i in 0 until qArr.length()) {
                val item = qArr.optJSONObject(i) ?: continue
                val parsed = parseQuestionObject(
                    item = item,
                    subject = subject,
                    paperTitle = paperTitle,
                    validNodeCodes = validNodeCodes,
                    answerMap = answerMap,
                ) ?: continue
                questions.add(parsed)
            }
        }

        return passages to questions
    }

    private fun parseQuestionObject(
        item: JSONObject,
        subject: String,
        paperTitle: String,
        validNodeCodes: Set<String>,
        answerMap: Map<String, AiAnswerEntry>,
    ): AiCleanedQuestion? {
        val number = item.optString("number", "").trim()
        val stem = item.optString("stem_markdown", "").trim()
        if (number.isBlank() || stem.isBlank()) return null

        val qType = QuestionType.fromWire(item.optString("type", "unknown"))
        val rawSubType = SubQuestionType.fromWire(item.optString("sub_type", ""))
        val blankHint = if (item.isNull("blank_hint")) {
            null
        } else {
            item.optString("blank_hint", "").trim().takeIf { it.isNotBlank() && it != "null" }
        }
        val passageRef = if (item.isNull("passage_ref")) {
            null
        } else {
            item.optString("passage_ref", "").trim().takeIf { it.isNotBlank() && it != "null" }
        }

        val opts = mutableListOf<ExtractedOption>()
        val optArr = item.optJSONArray("options")
        if (optArr != null) {
            for (j in 0 until optArr.length()) {
                val o = optArr.optJSONObject(j) ?: continue
                val lbl = o.optString("label", "").trim().uppercase()
                val md = o.optString("markdown", "").trim()
                if (lbl.isNotBlank() && md.isNotBlank()) {
                    opts.add(ExtractedOption(label = lbl, markdown = md))
                }
            }
        }

        val resolvedType = when {
            qType != QuestionType.UNKNOWN -> qType
            opts.size >= 2 -> QuestionType.SINGLE_CHOICE
            else -> QuestionType.FILL_BLANK
        }

        val allowBlankHint = subject == "英语" &&
            (rawSubType == SubQuestionType.GRAMMAR_CLOZE || resolvedType == QuestionType.FILL_BLANK)
        val safeBlankHint = if (allowBlankHint) blankHint else null

        val sourcePage = if (item.has("source_page") && !item.isNull("source_page")) {
            item.optInt("source_page", 0).takeIf { it > 0 }
        } else {
            null
        }
        val explicitHasImage = item.optBoolean("has_image", false)
        val inferredHasImage = explicitHasImage || (
            subject != "英语" && IMAGE_CLUE_REGEX.containsMatchIn(
                "$stem ${opts.joinToString(" ") { it.markdown }}",
            )
        )

        // Merge inline answer with back-of-paper AI Answer Map, always stripping Chinese commentary from `answer`
        val inlineAnsRaw = if (item.isNull("answer")) "" else item.optString("answer", "").trim().takeIf { it != "null" }.orEmpty()
        val inlineAnaRaw = if (item.isNull("analysis")) null else item.optString("analysis", "").trim().takeIf { it.isNotBlank() && it != "null" }
        val (inlinePureAns, inlineNote) = splitPureAnswerAndNote(inlineAnsRaw)

        val mappedEntry = answerMap[number]
            ?: number.substringAfterLast('-').takeIf { it != number }?.let { answerMap[it] }

        val finalAnswer = inlinePureAns.ifBlank { mappedEntry?.answer.orEmpty() }.takeIf { it.isNotBlank() }
        val finalAnalysis = mergeAnalysis(
            mergeAnalysis(inlineNote, inlineAnaRaw),
            mappedEntry?.analysis,
        )

        val heuristic = BeijingSyllabus.inferQuestionMeta(
            subject = subject,
            paperTitle = paperTitle,
            questionType = resolvedType,
            stemMarkdown = stem,
            optionsCount = opts.size,
            hasImages = false,
            explicitSubType = rawSubType.takeIf { it != SubQuestionType.GENERAL },
        )

        val subType = if (rawSubType != SubQuestionType.GENERAL) rawSubType else heuristic.subType
        val diff = item.optInt("difficulty_level", heuristic.difficultyLevel).coerceIn(1, 5)
        val scratch = if (item.has("scratchpad_level") && !item.isNull("scratchpad_level")) {
            ScratchpadLevel.fromLevel(item.optInt("scratchpad_level", heuristic.scratchpadLevel.level))
        } else {
            heuristic.scratchpadLevel
        }
        val estSec = item.optInt("estimated_sec", heuristic.estimatedSec).coerceIn(20, 600)

        val aiNodes = mutableListOf<String>()
        val nArr = item.optJSONArray("node_codes")
        if (nArr != null) {
            for (k in 0 until nArr.length()) {
                val code = nArr.optString(k, "").trim()
                if (code in validNodeCodes) aiNodes.add(code)
            }
        }
        val finalNodes = aiNodes.ifEmpty { heuristic.nodeCodes }

        return AiCleanedQuestion(
            number = number,
            passageRef = passageRef,
            questionType = resolvedType,
            subType = subType,
            stemMarkdown = stem,
            blankHint = safeBlankHint,
            options = opts,
            answer = finalAnswer,
            analysis = finalAnalysis,
            answerSource = if (!finalAnswer.isNullOrBlank()) AnswerSource.PAPER else AnswerSource.NONE,
            difficultyLevel = diff,
            scratchpadLevel = scratch,
            estimatedSec = estSec,
            nodeCodes = finalNodes,
            sourcePage = sourcePage,
            hasImage = inferredHasImage,
        )
    }

    private suspend fun callAiJson(
        systemPrompt: String,
        userPrompt: String,
        maxTokens: Int,
    ): String {
        val isDeepSeek = OpenAiVisionProvider.isDeepSeekModelOrEndpoint(config.aiModel, config.aiApiUrl)
        val isReasonerOnly = config.aiModel.equals("deepseek-reasoner", ignoreCase = true)
        val payload = JSONObject().apply {
            put("model", config.aiModel)
            put(
                "messages",
                JSONArray()
                    .put(JSONObject().put("role", "system").put("content", systemPrompt))
                    .put(JSONObject().put("role", "user").put("content", userPrompt)),
            )
            put("stream", false)
            put("temperature", 0.1)
            put("max_tokens", maxTokens)
            put("response_format", JSONObject().put("type", "json_object"))
            if (isDeepSeek && !isReasonerOnly) {
                put("thinking", JSONObject().put("type", "disabled"))
            }
        }
        val req = Request.Builder()
            .url(endpoint)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .header("Authorization", "Bearer ${config.aiApiKey}")
            .header("Content-Type", "application/json")
            .build()

        return withContext(Dispatchers.IO) {
            client.newCall(req).execute().use { res ->
                val body = res.body?.string().orEmpty()
                val json = runCatching { JSONObject(body) }.getOrNull()
                if (!res.isSuccessful) {
                    val errMsg = json?.optJSONObject("error")?.optString("message") ?: body.take(240)
                    throw IOException("DeepSeek 清洗失败 HTTP ${res.code}: ${Redactor.redactText(errMsg)}")
                }
                val content = json?.optJSONArray("choices")
                    ?.optJSONObject(0)
                    ?.optJSONObject("message")
                    ?.optString("content", "")
                    .orEmpty()
                if (content.isBlank()) throw IOException("DeepSeek 清洗返回空内容")
                content
            }
        }
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val PAGE_FURNITURE_REGEX = Regex("""第\s*\d+\s*页|共\s*\d+\s*页|^\s*[-—]?\s*\d{1,3}\s*[-—]?\s*$""")
        private val TRAILING_PAREN_NOTE = Regex("""^(.+?)\s*[（(]([^）)]*[\u4e00-\u9fff][^）)]*)[）)]\s*$""")
        private val IMAGE_CLUE_REGEX = Regex("""如图|下图|图\s*\d|图\s*[甲乙丙丁ab]|图示|装置|实验.*操作|示意图|曲线|坐标|图像|流程图|系谱图|结构简式|表\s*\d|下表|电路|光路|波形""")

        fun splitPureAnswerAndNote(rawAnswer: String): Pair<String, String?> {
            val trimmed = rawAnswer.trim()
            if (trimmed.isEmpty()) return "" to null
            val m = TRAILING_PAREN_NOTE.matchEntire(trimmed)
            if (m != null) {
                val pure = AnswerGrader.stripExplanatoryNotes(m.groupValues[1].trim())
                val note = m.groupValues[2].trim().takeIf { it.isNotEmpty() }
                return pure to note
            }
            return AnswerGrader.stripExplanatoryNotes(trimmed) to null
        }

        private fun mergeAnalysis(first: String?, second: String?): String? {
            val a = first?.trim()?.takeIf { it.isNotEmpty() }
            val b = second?.trim()?.takeIf { it.isNotEmpty() }
            return when {
                a != null && b != null && !b.contains(a) -> "$a\n$b"
                b != null -> b
                else -> a
            }
        }

        fun splitExamAndAnswerPages(
            pageBlocks: List<Pair<Int, List<String>>>,
        ): Pair<List<Pair<Int, List<String>>>, String> {
            // Look for dedicated back-of-paper answer heading after the first 25% of lines
            val totalLines = pageBlocks.sumOf { it.second.size }
            var seenLines = 0
            val examPages = mutableListOf<Pair<Int, List<String>>>()
            val ansLines = mutableListOf<String>()
            var inAnswerSection = false

            for ((pageNo, lines) in pageBlocks) {
                if (inAnswerSection) {
                    ansLines.add("=== Page $pageNo ===")
                    ansLines.addAll(lines)
                    continue
                }
                val splitIdx = lines.indexOfFirst { line ->
                    seenLines > totalLines * 0.25 && TextLayout.isAnswerHeading(line)
                }
                if (splitIdx >= 0) {
                    val before = lines.subList(0, splitIdx)
                    val after = lines.subList(splitIdx, lines.size)
                    if (before.isNotEmpty()) examPages.add(pageNo to before)
                    ansLines.add("=== Page $pageNo ===")
                    ansLines.addAll(after)
                    inAnswerSection = true
                } else {
                    examPages.add(pageNo to lines)
                }
                seenLines += lines.size
            }
            return examPages to ansLines.joinToString("\n")
        }

        fun buildExamChunks(
            examPages: List<Pair<Int, List<String>>>,
            maxChars: Int = 5_800,
        ): List<String> {
            if (examPages.isEmpty()) return emptyList()
            val chunks = mutableListOf<String>()
            val current = StringBuilder()

            for ((pageNo, lines) in examPages) {
                val pageStr = buildString {
                    appendLine("=== Page $pageNo ===")
                    for (l in lines) appendLine(l)
                }
                if (current.isNotEmpty() && current.length + pageStr.length > maxChars) {
                    chunks.add(current.toString().trim())
                    current.clear()
                }
                if (pageStr.length > maxChars) {
                    // Single dense page > maxChars: split by lines
                    val subChunks = chunkText(pageStr, maxChars)
                    chunks.addAll(subChunks)
                } else {
                    current.append(pageStr)
                }
            }
            if (current.isNotEmpty()) chunks.add(current.toString().trim())
            return chunks
        }

        fun chunkText(text: String, maxChars: Int): List<String> {
            val lines = text.lines()
            val out = mutableListOf<String>()
            val sb = StringBuilder()
            for (line in lines) {
                if (sb.isNotEmpty() && sb.length + line.length + 1 > maxChars) {
                    out.add(sb.toString().trim())
                    sb.clear()
                }
                sb.appendLine(line)
            }
            if (sb.isNotEmpty()) out.add(sb.toString().trim())
            return out
        }
    }
}

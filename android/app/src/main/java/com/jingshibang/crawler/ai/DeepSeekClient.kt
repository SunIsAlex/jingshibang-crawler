package com.jingshibang.crawler.ai

import com.jingshibang.crawler.config.CrawlerConfig
import com.jingshibang.crawler.config.StudySceneMode
import com.jingshibang.crawler.model.ExtractedOption
import com.jingshibang.crawler.model.KnowledgeNode
import com.jingshibang.crawler.model.MistakeDiagnosis
import com.jingshibang.crawler.model.MistakeRecord
import com.jingshibang.crawler.model.QuestionType
import com.jingshibang.crawler.model.ScratchpadLevel
import com.jingshibang.crawler.model.StudyQuestion
import com.jingshibang.crawler.model.SubQuestionType
import com.jingshibang.crawler.util.Redactor
import com.jingshibang.crawler.vision.OpenAiVisionProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit

data class AiQuestionTagResult(
    val questionId: Long,
    val nodeCodes: List<String>,
    val difficultyLevel: Int,
    val subType: SubQuestionType,
    val scratchpadLevel: ScratchpadLevel,
    val estimatedSec: Int,
)

data class GeneratedVariantDraft(
    val stemMarkdown: String,
    val options: List<ExtractedOption>,
    val questionType: QuestionType,
    val subType: SubQuestionType,
    val difficultyLevel: Int,
    val scratchpadLevel: ScratchpadLevel,
    val answer: String,
    val analysis: String,
)

data class HandwrittenGradeResult(
    val isCorrect: Boolean,
    val scorePercent: Int,
    val firstErrorStep: String?,
    val feedback: String,
    val diagnosis: MistakeDiagnosis?,
)

class DeepSeekClient(
    private val config: CrawlerConfig,
    baseClient: OkHttpClient = OkHttpClient(),
) {
    private val endpoint = OpenAiVisionProvider.chatCompletionsUrl(config.aiApiUrl)
    private val client = baseClient.newBuilder()
        .connectTimeout(25_000, TimeUnit.MILLISECONDS)
        .readTimeout(90_000, TimeUnit.MILLISECONDS)
        .writeTimeout(30_000, TimeUnit.MILLISECONDS)
        .callTimeout(100_000, TimeUnit.MILLISECONDS)
        .build()

    suspend fun testConnection(): Pair<Long, String> {
        config.assertAiConfigured()
        val started = System.currentTimeMillis()
        val reply = chat(
            systemPrompt = "你是一个简洁的连通性测试助手。",
            userPrompt = "请只回复：OK",
            jsonMode = false,
            maxTokens = 64,
            disableThinking = true,
        )
        return (System.currentTimeMillis() - started) to reply.trim()
    }

    suspend fun tagQuestionsBatch(
        subject: String,
        questions: List<StudyQuestion>,
        syllabusNodes: List<KnowledgeNode>,
    ): List<AiQuestionTagResult> {
        if (questions.isEmpty()) return emptyList()
        config.assertAiConfigured()

        val nodeListText = syllabusNodes.joinToString("\n") { "- ${it.code}: ${it.name}" }
        val subTypeListText = SubQuestionType.forSubject(subject).joinToString(", ") { "${it.wire}(${it.zhName})" }
        val qPayload = JSONArray().apply {
            for (q in questions) {
                put(
                    JSONObject().apply {
                        put("id", q.id)
                        put("type", q.questionType.wire)
                        put("stem", q.stemMarkdown.take(360))
                        put("options_count", q.options.size)
                        put("has_images", q.assets.isNotEmpty())
                    },
                )
            }
        }

        val prompt = """你是北京高中${subject}教研命题专家。请为下面题目批量标注考纲考点、难度、细分题型、草稿纸依赖度与预计耗时。
可用考纲节点（只能从中选择 1~2 个 code）：
$nodeListText

可用 sub_type：$subTypeListText

scratchpad_level 定义（非常重要，用于通勤无草稿纸选题目）：
- 0：免草稿（心算/阅读/概念辨析/定性判断/图像判断/英语填空阅读，在路上单手可做）
- 1：轻草稿（简单一步计算或画个小示意图）
- 2：需纸笔（复杂多步力学电磁/滴定平衡/复杂遗传计算或大段书写解答题）

difficulty_level：1(基础)~5(北京高考压轴)。
只输出严格 JSON：
{"items":[{"id":1,"node_codes":["CODE"],"difficulty_level":2,"sub_type":"...","scratchpad_level":0,"estimated_sec":60}]}

待标注题目：
$qPayload"""

        val raw = chat(
            systemPrompt = "严格输出合法 JSON，不输出任何多余文字。",
            userPrompt = prompt,
            jsonMode = true,
            maxTokens = 2_048,
            disableThinking = true,
        )
        val obj = JSONObject(OpenAiVisionProvider.stripCodeFence(raw))
        val arr = obj.optJSONArray("items") ?: return emptyList()
        val validCodes = syllabusNodes.map { it.code }.toSet()
        val out = mutableListOf<AiQuestionTagResult>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val qId = item.optLong("id", -1L)
            if (qId <= 0L) continue
            val codesArr = item.optJSONArray("node_codes") ?: JSONArray()
            val codes = (0 until codesArr.length())
                .mapNotNull { codesArr.optString(it).takeIf { c -> c in validCodes } }
                .distinct()
                .take(2)
            out.add(
                AiQuestionTagResult(
                    questionId = qId,
                    nodeCodes = codes,
                    difficultyLevel = item.optInt("difficulty_level", 2).coerceIn(1, 5),
                    subType = SubQuestionType.fromWire(item.optString("sub_type")),
                    scratchpadLevel = ScratchpadLevel.fromLevel(item.optInt("scratchpad_level", 1)),
                    estimatedSec = item.optInt("estimated_sec", 90).coerceIn(20, 600),
                ),
            )
        }
        return out
    }

    suspend fun generateFallbackAnswer(question: StudyQuestion): Pair<String, String> {
        config.assertAiConfigured()
        val passageContext = question.passageGroup?.passageText?.take(1200)?.let { "关联语篇：\n$it\n\n" }.orEmpty()
        val optsText = question.options.joinToString("\n") { "${it.label}. ${it.markdown}" }
        val prompt = """你是北京高中${question.subject}名师。请为下面这道无原卷答案的题目给出精准参考答案与简明解析。
${passageContext}题干：${question.stemMarkdown}
${if (optsText.isNotBlank()) "选项：\n$optsText" else ""}

只输出严格 JSON：
{"answer":"简洁标准答案（选择题只写字母如A或AC，语法填空只写词形）","analysis":"清晰、严谨的分步解析（公式请用 LaTeX $...$，化学方程式用 $\\ce{...}$）"}"""
        val raw = chat("只输出合法 JSON。", prompt, jsonMode = true, maxTokens = 1_500)
        val obj = JSONObject(OpenAiVisionProvider.stripCodeFence(raw))
        return obj.optString("answer", "").trim() to obj.optString("analysis", "").trim()
    }

    suspend fun getProgressiveHint(question: StudyQuestion, level: Int): String {
        config.assertAiConfigured()
        val clamped = level.coerceIn(1, 3)
        val instruction = when (clamped) {
            1 -> "第 1 级提示（极简方向）：只点明考查的核心知识点/物理化学模型/语法结构，绝不透露最终答案或选项字母。"
            2 -> "第 2 级提示（关键突破）：给出解题的关键方程、语境定位句或常见干扰陷阱，仍不直接说出最终答案。"
            else -> "第 3 级提示（完整思路）：给出完整推导步骤和关键转化过程。"
        }
        val optsText = question.options.joinToString("\n") { "${it.label}. ${it.markdown}" }
        val prompt = """学科：北京高中${question.subject}
题目：${question.stemMarkdown}
${if (optsText.isNotBlank()) "选项：\n$optsText" else ""}
要求：$instruction
请用简洁、鼓励性的中文回答（数学物理公式用 LaTeX $...$，化学式用 $\\ce{...}$）。"""
        return chat("你是苏格拉底式高中名师，擅长启发思路而非直接灌输答案。", prompt, jsonMode = false, maxTokens = 600).trim()
    }

    suspend fun analyzeMistake(
        question: StudyQuestion,
        userAnswer: String,
        durationSec: Int,
        syllabusNodes: List<KnowledgeNode>,
    ): MistakeDiagnosis {
        config.assertAiConfigured()
        val nodeListText = syllabusNodes.joinToString("\n") { "- ${it.code}: ${it.name}" }
        val subTypesText = SubQuestionType.forSubject(question.subject).joinToString(", ") { it.wire }
        val optsText = question.options.joinToString("\n") { "${it.label}. ${it.markdown}" }
        val prompt = """你是北京高考${question.subject}精准提分诊断专家。学生刚刚做错了下面这道题，请你深度分析病根并开出「靶向训练处方」。

【题目】${question.stemMarkdown}
${if (optsText.isNotBlank()) "【选项】\n$optsText" else ""}
【标准答案】${question.answer ?: "未知"}
【参考解析】${question.analysis?.take(600) ?: "无"}
【学生作答】$userAnswer（用时 ${durationSec} 秒，题目难度 ${question.difficultyLevel}/5）

可用考纲节点 code（只能从中选 1~2 个）：
$nodeListText
可用细分题型 sub_type：$subTypesText

请输出严格 JSON：
{
  "root_cause_category": "concept_gap|model_miss|trap_distractor|calc_algebra|grammar_rule|vocab_context",
  "root_cause_label": "简短中文错因标签（4-8字）",
  "specific_flaw": "一句话精准指出学生具体错在哪一步/哪个概念",
  "confused_pair": "易混概念或干扰项对比（如 'although vs despite'，没有则 null）",
  "micro_skills": ["具体微技能1", "具体微技能2"],
  "recommended_node_codes": ["CODE"],
  "target_sub_types": ["sub_type"],
  "target_diff_min": 1,
  "target_diff_max": 3,
  "search_keywords": ["适合在菁师帮北京题库搜补充真题的短关键词1", "关键词2"],
  "coaching_tip": "给学生的一句可立刻落地的纠错口诀或避坑建议"
}"""
        val raw = chat("你是严格输出 JSON 的错题诊断专家。", prompt, jsonMode = true, maxTokens = 1_200)
        val cleaned = OpenAiVisionProvider.stripCodeFence(raw)
        return MistakeDiagnosis.fromJson(cleaned)
            ?: throw IOException("AI 错题诊断返回的 JSON 格式无效")
    }

    suspend fun diagnoseMistakeCluster(
        subject: String,
        mistakes: List<MistakeRecord>,
        syllabusNodes: List<KnowledgeNode>,
    ): List<MistakeDiagnosis> {
        if (mistakes.isEmpty()) return emptyList()
        config.assertAiConfigured()
        val nodeListText = syllabusNodes.joinToString("\n") { "- ${it.code}: ${it.name}" }
        val subTypesText = SubQuestionType.forSubject(subject).joinToString(", ") { it.wire }
        val digest = JSONArray().apply {
            for (m in mistakes.take(15)) {
                put(
                    JSONObject().apply {
                        put("q", m.question.stemMarkdown.take(180))
                        put("sub_type", m.question.subType.wire)
                        put("diff", m.question.difficultyLevel)
                        put("nodes", JSONArray(m.question.nodeNames))
                        put("user_ans", m.lastUserAnswer.take(60))
                        put("correct_ans", m.question.answer?.take(60) ?: "")
                        put("prev_error", m.errorType ?: "")
                    },
                )
            }
        }

        val prompt = """你是北京高考${subject}首席学情分析师。下面是学生最近的 ${mistakes.take(15).size} 道错题摘要，请跨题聚类归纳出 1~3 个最核心的共性失分病根，并为每个病根开出一条可直接执行的「靶向训练处方」。

可用考纲节点 code：
$nodeListText
可用 sub_type：$subTypesText

近期错题：
$digest

只输出严格 JSON：
{"prescriptions":[{"root_cause_category":"...","root_cause_label":"...","specific_flaw":"...","confused_pair":null,"micro_skills":["..."],"recommended_node_codes":["CODE"],"target_sub_types":["..."],"target_diff_min":1,"target_diff_max":3,"search_keywords":["..."],"coaching_tip":"..."}]}"""
        val raw = chat("只输出严格 JSON。", prompt, jsonMode = true, maxTokens = 2_000)
        val obj = JSONObject(OpenAiVisionProvider.stripCodeFence(raw))
        val arr = obj.optJSONArray("prescriptions") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let { MistakeDiagnosis.fromJson(it.toString()) }
        }
    }

    suspend fun generateVariantQuestion(
        source: StudyQuestion,
        diagnosis: MistakeDiagnosis?,
        sceneMode: StudySceneMode,
    ): GeneratedVariantDraft {
        config.assertAiConfigured()
        val commuteRule = if (sceneMode == StudySceneMode.COMMUTE) {
            "【强约束：当前为通勤无草稿纸模式】必须出一道心算/阅读即可完成的单选题或语法填空题（scratchpad_level=0），禁止需要繁琐纸笔演算的计算题。"
        } else {
            "可保持与原题相近的北京模考题型和思维深度。"
        }
        val flawText = diagnosis?.let { "针对病根：${it.specificFlaw}；易混点：${it.confusedPair ?: "无"}" }.orEmpty()
        val prompt = """你是北京高考${source.subject}命题专家。请基于下面这道母题和学生错因，命制 1 道全新原创「同类靶向变式题」（换情境、换数值或换句式，但精准考查同一易错微技能）。
$commuteRule
$flawText
原题：${source.stemMarkdown}
原答案：${source.answer ?: "未知"}

只输出严格 JSON：
{
  "question_type": "single_choice|multiple_choice|fill_blank|short_answer",
  "sub_type": "${source.subType.wire}",
  "difficulty_level": ${diagnosis?.targetDiffMin ?: source.difficultyLevel},
  "scratchpad_level": ${if (sceneMode == StudySceneMode.COMMUTE) 0 else source.scratchpadLevel.level},
  "stem_markdown": "变式题干（公式用 LaTeX $...$，化学方程式用 $\\ce{...}$）",
  "options": [{"label":"A","markdown":"..."},{"label":"B","markdown":"..."},{"label":"C","markdown":"..."},{"label":"D","markdown":"..."}],
  "answer": "标准答案（选择题只写字母）",
  "analysis": "精准解析并点明如何避开上次的错因"
}"""
        val raw = chat("严格输出合法 JSON。", prompt, jsonMode = true, maxTokens = 1_600)
        val obj = JSONObject(OpenAiVisionProvider.stripCodeFence(raw))
        val optsArr = obj.optJSONArray("options") ?: JSONArray()
        val opts = (0 until optsArr.length()).mapNotNull { i ->
            val o = optsArr.optJSONObject(i) ?: return@mapNotNull null
            val lbl = o.optString("label", "").trim()
            val md = o.optString("markdown", "").trim()
            if (lbl.isNotEmpty() && md.isNotEmpty()) ExtractedOption(lbl, md) else null
        }
        return GeneratedVariantDraft(
            stemMarkdown = obj.getString("stem_markdown").trim(),
            options = opts,
            questionType = QuestionType.fromWireOrDefault(obj.optString("question_type", "single_choice")),
            subType = SubQuestionType.fromWire(obj.optString("sub_type", source.subType.wire)),
            difficultyLevel = obj.optInt("difficulty_level", source.difficultyLevel).coerceIn(1, 5),
            scratchpadLevel = if (sceneMode == StudySceneMode.COMMUTE) {
                ScratchpadLevel.NONE
            } else {
                ScratchpadLevel.fromLevel(obj.optInt("scratchpad_level", source.scratchpadLevel.level))
            },
            answer = obj.optString("answer", "").trim(),
            analysis = obj.optString("analysis", "").trim(),
        )
    }

    suspend fun explainEnglishInContext(selection: String, contextText: String): String {
        config.assertAiConfigured()
        val prompt = """请结合北京高中英语阅读语境，用 3~5 行简明中文解释词语/短语「$selection」在此句中的精准含义、词性及常见高考搭配（不要直接剧透题目答案）：
语境：${contextText.take(500)}"""
        return chat("你是精炼的高中英语阅读助教。", prompt, jsonMode = false, maxTokens = 400, disableThinking = true).trim()
    }

    suspend fun gradeHandwrittenPhoto(
        question: StudyQuestion,
        photoBytes: ByteArray,
        syllabusNodes: List<KnowledgeNode>,
    ): HandwrittenGradeResult {
        config.assertVisionConfigured()
        val visionEndpoint = OpenAiVisionProvider.chatCompletionsUrl(config.effectiveVisionApiUrl)
        val nodeListText = syllabusNodes.joinToString(", ") { "${it.code}(${it.name})" }
        val prompt = """你是北京高考${question.subject}阅卷名师。请批改图片中学生的手写解题过程。
【原题】${question.stemMarkdown}
【参考答案】${question.answer ?: "请自行先推导正确结果再批改"}
【参考解析】${question.analysis?.take(600) ?: "无"}
可用考纲节点：$nodeListText

请逐行核对学生手写过程，定位第一个出错步骤，并只输出严格 JSON：
{
  "is_correct": false,
  "score_percent": 60,
  "first_error_step": "指出具体从哪一步开始出错（全对则为 null）",
  "feedback": "简明扼要的逐步骤点评与得分点说明（公式用 LaTeX）",
  "diagnosis": {
    "root_cause_category": "concept_gap|model_miss|trap_distractor|calc_algebra",
    "root_cause_label": "简短错因标签",
    "specific_flaw": "一句话病根",
    "confused_pair": null,
    "micro_skills": ["微技能"],
    "recommended_node_codes": ["CODE"],
    "target_sub_types": ["${question.subType.wire}"],
    "target_diff_min": 1,
    "target_diff_max": ${question.difficultyLevel},
    "search_keywords": ["北京${question.subject}补题关键词"],
    "coaching_tip": "避坑建议"
  }
}"""
        val b64 = Base64.getEncoder().encodeToString(photoBytes)
        val content = JSONArray()
            .put(JSONObject().put("type", "text").put("text", prompt))
            .put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$b64")))
        val isDeepSeekVision = OpenAiVisionProvider.isDeepSeekModelOrEndpoint(
            config.effectiveVisionModel,
            config.effectiveVisionApiUrl,
        )
        val disableVisionThinking = isDeepSeekVision &&
            config.visionDisableThinking &&
            config.visionThinkingParamMode != com.jingshibang.crawler.config.ThinkingParamMode.NEVER
        val payload = JSONObject().apply {
            put("model", config.effectiveVisionModel)
            put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", content)))
            put("stream", false)
            put("max_tokens", if (disableVisionThinking) 2_048 else 4_096)
            put("temperature", 0.1)
            put("response_format", JSONObject().put("type", "json_object"))
            if (disableVisionThinking) {
                put("thinking", JSONObject().put("type", "disabled"))
            }
        }
        val req = Request.Builder()
            .url(visionEndpoint)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .header("Authorization", "Bearer ${config.effectiveVisionApiKey}")
            .header("Content-Type", "application/json")
            .build()

        val raw = withContext(Dispatchers.IO) {
            client.newCall(req).execute().use { res ->
                val body = res.body?.string().orEmpty()
                if (!res.isSuccessful) {
                    throw IOException("视觉批改失败 HTTP ${res.code}: ${Redactor.redactText(body.take(240))}")
                }
                val json = JSONObject(body)
                json.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")?.optString("content", "")
                    ?.takeIf { it.isNotBlank() }
                    ?: throw IOException("视觉模型未返回批改内容")
            }
        }
        val obj = JSONObject(OpenAiVisionProvider.stripCodeFence(raw))
        val diagObj = obj.optJSONObject("diagnosis")
        return HandwrittenGradeResult(
            isCorrect = obj.optBoolean("is_correct", false),
            scorePercent = obj.optInt("score_percent", 0).coerceIn(0, 100),
            firstErrorStep = obj.optString("first_error_step", "").takeIf { it.isNotBlank() && it != "null" },
            feedback = obj.optString("feedback", "").trim(),
            diagnosis = diagObj?.let { MistakeDiagnosis.fromJson(it.toString()) },
        )
    }

    private suspend fun chat(
        systemPrompt: String,
        userPrompt: String,
        jsonMode: Boolean,
        maxTokens: Int,
        disableThinking: Boolean = false,
    ): String {
        val isDeepSeek = OpenAiVisionProvider.isDeepSeekModelOrEndpoint(config.aiModel, config.aiApiUrl)
        val isReasonerOnly = config.aiModel.equals("deepseek-reasoner", ignoreCase = true)
        val effectiveMaxTokens = if (!disableThinking && isDeepSeek) maxOf(maxTokens, 4_096) else maxTokens
        val payload = JSONObject().apply {
            put("model", config.aiModel)
            put(
                "messages",
                JSONArray()
                    .put(JSONObject().put("role", "system").put("content", systemPrompt))
                    .put(JSONObject().put("role", "user").put("content", userPrompt)),
            )
            put("stream", false)
            put("temperature", if (jsonMode) 0.1 else 0.3)
            put("max_tokens", effectiveMaxTokens)
            if (jsonMode) {
                put("response_format", JSONObject().put("type", "json_object"))
            }
            if (disableThinking && isDeepSeek && !isReasonerOnly) {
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
                    throw IOException("DeepSeek API ${res.code}: ${Redactor.redactText(errMsg)}")
                }
                val content = json?.optJSONArray("choices")
                    ?.optJSONObject(0)
                    ?.optJSONObject("message")
                    ?.optString("content", "")
                    .orEmpty()
                if (content.isBlank()) throw IOException("DeepSeek 返回空内容")
                content
            }
        }
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}

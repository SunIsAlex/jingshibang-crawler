package com.jingshibang.crawler.ai

import com.jingshibang.crawler.config.CrawlerConfig
import com.jingshibang.crawler.config.StudySceneMode
import com.jingshibang.crawler.model.PaperListItem
import com.jingshibang.crawler.model.SearchOptions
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

data class AiPlannedQuery(
    val label: String,
    val options: SearchOptions,
)

data class AiFindPapersResult(
    val selectedPapers: List<PaperListItem>,
    val allCandidates: List<PaperListItem>,
    val reason: String,
    val executedQueries: List<String>,
)

/**
 * Autonomous DeepSeek-driven paper finder for Jingshibang:
 * 1) Plans 3-4 progressive search queries (short 2-4 char topic keywords -> Beijing mock/gaokao fallback)
 *    tailored to Jingshibang's strict title-substring matching.
 * 2) Runs queries sequentially until enough fresh (not yet locally crawled) candidates are gathered.
 * 3) Ranks & selects the top 1-2 best papers for the student's target syllabus node / flaw / scene mode.
 */
class AiPaperFinder(
    private val config: CrawlerConfig,
    baseClient: OkHttpClient = OkHttpClient(),
) {
    private val endpoint = OpenAiVisionProvider.chatCompletionsUrl(config.aiApiUrl)
    private val client = baseClient.newBuilder()
        .connectTimeout(25_000, TimeUnit.MILLISECONDS)
        .readTimeout(60_000, TimeUnit.MILLISECONDS)
        .writeTimeout(25_000, TimeUnit.MILLISECONDS)
        .callTimeout(75_000, TimeUnit.MILLISECONDS)
        .build()

    suspend fun findBestPapers(
        subject: String,
        goalDescription: String,
        sceneMode: StudySceneMode,
        existingPaperIds: Set<String>,
        maxPick: Int = 2,
        searchExecutor: suspend (SearchOptions) -> List<PaperListItem>,
        onProgress: (String) -> Unit = {},
    ): AiFindPapersResult {
        config.assertAiConfigured()
        val cleanGoal = goalDescription.trim()
        onProgress("DeepSeek 正在规划菁师帮检索策略...")

        val planned = planQueriesWithAi(subject, cleanGoal, sceneMode)
        val candidates = linkedMapOf<String, PaperListItem>()
        val executedLabels = mutableListOf<String>()

        for ((idx, plan) in planned.withIndex()) {
            currentCoroutineContext().ensureActive()
            onProgress("AI 检索 (${idx + 1}/${planned.size})：${plan.label}...")
            executedLabels.add(plan.label)
            try {
                val hits = searchExecutor(plan.options)
                for (item in hits) {
                    if (item.id !in candidates) {
                        candidates[item.id] = item
                    }
                }
                val freshCount = candidates.keys.count { it !in existingPaperIds }
                AppLogger.info(
                    "AI_FIND_QUERY",
                    mapOf("label" to plan.label, "hits" to hits.size, "freshTotal" to freshCount),
                )
                // Stop early once we have plenty of fresh candidates
                if (freshCount >= 12 && idx >= 1) break
                if (freshCount >= 18) break
            } catch (e: Throwable) {
                AppLogger.warn("AI_FIND_QUERY", mapOf("label" to plan.label, "error" to (e.message ?: e.toString())))
            }
        }

        val allList = candidates.values.toList()
        if (allList.isEmpty()) {
            return AiFindPapersResult(
                selectedPapers = emptyList(),
                allCandidates = emptyList(),
                reason = "已尝试 ${executedLabels.joinToString(" → ")}，暂未检索到试卷，请确认菁师帮账号已登录",
                executedQueries = executedLabels,
            )
        }

        // Prefer papers not yet in local bank, fall back to all if user already crawled them all
        val freshList = allList.filter { it.id !in existingPaperIds }.ifEmpty { allList }
        onProgress("DeepSeek 正在从 ${freshList.size} 份候选中挑选最匹配真题...")
        val (pickedIds, reason) = selectBestCandidatesWithAi(
            subject = subject,
            goalDescription = cleanGoal,
            sceneMode = sceneMode,
            candidates = freshList.take(25),
            maxPick = maxPick,
        )

        val picked = pickedIds.mapNotNull { id -> candidates[id] }.ifEmpty { freshList.take(maxPick) }
        val pickedIdSet = picked.map { it.id }.toSet()
        // Put AI-selected papers first, then other fresh papers, then already-local papers
        val ordered = picked +
            freshList.filter { it.id !in pickedIdSet } +
            allList.filter { it.id in existingPaperIds && it.id !in pickedIdSet }

        return AiFindPapersResult(
            selectedPapers = picked,
            allCandidates = ordered,
            reason = reason.ifBlank { "AI 已从 ${allList.size} 份北京试卷中为你精选最契合「$cleanGoal」的真题" },
            executedQueries = executedLabels,
        )
    }

    private suspend fun planQueriesWithAi(
        subject: String,
        goalDescription: String,
        sceneMode: StudySceneMode,
    ): List<AiPlannedQuery> {
        val out = mutableListOf<AiPlannedQuery>()
        try {
            val prompt = """你是北京高中题库「菁师帮」的智能检索规划器。
学生目标：学科=高中$subject，训练需求="${goalDescription.ifBlank { "高三综合真题" }}"，当前场景=${sceneMode.label}。

菁师帮搜索接口规则（极其重要）：
- `keyword` 是对试卷标题的**精确子串匹配**！像“化学平衡与水溶液”这种长复合词几乎搜不到（因为试卷标题只会写“化学平衡”或“水溶液”或“2026北京海淀高三一模化学”）。
- 专题搜索时：`keyword` 必须短（2~4个汉字，如 "化学平衡"、"语法填空"、"电化学"、"电磁感应"），且 `grade`/`region` 留空以免过严导致 0 结果！
- 兜底搜索时：`keyword` 留空 `""`，用 `subject` + `grade: "高三"` + `region: "海淀"` 或 `"西城"` 或 `""` 拉取最新北京名校整卷（整卷必含核心考点）。

请规划 3~4 条由精准到宽泛的递进检索策略，只输出严格 JSON：
{
  "queries": [
    {"label":"专题词：化学平衡","keyword":"化学平衡","subject":"$subject","grade":"","region":""},
    {"label":"同义专题词：水溶液","keyword":"水溶液","subject":"$subject","grade":"","region":""},
    {"label":"海淀高三真题兜底","keyword":"","subject":"$subject","grade":"高三","region":"海淀"}
  ]
}"""
            val raw = callAiJson(
                systemPrompt = "你是精准的试卷检索规划器，只输出合法 JSON。",
                userPrompt = prompt,
                maxTokens = 800,
            )
            val obj = JSONObject(OpenAiVisionProvider.stripCodeFence(raw))
            val arr = obj.optJSONArray("queries")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val q = arr.optJSONObject(i) ?: continue
                    val kw = q.optString("keyword", "").trim().takeIf { it.isNotBlank() && it != "null" }
                    val subj = q.optString("subject", subject).trim().takeIf { it.isNotBlank() && it != "null" }
                    val grade = q.optString("grade", "").trim().takeIf { it.isNotBlank() && it != "null" }
                    val region = q.optString("region", "").trim().takeIf { it.isNotBlank() && it != "null" }
                    val label = q.optString("label", "").trim().ifBlank {
                        listOfNotNull(region, grade, subj, kw).joinToString(" ").ifBlank { "智能检索" }
                    }
                    out.add(
                        AiPlannedQuery(
                            label = label,
                            options = SearchOptions(
                                keyword = kw,
                                subject = if (kw != null && subj == null) null else subj,
                                grade = grade,
                                region = region,
                                page = 1,
                            ),
                        ),
                    )
                }
            }
        } catch (e: Throwable) {
            AppLogger.warn("AI_FIND_PLAN", mapOf("error" to (e.message ?: e.toString())))
        }

        // Always append deterministic broad Beijing fallback queries if not already covered
        val hasPureFilterFallback = out.any { it.options.keyword.isNullOrBlank() }
        if (!hasPureFilterFallback) {
            out.add(
                AiPlannedQuery(
                    label = "海淀高三$subject 真题/模拟",
                    options = SearchOptions(subject = subject, grade = "高三", region = "海淀", page = 1),
                ),
            )
            out.add(
                AiPlannedQuery(
                    label = "北京高三$subject 全部最新试卷",
                    options = SearchOptions(subject = subject, grade = "高三", page = 1),
                ),
            )
        }
        return out.distinctBy {
            "${it.options.keyword.orEmpty()}|${it.options.subject.orEmpty()}|${it.options.grade.orEmpty()}|${it.options.region.orEmpty()}"
        }.take(5)
    }

    private suspend fun selectBestCandidatesWithAi(
        subject: String,
        goalDescription: String,
        sceneMode: StudySceneMode,
        candidates: List<PaperListItem>,
        maxPick: Int,
    ): Pair<List<String>, String> {
        if (candidates.size <= maxPick) {
            return candidates.map { it.id } to "已精准匹配 ${candidates.size} 份北京真题"
        }
        return try {
            val listArr = JSONArray().apply {
                for (c in candidates) {
                    put(
                        JSONObject().apply {
                            put("id", c.id)
                            put("title", c.storeName)
                            if (c.storeSubject.isNotBlank()) put("subject", c.storeSubject)
                            if (c.storeGrade.isNotBlank()) put("grade", c.storeGrade)
                            if (c.district.isNotBlank()) put("region", c.district)
                        },
                    )
                }
            }
            val sceneHint = if (sceneMode == StudySceneMode.COMMUTE) {
                "当前为【通勤免草稿模式】，优先选专项汇编、选择题/语法填空/阅读理解比例高的试卷。"
            } else {
                "当前为【桌面纸笔模式】，优先选北京高考真题、海淀/西城/东城/朝阳高三一模二模等高质量完整卷。"
            }
            val prompt = """请从下面的菁师帮北京试卷候选中，为学生挑选最契合需求的 $maxPick 份试卷。
学生需求：学科=高中$subject，考点/目标="${goalDescription.ifBlank { "高三综合提分" }}"。
$sceneHint

选卷优先级：
1. 标题直接命中目标考点/专项汇编（如“化学平衡”“语法填空汇编”）> 北京高考真题/海淀西城高三一模二模 > 普通月考卷。
2. 优先 2026 / 2025 / 2024 最新年份。
3. 严禁选错学科或选成初中试卷（除非需求明确初中）。

只输出严格 JSON：
{"selected_ids":["id1"],"reason":"用1句话精炼说明为什么挑中这几套卷"}

候选试卷列表：
$listArr"""
            val raw = callAiJson(
                systemPrompt = "你是北京高考名师选卷助手，只输出合法 JSON。",
                userPrompt = prompt,
                maxTokens = 600,
            )
            val obj = JSONObject(OpenAiVisionProvider.stripCodeFence(raw))
            val validIds = candidates.map { it.id }.toSet()
            val arr = obj.optJSONArray("selected_ids")
            val picked = mutableListOf<String>()
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val id = arr.optString(i, "").trim()
                    if (id in validIds && id !in picked) picked.add(id)
                }
            }
            val reason = obj.optString("reason", "").trim()
            picked.take(maxPick) to reason
        } catch (e: Throwable) {
            AppLogger.warn("AI_FIND_PICK", mapOf("error" to (e.message ?: e.toString())))
            candidates.take(maxPick).map { it.id } to "已按北京名校真题优先级为你筛选最佳试卷"
        }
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
                    throw IOException("DeepSeek 选卷失败 HTTP ${res.code}: ${Redactor.redactText(errMsg)}")
                }
                val content = json?.optJSONArray("choices")
                    ?.optJSONObject(0)
                    ?.optJSONObject("message")
                    ?.optString("content", "")
                    .orEmpty()
                if (content.isBlank()) throw IOException("DeepSeek 选卷返回空内容")
                content
            }
        }
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}

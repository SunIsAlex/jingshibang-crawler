package com.jingshibang.crawler.vision

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.jingshibang.crawler.config.CrawlerConfig
import com.jingshibang.crawler.config.ThinkingParamMode
import com.jingshibang.crawler.model.ExtractedQuestion
import com.jingshibang.crawler.model.FigureLocation
import com.jingshibang.crawler.model.ImageKind
import com.jingshibang.crawler.model.JsonSchemas
import com.jingshibang.crawler.model.QuestionType
import com.jingshibang.crawler.util.Redactor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit

enum class VisionMode {
    TRANSCRIPTION,
    VERIFY,
    FORMULA,
}

data class VisionExtractOptions(
    val paperId: String,
    val page: Int,
    val promptVersion: String,
    val mode: VisionMode = VisionMode.TRANSCRIPTION,
    val firstResult: List<ExtractedQuestion>? = null,
    val textHint: String? = null,
    val mimeTypes: List<String>? = null,
)

interface VisionProvider {
    val model: String
    suspend fun extractQuestion(images: List<ByteArray>, options: VisionExtractOptions): List<ExtractedQuestion>
    suspend fun locateFigures(
        images: List<ByteArray>,
        paperId: String,
        questionNo: String,
        stemMarkdown: String,
        promptVersion: String,
    ): List<FigureLocation>
}

class OpenAiVisionProvider(
    private val config: CrawlerConfig,
    baseClient: OkHttpClient = OkHttpClient(),
) : VisionProvider {

    override val model: String = config.effectiveVisionModel
    private val endpoint: String = chatCompletionsUrl(config.effectiveVisionApiUrl)
    private val apiKey: String = config.effectiveVisionApiKey
    private val isDeepSeekProvider: Boolean = isDeepSeekModelOrEndpoint(model, config.effectiveVisionApiUrl)
    private val client: OkHttpClient = baseClient.newBuilder()
        .connectTimeout(30_000, TimeUnit.MILLISECONDS)
        .readTimeout(120_000, TimeUnit.MILLISECONDS)
        .writeTimeout(60_000, TimeUnit.MILLISECONDS)
        .callTimeout(130_000, TimeUnit.MILLISECONDS)
        .build()

    override suspend fun extractQuestion(
        images: List<ByteArray>,
        options: VisionExtractOptions,
    ): List<ExtractedQuestion> {
        config.assertVisionConfigured()
        require(images.size in 1..3) { "Each vision request must contain 1 to 3 images" }

        val basePrompt = when (options.mode) {
            VisionMode.VERIFY -> VisionPrompts.VERIFY_PROMPT
            VisionMode.FORMULA -> VisionPrompts.FORMULA_VERIFY_PROMPT
            VisionMode.TRANSCRIPTION -> VisionPrompts.TRANSCRIPTION_PROMPT
        }.replace("\"paper_id\": \"string\"", "\"paper_id\": \"${options.paperId}\"")
            .replace("\"page\": 1", "\"page\": ${options.page}")
        val firstJson = if (options.mode == VisionMode.VERIFY) {
            "\n首轮结果：${JsonSchemas.extractedQuestionsToJsonArray(options.firstResult.orEmpty())}"
        } else {
            ""
        }
        val hintText = if (!options.textHint.isNullOrBlank() && options.mode != VisionMode.FORMULA) {
            "\n\n${VisionPrompts.PDF_TEXT_HINT_PROMPT}\nPDF 文字层：\n<<<\n${options.textHint}\n>>>"
        } else {
            ""
        }

        val content = JSONArray().apply {
            put(
                JSONObject().apply {
                    put("type", "text")
                    put("text", "$basePrompt$firstJson$hintText\npaper_id=${options.paperId}; page=${options.page}; prompt_version=${options.promptVersion}")
                },
            )
            images.forEachIndexed { idx, bytes ->
                val mime = options.mimeTypes?.getOrNull(idx) ?: "image/png"
                val b64 = Base64.getEncoder().encodeToString(bytes)
                put(
                    JSONObject().apply {
                        put("type", "image_url")
                        put("image_url", JSONObject().put("url", "data:$mime;base64,$b64"))
                    },
                )
            }
        }

        val messageContent = complete(content, maxTokens = 8_192)
        val cleanedJson = stripCodeFence(messageContent)

        if (options.mode == VisionMode.FORMULA) {
            val fObj = JSONObject(cleanedJson)
            val uncertain = mutableListOf<String>()
            val uArr = fObj.optJSONArray("uncertain_regions")
            if (uArr != null) {
                for (i in 0 until uArr.length()) uncertain.add(uArr.getString(i))
            }
            return listOf(
                ExtractedQuestion(
                    number = "formula",
                    type = QuestionType.UNKNOWN,
                    stemMarkdown = fObj.optString("formula", "[UNCERTAIN: formula]").ifBlank { "[UNCERTAIN: formula]" },
                    options = emptyList(),
                    images = emptyList(),
                    confidence = fObj.optDouble("confidence", 0.0).coerceIn(0.0, 1.0),
                    uncertainRegions = uncertain,
                    continuesFromPreviousPage = false,
                    continuesOnNextPage = false,
                ),
            )
        }

        return JsonSchemas.parseVisionResult(
            rawJson = cleanedJson,
            expectedPaperId = options.paperId,
            expectedPage = options.page,
            allowCollapsedVerifyObject = options.mode == VisionMode.VERIFY,
        )
    }

    override suspend fun locateFigures(
        images: List<ByteArray>,
        paperId: String,
        questionNo: String,
        stemMarkdown: String,
        promptVersion: String,
    ): List<FigureLocation> {
        config.assertVisionConfigured()
        require(images.size in 1..3) { "Figure location requires 1 to 3 source-page images" }
        val prompt = VisionPrompts.buildFigureLocationPrompt(paperId, questionNo, stemMarkdown, promptVersion)
        val content = JSONArray().apply {
            put(JSONObject().put("type", "text").put("text", prompt))
            for (bytes in images) {
                val b64 = Base64.getEncoder().encodeToString(bytes)
                put(
                    JSONObject().apply {
                        put("type", "image_url")
                        put("image_url", JSONObject().put("url", "data:image/png;base64,$b64"))
                    },
                )
            }
        }

        val messageContent = complete(content, maxTokens = 2_048)
        val obj = JSONObject(stripCodeFence(messageContent))
        val allowedRoot = setOf("figures")
        obj.keys().forEach { k ->
            if (k !in allowedRoot) throw IllegalArgumentException("Unexpected key '$k' in figure location response")
        }
        val arr = obj.getJSONArray("figures")
        if (arr.length() > 4) throw IllegalArgumentException("Too many located figures (${arr.length()} > 4)")
        val allowedItem = setOf("image_index", "bbox_1000", "confidence", "kind")
        val results = ArrayList<FigureLocation>(arr.length())
        for (i in 0 until arr.length()) {
            val item = arr.getJSONObject(i)
            item.keys().forEach { k ->
                if (k !in allowedItem) throw IllegalArgumentException("Unexpected key '$k' in figure item")
            }
            val imgIdx = item.getInt("image_index")
            if (imgIdx !in 0..2) throw IllegalArgumentException("Invalid image_index $imgIdx")
            val boxArr = item.getJSONArray("bbox_1000")
            if (boxArr.length() != 4) throw IllegalArgumentException("bbox_1000 must have 4 entries")
            val x1 = boxArr.getInt(0)
            val y1 = boxArr.getInt(1)
            val x2 = boxArr.getInt(2)
            val y2 = boxArr.getInt(3)
            if (listOf(x1, y1, x2, y2).any { it < 0 || it > 1_000 } || x2 <= x1 || y2 <= y1) {
                throw IllegalArgumentException("Figure locator returned an invalid normalized bounding box")
            }
            val conf = item.getDouble("confidence")
            if (conf < 0.0 || conf > 1.0 || conf.isNaN()) {
                throw IllegalArgumentException("Invalid confidence $conf")
            }
            val kind = ImageKind.fromWire(item.getString("kind"))
            results.add(
                FigureLocation(
                    imageIndex = imgIdx,
                    bbox1000 = listOf(x1, y1, x2, y2),
                    confidence = conf,
                    kind = kind,
                ),
            )
        }
        return results
    }

    suspend fun probeConnection(): Pair<Long, List<ExtractedQuestion>> {
        config.assertVisionConfigured()
        val bmp = Bitmap.createBitmap(560, 120, Bitmap.Config.ARGB_8888)
        val pngBytes = try {
            val canvas = Canvas(bmp)
            canvas.drawColor(Color.WHITE)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                textSize = 36f
            }
            canvas.drawText("1. 计算 1+1=____。", 24f, 72f, paint)
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            out.toByteArray()
        } finally {
            bmp.recycle()
        }
        val started = System.currentTimeMillis()
        val questions = extractQuestion(
            images = listOf(pngBytes),
            options = VisionExtractOptions(
                paperId = "vision-provider-probe",
                page = 1,
                promptVersion = config.visionPromptVersion,
            ),
        )
        return (System.currentTimeMillis() - started) to questions
    }

    private suspend fun complete(content: JSONArray, maxTokens: Int): String {
        config.assertVisionConfigured()
        val payload = JSONObject().apply {
            put("model", model)
            put(
                "messages",
                JSONArray().put(
                    JSONObject().apply {
                        put("role", "user")
                        put("content", content)
                    },
                ),
            )
            put("stream", false)
            put("max_tokens", maxTokens)
            put("temperature", 0.1)
            put("response_format", JSONObject().put("type", "json_object"))
            val deepSeekDisableThinking = isDeepSeekProvider &&
                config.visionDisableThinking &&
                config.visionThinkingParamMode != ThinkingParamMode.NEVER
            if (isDeepSeekProvider) {
                if (deepSeekDisableThinking) {
                    put("thinking", JSONObject().put("type", "disabled"))
                }
            } else {
                val enableThinking = resolveThinkingParameter(
                    model = model,
                    disableThinking = config.visionDisableThinking,
                    mode = config.visionThinkingParamMode,
                )
                if (enableThinking != null) {
                    put("enable_thinking", enableThinking)
                }
            }
        }

        val req = Request.Builder()
            .url(endpoint)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .header("Authorization", "Bearer $apiKey")
            .header("Content-Type", "application/json")
            .build()

        val enforceNoReasoning = config.visionDisableThinking && config.visionThinkingParamMode != ThinkingParamMode.NEVER
        return withContext(Dispatchers.IO) {
            client.newCall(req).execute().use { res ->
                val rawBody = res.body?.string().orEmpty()
                val json = try {
                    JSONObject(rawBody)
                } catch (_: Exception) {
                    if (!res.isSuccessful) {
                        throw IOException("Vision API ${res.code}: ${Redactor.redactText(rawBody.take(300))}")
                    }
                    throw IOException("Vision API returned invalid JSON")
                }
                if (!res.isSuccessful) {
                    val errMsg = json.optJSONObject("error")?.optString("message", "request failed") ?: "request failed"
                    throw IOException("Vision API ${res.code}: ${Redactor.redactText(errMsg)}")
                }
                val choices = json.optJSONArray("choices")
                val message = choices?.optJSONObject(0)?.optJSONObject("message")
                    ?: throw IOException("Vision API returned no choices/message")
                val msgContent = message.optString("content", "")
                if (msgContent.isBlank()) {
                    throw IOException("Vision API returned empty content")
                }
                val reasoning = if (message.isNull("reasoning_content")) "" else message.optString("reasoning_content", "")
                if (enforceNoReasoning && (reasoning.isNotBlank() || THINK_TAG_REGEX.containsMatchIn(msgContent))) {
                    throw IOException("Vision provider returned reasoning content; strict transcription rejected it")
                }
                if (THINK_TAG_REGEX.containsMatchIn(msgContent)) {
                    msgContent.replace(THINK_TAG_REGEX, "").trim()
                } else {
                    msgContent
                }
            }
        }
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val CODE_FENCE_START = Regex("""^```(?:json)?\s*""", RegexOption.IGNORE_CASE)
        private val CODE_FENCE_END = Regex("""\s*```$""")
        private val THINK_TAG_REGEX = Regex("""<think>[\s\S]*?</think>""", RegexOption.IGNORE_CASE)
        private val THINKING_MODEL_REGEX = Regex("""-Thinking(?:-|$)""", RegexOption.IGNORE_CASE)
        private val QWEN_REGEX = Regex("""Qwen""", RegexOption.IGNORE_CASE)
        private val INSTRUCT_REGEX = Regex("""-Instruct(?:-|$)""", RegexOption.IGNORE_CASE)

        fun isDeepSeekModelOrEndpoint(model: String, apiUrl: String): Boolean {
            return model.contains("deepseek", ignoreCase = true) ||
                apiUrl.contains("deepseek.com", ignoreCase = true)
        }

        fun chatCompletionsUrl(apiUrl: String): String {
            val trimmed = apiUrl.trim().trimEnd('/')
            return when {
                trimmed.endsWith("/chat/completions") -> trimmed
                trimmed.endsWith("/responses") -> trimmed.removeSuffix("/responses") + "/chat/completions"
                else -> "$trimmed/chat/completions"
            }
        }

        fun stripCodeFence(content: String): String {
            return content.trim()
                .replaceFirst(CODE_FENCE_START, "")
                .replaceFirst(CODE_FENCE_END, "")
                .trim()
        }

        fun resolveThinkingParameter(
            model: String,
            disableThinking: Boolean,
            mode: ThinkingParamMode,
        ): Boolean? {
            if (!disableThinking || mode == ThinkingParamMode.NEVER) return null
            if (THINKING_MODEL_REGEX.containsMatchIn(model)) {
                throw IllegalArgumentException("Thinking-only model $model is not allowed for strict transcription; choose an Instruct model")
            }
            if (mode == ThinkingParamMode.ALWAYS) return false
            if (QWEN_REGEX.containsMatchIn(model) && !INSTRUCT_REGEX.containsMatchIn(model)) return false
            return null
        }
    }
}

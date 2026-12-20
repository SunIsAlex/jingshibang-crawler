package com.jingshibang.crawler.config

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

enum class PdfTextMode(val wire: String, val label: String) {
    AUTO("auto", "自动（纯文字题直出，免 AI）"),
    HINT("hint", "全部走视觉，附文字层参考"),
    OFF("off", "忽略 PDF 文字层"),
    ;

    companion object {
        fun fromWire(value: String?): PdfTextMode =
            entries.firstOrNull { it.wire == value } ?: AUTO
    }
}

enum class ThinkingParamMode(val wire: String, val label: String) {
    AUTO("auto", "自动（DeepSeek 传 thinking=disabled；非 Instruct Qwen 传 enable_thinking=false）"),
    ALWAYS("always", "总是传递禁用思考参数"),
    NEVER("never", "从不传递禁用思考参数"),
    ;

    companion object {
        fun fromWire(value: String?): ThinkingParamMode =
            entries.firstOrNull { it.wire == value } ?: AUTO
    }
}

enum class StudySceneMode(val wire: String, val label: String, val shortLabel: String) {
    COMMUTE("commute", "通勤 / 无草稿纸模式", "通勤免草稿"),
    DESK("desk", "桌面 / 纸笔演练模式", "桌面纸笔"),
    ;

    companion object {
        fun fromWire(value: String?): StudySceneMode =
            entries.firstOrNull { it.wire == value } ?: COMMUTE
    }
}

data class CrawlerConfig(
    val visionUseDeepSeek: Boolean = true,
    val apiUrl: String = "https://api.deepseek.com/v1",
    val apiKey: String = "",
    val visionModel: String = "deepseek-flash",
    val visionPromptVersion: String = "v1",
    val visionDisableThinking: Boolean = true,
    val visionThinkingParamMode: ThinkingParamMode = ThinkingParamMode.AUTO,
    // DeepSeek text reasoning / tagging / mistake diagnosis / tutoring engine
    val aiApiUrl: String = "https://api.deepseek.com/v1",
    val aiApiKey: String = "",
    val aiModel: String = "deepseek-flash",
    val studySceneMode: StudySceneMode = StudySceneMode.COMMUTE,
    val activeSubject: String = "英语",
    val maxVisionRequestsPerRun: Int = 100,
    val maxVisionImagesPerRun: Int = 200,
    val pdfTextMode: PdfTextMode = PdfTextMode.AUTO,
    val pdfRenderScale: Float = 2.5f,
    val httpTimeoutMs: Long = 60_000L,
    val pdfMaxBytes: Long = 100L * 1024 * 1024,
    val requestDelayMinMs: Long = 800L,
    val requestDelayMaxMs: Long = 1500L,
    val requestRetries: Int = 2,
    val maxDownloadsPerDay: Int = 0, // Always 0: zero download quota consumption
) {
    val effectiveVisionApiUrl: String
        get() = (if (visionUseDeepSeek) aiApiUrl else apiUrl).trim()

    val effectiveVisionApiKey: String
        get() = (if (visionUseDeepSeek) aiApiKey else apiKey).trim()

    val effectiveVisionModel: String
        get() = visionModel.trim().ifBlank { "deepseek-flash" }

    val isVisionConfigured: Boolean
        get() = effectiveVisionApiKey.isNotBlank() &&
            effectiveVisionApiUrl.isNotBlank() &&
            effectiveVisionApiUrl.trimEnd('/') != "https://api.example.com/v1"

    val isAiConfigured: Boolean
        get() = aiApiKey.isNotBlank() && aiApiUrl.isNotBlank()

    fun assertVisionConfigured() {
        if (!isVisionConfigured) {
            val hint = if (visionUseDeepSeek) {
                "DeepSeek 视觉 API 尚未配置，请先在「我的 → 账号与 AI」填写 DEEPSEEK_API_KEY"
            } else {
                "视觉 API 尚未配置，请先在「我的 → 账号与 AI」填写视觉 API_URL 与 API_KEY"
            }
            throw IllegalStateException(hint)
        }
    }

    fun assertAiConfigured() {
        if (!isAiConfigured) {
            throw IllegalStateException("DeepSeek API 尚未配置，请先在「我的 → DeepSeek 引擎」填写 API_KEY")
        }
    }
}

class AppDirs(val root: File) {
    val authDir: File = File(root, "auth")
    val authStateFile: File = File(authDir, "auth-state.json")
    val pendingQrFile: File = File(authDir, "pending-qr.json")
    val dataDir: File = File(root, "data")
    val databaseFile: File = File(dataDir, "jingshibang.db")
    val pdfDir: File = File(dataDir, "pdfs")
    val rawPagesDir: File = File(dataDir, "raw-pages")
    val questionCropsDir: File = File(dataDir, "question-crops")
    val formulaCropsDir: File = File(dataDir, "formula-crops")
    val assetsDir: File = File(dataDir, "assets")
    val attemptPhotosDir: File = File(dataDir, "attempt-photos")
    val outputDir: File = File(root, "output")

    fun ensureAll() {
        listOf(
            authDir,
            dataDir,
            pdfDir,
            rawPagesDir,
            questionCropsDir,
            formulaCropsDir,
            assetsDir,
            attemptPhotosDir,
            outputDir,
        ).forEach { if (!it.exists()) it.mkdirs() }
    }
}

class AppSettingsStore(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("jingshibang_settings", Context.MODE_PRIVATE)

    private val _config = MutableStateFlow(load())
    val config: StateFlow<CrawlerConfig> = _config.asStateFlow()

    val current: CrawlerConfig
        get() = _config.value

    private fun load(): CrawlerConfig {
        val delayMin = prefs.getLong("request_delay_min_ms", 800L).coerceAtLeast(0L)
        val delayMax = prefs.getLong("request_delay_max_ms", 1500L).coerceAtLeast(delayMin)
        val rawApiUrl = prefs.getString("api_url", "https://api.deepseek.com/v1").orEmpty()
        val rawApiKey = prefs.getString("api_key", "").orEmpty()
        val rawVisionModel = prefs.getString("vision_model", "deepseek-flash").orEmpty()
        val hasExplicitSwitch = prefs.contains("vision_use_deepseek")
        val visionUseDeepSeek = if (hasExplicitSwitch) {
            prefs.getBoolean("vision_use_deepseek", true)
        } else {
            rawApiKey.isBlank() || rawApiUrl.trimEnd('/') == "https://api.example.com/v1"
        }
        val migratedApiUrl = when {
            rawApiUrl.isBlank() || rawApiUrl.trimEnd('/') == "https://api.example.com/v1" -> "https://api.deepseek.com/v1"
            else -> rawApiUrl
        }
        val migratedVisionModel = when {
            rawVisionModel.isBlank() -> "deepseek-flash"
            !hasExplicitSwitch && visionUseDeepSeek && rawVisionModel == "Qwen/Qwen3-VL-32B-Instruct" -> "deepseek-flash"
            else -> rawVisionModel
        }
        return CrawlerConfig(
            visionUseDeepSeek = visionUseDeepSeek,
            apiUrl = migratedApiUrl,
            apiKey = rawApiKey,
            visionModel = migratedVisionModel,
            visionPromptVersion = prefs.getString("vision_prompt_version", "v1").orEmpty().ifBlank { "v1" },
            visionDisableThinking = prefs.getBoolean("vision_disable_thinking", true),
            visionThinkingParamMode = ThinkingParamMode.fromWire(prefs.getString("vision_thinking_param_mode", "auto")),
            aiApiUrl = prefs.getString("ai_api_url", "https://api.deepseek.com/v1").orEmpty().ifBlank { "https://api.deepseek.com/v1" },
            aiApiKey = prefs.getString("ai_api_key", "").orEmpty(),
            aiModel = prefs.getString("ai_model", "deepseek-flash").orEmpty().ifBlank { "deepseek-flash" },
            studySceneMode = StudySceneMode.fromWire(prefs.getString("study_scene_mode", "commute")),
            activeSubject = prefs.getString("active_subject", "英语").orEmpty().ifBlank { "英语" },
            maxVisionRequestsPerRun = prefs.getInt("max_vision_requests", 100).coerceAtLeast(0),
            maxVisionImagesPerRun = prefs.getInt("max_vision_images", 200).coerceAtLeast(0),
            pdfTextMode = PdfTextMode.fromWire(prefs.getString("pdf_text_mode", "auto")),
            pdfRenderScale = prefs.getFloat("pdf_render_scale", 2.5f).coerceIn(1.0f, 4.0f),
            httpTimeoutMs = prefs.getLong("http_timeout_ms", 60_000L).coerceAtLeast(1_000L),
            pdfMaxBytes = prefs.getLong("pdf_max_bytes", 100L * 1024 * 1024).coerceAtLeast(1_024L),
            requestDelayMinMs = delayMin,
            requestDelayMaxMs = delayMax,
            requestRetries = prefs.getInt("request_retries", 2).coerceIn(0, 5),
            maxDownloadsPerDay = 0,
        )
    }

    fun update(transform: (CrawlerConfig) -> CrawlerConfig) {
        val raw = transform(_config.value)
        val sanitizedMin = raw.requestDelayMinMs.coerceAtLeast(0L)
        val sanitizedMax = raw.requestDelayMaxMs.coerceAtLeast(sanitizedMin)
        val next = raw.copy(
            pdfRenderScale = raw.pdfRenderScale.coerceIn(1.0f, 4.0f),
            httpTimeoutMs = raw.httpTimeoutMs.coerceAtLeast(1_000L),
            pdfMaxBytes = raw.pdfMaxBytes.coerceAtLeast(1_024L),
            requestDelayMinMs = sanitizedMin,
            requestDelayMaxMs = sanitizedMax,
            requestRetries = raw.requestRetries.coerceIn(0, 5),
            maxVisionRequestsPerRun = raw.maxVisionRequestsPerRun.coerceAtLeast(0),
            maxVisionImagesPerRun = raw.maxVisionImagesPerRun.coerceAtLeast(0),
            maxDownloadsPerDay = 0,
        )
        prefs.edit()
            .putBoolean("vision_use_deepseek", next.visionUseDeepSeek)
            .putString("api_url", next.apiUrl.trim())
            .putString("api_key", next.apiKey.trim())
            .putString("vision_model", next.visionModel.trim())
            .putString("vision_prompt_version", next.visionPromptVersion.trim())
            .putBoolean("vision_disable_thinking", next.visionDisableThinking)
            .putString("vision_thinking_param_mode", next.visionThinkingParamMode.wire)
            .putString("ai_api_url", next.aiApiUrl.trim())
            .putString("ai_api_key", next.aiApiKey.trim())
            .putString("ai_model", next.aiModel.trim())
            .putString("study_scene_mode", next.studySceneMode.wire)
            .putString("active_subject", next.activeSubject)
            .putInt("max_vision_requests", next.maxVisionRequestsPerRun)
            .putInt("max_vision_images", next.maxVisionImagesPerRun)
            .putString("pdf_text_mode", next.pdfTextMode.wire)
            .putFloat("pdf_render_scale", next.pdfRenderScale)
            .putLong("http_timeout_ms", next.httpTimeoutMs)
            .putLong("pdf_max_bytes", next.pdfMaxBytes)
            .putLong("request_delay_min_ms", next.requestDelayMinMs)
            .putLong("request_delay_max_ms", next.requestDelayMaxMs)
            .putInt("request_retries", next.requestRetries)
            .apply()
        _config.value = next
    }
}

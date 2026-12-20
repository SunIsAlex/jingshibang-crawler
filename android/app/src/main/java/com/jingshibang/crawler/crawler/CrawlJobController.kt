package com.jingshibang.crawler.crawler

import android.content.Context
import com.jingshibang.crawler.config.AppDirs
import com.jingshibang.crawler.config.AppSettingsStore
import com.jingshibang.crawler.data.Repository
import com.jingshibang.crawler.model.CrawlSummary
import com.jingshibang.crawler.model.NetworkStats
import com.jingshibang.crawler.model.VisionUsage
import com.jingshibang.crawler.util.AppLogger
import com.jingshibang.crawler.vision.FigureAssetRefiner
import com.jingshibang.crawler.vision.OpenAiVisionProvider
import com.jingshibang.crawler.vision.VisionBudgetGuard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class CrawlJobState(
    val running: Boolean = false,
    val title: String = "",
    val progress: CrawlProgress = CrawlProgress(stage = "空闲"),
    val lastStatus: String? = null,
    val lastMessage: String? = null,
)

class CrawlJobController(
    private val context: Context,
    private val engine: CrawlerEngine,
    private val repository: Repository,
    private val dirs: AppDirs,
    private val settingsStore: AppSettingsStore,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeJob: Job? = null

    private val _state = MutableStateFlow(CrawlJobState())
    val state: StateFlow<CrawlJobState> = _state.asStateFlow()

    fun startFetchPdfs(target: CrawlTarget, label: String, onFinished: () -> Unit = {}) {
        launchTask(title = "获取原卷 PDF · $label", onFinished = onFinished) { config ->
            engine.fetchOriginalPdfs(target, config) { progress ->
                updateProgress("获取原卷 PDF · $label", progress)
            }
        }
    }

    fun startCrawl(target: CrawlTarget, label: String, refresh: Boolean = false, onFinished: () -> Unit = {}) {
        launchTask(title = "采集与识别 · $label", onFinished = onFinished) { config ->
            engine.crawlPapers(target, config, refresh) { progress ->
                updateProgress("采集与识别 · $label", progress)
            }
        }
    }

    fun startRefineAssets(remoteId: String, title: String, onFinished: () -> Unit = {}) {
        launchTask(title = "精裁题图 · $title", onFinished = onFinished) { config ->
            val budget = VisionBudgetGuard(config.maxVisionRequestsPerRun, config.maxVisionImagesPerRun)
            val provider = OpenAiVisionProvider(config)
            val refiner = FigureAssetRefiner(
                store = repository,
                provider = provider,
                dirs = dirs,
                budget = budget,
                promptVersionBase = config.visionPromptVersion,
            )
            updateProgress(
                "精裁题图 · $title",
                CrawlProgress(stage = "正在定位并精裁题图...", currentPaperTitle = title),
            )
            val res = refiner.refinePaper(remoteId)
            CrawlOutcome(
                status = "SUCCESS",
                summary = CrawlSummary(),
                network = NetworkStats(),
                vision = budget.usage,
                message = "共 ${res.questions} 道含图题：精裁 ${res.refined}，保留原图 ${res.preserved}，AI 请求 ${res.visionRequests}",
            )
        }
    }

    fun cancelActiveJob() {
        activeJob?.cancel()
    }

    private fun launchTask(
        title: String,
        onFinished: () -> Unit,
        block: suspend (com.jingshibang.crawler.config.CrawlerConfig) -> CrawlOutcome,
    ) {
        if (activeJob?.isActive == true) {
            AppLogger.warn("TASK", mapOf("rejected" to "another job is already running"))
            return
        }
        val config = settingsStore.current
        _state.value = CrawlJobState(
            running = true,
            title = title,
            progress = CrawlProgress(stage = "准备开始..."),
        )
        CrawlForegroundService.startOrUpdate(context, title, "准备开始...")

        activeJob = scope.launch {
            try {
                val outcome = block(config)
                _state.value = _state.value.copy(
                    running = false,
                    lastStatus = outcome.status,
                    lastMessage = outcome.message,
                )
            } catch (_: CancellationException) {
                _state.value = _state.value.copy(
                    running = false,
                    lastStatus = "STOPPED",
                    lastMessage = "任务已手动取消，断点进度已保存",
                )
            } catch (e: Throwable) {
                val msg = e.message ?: e.toString()
                AppLogger.error("TASK_FAILED", mapOf("title" to title, "error" to msg))
                _state.value = _state.value.copy(
                    running = false,
                    lastStatus = "FAILED",
                    lastMessage = msg,
                )
            } finally {
                CrawlForegroundService.stop(context)
                onFinished()
            }
        }
    }

    private fun updateProgress(title: String, progress: CrawlProgress) {
        _state.value = _state.value.copy(progress = progress)
        val detail = buildString {
            append(progress.stage)
            if (progress.currentPaperTitle.isNotBlank()) {
                append(" · ")
                append(progress.currentPaperTitle)
            }
            if (progress.totalPages > 0) {
                append(" (第 ${progress.currentPage}/${progress.totalPages} 页)")
            }
        }
        CrawlForegroundService.startOrUpdate(context, title, detail)
    }
}

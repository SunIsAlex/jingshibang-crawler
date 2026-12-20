package com.jingshibang.crawler.ui

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.jingshibang.crawler.AppContainer
import com.jingshibang.crawler.ai.AiPaperFinder
import com.jingshibang.crawler.ai.DeepSeekClient
import com.jingshibang.crawler.auth.AuthStateStatus
import com.jingshibang.crawler.config.CrawlerConfig
import com.jingshibang.crawler.config.PdfTextMode
import com.jingshibang.crawler.config.StudySceneMode
import com.jingshibang.crawler.config.ThinkingParamMode
import com.jingshibang.crawler.crawler.CrawlJobState
import com.jingshibang.crawler.crawler.CrawlTarget
import com.jingshibang.crawler.crawler.CrawlerEngine
import com.jingshibang.crawler.data.PaperRecordInput
import com.jingshibang.crawler.exporter.ShareHelper
import com.jingshibang.crawler.model.AnswerSource
import com.jingshibang.crawler.model.CrawlCheckpoint
import com.jingshibang.crawler.model.CrawlRunRecord
import com.jingshibang.crawler.model.ExtractedOption
import com.jingshibang.crawler.model.ExtractedQuestion
import com.jingshibang.crawler.model.MistakeDiagnosis
import com.jingshibang.crawler.model.MistakeRecord
import com.jingshibang.crawler.model.PaperListItem
import com.jingshibang.crawler.model.PaperSummaryRow
import com.jingshibang.crawler.model.PracticeAttemptInput
import com.jingshibang.crawler.model.PracticeSessionFilter
import com.jingshibang.crawler.model.QuestionWithDetails
import com.jingshibang.crawler.model.ReviewQuestionItem
import com.jingshibang.crawler.model.ScratchpadLevel
import com.jingshibang.crawler.model.SearchOptions
import com.jingshibang.crawler.model.StudyQuestion
import com.jingshibang.crawler.model.SubQuestionType
import com.jingshibang.crawler.model.SubjectAnalytics
import com.jingshibang.crawler.model.TargetedPrescription
import com.jingshibang.crawler.network.JingshibangClient
import com.jingshibang.crawler.network.JingshibangHttp
import com.jingshibang.crawler.network.RequestSafetyGuard
import com.jingshibang.crawler.network.RequestScheduler
import com.jingshibang.crawler.network.StopCrawlError
import com.jingshibang.crawler.pdf.AndroidPdfDocument
import com.jingshibang.crawler.study.AnswerGrader
import com.jingshibang.crawler.study.BeijingSyllabus
import com.jingshibang.crawler.ui.screens.ActivePracticeState
import com.jingshibang.crawler.util.AppLogger
import com.jingshibang.crawler.util.LogEntry
import com.jingshibang.crawler.util.TextNormalizer
import com.jingshibang.crawler.util.atomicWriteBytes
import com.jingshibang.crawler.util.sha256Hex
import com.jingshibang.crawler.vision.OpenAiVisionProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class DiscoverUiState(
    val keyword: String = "",
    val directPaperId: String = "",
    val subject: String = "",
    val grade: String = "",
    val year: String = "",
    val region: String = "",
    val page: Int = 1,
    val showFilters: Boolean = false,
    val isLoading: Boolean = false,
    val error: String? = null,
    val results: List<PaperListItem> = emptyList(),
    val selectedIds: Set<String> = emptySet(),
    val checkpoint: CrawlCheckpoint? = null,
    val dryRunText: String? = null,
    val aiFindRunning: Boolean = false,
    val aiFindStatusText: String? = null,
    val aiFindRecommendation: String? = null,
    val aiRecommendedIds: Set<String> = emptySet(),
)

data class LibraryUiState(
    val papers: List<PaperSummaryRow> = emptyList(),
    val selectedPaper: PaperSummaryRow? = null,
    val paperQuestions: List<QuestionWithDetails> = emptyList(),
    val topicKeyword: String = "",
    val topicQuestions: List<QuestionWithDetails> = emptyList(),
    val aiCleaningPaperId: String? = null,
    val aiCleanStageText: String? = null,
)

data class AuthUiState(
    val status: AuthStateStatus = AuthStateStatus(exists = false, valid = false, expired = false),
    val qrPngBytes: ByteArray? = null,
    val qrFlag: String? = null,
    val qrLoading: Boolean = false,
    val qrPolling: Boolean = false,
    val qrStatusText: String = "",
    val deepSeekProbeLoading: Boolean = false,
    val deepSeekProbeText: String = "",
    val visionProbeLoading: Boolean = false,
    val visionProbeText: String = "",
)

data class StudyUiState(
    val analytics: SubjectAnalytics = SubjectAnalytics(
        subject = "英语",
        totalQuestions = 0,
        commuteFriendlyCount = 0,
        attemptedCount = 0,
        totalAttempts = 0,
        correctAttempts = 0,
        dueReviewCount = 0,
        activePrescriptions = emptyList(),
        masteryRows = emptyList(),
        errorBreakdown = emptyMap(),
        difficultyAccuracy = emptyMap(),
        subTypeAccuracy = emptyMap(),
    ),
    val mistakes: List<MistakeRecord> = emptyList(),
    val mistakeCommuteOnly: Boolean = false,
    val isAiTagging: Boolean = false,
    val isClusterAnalyzing: Boolean = false,
    val autoSupplyStatus: String? = null,
    val trainingPaperScopeBySubject: Map<String, Set<String>> = emptyMap(),
)

data class StorageSummary(
    val pdfCount: Int = 0,
    val totalBytes: Long = 0L,
)

class MainViewModel(
    private val container: AppContainer,
) : ViewModel() {

    private val _discover = MutableStateFlow(DiscoverUiState())
    val discover: StateFlow<DiscoverUiState> = _discover.asStateFlow()

    private val _library = MutableStateFlow(LibraryUiState())
    val library: StateFlow<LibraryUiState> = _library.asStateFlow()

    private val _study = MutableStateFlow(StudyUiState())
    val study: StateFlow<StudyUiState> = _study.asStateFlow()

    private val _activePractice = MutableStateFlow<ActivePracticeState?>(null)
    val activePractice: StateFlow<ActivePracticeState?> = _activePractice.asStateFlow()

    private val _reviews = MutableStateFlow<List<ReviewQuestionItem>>(emptyList())
    val reviews: StateFlow<List<ReviewQuestionItem>> = _reviews.asStateFlow()

    private val _runs = MutableStateFlow<List<CrawlRunRecord>>(emptyList())
    val runs: StateFlow<List<CrawlRunRecord>> = _runs.asStateFlow()

    private val _authUi = MutableStateFlow(AuthUiState())
    val authUi: StateFlow<AuthUiState> = _authUi.asStateFlow()

    private val _storage = MutableStateFlow(StorageSummary())
    val storage: StateFlow<StorageSummary> = _storage.asStateFlow()

    private val _uiMessages = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val uiMessages: SharedFlow<String> = _uiMessages.asSharedFlow()

    val jobState: StateFlow<CrawlJobState> = container.jobController.state
    val logs: StateFlow<List<LogEntry>> = AppLogger.logs
    val config: StateFlow<CrawlerConfig> = container.settingsStore.config

    private var qrPollJob: Job? = null
    private var searchJob: Job? = null

    init {
        refreshAllLocalData()
        refreshAuthStatus()
    }

    fun emitMessage(msg: String) {
        _uiMessages.tryEmit(msg)
    }

    fun refreshAllLocalData() {
        viewModelScope.launch(Dispatchers.IO) {
            val papers = container.repository.listAllPapers()
            val reviews = container.repository.listPendingReviews()
            val runs = container.repository.listCrawlRuns()
            val cp = container.repository.loadCheckpoint("crawl")
            val selectedId = _library.value.selectedPaper?.remoteId
            val refreshedPaper = selectedId?.let { container.repository.getPaperByRemoteId(it) }
            val refreshedQuestions = if (refreshedPaper != null) {
                container.repository.listPaperQuestions(refreshedPaper.remoteId)
            } else {
                emptyList()
            }
            val storageStats = computeStorageSummary()
            val activeSubject = container.settingsStore.current.activeSubject
            val analytics = container.studyRepository.buildSubjectAnalytics(activeSubject)
            val mistakes = container.studyRepository.listMistakes(
                subject = activeSubject,
                commuteOnly = _study.value.mistakeCommuteOnly,
            )

            _library.update { state ->
                state.copy(
                    papers = papers,
                    selectedPaper = refreshedPaper,
                    paperQuestions = refreshedQuestions,
                )
            }
            val validPaperIds = papers.map { it.remoteId }.toSet()
            _study.update { state ->
                val prunedScope = state.trainingPaperScopeBySubject
                    .mapValues { (_, ids) -> ids.intersect(validPaperIds) }
                    .filterValues { it.isNotEmpty() }
                state.copy(
                    analytics = analytics,
                    mistakes = mistakes,
                    trainingPaperScopeBySubject = prunedScope,
                )
            }
            _reviews.value = reviews
            _runs.value = runs
            _discover.update { it.copy(checkpoint = cp) }
            _storage.value = storageStats
        }
    }

    private fun computeStorageSummary(): StorageSummary {
        fun dirSize(file: File): Long {
            if (!file.exists()) return 0L
            if (file.isFile) return file.length()
            return file.listFiles()?.sumOf { dirSize(it) } ?: 0L
        }
        val pdfs = container.dirs.pdfDir.listFiles()?.count { it.isFile && it.name.endsWith(".pdf", true) } ?: 0
        val total = dirSize(container.dirs.dataDir) + dirSize(container.dirs.outputDir)
        return StorageSummary(pdfCount = pdfs, totalBytes = total)
    }

    // ---- Discover Actions ----

    fun updateKeyword(v: String) = _discover.update { it.copy(keyword = v) }
    fun updateDirectPaperId(v: String) = _discover.update { it.copy(directPaperId = v.filter { ch -> ch.isDigit() }) }
    fun updateSubject(v: String) = _discover.update { it.copy(subject = if (it.subject == v) "" else v) }
    fun updateGrade(v: String) = _discover.update { it.copy(grade = if (it.grade == v) "" else v) }
    fun updateYear(v: String) = _discover.update { it.copy(year = if (it.year == v) "" else v) }
    fun updateRegion(v: String) = _discover.update { it.copy(region = if (it.region == v) "" else v) }
    fun toggleFilters() = _discover.update { it.copy(showFilters = !it.showFilters) }

    fun clearFilters() {
        _discover.update { it.copy(subject = "", grade = "", year = "", region = "") }
    }

    fun toggleSelectPaper(id: String) {
        _discover.update { state ->
            val next = if (id in state.selectedIds) state.selectedIds - id else state.selectedIds + id
            state.copy(selectedIds = next)
        }
    }

    fun selectAllDiscovered() {
        _discover.update { state ->
            val allIds = state.results.map { it.id }.toSet()
            val next = if (state.selectedIds.size == allIds.size && allIds.isNotEmpty()) emptySet() else allIds
            state.copy(selectedIds = next)
        }
    }

    fun searchPapers(pageOverride: Int? = null) {
        searchJob?.cancel()
        val state = _discover.value
        val targetPage = (pageOverride ?: 1).coerceAtLeast(1)
        val hasFilters = state.subject.isNotBlank() || state.grade.isNotBlank() ||
            state.year.isNotBlank() || state.region.isNotBlank()
        val searchOpts = SearchOptions(
            keyword = state.keyword.trim().ifBlank { null },
            subject = state.subject.ifBlank { null },
            grade = state.grade.ifBlank { null },
            year = state.year.toIntOrNull(),
            region = state.region.ifBlank { null },
            page = targetPage,
        )
        _discover.update { it.copy(isLoading = true, error = null, page = targetPage) }
        searchJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val cfg = container.settingsStore.current
                val token = container.authManager.requireAuthToken()
                val guard = RequestSafetyGuard()
                val http = JingshibangHttp(
                    token = token,
                    guard = guard,
                    scheduler = RequestScheduler(0L, 0L, cfg.requestRetries),
                    timeoutMs = cfg.httpTimeoutMs,
                    maxPdfBytes = cfg.pdfMaxBytes,
                )
                val client = JingshibangClient(http, guard, container.dirs, cfg.pdfRenderScale, AndroidPdfDocument)
                val items = client.discover(searchOpts)
                _discover.update {
                    it.copy(
                        isLoading = false,
                        results = items,
                        selectedIds = emptySet(),
                        error = if (items.isEmpty()) {
                            if (hasFilters) "未找到符合条件的试卷（当前已启用筛选条件，可尝试清除筛选后重试）"
                            else "未找到符合条件的试卷"
                        } else {
                            null
                        },
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val msg = e.message ?: e.toString()
                AppLogger.warn("DISCOVER", mapOf("error" to msg))
                _discover.update {
                    it.copy(isLoading = false, error = "搜索失败：$msg")
                }
                emitMessage("搜索失败：$msg")
            }
        }
    }

    /**
     * Autonomous AI multi-query search inside DiscoverScreen:
     * Plans short topic queries + Beijing mock/gaokao fallbacks, runs them against Jingshibang,
     * and lets DeepSeek select & pre-check the best matching papers.
     */
    fun aiSmartDiscover() {
        searchJob?.cancel()
        val cfg = container.settingsStore.current
        if (!cfg.isAiConfigured) {
            emitMessage("请先在「我的 → 账号与 AI」填写 DEEPSEEK_API_KEY")
            return
        }
        val state = _discover.value
        val subject = state.subject.ifBlank { cfg.activeSubject }
        val goal = buildString {
            if (state.keyword.isNotBlank()) append(state.keyword.trim())
            if (state.region.isNotBlank()) {
                if (isNotEmpty()) append(" ")
                append(state.region)
            }
            if (state.grade.isNotBlank()) {
                if (isNotEmpty()) append(" ")
                append(state.grade)
            }
        }.ifBlank { "北京高三$subject 高频核心真题" }

        _discover.update {
            it.copy(
                aiFindRunning = true,
                aiFindStatusText = "DeepSeek 正在规划多轮检索词...",
                aiFindRecommendation = null,
                error = null,
            )
        }
        searchJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val token = container.authManager.requireAuthToken()
                val guard = RequestSafetyGuard()
                val http = JingshibangHttp(
                    token = token,
                    guard = guard,
                    scheduler = RequestScheduler(350L, 650L, cfg.requestRetries),
                    timeoutMs = cfg.httpTimeoutMs,
                    maxPdfBytes = cfg.pdfMaxBytes,
                )
                val client = JingshibangClient(http, guard, container.dirs, cfg.pdfRenderScale, AndroidPdfDocument)
                val existingIds = container.repository.listAllPapers()
                    .filter { it.questionCount > 0 }
                    .map { it.remoteId }
                    .toSet()

                val res = AiPaperFinder(cfg).findBestPapers(
                    subject = subject,
                    goalDescription = goal,
                    sceneMode = cfg.studySceneMode,
                    existingPaperIds = existingIds,
                    maxPick = 2,
                    searchExecutor = { opts -> client.discover(opts) },
                    onProgress = { msg ->
                        _discover.update { it.copy(aiFindStatusText = msg) }
                    },
                )
                val pickedIds = res.selectedPapers.map { it.id }.toSet()
                _discover.update {
                    it.copy(
                        aiFindRunning = false,
                        aiFindStatusText = null,
                        results = res.allCandidates,
                        selectedIds = pickedIds,
                        aiRecommendedIds = pickedIds,
                        aiFindRecommendation = "${res.reason}（已自动尝试：${res.executedQueries.joinToString(" → ")}）",
                        error = if (res.allCandidates.isEmpty()) res.reason else null,
                    )
                }
                if (res.selectedPapers.isNotEmpty()) {
                    emitMessage("AI 已自动精选 ${res.selectedPapers.size} 份北京真题并勾选，点底部「批量采集」即可入库")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val msg = e.message ?: e.toString()
                _discover.update {
                    it.copy(aiFindRunning = false, aiFindStatusText = null, error = "AI 找卷失败：$msg")
                }
                emitMessage("AI 找卷失败：$msg")
            }
        }
    }

    /**
     * End-to-end autonomous pipeline from TrainHomeScreen:
     * AI finds best Beijing paper on Jingshibang -> downloads preview PDF -> AI cleans & tags -> ready to practice!
     */
    fun aiAutoFindAndCrawl(subject: String, goalDescription: String) {
        if (_study.value.autoSupplyStatus != null) {
            emitMessage("AI 正在自动找题并入库，请稍候...")
            return
        }
        val cfg = container.settingsStore.current
        if (!cfg.isAiConfigured) {
            emitMessage("请先在「我的 → 账号与 AI」填写 DEEPSEEK_API_KEY")
            return
        }
        _study.update { it.copy(autoSupplyStatus = "✨ AI 正在为「${goalDescription.take(18)}」规划检索策略...") }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val token = container.authManager.requireAuthToken()
                val guard = RequestSafetyGuard()
                val http = JingshibangHttp(
                    token = token,
                    guard = guard,
                    scheduler = RequestScheduler(350L, 650L, cfg.requestRetries),
                    timeoutMs = cfg.httpTimeoutMs,
                    maxPdfBytes = cfg.pdfMaxBytes,
                )
                val client = JingshibangClient(http, guard, container.dirs, cfg.pdfRenderScale, AndroidPdfDocument)
                val existingIds = container.repository.listAllPapers()
                    .filter { it.questionCount > 0 }
                    .map { it.remoteId }
                    .toSet()

                val found = AiPaperFinder(cfg).findBestPapers(
                    subject = subject,
                    goalDescription = goalDescription,
                    sceneMode = cfg.studySceneMode,
                    existingPaperIds = existingIds,
                    maxPick = 1,
                    searchExecutor = { opts -> client.discover(opts) },
                    onProgress = { msg ->
                        _study.update { it.copy(autoSupplyStatus = "✨ $msg") }
                    },
                )
                val best = found.selectedPapers.firstOrNull()
                if (best == null) {
                    _study.update { it.copy(autoSupplyStatus = null) }
                    emitMessage(found.reason)
                    return@launch
                }

                _study.update {
                    it.copy(autoSupplyStatus = "✨ AI 选中《${best.storeName.take(24)}》，正在采集并深度清洗...")
                }
                val outcome = container.crawlerEngine.crawlPapers(
                    target = CrawlTarget.PaperIds(listOf(best.id to best.storeName), explicitlyRequested = true),
                    config = cfg,
                    refresh = false,
                    onProgress = { prog ->
                        _study.update {
                            it.copy(autoSupplyStatus = "✨ ${prog.stage} · ${best.storeName.take(18)}")
                        }
                    },
                )
                refreshAllLocalData()
                _study.update { it.copy(autoSupplyStatus = null) }
                val totalAdded = outcome.summary.newQuestions + outcome.summary.duplicates
                emitMessage("✨ AI 已自动入库《${best.storeName.take(22)}》（共 $totalAdded 题），可直接开刷！")
            } catch (e: CancellationException) {
                _study.update { it.copy(autoSupplyStatus = null) }
                throw e
            } catch (e: Throwable) {
                _study.update { it.copy(autoSupplyStatus = null) }
                emitMessage("AI 自动找题失败：${e.message}")
            }
        }
    }

    fun showDryRunForSearch() {
        val s = _discover.value
        val direct = s.directPaperId.trim().ifBlank { null }
        val opts = SearchOptions(
            keyword = s.keyword.trim().ifBlank { null },
            subject = s.subject.ifBlank { null },
            grade = s.grade.ifBlank { null },
            year = s.year.toIntOrNull(),
            region = s.region.ifBlank { null },
            page = s.page,
        )
        val text = CrawlerEngine.dryRunSummary(
            modeLabel = if (direct != null) "单卷采集/预览" else "搜索列表采集",
            paperId = direct,
            search = opts,
            config = container.settingsStore.current,
        )
        _discover.update { it.copy(dryRunText = text) }
    }

    fun dismissDryRun() = _discover.update { it.copy(dryRunText = null) }

    fun fetchSinglePdf(item: PaperListItem, onNavigateToTasks: () -> Unit) {
        container.jobController.startFetchPdfs(
            target = CrawlTarget.PaperIds(listOf(item.id to item.storeName), explicitlyRequested = false),
            label = item.storeName.take(16).ifBlank { item.id },
            onFinished = { refreshAllLocalData() },
        )
        onNavigateToTasks()
    }

    fun crawlSinglePaper(item: PaperListItem, onNavigateToTasks: () -> Unit) {
        if (!checkVisionReadyOrWarn()) return
        container.jobController.startCrawl(
            target = CrawlTarget.PaperIds(listOf(item.id to item.storeName), explicitlyRequested = false),
            label = item.storeName.take(16).ifBlank { item.id },
            refresh = false,
            onFinished = { refreshAllLocalData() },
        )
        onNavigateToTasks()
    }

    fun batchFetchSelectedPdfs(onNavigateToTasks: () -> Unit) {
        val state = _discover.value
        val selected = state.results.filter { it.id in state.selectedIds }
        if (selected.isEmpty()) {
            emitMessage("请先勾选至少一份试卷")
            return
        }
        container.jobController.startFetchPdfs(
            target = CrawlTarget.PaperIds(selected.map { it.id to it.storeName }, explicitlyRequested = false),
            label = "批量 ${selected.size} 份",
            onFinished = { refreshAllLocalData() },
        )
        onNavigateToTasks()
    }

    fun batchCrawlSelected(onNavigateToTasks: () -> Unit) {
        if (!checkVisionReadyOrWarn()) return
        val state = _discover.value
        val selected = state.results.filter { it.id in state.selectedIds }
        if (selected.isEmpty()) {
            emitMessage("请先勾选至少一份试卷")
            return
        }
        container.jobController.startCrawl(
            target = CrawlTarget.PaperIds(selected.map { it.id to it.storeName }, explicitlyRequested = false),
            label = "批量 ${selected.size} 份",
            refresh = false,
            onFinished = { refreshAllLocalData() },
        )
        onNavigateToTasks()
    }

    fun fetchDirectPaperPdf(onNavigateToTasks: () -> Unit) {
        val id = _discover.value.directPaperId.trim()
        if (!id.matches(Regex("""^\d+$"""))) {
            emitMessage("请输入纯数字 Paper ID")
            return
        }
        container.jobController.startFetchPdfs(
            target = CrawlTarget.PaperIds(listOf(id to ""), explicitlyRequested = true),
            label = "ID $id",
            onFinished = { refreshAllLocalData() },
        )
        onNavigateToTasks()
    }

    fun crawlDirectPaper(onNavigateToTasks: () -> Unit) {
        if (!checkVisionReadyOrWarn()) return
        val id = _discover.value.directPaperId.trim()
        if (!id.matches(Regex("""^\d+$"""))) {
            emitMessage("请输入纯数字 Paper ID")
            return
        }
        container.jobController.startCrawl(
            target = CrawlTarget.PaperIds(listOf(id to ""), explicitlyRequested = true),
            label = "ID $id",
            refresh = false,
            onFinished = { refreshAllLocalData() },
        )
        onNavigateToTasks()
    }

    fun resumeCheckpointCrawl(onNavigateToTasks: () -> Unit) {
        if (!checkVisionReadyOrWarn()) return
        container.jobController.startCrawl(
            target = CrawlTarget.Resume,
            label = "断点续采",
            refresh = false,
            onFinished = { refreshAllLocalData() },
        )
        onNavigateToTasks()
    }

    fun clearSavedCheckpoint() {
        viewModelScope.launch(Dispatchers.IO) {
            container.repository.clearCheckpoint("crawl")
            refreshAllLocalData()
            emitMessage("已清除断点记录")
        }
    }

    private fun checkVisionReadyOrWarn(): Boolean {
        val cfg = container.settingsStore.current
        if (!cfg.isVisionConfigured) {
            emitMessage("提示：纯文字试卷将自动直出；含公式/图题需先在「我的 → 账号与 AI」填写 DeepSeek API_KEY")
        }
        return true
    }

    // ---- Library & Paper Detail Actions ----

    fun openPaperDetail(paper: PaperSummaryRow) {
        viewModelScope.launch(Dispatchers.IO) {
            val questions = container.repository.listPaperQuestions(paper.remoteId)
            _library.update {
                it.copy(selectedPaper = paper, paperQuestions = questions)
            }
        }
    }

    fun closePaperDetail() {
        _library.update { it.copy(selectedPaper = null, paperQuestions = emptyList()) }
    }

    fun searchTopicQuestions(keyword: String) {
        val kw = keyword.trim()
        _library.update { it.copy(topicKeyword = keyword) }
        viewModelScope.launch(Dispatchers.IO) {
            val list = if (kw.isEmpty()) emptyList() else container.repository.listTopicQuestions(kw)
            _library.update { it.copy(topicQuestions = list) }
        }
    }

    fun exportPaperMarkdownZip(context: Context, remoteId: String, includeAnswer: Boolean, saveToDownloads: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val zipFile = container.exporter.exportPaperZip(remoteId, includeAnswer)
                if (saveToDownloads) {
                    val savedPath = ShareHelper.saveToDownloads(
                        context,
                        zipFile,
                        "paper-$remoteId.zip",
                        "application/zip",
                    )
                    emitMessage("已保存到 $savedPath")
                } else {
                    withContext(Dispatchers.Main) {
                        ShareHelper.shareFile(context, zipFile, "application/zip", "分享试卷 Markdown 压缩包")
                    }
                }
            } catch (e: Throwable) {
                emitMessage("导出失败：${e.message}")
            }
        }
    }

    fun exportPaperJson(context: Context, remoteId: String, includeAnswer: Boolean, saveToDownloads: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val jsonFile = container.exporter.exportPaper(remoteId, includeAnswer, "json")
                if (saveToDownloads) {
                    val savedPath = ShareHelper.saveToDownloads(
                        context,
                        jsonFile,
                        "paper-$remoteId.json",
                        "application/json",
                    )
                    emitMessage("已保存到 $savedPath")
                } else {
                    withContext(Dispatchers.Main) {
                        ShareHelper.shareFile(context, jsonFile, "application/json", "分享试卷 JSON")
                    }
                }
            } catch (e: Throwable) {
                emitMessage("导出失败：${e.message}")
            }
        }
    }

    fun exportTopicMarkdownZip(context: Context, keyword: String, saveToDownloads: Boolean) {
        val kw = keyword.trim()
        if (kw.isEmpty()) {
            emitMessage("请输入专题关键词")
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val zipFile = container.exporter.exportTopicZip(kw)
                val safeName = TextNormalizer.safeFileName(kw).ifBlank { "topic" }
                if (saveToDownloads) {
                    val savedPath = ShareHelper.saveToDownloads(
                        context,
                        zipFile,
                        "$safeName-专题汇编.zip",
                        "application/zip",
                    )
                    emitMessage("已保存到 $savedPath")
                } else {
                    withContext(Dispatchers.Main) {
                        ShareHelper.shareFile(context, zipFile, "application/zip", "分享专题汇编")
                    }
                }
            } catch (e: Throwable) {
                emitMessage("导出失败：${e.message}")
            }
        }
    }

    fun exportPaperPdf(context: Context, paper: PaperSummaryRow, saveToDownloads: Boolean) {
        val path = paper.pdfPath
        if (path.isNullOrBlank()) {
            emitMessage("该试卷尚未保存本地 PDF")
            return
        }
        val file = File(path)
        if (!file.exists()) {
            emitMessage("本地 PDF 文件不存在")
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val safeName = "${TextNormalizer.safeFileName(paper.title).ifBlank { paper.remoteId }}.pdf"
                if (saveToDownloads) {
                    val savedPath = ShareHelper.saveToDownloads(context, file, safeName, "application/pdf")
                    emitMessage("已保存 PDF 到 $savedPath")
                } else {
                    withContext(Dispatchers.Main) {
                        ShareHelper.shareFile(context, file, "application/pdf", "分享原卷 PDF")
                    }
                }
            } catch (e: Throwable) {
                emitMessage("PDF 导出失败：${e.message}")
            }
        }
    }

    fun recleanLocalPaperWithAi(paper: PaperSummaryRow) {
        recleanLocalPapersWithAi(listOf(paper))
    }

    fun recleanLocalPapersWithAi(papers: List<PaperSummaryRow>) {
        val targets = papers.distinctBy { it.remoteId }
        if (targets.isEmpty()) return
        if (_library.value.aiCleaningPaperId != null) {
            emitMessage("已有试卷正在 AI 切题入库中，请稍候...")
            return
        }
        val cfg = container.settingsStore.current
        if (!cfg.isAiConfigured) {
            emitMessage("请先在「我的 → 账号与 AI」填入 DEEPSEEK_API_KEY")
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            var totalSaved = 0
            val errors = mutableListOf<String>()
            try {
                for ((idx, paper) in targets.withIndex()) {
                    val prefix = if (targets.size > 1) "[${idx + 1}/${targets.size}] " else ""
                    _library.update {
                        it.copy(
                            aiCleaningPaperId = paper.remoteId,
                            aiCleanStageText = "${prefix}正在启动 DeepSeek AI 切题入库...",
                        )
                    }
                    try {
                        val outcome = container.crawlerEngine.recleanLocalPaper(
                            paperRemoteId = paper.remoteId,
                            config = cfg,
                            onProgress = { prog ->
                                _library.update { it.copy(aiCleanStageText = "${prefix}${prog.stage}") }
                            },
                        )
                        refreshAllLocalData()
                        val updatedPaper = container.repository.getPaperByRemoteId(paper.remoteId) ?: paper
                        val updatedQuestions = container.repository.listPaperQuestions(paper.remoteId)
                        totalSaved += updatedQuestions.size
                        _library.update {
                            it.copy(
                                selectedPaper = if (it.selectedPaper?.remoteId == paper.remoteId) updatedPaper else it.selectedPaper,
                                paperQuestions = if (it.selectedPaper?.remoteId == paper.remoteId) updatedQuestions else it.paperQuestions,
                            )
                        }
                        if (targets.size == 1) {
                            emitMessage(outcome.message)
                        }
                    } catch (e: Throwable) {
                        errors.add("${paper.title.take(14)}：${e.message}")
                    }
                }
                if (targets.size > 1) {
                    val summary = if (errors.isEmpty()) {
                        "已完成 ${targets.size} 份卷子 AI 切题入库，共入库 $totalSaved 题，现在可直接开始特训！"
                    } else {
                        "完成 ${targets.size - errors.size}/${targets.size} 份（入库 $totalSaved 题），失败：${errors.first()}"
                    }
                    emitMessage(summary)
                } else if (errors.isNotEmpty()) {
                    emitMessage("AI 切题入库失败：${errors.first()}")
                }
            } finally {
                _library.update { it.copy(aiCleaningPaperId = null, aiCleanStageText = null) }
            }
        }
    }

    fun refinePaperAssets(paper: PaperSummaryRow, onNavigateToTasks: () -> Unit) {
        container.jobController.startRefineAssets(paper.remoteId, paper.title) {
            refreshAllLocalData()
        }
        onNavigateToTasks()
    }

    fun refreshPaperCrawl(paper: PaperSummaryRow, onNavigateToTasks: () -> Unit) {
        container.jobController.startCrawl(
            target = CrawlTarget.PaperIds(listOf(paper.remoteId to paper.title), explicitlyRequested = true),
            label = paper.title.take(16),
            refresh = true,
            onFinished = { refreshAllLocalData() },
        )
        onNavigateToTasks()
    }

    fun deletePaper(remoteId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            container.repository.deletePaper(remoteId)
            closePaperDetail()
            refreshAllLocalData()
            emitMessage("已从题库删除试卷 $remoteId")
        }
    }

    // ---- Review Actions ----

    fun confirmQuestion(questionId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            container.repository.confirmQuestionReview(questionId)
            refreshAllLocalData()
            emitMessage("已确认题目 #$questionId")
        }
    }

    fun saveAndConfirmQuestion(questionId: Long, stem: String, options: List<ExtractedOption>) {
        viewModelScope.launch(Dispatchers.IO) {
            container.repository.updateQuestionContent(questionId, stem, options, markConfirmed = true)
            refreshAllLocalData()
            emitMessage("已保存修改并确认 #$questionId")
        }
    }

    // ---- Tasks ----

    fun cancelActiveTask() {
        container.jobController.cancelActiveJob()
        emitMessage("正在停止任务...")
    }

    fun clearLogs() = AppLogger.clear()

    // ---- Auth & Settings ----

    fun refreshAuthStatus() {
        viewModelScope.launch(Dispatchers.IO) {
            var st = try {
                container.authManager.ensureFreshAuthState()
            } catch (_: Throwable) {
                AuthStateStatus(exists = false, valid = false, expired = false)
            }
            if (!st.valid) {
                val recovered = try {
                    container.authManager.checkPendingQrAuth()
                } catch (_: Throwable) {
                    false
                }
                if (recovered) {
                    st = runCatching { container.authManager.ensureFreshAuthState() }.getOrDefault(st)
                    qrPollJob?.cancel()
                    _authUi.update {
                        it.copy(
                            status = st,
                            qrPolling = false,
                            qrPngBytes = null,
                            qrFlag = null,
                            qrStatusText = "微信扫码登录成功！",
                        )
                    }
                    emitMessage("微信扫码登录成功")
                    return@launch
                }
            }
            _authUi.update { it.copy(status = st) }
        }
    }

    fun onAppResumed() {
        val currentAuth = _authUi.value
        if (currentAuth.status.valid) return
        viewModelScope.launch(Dispatchers.IO) {
            val recovered = try {
                container.authManager.checkPendingQrAuth()
            } catch (_: Throwable) {
                false
            }
            if (recovered) {
                val st = runCatching { container.authManager.ensureFreshAuthState() }
                    .getOrDefault(AuthStateStatus(exists = true, valid = true, expired = false))
                qrPollJob?.cancel()
                _authUi.update {
                    it.copy(
                        status = st,
                        qrPolling = false,
                        qrPngBytes = null,
                        qrFlag = null,
                        qrStatusText = "微信扫码登录成功！",
                    )
                }
                emitMessage("微信扫码登录成功")
                return@launch
            }
            val flag = _authUi.value.qrFlag
            if (!flag.isNullOrBlank() && qrPollJob?.isActive != true) {
                _authUi.update {
                    it.copy(
                        qrPolling = true,
                        qrStatusText = "已切回前台，继续检测微信扫码状态...",
                    )
                }
                startQrPollingLoop(flag)
            }
        }
    }

    fun startQrLogin(forceRefresh: Boolean = false) {
        qrPollJob?.cancel()
        _authUi.update { it.copy(qrLoading = true, qrStatusText = "正在获取微信登录二维码...") }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                if (!forceRefresh && container.authManager.checkPendingQrAuth()) {
                    val st = container.authManager.ensureFreshAuthState()
                    _authUi.update {
                        it.copy(
                            status = st,
                            qrLoading = false,
                            qrPolling = false,
                            qrPngBytes = null,
                            qrFlag = null,
                            qrStatusText = "检测到已完成扫码，登录凭证已自动生效",
                        )
                    }
                    return@launch
                }
                val session = container.authManager.startOrResumeQrLogin(forceRefresh)
                _authUi.update {
                    it.copy(
                        qrLoading = false,
                        qrPolling = true,
                        qrPngBytes = session.qrPngBytes,
                        qrFlag = session.weChatFlag,
                        qrStatusText = "请用已关注「北京题库」的微信扫码（可先保存相册再扫）",
                    )
                }
                startQrPollingLoop(session.weChatFlag)
            } catch (e: Throwable) {
                _authUi.update {
                    it.copy(
                        qrLoading = false,
                        qrPolling = false,
                        qrStatusText = "获取二维码失败：${e.message}",
                    )
                }
            }
        }
    }

    private fun startQrPollingLoop(weChatFlag: String) {
        qrPollJob?.cancel()
        qrPollJob = viewModelScope.launch(Dispatchers.IO) {
            val deadline = System.currentTimeMillis() + 5 * 60_000L
            var hadTransientError = false
            while (isActive && System.currentTimeMillis() < deadline) {
                delay(2_000L)
                try {
                    val done = container.authManager.pollQrOnce(weChatFlag)
                    if (done) {
                        val st = container.authManager.ensureFreshAuthState()
                        _authUi.update {
                            it.copy(
                                status = st,
                                qrPolling = false,
                                qrPngBytes = null,
                                qrFlag = null,
                                qrStatusText = "微信扫码登录成功！",
                            )
                        }
                        emitMessage("微信扫码登录成功")
                        return@launch
                    }
                    if (hadTransientError) {
                        hadTransientError = false
                        _authUi.update {
                            it.copy(qrStatusText = "网络已恢复，正在等待微信扫码确认...")
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: StopCrawlError) {
                    _authUi.update {
                        it.copy(
                            qrPolling = false,
                            qrStatusText = "扫码轮询停止：${e.message}",
                        )
                    }
                    return@launch
                } catch (e: Throwable) {
                    hadTransientError = true
                    AppLogger.debug("AUTH", mapOf("step" to "poll-qr-retry", "message" to (e.message ?: e.toString())))
                    _authUi.update {
                        it.copy(qrStatusText = "等待扫码中（切后台/网络瞬时波动，恢复后将自动重连）...")
                    }
                }
            }
            _authUi.update {
                it.copy(
                    qrPolling = false,
                    qrStatusText = "二维码已超时，请点击刷新重试",
                )
            }
        }
    }

    fun cancelQrPolling() {
        qrPollJob?.cancel()
        _authUi.update { it.copy(qrPolling = false) }
    }

    fun saveQrToGallery(context: Context) {
        val bytes = _authUi.value.qrPngBytes ?: return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val path = ShareHelper.saveQrToGallery(context, bytes)
                emitMessage("二维码已保存至相册：$path")
            } catch (e: Throwable) {
                emitMessage("保存相册失败：${e.message}")
            }
        }
    }

    fun shareQrImage(context: Context) {
        val bytes = _authUi.value.qrPngBytes ?: return
        ShareHelper.shareBytesViaCache(context, bytes, "jingshibang-login-qr.png", "image/png", "分享微信登录二维码")
    }

    fun importToken(rawToken: String) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val st = container.authManager.importToken(rawToken)
                qrPollJob?.cancel()
                _authUi.update {
                    it.copy(status = st, qrPolling = false, qrPngBytes = null, qrStatusText = "Token 导入成功")
                }
                emitMessage("Token 导入成功")
            } catch (e: Throwable) {
                emitMessage("导入失败：${e.message}")
            }
        }
    }

    fun importAuthStateJson(rawJson: String) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val st = container.authManager.importAuthStateJson(rawJson)
                qrPollJob?.cancel()
                _authUi.update {
                    it.copy(status = st, qrPolling = false, qrPngBytes = null, qrStatusText = "auth-state.json 导入成功")
                }
                emitMessage("auth-state.json 导入成功")
            } catch (e: Throwable) {
                emitMessage("导入失败：${e.message}")
            }
        }
    }

    fun logout() {
        qrPollJob?.cancel()
        viewModelScope.launch(Dispatchers.IO) {
            container.authManager.logout()
            _authUi.update {
                AuthUiState(status = AuthStateStatus(exists = false, valid = false, expired = false))
            }
            emitMessage("已退出登录并清除本地凭证")
        }
    }

    fun updateSettings(transform: (CrawlerConfig) -> CrawlerConfig) {
        container.settingsStore.update(transform)
    }

    fun setPdfTextMode(mode: PdfTextMode) = updateSettings { it.copy(pdfTextMode = mode) }
    fun setThinkingParamMode(mode: ThinkingParamMode) = updateSettings { it.copy(visionThinkingParamMode = mode) }

    fun testDeepSeekConnection() {
        val cfg = container.settingsStore.current
        if (!cfg.isAiConfigured) {
            _authUi.update { it.copy(deepSeekProbeText = "请先填写有效的 DEEPSEEK_API_KEY") }
            return
        }
        _authUi.update { it.copy(deepSeekProbeLoading = true, deepSeekProbeText = "正在测试 ${cfg.aiModel} 连通性...") }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val (elapsed, reply) = DeepSeekClient(cfg).testConnection()
                _authUi.update {
                    it.copy(
                        deepSeekProbeLoading = false,
                        deepSeekProbeText = "连接成功 (${elapsed}ms)：模型 ${cfg.aiModel} 回复=\"$reply\"",
                    )
                }
            } catch (e: Throwable) {
                _authUi.update {
                    it.copy(
                        deepSeekProbeLoading = false,
                        deepSeekProbeText = "连接测试失败：${e.message}",
                    )
                }
            }
        }
    }

    // ---- Study, Targeted Training & AI Mistake Diagnosis ----

    fun selectActiveSubject(subject: String) {
        updateSettings { it.copy(activeSubject = subject) }
        refreshAllLocalData()
    }

    fun selectStudySceneMode(mode: StudySceneMode) {
        updateSettings { it.copy(studySceneMode = mode) }
        emitMessage("已切换至：${mode.label}")
    }

    fun toggleMistakeCommuteOnly() {
        _study.update { it.copy(mistakeCommuteOnly = !it.mistakeCommuteOnly) }
        refreshAllLocalData()
    }

    fun jumpToSupplySearch(options: SearchOptions, onGoDiscover: () -> Unit) {
        _discover.update {
            it.copy(
                keyword = options.keyword.orEmpty(),
                subject = options.subject.orEmpty(),
                grade = options.grade.orEmpty(),
                year = options.year?.toString().orEmpty(),
                region = options.region.orEmpty(),
                page = 1,
                showFilters = true,
            )
        }
        onGoDiscover()
        searchPapers(1)
    }

    private fun scopedPapersFor(subject: String): Set<String> {
        return _study.value.trainingPaperScopeBySubject[subject].orEmpty()
    }

    fun updateTrainingPaperScope(paperRemoteIds: Set<String>) {
        val subject = container.settingsStore.current.activeSubject
        _study.update { st ->
            val nextMap = st.trainingPaperScopeBySubject.toMutableMap()
            if (paperRemoteIds.isEmpty()) {
                nextMap.remove(subject)
            } else {
                nextMap[subject] = paperRemoteIds
            }
            st.copy(trainingPaperScopeBySubject = nextMap)
        }
    }

    fun toggleTrainingPaperInScope(paper: PaperSummaryRow) {
        val subject = container.settingsStore.current.activeSubject
        val current = scopedPapersFor(subject)
        val next = if (paper.remoteId in current) current - paper.remoteId else current + paper.remoteId
        updateTrainingPaperScope(next)
    }

    fun clearTrainingPaperScope() {
        updateTrainingPaperScope(emptySet())
    }

    fun startTargetedPracticeWithPapers(paperRemoteIds: Set<String>) {
        val cfg = container.settingsStore.current
        updateTrainingPaperScope(paperRemoteIds)
        launchPracticeWithFilter(
            PracticeSessionFilter(
                subject = cfg.activeSubject,
                sceneMode = cfg.studySceneMode,
                minDifficulty = 1,
                maxDifficulty = 5,
                paperRemoteIds = paperRemoteIds,
                count = 8,
            ),
        )
    }

    fun startTargetedPractice(minDiff: Int, maxDiff: Int, subTypes: Set<SubQuestionType>) {
        val cfg = container.settingsStore.current
        launchPracticeWithFilter(
            PracticeSessionFilter(
                subject = cfg.activeSubject,
                sceneMode = cfg.studySceneMode,
                minDifficulty = minDiff,
                maxDifficulty = maxDiff,
                subTypes = subTypes,
                paperRemoteIds = scopedPapersFor(cfg.activeSubject),
                count = 8,
            ),
        )
    }

    fun startDueReviewPractice() {
        val cfg = container.settingsStore.current
        launchPracticeWithFilter(
            PracticeSessionFilter(
                subject = cfg.activeSubject,
                sceneMode = cfg.studySceneMode,
                paperRemoteIds = scopedPapersFor(cfg.activeSubject),
                onlyDueReview = true,
                count = 10,
            ),
        )
    }

    fun startNodeDrillPractice(nodeCode: String) {
        val cfg = container.settingsStore.current
        launchPracticeWithFilter(
            PracticeSessionFilter(
                subject = cfg.activeSubject,
                sceneMode = cfg.studySceneMode,
                nodeCode = nodeCode,
                paperRemoteIds = scopedPapersFor(cfg.activeSubject),
                count = 8,
            ),
        )
    }

    fun startPrescriptionPractice(prescription: TargetedPrescription) {
        val cfg = container.settingsStore.current
        launchPracticeWithFilter(
            PracticeSessionFilter(
                subject = prescription.subject,
                sceneMode = cfg.studySceneMode,
                prescriptionId = prescription.id,
                paperRemoteIds = scopedPapersFor(prescription.subject),
                count = 6,
            ),
        )
    }

    fun startPaperPractice(remoteId: String) {
        val cfg = container.settingsStore.current
        launchPracticeWithFilter(
            PracticeSessionFilter(
                subject = cfg.activeSubject,
                sceneMode = cfg.studySceneMode,
                paperRemoteId = remoteId,
            ),
        )
    }

    fun startSingleQuestionPractice(question: StudyQuestion) {
        viewModelScope.launch(Dispatchers.IO) {
            val cfg = container.settingsStore.current
            val sid = container.studyRepository.startPracticeSession(
                mode = "mistake_redo",
                sceneMode = cfg.studySceneMode,
                title = "错题重做 · ${question.subType.zhName}",
                subject = question.subject,
                totalQuestions = 1,
            )
            _activePractice.value = ActivePracticeState(
                sessionId = sid,
                title = "错题重做 · ${question.subType.zhName}",
                rationale = "重做错题并刷新掌握度",
                sceneMode = cfg.studySceneMode,
                questions = listOf(question),
            )
        }
    }

    fun startSimilarFromDiagnosis(source: StudyQuestion, diagnosis: MistakeDiagnosis?) {
        val cfg = container.settingsStore.current
        viewModelScope.launch(Dispatchers.IO) {
            val nodeCodes = diagnosis?.recommendedNodeCodes?.takeIf { it.isNotEmpty() }?.toSet()
                ?: source.nodeCodes.toSet()
            val candidates = container.studyRepository.listCandidateQuestions(
                subject = source.subject,
                sceneMode = cfg.studySceneMode,
                minDifficulty = diagnosis?.targetDiffMin ?: 1,
                maxDifficulty = diagnosis?.targetDiffMax ?: 5,
                nodeCodes = nodeCodes,
                limit = 8,
            ).filter { it.id != source.id }.take(5)

            if (candidates.isEmpty()) {
                emitMessage("本地符合「${cfg.studySceneMode.shortLabel}」的同类真题不足，可点「AI 出一道同类变式」或去菁师帮补卷")
                return@launch
            }
            val title = "同类靶向 · ${diagnosis?.rootCauseLabel ?: source.subType.zhName}"
            val sid = container.studyRepository.startPracticeSession(
                mode = "prescription",
                sceneMode = cfg.studySceneMode,
                title = title,
                subject = source.subject,
                totalQuestions = candidates.size,
            )
            _activePractice.value = ActivePracticeState(
                sessionId = sid,
                title = title,
                rationale = diagnosis?.specificFlaw ?: "同考点靶向加练",
                sceneMode = cfg.studySceneMode,
                questions = candidates,
            )
        }
    }

    private fun launchPracticeWithFilter(filter: PracticeSessionFilter) {
        viewModelScope.launch(Dispatchers.IO) {
            val plan = container.targetedEngine.buildSession(filter)
            if (plan.questions.isEmpty()) {
                val hint = plan.supplySuggestion?.reason
                    ?: "未找到符合当前条件（${filter.sceneMode.shortLabel}）的题目，可切换桌面模式或先从菁师帮采集真题"
                emitMessage(hint)
                return@launch
            }
            val sid = container.studyRepository.startPracticeSession(
                mode = plan.mode,
                sceneMode = filter.sceneMode,
                title = plan.title,
                subject = filter.subject,
                totalQuestions = plan.questions.size,
            )
            _activePractice.value = ActivePracticeState(
                sessionId = sid,
                title = plan.title,
                rationale = plan.rationale,
                sceneMode = filter.sceneMode,
                activePrescriptionId = plan.activePrescriptionId,
                questions = plan.questions,
            )
        }
    }

    fun exitPractice() {
        val current = _activePractice.value
        if (current != null) {
            viewModelScope.launch(Dispatchers.IO) {
                container.studyRepository.finishPracticeSession(
                    current.sessionId,
                    current.submitted.values.count { it },
                )
                refreshAllLocalData()
            }
        }
        _activePractice.value = null
    }

    fun updatePracticeAnswer(questionId: Long, value: String) {
        _activePractice.update { st ->
            st?.copy(userAnswers = st.userAnswers + (questionId to value))
        }
    }

    fun togglePracticeEliminate(questionId: Long, label: String) {
        _activePractice.update { st ->
            if (st == null) return@update null
            val existing = st.eliminatedOptions[questionId].orEmpty()
            val next = if (label in existing) existing - label else existing + label
            st.copy(eliminatedOptions = st.eliminatedOptions + (questionId to next))
        }
    }

    fun submitCurrentPracticeQuestion(durationSec: Int) {
        val st = _activePractice.value ?: return
        val q = st.questions.getOrNull(st.currentIndex) ?: return
        val ans = st.userAnswers[q.id].orEmpty()
        val grade = AnswerGrader.grade(q.questionType, q.answer, ans, hasOptions = q.options.isNotEmpty())
        val hintsUsed = st.hints[q.id]?.size ?: 0

        viewModelScope.launch(Dispatchers.IO) {
            val attemptId = container.studyRepository.recordAttempt(
                PracticeAttemptInput(
                    sessionId = st.sessionId,
                    questionId = q.id,
                    userAnswer = ans,
                    isCorrect = grade.isCorrect,
                    durationSec = durationSec,
                    hintsUsed = hintsUsed,
                ),
                activePrescriptionId = st.activePrescriptionId,
            )
            _activePractice.update { cur ->
                cur?.copy(
                    submitted = cur.submitted + (q.id to grade.isCorrect),
                    attemptIds = cur.attemptIds + (q.id to attemptId),
                )
            }
            // Auto-trigger DeepSeek diagnosis when wrong and DeepSeek is configured!
            if (!grade.isCorrect && container.settingsStore.current.isAiConfigured) {
                analyzeCurrentMistakeInternal(q, ans, durationSec, attemptId)
            }
        }
    }

    fun selfMarkSubjective(isCorrect: Boolean, durationSec: Int) {
        val st = _activePractice.value ?: return
        val q = st.questions.getOrNull(st.currentIndex) ?: return
        val ans = st.userAnswers[q.id].orEmpty().ifBlank { if (isCorrect) "[自评正确]" else "[自评错误]" }
        viewModelScope.launch(Dispatchers.IO) {
            val attemptId = container.studyRepository.recordAttempt(
                PracticeAttemptInput(
                    sessionId = st.sessionId,
                    questionId = q.id,
                    userAnswer = ans,
                    isCorrect = isCorrect,
                    durationSec = durationSec,
                    hintsUsed = st.hints[q.id]?.size ?: 0,
                ),
                activePrescriptionId = st.activePrescriptionId,
            )
            _activePractice.update { cur ->
                cur?.copy(
                    submitted = cur.submitted + (q.id to isCorrect),
                    attemptIds = cur.attemptIds + (q.id to attemptId),
                )
            }
            emitMessage(if (isCorrect) "已记录为掌握" else "已计入错题本与 FSRS 复习队列")
        }
    }

    fun gradeCurrentHandwrittenPhoto(photoBytes: ByteArray, durationSec: Int) {
        val st = _activePractice.value ?: return
        val q = st.questions.getOrNull(st.currentIndex) ?: return
        _activePractice.update { it?.copy(aiLoadingText = "视觉模型正在逐步骤批改手写过程...") }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val cfg = container.settingsStore.current
                val photoHash = sha256Hex(photoBytes)
                val photoFile = File(container.dirs.attemptPhotosDir, "$photoHash.jpg")
                atomicWriteBytes(photoFile, photoBytes)

                val nodes = container.studyRepository.listKnowledgeNodes(q.subject)
                val res = DeepSeekClient(cfg).gradeHandwrittenPhoto(q, photoBytes, nodes)
                val feedbackFull = buildString {
                    appendLine("得分估计：${res.scorePercent}%")
                    if (!res.firstErrorStep.isNullOrBlank()) {
                        appendLine("首次出错步骤：${res.firstErrorStep}")
                    }
                    append(res.feedback)
                }
                val attemptId = container.studyRepository.recordAttempt(
                    PracticeAttemptInput(
                        sessionId = st.sessionId,
                        questionId = q.id,
                        userAnswer = "[手写照片批改 ${res.scorePercent}%]",
                        photoPath = photoFile.absolutePath,
                        isCorrect = res.isCorrect,
                        durationSec = durationSec,
                        hintsUsed = st.hints[q.id]?.size ?: 0,
                        errorType = res.diagnosis?.rootCauseLabel,
                        aiFeedback = feedbackFull,
                        diagnosis = res.diagnosis,
                    ),
                    activePrescriptionId = st.activePrescriptionId,
                )
                if (!res.isCorrect && res.diagnosis != null) {
                    container.studyRepository.savePrescription(q.subject, q.id, res.diagnosis)
                }
                _activePractice.update { cur ->
                    cur?.copy(
                        aiLoadingText = null,
                        submitted = cur.submitted + (q.id to res.isCorrect),
                        attemptIds = cur.attemptIds + (q.id to attemptId),
                        aiFeedbacks = cur.aiFeedbacks + (q.id to feedbackFull),
                        diagnoses = if (res.diagnosis != null) cur.diagnoses + (q.id to res.diagnosis) else cur.diagnoses,
                    )
                }
            } catch (e: Throwable) {
                _activePractice.update { it?.copy(aiLoadingText = null) }
                emitMessage("拍照批改失败：${e.message}")
            }
        }
    }

    fun requestPracticeHint() {
        val st = _activePractice.value ?: return
        val q = st.questions.getOrNull(st.currentIndex) ?: return
        val nextLevel = (st.hints[q.id]?.size ?: 0) + 1
        if (nextLevel > 3) return
        _activePractice.update { it?.copy(aiLoadingText = "DeepSeek 正在生成第 $nextLevel 级提示...") }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val hint = DeepSeekClient(container.settingsStore.current).getProgressiveHint(q, nextLevel)
                _activePractice.update { cur ->
                    if (cur == null) return@update null
                    val prev = cur.hints[q.id].orEmpty()
                    cur.copy(aiLoadingText = null, hints = cur.hints + (q.id to (prev + hint)))
                }
            } catch (e: Throwable) {
                _activePractice.update { it?.copy(aiLoadingText = null) }
                emitMessage("获取提示失败：${e.message}")
            }
        }
    }

    fun generateFallbackAnswerForCurrent() {
        val st = _activePractice.value ?: return
        val q = st.questions.getOrNull(st.currentIndex) ?: return
        _activePractice.update { it?.copy(aiLoadingText = "DeepSeek 正在生成参考答案与解析...") }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val (ans, ana) = DeepSeekClient(container.settingsStore.current).generateFallbackAnswer(q)
                container.studyRepository.updateQuestionStudyMetadata(
                    questionId = q.id,
                    answer = ans,
                    analysis = ana,
                    answerSource = AnswerSource.AI_GENERATED,
                )
                val updatedQ = q.copy(answer = ans, analysis = ana, answerSource = AnswerSource.AI_GENERATED)
                _activePractice.update { cur ->
                    if (cur == null) return@update null
                    val nextQs = cur.questions.map { if (it.id == q.id) updatedQ else it }
                    cur.copy(aiLoadingText = null, questions = nextQs)
                }
            } catch (e: Throwable) {
                _activePractice.update { it?.copy(aiLoadingText = null) }
                emitMessage("生成参考解析失败：${e.message}")
            }
        }
    }

    fun analyzeCurrentPracticeMistake() {
        val st = _activePractice.value ?: return
        val q = st.questions.getOrNull(st.currentIndex) ?: return
        val ans = st.userAnswers[q.id].orEmpty()
        val attemptId = st.attemptIds[q.id]
        viewModelScope.launch(Dispatchers.IO) {
            analyzeCurrentMistakeInternal(q, ans, 60, attemptId)
        }
    }

    private suspend fun analyzeCurrentMistakeInternal(
        q: StudyQuestion,
        userAnswer: String,
        durationSec: Int,
        attemptId: Long?,
    ) {
        _activePractice.update { it?.copy(aiLoadingText = "DeepSeek 正在剖析错因并生成靶向处方...") }
        try {
            val nodes = container.studyRepository.listKnowledgeNodes(q.subject)
            val diag = DeepSeekClient(container.settingsStore.current).analyzeMistake(q, userAnswer, durationSec, nodes)
            if (attemptId != null) {
                container.studyRepository.updateAttemptDiagnosis(attemptId, diag, diag.coachingTip)
            }
            container.studyRepository.savePrescription(q.subject, q.id, diag)
            _activePractice.update { cur ->
                cur?.copy(
                    aiLoadingText = null,
                    diagnoses = cur.diagnoses + (q.id to diag),
                )
            }
            refreshAllLocalData()
        } catch (e: Throwable) {
            _activePractice.update { it?.copy(aiLoadingText = null) }
            emitMessage("错因分析失败：${e.message}")
        }
    }

    fun generateVariantAndAppend(source: StudyQuestion, diagnosis: MistakeDiagnosis?) {
        val st = _activePractice.value ?: return
        _activePractice.update { it?.copy(aiLoadingText = "DeepSeek 正在命制同类变式巩固题...") }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val cfg = container.settingsStore.current
                val draft = DeepSeekClient(cfg).generateVariantQuestion(source, diagnosis, st.sceneMode)
                val paperRecord = container.repository.upsertPaper(
                    PaperRecordInput(
                        remoteId = "ai-variants-${source.subject}",
                        title = "AI 靶向变式题库（${source.subject}）",
                        subject = source.subject,
                        sourceUrl = "local://ai-variant",
                        contentHash = "ai-variants-${source.subject}",
                    ),
                )
                val saved = container.repository.saveQuestion(
                    paperId = paperRecord.id,
                    question = ExtractedQuestion(
                        number = "V${System.currentTimeMillis() % 10000}",
                        type = draft.questionType,
                        stemMarkdown = draft.stemMarkdown,
                        options = draft.options,
                        confidence = 0.99,
                    ),
                    sourcePages = emptyList(),
                    cropPath = null,
                    finalConfidence = 0.99,
                    extractionMethod = "ai_variant",
                )
                container.studyRepository.updateQuestionStudyMetadata(
                    questionId = saved.id,
                    answer = draft.answer,
                    analysis = draft.analysis,
                    answerSource = AnswerSource.AI_GENERATED,
                    difficultyLevel = draft.difficultyLevel,
                    subType = draft.subType,
                    scratchpadLevel = draft.scratchpadLevel,
                    estimatedSec = draft.subType.defaultSeconds,
                )
                val targetNodes = diagnosis?.recommendedNodeCodes?.takeIf { it.isNotEmpty() } ?: source.nodeCodes
                container.studyRepository.setQuestionTags(saved.id, targetNodes, draft.difficultyLevel, "ai_variant")
                val variantStudyQ = container.studyRepository.getStudyQuestion(saved.id)
                if (variantStudyQ != null) {
                    _activePractice.update { cur ->
                        if (cur == null) return@update null
                        val nextList = cur.questions + variantStudyQ
                        cur.copy(
                            aiLoadingText = null,
                            questions = nextList,
                            currentIndex = nextList.lastIndex,
                        )
                    }
                    emitMessage("已生成同类变式题，请直接作答！")
                } else {
                    _activePractice.update { it?.copy(aiLoadingText = null) }
                }
            } catch (e: Throwable) {
                _activePractice.update { it?.copy(aiLoadingText = null) }
                emitMessage("生成变式题失败：${e.message}")
            }
        }
    }

    fun explainWordInContext(word: String, contextText: String) {
        _activePractice.update { it?.copy(aiLoadingText = "DeepSeek 正在解释「$word」...") }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val explanation = DeepSeekClient(container.settingsStore.current).explainEnglishInContext(word, contextText)
                _activePractice.update { it?.copy(aiLoadingText = null, wordLookupText = explanation) }
            } catch (e: Throwable) {
                _activePractice.update { it?.copy(aiLoadingText = null) }
                emitMessage("查词失败：${e.message}")
            }
        }
    }

    fun dismissWordLookup() = _activePractice.update { it?.copy(wordLookupText = null) }

    fun overrideQuestionScratchpadAndDifficulty(questionId: Long, sp: ScratchpadLevel, diff: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            container.studyRepository.updateQuestionStudyMetadata(
                questionId = questionId,
                difficultyLevel = diff,
                scratchpadLevel = sp,
            )
            _activePractice.update { cur ->
                if (cur == null) return@update null
                cur.copy(
                    questions = cur.questions.map {
                        if (it.id == questionId) it.copy(scratchpadLevel = sp, difficultyLevel = diff) else it
                    },
                )
            }
            refreshAllLocalData()
            emitMessage("已更新标记：${sp.shortLabel} · ${diff}★")
        }
    }

    fun nextPracticeQuestion() {
        _activePractice.update { cur ->
            if (cur == null) return@update null
            if (cur.currentIndex + 1 >= cur.questions.size) {
                cur.copy(finished = true)
            } else {
                cur.copy(currentIndex = cur.currentIndex + 1)
            }
        }
    }

    fun prevPracticeQuestion() {
        _activePractice.update { cur ->
            if (cur == null) return@update null
            cur.copy(currentIndex = (cur.currentIndex - 1).coerceAtLeast(0))
        }
    }

    fun batchAiTagUntaggedQuestions() {
        val cfg = container.settingsStore.current
        if (!cfg.isAiConfigured) {
            emitMessage("请先在「我的 → DeepSeek 引擎」配置 API_KEY")
            return
        }
        _study.update { it.copy(isAiTagging = true) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val subject = cfg.activeSubject
                val nodes = container.studyRepository.listKnowledgeNodes(subject)
                val targetQs = container.studyRepository.listCandidateQuestions(
                    subject = subject,
                    sceneMode = StudySceneMode.DESK,
                    limit = 10,
                )
                if (targetQs.isEmpty()) {
                    emitMessage("当前学科暂无待标注题目")
                    _study.update { it.copy(isAiTagging = false) }
                    return@launch
                }
                val tagged = DeepSeekClient(cfg).tagQuestionsBatch(subject, targetQs, nodes)
                for (t in tagged) {
                    val q = targetQs.firstOrNull { it.id == t.questionId }
                    container.studyRepository.updateQuestionStudyMetadata(
                        questionId = t.questionId,
                        difficultyLevel = t.difficultyLevel,
                        subType = t.subType,
                        scratchpadLevel = t.scratchpadLevel,
                        estimatedSec = t.estimatedSec,
                    )
                    if (t.nodeCodes.isNotEmpty()) {
                        val tier = q?.let { BeijingSyllabus.inferPaperTier(it.paperTitle) } ?: "school"
                        container.studyRepository.setQuestionTags(t.questionId, t.nodeCodes, t.difficultyLevel, tier)
                    }
                }
                refreshAllLocalData()
                emitMessage("DeepSeek 已精准标注 ${tagged.size} 道题目（考点/难度/免草稿标签）")
            } catch (e: Throwable) {
                emitMessage("AI 批量标注失败：${e.message}")
            } finally {
                _study.update { it.copy(isAiTagging = false) }
            }
        }
    }

    fun analyzeSingleMistakeFromBook(record: MistakeRecord) {
        val cfg = container.settingsStore.current
        if (!cfg.isAiConfigured) {
            emitMessage("请先在「我的 → DeepSeek 引擎」填写 API_KEY")
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val nodes = container.studyRepository.listKnowledgeNodes(record.question.subject)
                val diag = DeepSeekClient(cfg).analyzeMistake(record.question, record.lastUserAnswer, 60, nodes)
                container.studyRepository.updateAttemptDiagnosis(record.attemptId, diag, diag.coachingTip)
                container.studyRepository.savePrescription(record.question.subject, record.question.id, diag)
                refreshAllLocalData()
                emitMessage("已完成错因分析并生成靶向处方：${diag.rootCauseLabel}")
            } catch (e: Throwable) {
                emitMessage("错因分析失败：${e.message}")
            }
        }
    }

    fun clusterDiagnoseMistakes() {
        val cfg = container.settingsStore.current
        if (!cfg.isAiConfigured) {
            emitMessage("请先在「我的 → DeepSeek 引擎」填写 API_KEY")
            return
        }
        val mistakes = _study.value.mistakes
        if (mistakes.isEmpty()) {
            emitMessage("当前暂无错题可分析")
            return
        }
        _study.update { it.copy(isClusterAnalyzing = true) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val subject = cfg.activeSubject
                val nodes = container.studyRepository.listKnowledgeNodes(subject)
                val prescriptions = DeepSeekClient(cfg).diagnoseMistakeCluster(subject, mistakes, nodes)
                for (diag in prescriptions) {
                    container.studyRepository.savePrescription(subject, null, diag)
                }
                refreshAllLocalData()
                emitMessage("AI 已聚类错题并开出 ${prescriptions.size} 条靶向训练处方，可回「训练」页一键开刷")
            } catch (e: Throwable) {
                emitMessage("错题聚类分析失败：${e.message}")
            } finally {
                _study.update { it.copy(isClusterAnalyzing = false) }
            }
        }
    }

    fun resolvePrescription(id: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            container.studyRepository.resolvePrescription(id)
            refreshAllLocalData()
            emitMessage("处方已销号")
        }
    }

    fun testVisionConnection() {
        val cfg = container.settingsStore.current
        if (!cfg.isVisionConfigured) {
            val hint = if (cfg.visionUseDeepSeek) {
                "请先在上方填写 DEEPSEEK_API_KEY（默认视觉模型 deepseek-flash）"
            } else {
                "请先填写有效的视觉 API_URL 与 API_KEY"
            }
            _authUi.update { it.copy(visionProbeText = hint) }
            return
        }
        _authUi.update { it.copy(visionProbeLoading = true, visionProbeText = "正在发送测试图片到 ${cfg.effectiveVisionModel}...") }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val provider = OpenAiVisionProvider(cfg)
                val (elapsed, questions) = provider.probeConnection()
                val first = questions.firstOrNull()
                _authUi.update {
                    it.copy(
                        visionProbeLoading = false,
                        visionProbeText = "连接成功 (${elapsed}ms)：返回 ${questions.size} 题，示例识别=\"${first?.stemMarkdown.orEmpty().take(30)}\" 置信度=${first?.confidence ?: 0.0}",
                    )
                }
            } catch (e: Throwable) {
                _authUi.update {
                    it.copy(
                        visionProbeLoading = false,
                        visionProbeText = "连接测试失败：${e.message}",
                    )
                }
            }
        }
    }

    fun exportDatabaseToDownloads(context: Context) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val dbFile = container.dirs.databaseFile
                if (!dbFile.exists()) {
                    emitMessage("数据库尚未初始化")
                    return@launch
                }
                // Force WAL checkpoint so single-file copy contains all committed writes
                container.database.writableDatabase.rawQuery("PRAGMA wal_checkpoint(FULL)", null).use { }
                val savedPath = ShareHelper.saveToDownloads(
                    context,
                    dbFile,
                    "jingshibang.db",
                    "application/x-sqlite3",
                )
                emitMessage("数据库已导出至 $savedPath")
            } catch (e: Throwable) {
                emitMessage("导出数据库失败：${e.message}")
            }
        }
    }

    fun clearCaches() {
        viewModelScope.launch(Dispatchers.IO) {
            container.repository.clearCaches()
            refreshAllLocalData()
            emitMessage("已清理视觉、定位与 HTTP 缓存")
        }
    }

    override fun onCleared() {
        super.onCleared()
        qrPollJob?.cancel()
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return MainViewModel(container) as T
                }
            }
    }
}

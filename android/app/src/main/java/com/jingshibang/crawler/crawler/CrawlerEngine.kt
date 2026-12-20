package com.jingshibang.crawler.crawler

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.jingshibang.crawler.ai.AiPaperProcessor
import com.jingshibang.crawler.ai.AiProcessedPaper
import com.jingshibang.crawler.auth.AuthManager
import com.jingshibang.crawler.config.AppDirs
import com.jingshibang.crawler.config.CrawlerConfig
import com.jingshibang.crawler.config.PdfTextMode
import com.jingshibang.crawler.data.CrawlRunFinishStats
import com.jingshibang.crawler.data.PaperRecordInput
import com.jingshibang.crawler.data.Repository
import com.jingshibang.crawler.data.StudyRepository
import com.jingshibang.crawler.model.AnswerSource
import com.jingshibang.crawler.model.CapturedPage
import com.jingshibang.crawler.model.CrawlCheckpoint
import com.jingshibang.crawler.model.CrawlSummary
import com.jingshibang.crawler.model.ExtractedImage
import com.jingshibang.crawler.model.ExtractedOption
import com.jingshibang.crawler.model.ExtractedQuestion
import com.jingshibang.crawler.model.NetworkStats
import com.jingshibang.crawler.model.PaperListItem
import com.jingshibang.crawler.model.PixelBox
import com.jingshibang.crawler.model.QuestionType
import com.jingshibang.crawler.model.ScoredQuestion
import com.jingshibang.crawler.model.SearchOptions
import com.jingshibang.crawler.model.VisionUsage
import com.jingshibang.crawler.network.JingshibangClient
import com.jingshibang.crawler.network.JingshibangHttp
import com.jingshibang.crawler.network.JingshibangRoutes
import com.jingshibang.crawler.network.PdfDocumentOpener
import com.jingshibang.crawler.network.RequestSafetyGuard
import com.jingshibang.crawler.network.RequestScheduler
import com.jingshibang.crawler.network.StopCrawlError
import com.jingshibang.crawler.pdf.AndroidPdfDocument
import com.jingshibang.crawler.pdf.AnswerExtractor
import com.jingshibang.crawler.pdf.EnglishPaperParser
import com.jingshibang.crawler.pdf.PageSegmenter
import com.jingshibang.crawler.pdf.QuestionRegion
import com.jingshibang.crawler.pdf.RegionPlan
import com.jingshibang.crawler.pdf.RegionRaster
import com.jingshibang.crawler.pdf.TextLayout
import com.jingshibang.crawler.study.BeijingSyllabus
import com.jingshibang.crawler.util.AppLogger
import com.jingshibang.crawler.util.TextNormalizer
import com.jingshibang.crawler.util.atomicWriteBytes
import com.jingshibang.crawler.util.atomicWriteText
import com.jingshibang.crawler.util.sha256Hex
import com.jingshibang.crawler.vision.FormulaVisionVerifier
import com.jingshibang.crawler.vision.OpenAiVisionProvider
import com.jingshibang.crawler.vision.VisionBudgetGuard
import com.jingshibang.crawler.vision.VisionExtractor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

sealed class CrawlTarget {
    data class PaperIds(
        val papers: List<Pair<String, String>>,
        val explicitlyRequested: Boolean,
    ) : CrawlTarget()

    data class Search(val options: SearchOptions) : CrawlTarget()
    data object Resume : CrawlTarget()
}

data class CrawlProgress(
    val stage: String,
    val currentPaperTitle: String = "",
    val completedPapers: Int = 0,
    val totalPapers: Int = 0,
    val currentPage: Int = 0,
    val totalPages: Int = 0,
    val summary: CrawlSummary = CrawlSummary(),
    val network: NetworkStats = NetworkStats(),
    val vision: VisionUsage = VisionUsage(),
)

data class CrawlOutcome(
    val status: String,
    val summary: CrawlSummary,
    val network: NetworkStats,
    val vision: VisionUsage,
    val message: String,
)

class CrawlerEngine(
    private val authManager: AuthManager,
    private val repository: Repository,
    private val studyRepository: StudyRepository,
    private val dirs: AppDirs,
    private val pdfOpener: PdfDocumentOpener = AndroidPdfDocument,
) {
    private data class FormulaReviewResult(
        val cropPath: String,
        val formula: String,
        val confidence: Double,
        val issues: List<String>,
    )

    private data class FigureRef(
        val pagePath: String,
        val box: PixelBox,
    )

    private data class PageItem(
        val buffer: ByteArray,
        val cropPath: String,
        val textHint: String? = null,
        val textQuestion: ExtractedQuestion? = null,
        val figures: List<FigureRef> = emptyList(),
        val method: String,
        val planned: Boolean,
    )

    private data class PageExtraction(
        val item: PageItem,
        val scored: MutableList<ScoredQuestion>,
    )

    private data class PendingSave(
        var scored: ScoredQuestion,
        val sourcePages: MutableList<Int>,
        val cropPath: String,
        var formulaReview: FormulaReviewResult?,
        var method: String,
        var planned: Boolean,
        val figures: MutableList<FigureRef>,
    )

    private fun newClient(token: String, config: CrawlerConfig, stats: NetworkStats): Pair<JingshibangClient, RequestSafetyGuard> {
        val guard = RequestSafetyGuard()
        val scheduler = RequestScheduler(
            minDelayMs = config.requestDelayMinMs,
            maxDelayMs = config.requestDelayMaxMs,
            retries = config.requestRetries,
        )
        val http = JingshibangHttp(
            token = token,
            guard = guard,
            scheduler = scheduler,
            stats = stats,
            timeoutMs = config.httpTimeoutMs,
            maxPdfBytes = config.pdfMaxBytes,
        )
        val client = JingshibangClient(
            http = http,
            guard = guard,
            dirs = dirs,
            renderScale = config.pdfRenderScale,
            pdfOpener = pdfOpener,
        )
        return client to guard
    }

    suspend fun fetchOriginalPdfs(
        target: CrawlTarget,
        config: CrawlerConfig,
        onProgress: (CrawlProgress) -> Unit,
    ): CrawlOutcome {
        dirs.ensureAll()
        val token = authManager.requireAuthToken()
        val stats = NetworkStats()
        val summary = CrawlSummary()
        val (client, guard) = newClient(token, config, stats)

        val papers: List<PaperListItem> = when (target) {
            is CrawlTarget.PaperIds -> {
                target.papers.map { (id, title) ->
                    guard.registerPaperId(id)
                    PaperListItem(id = id, storeName = title)
                }
            }
            is CrawlTarget.Search -> {
                onProgress(CrawlProgress(stage = "正在检索试卷列表...", network = stats.copy()))
                client.discover(target.options)
            }
            is CrawlTarget.Resume -> {
                val cp = repository.loadCheckpoint("crawl")
                val opts = SearchOptions(keyword = cp?.keyword, page = cp?.page ?: 1)
                onProgress(CrawlProgress(stage = "从断点恢复列表检索...", network = stats.copy()))
                client.discover(opts)
            }
        }

        val explicitSingle = target is CrawlTarget.PaperIds && target.explicitlyRequested && target.papers.size == 1
        papers.forEachIndexed { idx, paper ->
            currentCoroutineContext().ensureActive()
            onProgress(
                CrawlProgress(
                    stage = "正在获取原卷 PDF (${idx + 1}/${papers.size})",
                    currentPaperTitle = paper.storeName.ifBlank { "试卷 ${paper.id}" },
                    completedPapers = idx,
                    totalPapers = papers.size,
                    summary = summary.copy(),
                    network = stats.copy(),
                ),
            )
            try {
                val (detail, pdf) = client.fetchPdf(paper.id, paper.storeName, explicitSingle)
                val title = detail.storeName.ifBlank { paper.storeName }.ifBlank { "试卷_${paper.id}" }
                val safeTitle = TextNormalizer.safeFileName(title).ifBlank { paper.id }
                val outFile = File(dirs.outputDir, "${paper.id}/$safeTitle.pdf")
                outFile.parentFile?.let { if (!it.exists()) it.mkdirs() }
                File(pdf.localPath).copyTo(outFile, overwrite = true)

                val contentHash = sha256Hex(
                    JSONObject().apply {
                        put("title", detail.storeName)
                        put("date", detail.addTime)
                        put("sourcePdf", pdf.sha256)
                    }.toString(),
                )
                val paperRecord = repository.upsertPaper(
                    PaperRecordInput(
                        remoteId = paper.id,
                        title = title,
                        year = parseYear(title),
                        region = detail.district.ifBlank { null },
                        grade = detail.storeGrade.ifBlank { null },
                        subject = detail.storeSubject.ifBlank { null },
                        examType = detail.storeType.ifBlank { null },
                        sourceUrl = JingshibangRoutes.paperDetailUrl(paper.id, title),
                        contentHash = contentHash,
                    ),
                )
                repository.savePaperDocument(
                    paperId = paperRecord.id,
                    kind = "preview_pdf",
                    sourceUrl = pdf.sourceUrl,
                    localPath = pdf.localPath,
                    sha256 = pdf.sha256,
                    byteSize = pdf.byteSize,
                    pageCount = pdf.pageCount,
                    textLayerPages = pdf.textLayerPages,
                )
                summary.savedPdfs += 1
                summary.pdfPapers += 1
                AppLogger.info(
                    "PDF_SAVED",
                    mapOf("paper" to paper.id, "pages" to pdf.pageCount, "textPages" to pdf.textLayerPages),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: StopCrawlError) {
                throw e
            } catch (e: Throwable) {
                if (explicitSingle) throw e
                summary.failedPdfs += 1
                AppLogger.warn("PDF", mapOf("paper" to paper.id, "saved" to false, "message" to (e.message ?: e.toString())))
            }
        }

        onProgress(
            CrawlProgress(
                stage = "PDF 获取完成",
                completedPapers = papers.size,
                totalPapers = papers.size,
                summary = summary.copy(),
                network = stats.copy(),
            ),
        )
        return CrawlOutcome(
            status = "SUCCESS",
            summary = summary,
            network = stats,
            vision = VisionUsage(),
            message = "已保存 ${summary.savedPdfs} 份原卷 PDF（失败 ${summary.failedPdfs}），AI 请求 0，下载额度消耗 0",
        )
    }

    suspend fun crawlPapers(
        target: CrawlTarget,
        config: CrawlerConfig,
        refresh: Boolean = false,
        onProgress: (CrawlProgress) -> Unit,
    ): CrawlOutcome {
        dirs.ensureAll()
        val token = authManager.requireAuthToken()
        val runId = repository.startCrawlRun()
        val budget = VisionBudgetGuard(config.maxVisionRequestsPerRun, config.maxVisionImagesPerRun)
        val provider = OpenAiVisionProvider(config)
        val vision = VisionExtractor(provider, repository, budget, config.visionPromptVersion)
        val formulaVerifier = FormulaVisionVerifier(vision, dirs)
        val segmenter = PageSegmenter(dirs.questionCropsDir)
        val stats = NetworkStats()
        val summary = CrawlSummary()
        val (client, guard) = newClient(token, config, stats)

        var statusStr = "SUCCESS"
        var keywordForCheckpoint: String? = null
        var pageForCheckpoint = 1

        try {
            val papers: List<PaperListItem> = when (target) {
                is CrawlTarget.PaperIds -> {
                    target.papers.map { (id, title) ->
                        guard.registerPaperId(id)
                        PaperListItem(id = id, storeName = title)
                    }
                }
                is CrawlTarget.Search -> {
                    keywordForCheckpoint = target.options.keyword
                    pageForCheckpoint = target.options.page
                    onProgress(CrawlProgress(stage = "正在检索试卷列表...", network = stats.copy(), vision = budget.usage.copy()))
                    client.discover(target.options)
                }
                is CrawlTarget.Resume -> {
                    val cp = repository.loadCheckpoint("crawl")
                    keywordForCheckpoint = cp?.keyword
                    pageForCheckpoint = cp?.page ?: 1
                    onProgress(CrawlProgress(stage = "正在从断点恢复任务...", network = stats.copy(), vision = budget.usage.copy()))
                    client.discover(SearchOptions(keyword = keywordForCheckpoint, page = pageForCheckpoint))
                }
            }

            val explicitSingle = target is CrawlTarget.PaperIds && target.explicitlyRequested && target.papers.size == 1

            papers.forEachIndexed { paperIdx, paper ->
                currentCoroutineContext().ensureActive()
                summary.scannedPapers += 1
                repository.saveCheckpoint(
                    "crawl",
                    CrawlCheckpoint(
                        keyword = keywordForCheckpoint,
                        page = pageForCheckpoint,
                        paperId = paper.id,
                        previewPage = 0,
                    ),
                )

                val paperTitle = paper.storeName.ifBlank { "试卷 ${paper.id}" }
                onProgress(
                    CrawlProgress(
                        stage = "正在下载并渲染试卷 (${paperIdx + 1}/${papers.size})",
                        currentPaperTitle = paperTitle,
                        completedPapers = paperIdx,
                        totalPapers = papers.size,
                        summary = summary.copy(),
                        network = stats.copy(),
                        vision = budget.usage.copy(),
                    ),
                )

                val opened = client.openPaper(paper.id, paper.storeName, explicitSingle)
                val detail = opened.detail
                val resolvedTitle = detail.storeName.ifBlank { paperTitle }
                val contentHash = sha256Hex(
                    JSONObject().apply {
                        put("title", detail.storeName)
                        put("date", detail.addTime)
                        put("pdf", detail.pdfPaper.isNotBlank())
                        put("answer", detail.pdfAnswer.isNotBlank())
                        put("pages", JSONArray(opened.pages.map { it.sha256 }))
                        put("sourcePdf", opened.pdf.sha256)
                    }.toString(),
                )
                val paperRecord = repository.upsertPaper(
                    PaperRecordInput(
                        remoteId = paper.id,
                        title = resolvedTitle,
                        year = parseYear(resolvedTitle),
                        region = detail.district.ifBlank { null },
                        grade = detail.storeGrade.ifBlank { null },
                        subject = detail.storeSubject.ifBlank { null },
                        examType = detail.storeType.ifBlank { null },
                        sourceUrl = JingshibangRoutes.paperDetailUrl(paper.id, resolvedTitle),
                        contentHash = contentHash,
                    ),
                )
                if (paperRecord.created) summary.newPapers += 1 else summary.existingPapers += 1

                summary.pdfPapers += 1
                repository.savePaperDocument(
                    paperId = paperRecord.id,
                    kind = "preview_pdf",
                    sourceUrl = opened.pdf.sourceUrl,
                    localPath = opened.pdf.localPath,
                    sha256 = opened.pdf.sha256,
                    byteSize = opened.pdf.byteSize,
                    pageCount = opened.pdf.pageCount,
                    textLayerPages = opened.pdf.textLayerPages,
                )
                for (pg in opened.pages) {
                    repository.savePaperPage(
                        paperId = paperRecord.id,
                        pageNo = pg.pageNo,
                        localPath = pg.localPath,
                        sha256 = pg.sha256,
                        width = pg.width,
                        height = pg.height,
                    )
                    if (pg.cached) summary.pageCacheHits += 1
                }

                if (!refresh && !paperRecord.created && !paperRecord.changed && repository.paperQuestionCount(paperRecord.id) > 0) {
                    AppLogger.info("PAPER", mapOf("paper" to paper.id, "cached" to true, "reason" to "content-hash-unchanged"))
                    repository.saveCheckpoint(
                        "crawl",
                        CrawlCheckpoint(
                            keyword = keywordForCheckpoint,
                            page = pageForCheckpoint,
                            paperId = paper.id,
                            previewPage = opened.pages.size,
                        ),
                    )
                    return@forEachIndexed
                }

                val inferredSubject = BeijingSyllabus.inferSubject(detail.storeSubject, resolvedTitle)
                val pageTexts = opened.pages.mapNotNull { it.text }
                val reliableCount = pageTexts.count { it.reliable }

                // Text-only AI extraction is ONLY safe for pure-prose English PDFs.
                // Math / Physics / Chemistry / Biology PDFs embed chemical formulas & equations as raster images,
                // so they MUST go through the Multimodal Vision + PDF Text Hint pipeline below!
                val shouldUseAiTextClean = config.isAiConfigured &&
                    inferredSubject == "英语" &&
                    config.pdfTextMode != PdfTextMode.OFF &&
                    reliableCount >= 1
                if (shouldUseAiTextClean) {
                    try {
                        val syllabusNodes = studyRepository.listKnowledgeNodes(inferredSubject)
                        val aiProcessed = AiPaperProcessor(config).processPages(
                            paperTitle = resolvedTitle,
                            subject = inferredSubject,
                            pages = pageTexts,
                            syllabusNodes = syllabusNodes,
                            onProgress = { msg ->
                                onProgress(
                                    CrawlProgress(
                                        stage = msg,
                                        currentPaperTitle = resolvedTitle,
                                        completedPapers = paperIdx,
                                        totalPapers = papers.size,
                                        summary = summary.copy(),
                                        network = stats.copy(),
                                        vision = budget.usage.copy(),
                                    ),
                                )
                            },
                        )
                        if (aiProcessed.questions.isNotEmpty()) {
                            onProgress(
                                CrawlProgress(
                                    stage = "正在裁剪并关联原卷题图与实验装置图...",
                                    currentPaperTitle = resolvedTitle,
                                    completedPapers = paperIdx,
                                    totalPapers = papers.size,
                                    summary = summary.copy(),
                                    network = stats.copy(),
                                    vision = budget.usage.copy(),
                                ),
                            )
                            val visualSlices = if (inferredSubject != "英语" || aiProcessed.questions.any { it.hasImage }) {
                                extractVisualSlicesForPaper(paper.id, opened.pages, config)
                            } else {
                                emptyList()
                            }
                            persistAiProcessedPaper(
                                paperId = paperRecord.id,
                                paperRemoteId = paper.id,
                                paperTitle = resolvedTitle,
                                aiProcessed = aiProcessed,
                                visualSlices = visualSlices,
                                summary = summary,
                                replaceExisting = true,
                            )
                            AppLogger.info(
                                "AI_PAPER_CLEAN",
                                mapOf(
                                    "paper" to paper.id,
                                    "passages" to aiProcessed.passages.size,
                                    "questions" to aiProcessed.questions.size,
                                    "aiRequests" to aiProcessed.aiRequests,
                                ),
                            )
                            return@forEachIndexed
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        AppLogger.warn("AI_PAPER_CLEAN", mapOf("paper" to paper.id, "fallback" to true, "error" to (e.message ?: e.toString())))
                    }
                }

                val extractedAnswers = AnswerExtractor.extract(pageTexts)
                AppLogger.info("ANSWER_EXTRACT", mapOf("paper" to paper.id, "answers" to extractedAnswers.size))

                // Offline fallback (when DeepSeek is not configured): local regex English parser
                if (inferredSubject == "英语" && config.pdfTextMode != PdfTextMode.OFF && reliableCount >= 2) {
                    val englishPassages = EnglishPaperParser.parse(pageTexts)
                    val totalEngQs = englishPassages.sumOf { it.questions.size }
                    if (totalEngQs >= 4) {
                        AppLogger.info("ENGLISH_PARSER", mapOf("paper" to paper.id, "passages" to englishPassages.size, "questions" to totalEngQs))
                        repository.inTransaction {
                            if (!paperRecord.created) {
                                repository.replacePaperSources(paperRecord.id)
                                studyRepository.clearPassagesForPaper(paperRecord.id)
                            }
                            for (p in englishPassages) {
                                val passageId = studyRepository.upsertPassageGroup(
                                    paperId = paperRecord.id,
                                    sectionType = p.sectionType,
                                    label = p.label,
                                    title = p.title,
                                    paragraphs = p.paragraphs,
                                    passageText = p.passageText,
                                )
                                for (pq in p.questions) {
                                    val saved = repository.saveQuestion(
                                        paperId = paperRecord.id,
                                        question = pq.question,
                                        sourcePages = emptyList(),
                                        cropPath = null,
                                        finalConfidence = pq.question.confidence,
                                        imageHashes = emptyList(),
                                        extractionMethod = "pdf_text",
                                    )
                                    val meta = BeijingSyllabus.inferQuestionMeta(
                                        subject = "英语",
                                        paperTitle = resolvedTitle,
                                        questionType = pq.question.type,
                                        stemMarkdown = pq.question.stemMarkdown,
                                        optionsCount = pq.question.options.size,
                                        hasImages = false,
                                        explicitSubType = pq.subType,
                                    )
                                    val ans = pq.answer ?: extractedAnswers[pq.question.number]?.answer?.takeIf { it.isNotBlank() }
                                    val ana = pq.analysis ?: extractedAnswers[pq.question.number]?.analysis
                                    studyRepository.updateQuestionStudyMetadata(
                                        questionId = saved.id,
                                        answer = ans,
                                        analysis = ana,
                                        answerSource = if (!ans.isNullOrBlank()) AnswerSource.PAPER else null,
                                        difficultyLevel = meta.difficultyLevel,
                                        subType = meta.subType,
                                        scratchpadLevel = meta.scratchpadLevel,
                                        estimatedSec = meta.estimatedSec,
                                        passageId = passageId,
                                        subIndex = pq.subIndex,
                                        blankHint = pq.blankHint,
                                    )
                                    studyRepository.setQuestionTags(saved.id, meta.nodeCodes, meta.difficultyLevel, meta.sourceTier)
                                    summary.scannedQuestions += 1
                                    summary.textOnlyQuestions += 1
                                    if (saved.duplicate) summary.duplicates += 1 else summary.newQuestions += 1
                                }
                            }
                        }
                        return@forEachIndexed
                    }
                }

                val pending = mutableListOf<PendingSave>()
                val plan = planFromTextLayer(opened.pages, paper.id, config)

                for (pg in opened.pages) {
                    currentCoroutineContext().ensureActive()
                    val ansBound = plan?.answerBoundary
                    if (ansBound != null && (pg.pageNo > ansBound.pageNo || (pg.pageNo == ansBound.pageNo && plan.regions.none { it.pageNo == pg.pageNo }))) {
                        break
                    }

                    onProgress(
                        CrawlProgress(
                            stage = "正在解析题面 (${paperIdx + 1}/${papers.size})",
                            currentPaperTitle = resolvedTitle,
                            completedPapers = paperIdx,
                            totalPapers = papers.size,
                            currentPage = pg.pageNo,
                            totalPages = opened.pages.size,
                            summary = summary.copy(),
                            network = stats.copy(),
                            vision = budget.usage.copy(),
                        ),
                    )

                    val items = preparePageItems(pg, paper.id, plan, segmenter, config)
                    val pageExtractions = mutableListOf<PageExtraction>()
                    var answerPageDetected = false

                    for (item in items) {
                        currentCoroutineContext().ensureActive()
                        val scored = if (item.textQuestion != null) {
                            mutableListOf(vision.score(item.textQuestion))
                        } else {
                            try {
                                vision.extract(listOf(item.buffer), paper.id, pg.pageNo, item.textHint).toMutableList()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: StopCrawlError) {
                                throw e
                            } catch (e: Throwable) {
                                AppLogger.warn("VISION_CROP", mapOf("page" to pg.pageNo, "error" to (e.message ?: e.toString())))
                                mutableListOf()
                            }
                        }
                        if (scored.isEmpty()) continue
                        pageExtractions.add(PageExtraction(item, scored))
                        if (looksLikeAnswerMaterial(scored)) {
                            answerPageDetected = true
                            break
                        }
                    }

                    val allPageQuestions = pageExtractions.flatMap { it.scored }
                    if (answerPageDetected || looksLikeAnswerMaterial(allPageQuestions)) {
                        AppLogger.info("PREVIEW", mapOf("paper" to paper.id, "answerSectionAtPage" to pg.pageNo, "action" to "stop-before-persist"))
                        break
                    }

                    repairAdjacentChoiceBoundaries(pageExtractions, vision, paper.id, pg.pageNo)
                    repairIncompleteCrossPageChoice(pending, pageExtractions, vision, paper.id, pg.pageNo)

                    for (extraction in pageExtractions) {
                        val verifiedList = if (extraction.item.method == "pdf_text") {
                            extraction.scored
                        } else {
                            try {
                                vision.verifyLowConfidence(
                                    listOf(extraction.item.buffer),
                                    paper.id,
                                    pg.pageNo,
                                    extraction.scored,
                                    extraction.item.textHint,
                                )
                            } catch (_: Throwable) {
                                AppLogger.warn("VISION", mapOf("page" to pg.pageNo, "verify" to "failed", "action" to "retain-needs-review"))
                                extraction.scored.map { s ->
                                    s.copy(
                                        finalConfidence = min(s.finalConfidence, 0.79),
                                        question = s.question.copy(
                                            uncertainRegions = s.question.uncertainRegions + "secondary verification failed",
                                        ),
                                    )
                                }
                            }
                        }

                        for (rawItem in verifiedList) {
                            var item = rawItem
                            var formulaReview: FormulaReviewResult? = null
                            if (item.formulaIssues.isNotEmpty()) {
                                try {
                                    val review = formulaVerifier.verifyCenterRegion(
                                        extraction.item.cropPath,
                                        paper.id,
                                        item.question.number,
                                        pg.pageNo,
                                    )
                                    formulaReview = FormulaReviewResult(
                                        cropPath = review.cropPath,
                                        formula = review.formula,
                                        confidence = review.confidence,
                                        issues = item.formulaIssues,
                                    )
                                    item = item.copy(finalConfidence = min(item.finalConfidence, review.confidence))
                                    AppLogger.info("FORMULA", mapOf("q" to item.question.number, "localReview" to true, "confidence" to review.confidence))
                                } catch (_: Throwable) {
                                    item = item.copy(
                                        finalConfidence = min(item.finalConfidence, 0.79),
                                        question = item.question.copy(
                                            uncertainRegions = item.question.uncertainRegions + "local formula verification failed",
                                        ),
                                    )
                                    AppLogger.warn("FORMULA", mapOf("q" to item.question.number, "localReview" to "failed", "action" to "needs-review"))
                                }
                            }
                            appendPending(pending, item, pg.pageNo, extraction.item, formulaReview)
                        }
                    }

                    repository.saveCheckpoint(
                        "crawl",
                        CrawlCheckpoint(
                            keyword = keywordForCheckpoint,
                            page = pageForCheckpoint,
                            paperId = paper.id,
                            previewPage = pg.pageNo,
                        ),
                    )
                    if (plan?.answerBoundary?.pageNo == pg.pageNo) {
                        AppLogger.info(
                            "PREVIEW",
                            mapOf(
                                "paper" to paper.id,
                                "answerSectionAtPage" to pg.pageNo,
                                "reason" to plan.answerBoundary!!.reason,
                                "action" to "stop-after-question-regions",
                            ),
                        )
                        break
                    }
                }

                currentCoroutineContext().ensureActive()
                if (pending.isEmpty()) {
                    throw IllegalStateException("试卷 ${paper.id} 未能识别出任何题目页面")
                }
                runCatching {
                    assertCompleteNumericSequence(pending.map { it.scored.question.number })
                }.onFailure { e ->
                    AppLogger.warn("VALIDATION", mapOf("paper" to paper.id, "sequence" to (e.message ?: e.toString())))
                }
                runCatching {
                    assertChoiceOptionsComplete(pending.map { it.scored.question })
                }.onFailure { e ->
                    AppLogger.warn("VALIDATION", mapOf("paper" to paper.id, "options" to (e.message ?: e.toString())))
                }

                val prepared = pending.map { item ->
                    val (updatedQuestion, assets) = materializeQuestionAssets(item.scored.question, item.cropPath, item.figures)
                    item.scored = item.scored.copy(question = updatedQuestion)
                    item to assets
                }

                // Extract clean answer map + run AI post-clean & question<->analysis consistency verification
                val aiAnswerMap = if (config.isAiConfigured && pageTexts.isNotEmpty()) {
                    AiPaperProcessor(config).extractAnswersFromPages(
                        paperTitle = resolvedTitle,
                        subject = inferredSubject,
                        pages = pageTexts,
                        onProgress = { msg ->
                            onProgress(
                                CrawlProgress(
                                    stage = msg,
                                    currentPaperTitle = resolvedTitle,
                                    completedPapers = paperIdx,
                                    totalPapers = papers.size,
                                    summary = summary.copy(),
                                    network = stats.copy(),
                                    vision = budget.usage.copy(),
                                ),
                            )
                        },
                    )
                } else {
                    emptyMap()
                }
                val visionCleanedMap = if (config.isAiConfigured && prepared.isNotEmpty()) {
                    onProgress(
                        CrawlProgress(
                            stage = "DeepSeek AI 正在清洗 OCR 题面并核验解析一致性...",
                            currentPaperTitle = resolvedTitle,
                            completedPapers = paperIdx,
                            totalPapers = papers.size,
                            summary = summary.copy(),
                            network = stats.copy(),
                            vision = budget.usage.copy(),
                        ),
                    )
                    AiPaperProcessor(config).cleanVisionQuestions(
                        paperTitle = resolvedTitle,
                        subject = inferredSubject,
                        questions = prepared.map { it.first.scored.question },
                        syllabusNodes = studyRepository.listKnowledgeNodes(inferredSubject),
                        candidateAnswers = aiAnswerMap,
                    )
                } else {
                    emptyMap()
                }

                val savedPairs = repository.inTransaction {
                    if (!paperRecord.created) {
                        repository.replacePaperSources(paperRecord.id)
                        studyRepository.clearPassagesForPaper(paperRecord.id)
                    }
                    prepared.map { (item, assets) ->
                        val aiCleaned = visionCleanedMap[item.scored.question.number]
                        val cleanQuestion = if (aiCleaned != null) {
                            item.scored.question.copy(
                                type = aiCleaned.questionType,
                                stemMarkdown = aiCleaned.stemMarkdown,
                                options = aiCleaned.options.ifEmpty { item.scored.question.options },
                            )
                        } else {
                            item.scored.question
                        }
                        // Ensure apparatus grids (A/B/C/D each have a figure) or image-dependent questions always carry crisp visuals
                        val cropFile = File(item.cropPath)
                        val effectiveAssets: List<Pair<String, String>> = when {
                            cleanQuestion.options.size >= 2 && item.figures.size >= 3 && cropFile.exists() -> {
                                listOf(cropFile.absolutePath to sha256Hex(cropFile.readBytes()))
                            }
                            assets.isNotEmpty() -> assets
                            aiCleaned?.hasImage == true && cropFile.exists() -> {
                                listOf(cropFile.absolutePath to sha256Hex(cropFile.readBytes()))
                            }
                            else -> emptyList()
                        }
                        val saved = repository.saveQuestion(
                            paperId = paperRecord.id,
                            question = cleanQuestion,
                            sourcePages = item.sourcePages,
                            cropPath = item.cropPath,
                            finalConfidence = item.scored.finalConfidence,
                            imageHashes = effectiveAssets.map { it.second },
                            extractionMethod = if (aiCleaned != null) "vision+ai_cleaned" else item.method,
                        )
                        for ((localPath, assetHash) in effectiveAssets) {
                            repository.saveAsset(
                                questionId = saved.id,
                                localPath = localPath,
                                sha256 = assetHash,
                                mimeType = "image/png",
                            )
                        }
                        item.formulaReview?.let { fr ->
                            repository.saveFormulaReview(
                                questionId = saved.id,
                                cropPath = fr.cropPath,
                                formulaMarkdown = fr.formula,
                                confidence = fr.confidence,
                                issues = fr.issues,
                            )
                        }
                        val fallbackAns = aiAnswerMap[cleanQuestion.number] ?: extractedAnswers[cleanQuestion.number]?.let {
                            com.jingshibang.crawler.ai.AiAnswerEntry(it.answer, it.analysis)
                        }
                        val meta = BeijingSyllabus.inferQuestionMeta(
                            subject = inferredSubject,
                            paperTitle = resolvedTitle,
                            questionType = cleanQuestion.type,
                            stemMarkdown = cleanQuestion.stemMarkdown,
                            optionsCount = cleanQuestion.options.size,
                            hasImages = effectiveAssets.isNotEmpty(),
                            explicitSubType = aiCleaned?.subType,
                        )
                        // Honor AI consistency check: if aiCleaned exists and explicitly nulled mismatched answer/analysis, do NOT resurrect mismatched fallback!
                        val finalAns = if (aiCleaned != null) aiCleaned.answer else fallbackAns?.answer?.takeIf { it.isNotBlank() }
                        val finalAna = if (aiCleaned != null) aiCleaned.analysis else fallbackAns?.analysis
                        studyRepository.updateQuestionStudyMetadata(
                            questionId = saved.id,
                            answer = finalAns,
                            analysis = finalAna,
                            answerSource = if (!finalAns.isNullOrBlank()) AnswerSource.PAPER else null,
                            difficultyLevel = aiCleaned?.difficultyLevel ?: meta.difficultyLevel,
                            subType = aiCleaned?.subType ?: meta.subType,
                            scratchpadLevel = aiCleaned?.scratchpadLevel ?: meta.scratchpadLevel,
                            estimatedSec = aiCleaned?.estimatedSec ?: meta.estimatedSec,
                            blankHint = aiCleaned?.blankHint,
                        )
                        studyRepository.setQuestionTags(
                            saved.id,
                            aiCleaned?.nodeCodes?.takeIf { it.isNotEmpty() } ?: meta.nodeCodes,
                            aiCleaned?.difficultyLevel ?: meta.difficultyLevel,
                            meta.sourceTier,
                        )
                        item to saved
                    }
                }

                for ((item, saved) in savedPairs) {
                    summary.scannedQuestions += 1
                    if (saved.duplicate) summary.duplicates += 1 else summary.newQuestions += 1
                    if (item.method == "pdf_text") summary.textOnlyQuestions += 1
                    AppLogger.info(
                        "QUESTION",
                        mapOf(
                            "number" to item.scored.question.number,
                            "method" to item.method,
                            "duplicate" to saved.duplicate,
                            "hash" to saved.contentHash.take(12),
                        ),
                    )
                }
            }

            repository.clearCheckpoint("crawl")
        } catch (e: CancellationException) {
            statusStr = "STOPPED"
            AppLogger.warn("CHECKPOINT", mapOf("reason" to "CANCELLED"))
            saveRunRecords(runId, summary, stats, budget.usage, statusStr)
            throw e
        } catch (e: Throwable) {
            statusStr = "FAILED"
            saveRunRecords(runId, summary, stats, budget.usage, statusStr, failedExtra = 1)
            throw e
        }

        saveRunRecords(runId, summary, stats, budget.usage, statusStr)
        onProgress(
            CrawlProgress(
                stage = "采集完成",
                completedPapers = summary.scannedPapers,
                totalPapers = summary.scannedPapers,
                summary = summary.copy(),
                network = stats.copy(),
                vision = budget.usage.copy(),
            ),
        )
        return CrawlOutcome(
            status = statusStr,
            summary = summary,
            network = stats,
            vision = budget.usage,
            message = "完成 ${summary.scannedPapers} 份试卷：新增题目 ${summary.newQuestions}（PDF 直出 ${summary.textOnlyQuestions}），重复 ${summary.duplicates}，AI 请求 ${budget.usage.requests}",
        )
    }

    /**
     * Re-cleans and re-structures an already locally cached PDF paper using DeepSeek AI
     * (zero Jingshibang network requests; works offline from the cached PDF).
     */
    suspend fun recleanLocalPaper(
        paperRemoteId: String,
        config: CrawlerConfig,
        onProgress: (CrawlProgress) -> Unit,
    ): CrawlOutcome {
        config.assertAiConfigured()
        dirs.ensureAll()
        val paper = repository.getPaperByRemoteId(paperRemoteId)
            ?: throw IllegalStateException("本地未找到试卷 $paperRemoteId")
        val pdfPath = paper.pdfPath?.takeIf { it.isNotBlank() && File(it).exists() }
            ?: throw IllegalStateException("该试卷未缓存原卷 PDF，请先获取原卷 PDF 或重新采集")

        val summary = CrawlSummary(scannedPapers = 1, pdfPapers = 1)
        val subject = BeijingSyllabus.inferSubject(paper.subject, paper.title)
        val syllabusNodes = studyRepository.listKnowledgeNodes(subject)

        onProgress(
            CrawlProgress(
                stage = "正在读取本地 PDF 文字层...",
                currentPaperTitle = paper.title,
                completedPapers = 0,
                totalPapers = 1,
                summary = summary.copy(),
            ),
        )

        val pageTexts = mutableListOf<com.jingshibang.crawler.model.PdfPageText>()
        val renderedPages = mutableListOf<CapturedPage>()
        val needRenderForFigures = subject != "英语"
        val pageDir = File(dirs.rawPagesDir, paperRemoteId)
        if (needRenderForFigures && !pageDir.exists()) pageDir.mkdirs()

        pdfOpener.open(File(pdfPath)).use { doc ->
            for (pageNo in 1..doc.pageCount) {
                currentCoroutineContext().ensureActive()
                val pt = doc.extractText(pageNo, config.pdfRenderScale)
                pageTexts.add(pt)
                if (needRenderForFigures) {
                    val pageFile = File(pageDir, "page-${pageNo.toString().padStart(3, '0')}.png")
                    val width: Int
                    val height: Int
                    val sha: String
                    if (pageFile.exists() && pageFile.length() > 0L) {
                        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeFile(pageFile.absolutePath, opts)
                        width = opts.outWidth.coerceAtLeast(1)
                        height = opts.outHeight.coerceAtLeast(1)
                        sha = sha256Hex(pageFile.readBytes())
                    } else {
                        val rendered = doc.renderPage(pageNo, config.pdfRenderScale)
                        atomicWriteBytes(pageFile, rendered.pngBytes)
                        width = rendered.width
                        height = rendered.height
                        sha = sha256Hex(rendered.pngBytes)
                    }
                    renderedPages.add(
                        CapturedPage(
                            pageNo = pageNo,
                            localPath = pageFile.absolutePath,
                            sha256 = sha,
                            width = width,
                            height = height,
                            cached = true,
                            text = pt,
                        ),
                    )
                }
            }
        }
        val reliableCount = pageTexts.count { it.reliable }
        val processor = AiPaperProcessor(config)

        // Science / Math papers (Physics, Chemistry, Biology, Math) embed formulas & diagrams as images inside PDFs.
        // Run Multimodal Vision (deepseek-flash) + PDF text hint + exact figure cropping + consistency verification!
        if (subject != "英语") {
            config.assertVisionConfigured()
            val budget = VisionBudgetGuard(config.maxVisionRequestsPerRun, config.maxVisionImagesPerRun)
            val provider = OpenAiVisionProvider(config)
            val vision = VisionExtractor(provider, repository, budget, config.visionPromptVersion)
            val segmenter = PageSegmenter(dirs.questionCropsDir)
            val plan = planFromTextLayer(renderedPages, paperRemoteId, config)
            val pending = mutableListOf<PendingSave>()

            for (pg in renderedPages) {
                currentCoroutineContext().ensureActive()
                val ansBound = plan?.answerBoundary
                if (ansBound != null && (pg.pageNo > ansBound.pageNo || (pg.pageNo == ansBound.pageNo && plan.regions.none { it.pageNo == pg.pageNo }))) {
                    break
                }
                onProgress(
                    CrawlProgress(
                        stage = "DeepSeek 多模态视觉识题 (${pg.pageNo}/${renderedPages.size}页)...",
                        currentPaperTitle = paper.title,
                        completedPapers = 0,
                        totalPapers = 1,
                        currentPage = pg.pageNo,
                        totalPages = renderedPages.size,
                        summary = summary.copy(),
                        vision = budget.usage.copy(),
                    ),
                )
                val items = preparePageItems(pg, paperRemoteId, plan, segmenter, config)
                val pageExtractions = mutableListOf<PageExtraction>()
                var answerPageDetected = false
                for (item in items) {
                    currentCoroutineContext().ensureActive()
                    val scored = if (item.textQuestion != null) {
                        mutableListOf(vision.score(item.textQuestion))
                    } else {
                        try {
                            vision.extract(listOf(item.buffer), paperRemoteId, pg.pageNo, item.textHint).toMutableList()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: StopCrawlError) {
                            throw e
                        } catch (e: Throwable) {
                            AppLogger.warn("VISION_CROP", mapOf("page" to pg.pageNo, "error" to (e.message ?: e.toString())))
                            mutableListOf()
                        }
                    }
                    if (scored.isEmpty()) continue
                    pageExtractions.add(PageExtraction(item, scored))
                    if (looksLikeAnswerMaterial(scored)) {
                        answerPageDetected = true
                        break
                    }
                }
                if (answerPageDetected || looksLikeAnswerMaterial(pageExtractions.flatMap { it.scored })) break
                repairAdjacentChoiceBoundaries(pageExtractions, vision, paperRemoteId, pg.pageNo)
                repairIncompleteCrossPageChoice(pending, pageExtractions, vision, paperRemoteId, pg.pageNo)
                for (extraction in pageExtractions) {
                    for (rawItem in extraction.scored) {
                        appendPending(pending, rawItem, pg.pageNo, extraction.item, null)
                    }
                }
            }

            val filteredPending = pending.filterNot { item ->
                isContinuationOrUncertainNumber(item.scored.question.number) &&
                    isUncertainPlaceholderStem(item.scored.question.stemMarkdown)
            }
            if (filteredPending.isEmpty()) {
                throw IllegalStateException("视觉模型未能从该 PDF 中提取出有效题目")
            }

            val prepared = filteredPending.map { item ->
                val (updatedQuestion, assets) = materializeQuestionAssets(item.scored.question, item.cropPath, item.figures)
                item.scored = item.scored.copy(question = updatedQuestion)
                item to assets
            }
            val aiAnswerMap = processor.extractAnswersFromPages(
                paperTitle = paper.title,
                subject = subject,
                pages = pageTexts,
                onProgress = { msg ->
                    onProgress(CrawlProgress(stage = msg, currentPaperTitle = paper.title, totalPapers = 1, vision = budget.usage.copy()))
                },
            )
            onProgress(CrawlProgress(stage = "DeepSeek AI 正在核验题干↔解析一致性与标签...", currentPaperTitle = paper.title, totalPapers = 1, vision = budget.usage.copy()))
            val cleanedMap = processor.cleanVisionQuestions(
                paperTitle = paper.title,
                subject = subject,
                questions = prepared.map { it.first.scored.question },
                syllabusNodes = syllabusNodes,
                candidateAnswers = aiAnswerMap,
            )

            val tier = BeijingSyllabus.inferPaperTier(paper.title)
            repository.inTransaction {
                repository.replacePaperSources(paper.id)
                studyRepository.clearPassagesForPaper(paper.id)
                for ((item, assets) in prepared) {
                    val aiCleaned = cleanedMap[item.scored.question.number]
                    val cleanQ = if (aiCleaned != null) {
                        item.scored.question.copy(
                            type = aiCleaned.questionType,
                            stemMarkdown = aiCleaned.stemMarkdown,
                            options = aiCleaned.options.ifEmpty { item.scored.question.options },
                        )
                    } else {
                        item.scored.question
                    }
                    val cropFile = File(item.cropPath)
                    val mentionsFigure = Regex("""如图|下图|上图|图示|示意图|流程|装置|曲线|图像|表格|如下表|见图""").containsMatchIn(cleanQ.stemMarkdown)
                    val effectiveAssets: List<Pair<String, String>> = when {
                        cleanQ.options.size >= 2 && item.figures.size >= 3 && cropFile.exists() && item.planned -> {
                            listOf(cropFile.absolutePath to sha256Hex(cropFile.readBytes()))
                        }
                        assets.isNotEmpty() -> assets
                        (aiCleaned?.hasImage == true || mentionsFigure) && cropFile.exists() && item.planned -> {
                            listOf(cropFile.absolutePath to sha256Hex(cropFile.readBytes()))
                        }
                        else -> emptyList()
                    }
                    val saved = repository.saveQuestion(
                        paperId = paper.id,
                        question = cleanQ,
                        sourcePages = item.sourcePages,
                        cropPath = item.cropPath,
                        finalConfidence = item.scored.finalConfidence,
                        imageHashes = effectiveAssets.map { it.second },
                        extractionMethod = "vision+ai_cleaned",
                    )
                    for ((localPath, assetHash) in effectiveAssets) {
                        repository.saveAsset(
                            questionId = saved.id,
                            localPath = localPath,
                            sha256 = assetHash,
                            mimeType = "image/png",
                        )
                    }
                    val meta = BeijingSyllabus.inferQuestionMeta(
                        subject = subject,
                        paperTitle = paper.title,
                        questionType = cleanQ.type,
                        stemMarkdown = cleanQ.stemMarkdown,
                        optionsCount = cleanQ.options.size,
                        hasImages = effectiveAssets.isNotEmpty(),
                        explicitSubType = aiCleaned?.subType,
                    )
                    val finalAns = if (aiCleaned != null) aiCleaned.answer else aiAnswerMap[cleanQ.number]?.answer
                    val finalAna = if (aiCleaned != null) aiCleaned.analysis else aiAnswerMap[cleanQ.number]?.analysis
                    studyRepository.updateQuestionStudyMetadata(
                        questionId = saved.id,
                        answer = finalAns,
                        analysis = finalAna,
                        answerSource = if (!finalAns.isNullOrBlank()) AnswerSource.PAPER else null,
                        difficultyLevel = aiCleaned?.difficultyLevel ?: meta.difficultyLevel,
                        subType = aiCleaned?.subType ?: meta.subType,
                        scratchpadLevel = aiCleaned?.scratchpadLevel ?: meta.scratchpadLevel,
                        estimatedSec = aiCleaned?.estimatedSec ?: meta.estimatedSec,
                        blankHint = null,
                    )
                    studyRepository.setQuestionTags(
                        saved.id,
                        aiCleaned?.nodeCodes?.takeIf { it.isNotEmpty() } ?: meta.nodeCodes,
                        aiCleaned?.difficultyLevel ?: meta.difficultyLevel,
                        tier,
                    )
                    summary.scannedQuestions += 1
                    if (saved.duplicate) summary.duplicates += 1 else summary.newQuestions += 1
                }
            }
            return CrawlOutcome(
                status = "SUCCESS",
                summary = summary,
                network = NetworkStats(),
                vision = budget.usage,
                message = "多模态视觉精洗完成：入库 ${prepared.size} 道公式精准、配图完整且解析一致的题目（视觉调用 ${budget.usage.requests} 次）",
            )
        }

        if (reliableCount == 0) {
            throw IllegalStateException("该英语 PDF 无内嵌文字层（纯扫描图片），请在右上角菜单点击「重新采集整卷」走多模态视觉识别")
        }

        val aiProcessed = processor.processPages(
            paperTitle = paper.title,
            subject = subject,
            pages = pageTexts,
            syllabusNodes = syllabusNodes,
            onProgress = { msg ->
                onProgress(
                    CrawlProgress(
                        stage = msg,
                        currentPaperTitle = paper.title,
                        completedPapers = 0,
                        totalPapers = 1,
                        summary = summary.copy(),
                    ),
                )
            },
        )
        if (aiProcessed.questions.isEmpty()) {
            throw IllegalStateException("DeepSeek AI 未能从该 PDF 中提取出有效题目，请检查 PDF 内容或尝试视觉重采")
        }

        val visualSlices = if (renderedPages.isNotEmpty() || aiProcessed.questions.any { it.hasImage }) {
            onProgress(
                CrawlProgress(
                    stage = "正在裁剪原卷题图与实验装置图...",
                    currentPaperTitle = paper.title,
                    completedPapers = 0,
                    totalPapers = 1,
                    summary = summary.copy(),
                ),
            )
            extractVisualSlicesForPaper(paperRemoteId, renderedPages, config)
        } else {
            emptyList()
        }

        persistAiProcessedPaper(
            paperId = paper.id,
            paperRemoteId = paperRemoteId,
            paperTitle = paper.title,
            aiProcessed = aiProcessed,
            visualSlices = visualSlices,
            summary = summary,
            replaceExisting = true,
        )

        val visionUsage = VisionUsage(requests = aiProcessed.aiRequests)
        onProgress(
            CrawlProgress(
                stage = "AI 深度清洗完成",
                currentPaperTitle = paper.title,
                completedPapers = 1,
                totalPapers = 1,
                summary = summary.copy(),
                vision = visionUsage,
            ),
        )
        AppLogger.info(
            "AI_RECLEAN_DONE",
            mapOf(
                "paper" to paperRemoteId,
                "passages" to aiProcessed.passages.size,
                "questions" to aiProcessed.questions.size,
                "aiRequests" to aiProcessed.aiRequests,
            ),
        )
        return CrawlOutcome(
            status = "SUCCESS",
            summary = summary,
            network = NetworkStats(),
            vision = visionUsage,
            message = "AI 清洗完成：入库 ${aiProcessed.questions.size} 道干净题目、${aiProcessed.passages.size} 篇语篇（调用 DeepSeek ${aiProcessed.aiRequests} 次）",
        )
    }

    private data class QuestionVisualSlice(
        val pageNo: Int,
        val questionNo: String,
        val regionText: String,
        val cropPath: String,
        val cropHash: String,
        val figureAssets: List<Pair<String, String>>,
        val residualInkRatio: Double,
    )

    private fun extractVisualSlicesForPaper(
        paperRemoteId: String,
        pages: List<CapturedPage>,
        config: CrawlerConfig,
    ): List<QuestionVisualSlice> {
        if (pages.isEmpty()) return emptyList()
        val plan = planFromTextLayer(pages, paperRemoteId, config) ?: return emptyList()
        val cropDir = File(dirs.questionCropsDir, paperRemoteId).apply { if (!exists()) mkdirs() }
        val assetDir = File(dirs.assetsDir, paperRemoteId).apply { if (!exists()) mkdirs() }
        val slices = mutableListOf<QuestionVisualSlice>()

        for (page in pages) {
            if (plan.answerBoundary != null && page.pageNo > plan.answerBoundary!!.pageNo) break
            val regions = plan.regions.filter { it.pageNo == page.pageNo }
            if (regions.isEmpty()) continue
            val pageFile = File(page.localPath)
            if (!pageFile.exists()) continue
            val bmp = BitmapFactory.decodeFile(pageFile.absolutePath) ?: continue
            try {
                val raster = RegionRaster.bitmapToGreyRaster(bmp)
                for (region in regions) {
                    val regionItems = region.lines.flatMap { it.items }
                    val analysis = RegionRaster.analyzeRegion(raster, region.top, region.bottom, regionItems)
                    if (analysis.empty) continue

                    val padding = (14.0 * config.pdfRenderScale / 2.0).roundToInt()
                    val top = max(0, analysis.top - padding)
                    val bottom = min(raster.height, analysis.bottom + padding)
                    val cropHeight = bottom - top
                    if (cropHeight <= 0) continue

                    val contSuffix = if (region.continuesFromPreviousPage) "-cont" else ""
                    val cropFile = File(
                        cropDir,
                        "$paperRemoteId-p${page.pageNo.toString().padStart(3, '0')}-q${region.questionNo.padStart(2, '0')}$contSuffix.png",
                    )
                    val sub = Bitmap.createBitmap(bmp, 0, top, raster.width, cropHeight)
                    val cropBytes: ByteArray
                    try {
                        val out = ByteArrayOutputStream()
                        sub.compress(Bitmap.CompressFormat.PNG, 100, out)
                        cropBytes = out.toByteArray()
                        FileOutputStream(cropFile).use { it.write(cropBytes) }
                    } finally {
                        sub.recycle()
                    }
                    val cropHash = sha256Hex(cropBytes)

                    val figAssets = mutableListOf<Pair<String, String>>()
                    for ((fIdx, box) in analysis.figures.withIndex()) {
                        val x = box.left.coerceIn(0, bmp.width - 1)
                        val y = box.top.coerceIn(0, bmp.height - 1)
                        val w = min(box.right - box.left, bmp.width - x)
                        val h = min(box.bottom - box.top, bmp.height - y)
                        if (w < 24 || h < 24) continue
                        val fBmp = Bitmap.createBitmap(bmp, x, y, w, h)
                        val fBytes: ByteArray
                        try {
                            val out = ByteArrayOutputStream()
                            fBmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                            fBytes = out.toByteArray()
                        } finally {
                            fBmp.recycle()
                        }
                        val fHash = sha256Hex(fBytes)
                        val fFile = File(
                            assetDir,
                            "$paperRemoteId-p${page.pageNo}-q${region.questionNo}-fig${fIdx + 1}-${fHash.take(8)}.png",
                        )
                        if (!fFile.exists()) atomicWriteBytes(fFile, fBytes)
                        if (figAssets.none { it.second == fHash }) {
                            figAssets.add(fFile.absolutePath to fHash)
                        }
                    }

                    slices.add(
                        QuestionVisualSlice(
                            pageNo = page.pageNo,
                            questionNo = region.questionNo,
                            regionText = TextLayout.regionText(region),
                            cropPath = cropFile.absolutePath,
                            cropHash = cropHash,
                            figureAssets = figAssets,
                            residualInkRatio = analysis.residualInkRatio,
                        ),
                    )
                }
            } finally {
                bmp.recycle()
            }
        }
        return slices
    }

    private fun matchVisualSlice(
        q: com.jingshibang.crawler.ai.AiCleanedQuestion,
        slices: List<QuestionVisualSlice>,
    ): QuestionVisualSlice? {
        if (slices.isEmpty()) return null
        val normNo = q.number.trim().substringAfterLast('-').trim()
        // 1. Exact (sourcePage, questionNo) match
        if (q.sourcePage != null) {
            val exactOnPage = slices.firstOrNull { it.pageNo == q.sourcePage && it.questionNo == normNo }
            if (exactOnPage != null) return exactOnPage
            // 2. Best stem text similarity on sourcePage
            val onPageBest = slices.filter { it.pageNo == q.sourcePage }
                .maxByOrNull { continuationTextSimilarity(q.stemMarkdown, it.regionText) }
            if (onPageBest != null && continuationTextSimilarity(q.stemMarkdown, onPageBest.regionText) >= 0.22) {
                return onPageBest
            }
        }
        // 3. Matching questionNo with best stem overlap
        val byNumber = slices.filter { it.questionNo == normNo }
        if (byNumber.size == 1) return byNumber.first()
        if (byNumber.size > 1) {
            return byNumber.maxByOrNull { continuationTextSimilarity(q.stemMarkdown, it.regionText) }
        }
        // 4. Global text overlap fallback
        val globalBest = slices.maxByOrNull { continuationTextSimilarity(q.stemMarkdown, it.regionText) }
        return globalBest?.takeIf { continuationTextSimilarity(q.stemMarkdown, it.regionText) >= 0.30 }
    }

    private fun persistAiProcessedPaper(
        paperId: Long,
        paperRemoteId: String,
        paperTitle: String,
        aiProcessed: AiProcessedPaper,
        visualSlices: List<QuestionVisualSlice>,
        summary: CrawlSummary,
        replaceExisting: Boolean,
    ) {
        val tier = BeijingSyllabus.inferPaperTier(paperTitle)
        repository.inTransaction {
            if (replaceExisting) {
                repository.replacePaperSources(paperId)
                studyRepository.clearPassagesForPaper(paperId)
            }
            val refToPassageId = hashMapOf<String, Long>()
            for (p in aiProcessed.passages) {
                val pid = studyRepository.upsertPassageGroup(
                    paperId = paperId,
                    sectionType = p.sectionType,
                    label = p.label,
                    title = p.title,
                    paragraphs = listOf(p.passageText),
                    passageText = p.passageText,
                )
                refToPassageId[p.refId] = pid
            }

            aiProcessed.questions.forEachIndexed { idx, q ->
                val slice = matchVisualSlice(q, visualSlices)
                val attachedAssets: List<Pair<String, String>> = if (slice != null) {
                    val hasMultiPanelOptions = q.options.size >= 2 && slice.figureAssets.size >= 3
                    when {
                        // Multi-panel apparatus/diagram options (A/B/C/D each have a figure): attach aligned full question slice!
                        hasMultiPanelOptions -> listOf(slice.cropPath to slice.cropHash)
                        slice.figureAssets.isNotEmpty() -> slice.figureAssets
                        q.hasImage || slice.residualInkRatio >= 0.015 -> listOf(slice.cropPath to slice.cropHash)
                        else -> emptyList()
                    }
                } else {
                    emptyList()
                }
                val extracted = ExtractedQuestion(
                    number = q.number,
                    type = q.questionType,
                    stemMarkdown = q.stemMarkdown,
                    options = q.options,
                    confidence = 0.98,
                )
                val saved = repository.saveQuestion(
                    paperId = paperId,
                    question = extracted,
                    sourcePages = listOfNotNull(slice?.pageNo ?: q.sourcePage),
                    cropPath = slice?.cropPath,
                    finalConfidence = 0.98,
                    imageHashes = attachedAssets.map { it.second },
                    extractionMethod = "ai_cleaned",
                )
                for ((localPath, assetHash) in attachedAssets) {
                    repository.saveAsset(
                        questionId = saved.id,
                        localPath = localPath,
                        sha256 = assetHash,
                        mimeType = "image/png",
                    )
                }
                studyRepository.updateQuestionStudyMetadata(
                    questionId = saved.id,
                    answer = q.answer,
                    analysis = q.analysis,
                    answerSource = q.answerSource,
                    difficultyLevel = q.difficultyLevel,
                    subType = q.subType,
                    scratchpadLevel = q.scratchpadLevel,
                    estimatedSec = q.estimatedSec,
                    passageId = q.passageRef?.let { refToPassageId[it] },
                    subIndex = idx + 1,
                    blankHint = q.blankHint,
                )
                studyRepository.setQuestionTags(saved.id, q.nodeCodes, q.difficultyLevel, tier)
                summary.scannedQuestions += 1
                summary.textOnlyQuestions += 1
                if (saved.duplicate) summary.duplicates += 1 else summary.newQuestions += 1
            }
        }
    }

    private fun saveRunRecords(
        runId: Long,
        summary: CrawlSummary,
        stats: NetworkStats,
        usage: VisionUsage,
        status: String,
        failedExtra: Int = 0,
    ) {
        repository.finishCrawlRun(
            runId,
            CrawlRunFinishStats(
                newPapers = summary.newPapers,
                newQuestions = summary.newQuestions,
                updatedQuestions = summary.updated,
                duplicateQuestions = summary.duplicates,
                networkRequests = stats.requests,
                cacheHits = summary.pageCacheHits,
                visionRequests = usage.requests,
                visionCacheHits = usage.cacheHits,
                failedRequests = stats.failed + usage.failed + failedExtra,
            ),
        )
        val summaryJson = JSONObject().apply {
            put("scannedPapers", summary.scannedPapers)
            put("newPapers", summary.newPapers)
            put("newQuestions", summary.newQuestions)
            put("duplicates", summary.duplicates)
            put("textOnlyQuestions", summary.textOnlyQuestions)
            put("downloads", 0)
            put("status", status)
            put("network", JSONObject().put("requests", stats.requests).put("failed", stats.failed))
            put("vision", JSONObject().put("requests", usage.requests).put("cacheHits", usage.cacheHits))
        }
        atomicWriteText(File(dirs.dataDir, "last-run-summary.json"), summaryJson.toString(2))
    }

    private fun appendPending(
        pending: MutableList<PendingSave>,
        scored: ScoredQuestion,
        page: Int,
        source: PageItem,
        formulaReview: FormulaReviewResult?,
    ) {
        val previous = pending.lastOrNull()
        val question = scored.question
        val previousPage = previous?.sourcePages?.lastOrNull()
        val sameNumber = previous?.scored?.question?.number == question.number
        val continuationNumber = isContinuationOrUncertainNumber(question.number)
        val semanticContinuation = previous != null &&
            previousPage != page &&
            previous.scored.question.continuesOnNextPage &&
            continuationTextSimilarity(previous.scored.question.stemMarkdown, question.stemMarkdown) >= 0.2
        val prevNeedsOptions = previous != null &&
            (previous.scored.question.type == QuestionType.SINGLE_CHOICE || previous.scored.question.type == QuestionType.MULTIPLE_CHOICE) &&
            previous.scored.question.options.size < 4

        val shouldMerge = previous != null && (
            (sameNumber && (question.continuesFromPreviousPage || previous.scored.question.continuesOnNextPage || previousPage != page)) ||
                (continuationNumber && (question.continuesFromPreviousPage || previousPage != page || prevNeedsOptions)) ||
                semanticContinuation
            )

        if (shouldMerge) {
            val target = previous.scored.question
            var continuationStem = if (isUncertainPlaceholderStem(question.stemMarkdown)) "" else question.stemMarkdown
            if (semanticContinuation && continuationStem.isNotEmpty()) {
                val paragraphs = continuationStem.split(Regex("""\n+""")).toMutableList()
                if (paragraphs.isNotEmpty() && continuationTextSimilarity(target.stemMarkdown, paragraphs[0]) >= 0.2) {
                    paragraphs.removeAt(0)
                }
                continuationStem = paragraphs.joinToString("\n").trim()
            }
            val mergedStem = buildString {
                append(target.stemMarkdown)
                if (continuationStem.isNotEmpty()) {
                    append('\n')
                    append(continuationStem)
                }
            }.trim()
            previous.scored = previous.scored.copy(
                question = target.copy(
                    stemMarkdown = mergedStem,
                    options = mergeOptionsByLabel(target.options, question.options),
                    images = target.images + question.images,
                    uncertainRegions = target.uncertainRegions + question.uncertainRegions,
                    continuesOnNextPage = question.continuesOnNextPage,
                ),
                finalConfidence = min(previous.scored.finalConfidence, scored.finalConfidence),
            )
            if (page !in previous.sourcePages) previous.sourcePages.add(page)
            if (previous.formulaReview == null) previous.formulaReview = formulaReview
            if (previous.method != source.method) previous.method = "vision+pdf_text"
            previous.planned = previous.planned && source.planned
            previous.figures.addAll(source.figures)
        } else {
            pending.add(
                PendingSave(
                    scored = scored.copy(),
                    sourcePages = mutableListOf(page),
                    cropPath = source.cropPath,
                    formulaReview = formulaReview,
                    method = source.method,
                    planned = source.planned,
                    figures = source.figures.toMutableList(),
                ),
            )
        }
    }

    private suspend fun repairIncompleteCrossPageChoice(
        pending: List<PendingSave>,
        pageExtractions: List<PageExtraction>,
        vision: VisionExtractor,
        paperId: String,
        page: Int,
    ) {
        val previous = pending.lastOrNull() ?: return
        val first = pageExtractions.firstOrNull() ?: return
        if (previous.sourcePages.lastOrNull() == page) return
        val question = previous.scored.question
        if (question.type != QuestionType.SINGLE_CHOICE && question.type != QuestionType.MULTIPLE_CHOICE) return
        if (previous.planned && first.item.planned && question.options.size >= 4) return
        val firstHasContinuation = first.scored.any {
            it.question.continuesFromPreviousPage ||
                it.question.number == question.number ||
                isContinuationOrUncertainNumber(it.question.number)
        }
        val firstNumber = first.scored.map { it.question.number }.firstOrNull { Regex("""^\d+$""").matches(it) }
        val consecutiveBoundary = firstNumber != null &&
            question.number.toIntOrNull() != null &&
            firstNumber.toInt() == question.number.toInt() + 1
        if (question.options.size >= 4 && !firstHasContinuation) return
        if (question.options.size >= 2 && !consecutiveBoundary && !firstHasContinuation) return

        val previousBuffer = File(previous.cropPath).readBytes()
        val crossPage = vision.extract(listOf(previousBuffer, first.item.buffer), paperId, page)
        val repaired = crossPage.firstOrNull {
            it.question.number == question.number && it.question.options.size >= max(2, question.options.size)
        }
        if (repaired == null) {
            if (question.options.size < 2) {
                previous.scored = previous.scored.copy(
                    finalConfidence = min(previous.scored.finalConfidence, 0.79),
                    question = question.copy(uncertainRegions = question.uncertainRegions + "cross-page options require manual review"),
                )
            }
            return
        }
        previous.scored = repaired
        if (page !in previous.sourcePages) previous.sourcePages.add(page)
        previous.figures.addAll(first.item.figures)
        // Consume the continuation / uncertain fragment from first.scored so it isn't saved a second time
        first.scored.removeAll { item ->
            item.question.number == question.number ||
                item.question.continuesFromPreviousPage ||
                isContinuationOrUncertainNumber(item.question.number)
        }
        AppLogger.info("VISION", mapOf("page" to page, "q" to question.number, "crossPageRepair" to true, "options" to repaired.question.options.size))
    }

    private suspend fun repairAdjacentChoiceBoundaries(
        extractions: List<PageExtraction>,
        vision: VisionExtractor,
        paperId: String,
        page: Int,
    ) {
        for (idx in 0 until extractions.size - 1) {
            val current = extractions[idx]
            val next = extractions[idx + 1]
            if (current.item.planned && next.item.planned) continue
            val candidate = current.scored.lastOrNull() ?: continue
            if (candidate.question.type != QuestionType.SINGLE_CHOICE && candidate.question.type != QuestionType.MULTIPLE_CHOICE) continue
            if (candidate.question.options.size >= 2 && !candidate.question.continuesOnNextPage) continue
            val combined = vision.extract(listOf(current.item.buffer, next.item.buffer), paperId, page)
            val repaired = combined.firstOrNull {
                it.question.number == candidate.question.number && it.question.options.size >= 2
            }
            if (repaired != null) {
                current.scored[current.scored.lastIndex] = repaired
                AppLogger.info("VISION", mapOf("page" to page, "q" to candidate.question.number, "adjacentCropRepair" to true, "options" to repaired.question.options.size))
            }
        }
    }

    private fun materializeQuestionAssets(
        question: ExtractedQuestion,
        cropPath: String,
        figures: List<FigureRef>,
    ): Pair<ExtractedQuestion, List<Pair<String, String>>> {
        if (question.images.isEmpty()) return question to emptyList()
        val buffers: List<ByteArray> = if (figures.isNotEmpty()) {
            figures.mapNotNull { fig ->
                val bmp = BitmapFactory.decodeFile(fig.pagePath) ?: return@mapNotNull null
                try {
                    val left = max(0, fig.box.left)
                    val top = max(0, fig.box.top)
                    val w = min(bmp.width - left, fig.box.right - left)
                    val h = min(bmp.height - top, fig.box.bottom - top)
                    if (w <= 0 || h <= 0) return@mapNotNull null
                    val sub = Bitmap.createBitmap(bmp, left, top, w, h)
                    try {
                        val out = ByteArrayOutputStream()
                        sub.compress(Bitmap.CompressFormat.PNG, 100, out)
                        out.toByteArray()
                    } finally {
                        sub.recycle()
                    }
                } finally {
                    bmp.recycle()
                }
            }.ifEmpty { listOf(File(cropPath).readBytes()) }
        } else {
            listOf(File(cropPath).readBytes())
        }

        if (!dirs.assetsDir.exists()) dirs.assetsDir.mkdirs()
        val assets = mutableListOf<Pair<String, String>>()
        for (buf in buffers) {
            val hash = sha256Hex(buf)
            val dest = File(dirs.assetsDir, "$hash.png")
            if (!dest.exists()) atomicWriteBytes(dest, buf)
            if (assets.none { it.second == hash }) {
                assets.add(dest.absolutePath to hash)
            }
        }
        val updatedImages: List<ExtractedImage> = question.images.mapIndexed { idx, img ->
            val path = assets[min(idx, assets.lastIndex)].first
            img.copy(path = path)
        }
        return question.copy(images = updatedImages) to assets
    }

    private fun planFromTextLayer(pages: List<CapturedPage>, paperId: String, config: CrawlerConfig): RegionPlan? {
        if (config.pdfTextMode == PdfTextMode.OFF) return null
        val texts = pages.mapNotNull { it.text }
        if (texts.isEmpty()) return null
        val plan = TextLayout.planQuestionRegions(texts)
        AppLogger.info(
            "PDF_TEXT",
            mapOf(
                "paper" to paperId,
                "textPages" to plan.plannedPages.size,
                "regions" to plan.regions.size,
                "answerBoundaryPage" to plan.answerBoundary?.pageNo,
            ),
        )
        return if (plan.regions.isNotEmpty()) plan else null
    }

    private fun preparePageItems(
        page: CapturedPage,
        paperId: String,
        plan: RegionPlan?,
        segmenter: PageSegmenter,
        config: CrawlerConfig,
    ): List<PageItem> {
        val text = if (config.pdfTextMode != PdfTextMode.OFF && page.text?.reliable == true) page.text else null
        if (plan == null || text == null || page.pageNo !in plan.plannedPages) {
            val crops = segmenter.segment(page.localPath, paperId, page.pageNo)
            return crops.map { crop ->
                val hint = text?.let {
                    TextLayout.linesInBand(it.lines, crop.top.toDouble(), (crop.top + crop.height).toDouble())
                        .joinToString("\n") { line -> line.text }
                }.orEmpty()
                PageItem(
                    buffer = File(crop.path).readBytes(),
                    cropPath = crop.path,
                    textHint = hint.ifBlank { null },
                    method = if (hint.isNotBlank()) "vision+pdf_text" else "vision",
                    planned = false,
                )
            }
        }

        val bmp = BitmapFactory.decodeFile(page.localPath)
            ?: throw IllegalStateException("Cannot decode rendered page: ${page.localPath}")
        try {
            val raster = RegionRaster.bitmapToGreyRaster(bmp)
            val cropDir = File(dirs.questionCropsDir, paperId)
            if (!cropDir.exists()) cropDir.mkdirs()

            val items = mutableListOf<PageItem>()
            for (region in plan.regions.filter { it.pageNo == page.pageNo }) {
                val regionItems = region.lines.flatMap { it.items }
                val analysis = RegionRaster.analyzeRegion(raster, region.top, region.bottom, regionItems)
                if (analysis.empty) continue

                val padding = (12.0 * config.pdfRenderScale / 2.0).roundToInt()
                val top = max(0, analysis.top - padding)
                val bottom = min(raster.height, analysis.bottom + padding)
                val cropHeight = bottom - top
                if (cropHeight <= 0) continue

                val contSuffix = if (region.continuesFromPreviousPage) "-cont" else ""
                val cropFile = File(
                    cropDir,
                    "$paperId-p${page.pageNo.toString().padStart(3, '0')}-q${region.questionNo.padStart(2, '0')}$contSuffix.png",
                )
                val sub = Bitmap.createBitmap(bmp, 0, top, raster.width, cropHeight)
                val bytes: ByteArray
                try {
                    val out = ByteArrayOutputStream()
                    sub.compress(Bitmap.CompressFormat.PNG, 100, out)
                    bytes = out.toByteArray()
                    FileOutputStream(cropFile).use { it.write(bytes) }
                } finally {
                    sub.recycle()
                }

                val figures = analysis.figures.map { box -> FigureRef(pagePath = page.localPath, box = box) }
                val question = TextLayout.parseTextQuestion(region)
                if (config.pdfTextMode == PdfTextMode.AUTO &&
                    TextLayout.isTextOnlyEligible(region, analysis.residualInkRatio, question)
                ) {
                    AppLogger.info("PDF_TEXT", mapOf("page" to page.pageNo, "q" to region.questionNo, "textOnly" to true))
                    items.add(
                        PageItem(
                            buffer = bytes,
                            cropPath = cropFile.absolutePath,
                            textQuestion = question,
                            figures = figures,
                            method = "pdf_text",
                            planned = true,
                        ),
                    )
                } else {
                    items.add(
                        PageItem(
                            buffer = bytes,
                            cropPath = cropFile.absolutePath,
                            textHint = regionHint(region),
                            figures = figures,
                            method = "vision+pdf_text",
                            planned = true,
                        ),
                    )
                }
            }
            return items
        } finally {
            bmp.recycle()
        }
    }

    private fun regionHint(region: QuestionRegion): String {
        val note = if (region.continuesFromPreviousPage) {
            "（本图片区域是第 ${region.questionNo} 题跨页后的续接部分：number 填 \"${region.questionNo}\"，continues_from_previous_page=true。）\n"
        } else {
            ""
        }
        return "$note${TextLayout.regionText(region)}"
    }

    private fun parseYear(title: String): Int? {
        return Regex("""(?:19|20)\d{2}""").find(title)?.value?.toIntOrNull()
    }

    companion object {
        private val ANSWER_MARKER_REGEX = Regex("""参考答案|答案[:：]|【(?:详解|解析|分析)】|故选(?:项)?\s*[A-D]|正确答案""")
        private val NUMERIC_ONLY_REGEX = Regex("""^\d+$""")
        private val CONTINUATION_NUMBER_REGEX = Regex("""^(?:|continuation|continued|unknown|续|接上页|\?)$""", RegexOption.IGNORE_CASE)
        private val UNCERTAIN_TAG_REGEX = Regex("""^\s*\[?UNCERTAIN\b|题号未在图中显示|无题号|未见题号""", RegexOption.IGNORE_CASE)
        private val UNCERTAIN_STEM_REGEX = Regex("""^\s*\[UNCERTAIN[^\]]*]\s*$""", RegexOption.IGNORE_CASE)
        private val LATEX_CMD_REGEX = Regex("""\\[a-z]+""")
        private val NON_LETTER_DIGIT_REGEX = Regex("""[^\p{L}\p{N}]""")

        fun isContinuationOrUncertainNumber(raw: String): Boolean {
            val trimmed = raw.trim()
            return CONTINUATION_NUMBER_REGEX.matches(trimmed) || UNCERTAIN_TAG_REGEX.containsMatchIn(trimmed)
        }

        fun isUncertainPlaceholderStem(raw: String): Boolean {
            val trimmed = raw.trim()
            return trimmed.isEmpty() || UNCERTAIN_STEM_REGEX.matches(trimmed)
        }

        fun mergeOptionsByLabel(
            existing: List<ExtractedOption>,
            incoming: List<ExtractedOption>,
        ): List<ExtractedOption> {
            val byLabel = linkedMapOf<String, ExtractedOption>()
            for (opt in existing) {
                val key = opt.label.trim().uppercase()
                if (key.isNotEmpty()) byLabel[key] = opt
            }
            for (opt in incoming) {
                val key = opt.label.trim().uppercase()
                if (key.isEmpty()) continue
                val prev = byLabel[key]
                val incomingPlaceholder = UNCERTAIN_TAG_REGEX.containsMatchIn(opt.markdown) || opt.markdown.trim().equals(key, ignoreCase = true)
                val prevPlaceholder = prev == null || UNCERTAIN_TAG_REGEX.containsMatchIn(prev.markdown) || prev.markdown.trim().equals(key, ignoreCase = true)
                if (prev == null || (prevPlaceholder && !incomingPlaceholder)) {
                    byLabel[key] = opt
                }
            }
            return byLabel.values.toList()
        }

        fun looksLikeAnswerMaterial(items: List<ScoredQuestion>): Boolean {
            if (items.isEmpty()) return false
            val marked = items.count { ANSWER_MARKER_REGEX.containsMatchIn(it.question.stemMarkdown) }
            return marked >= max(1, ceil(items.size / 2.0).toInt())
        }

        fun assertCompleteNumericSequence(rawNumbers: List<String>) {
            val numbers = rawNumbers.map { it.trim() }.filter { NUMERIC_ONLY_REGEX.matches(it) }.map { it.toInt() }
            if (numbers.size < 2 || 1 !in numbers) return
            val maximum = numbers.max()
            val counts = mutableMapOf<Int, Int>()
            for (n in numbers) counts[n] = (counts[n] ?: 0) + 1
            val missing = (1..maximum).filter { it !in counts }
            val duplicates = counts.filter { it.value > 1 }.keys.toList()
            if (missing.isNotEmpty() || duplicates.isNotEmpty()) {
                throw IllegalStateException(
                    "Question sequence validation failed; missing=[${missing.joinToString(",")}], duplicates=[${duplicates.joinToString(",")}]",
                )
            }
        }

        fun assertChoiceOptionsComplete(questions: List<ExtractedQuestion>) {
            val invalid = questions.filter { q ->
                if (q.type != QuestionType.SINGLE_CHOICE && q.type != QuestionType.MULTIPLE_CHOICE) {
                    false
                } else {
                    val labels = q.options.map { it.label.trim().uppercase() }
                    labels.size < 2 || labels.distinct().size != labels.size
                }
            }.map { it.number }
            if (invalid.isNotEmpty()) {
                throw IllegalStateException("Choice option validation failed for questions [${invalid.joinToString(",")}]")
            }
        }

        fun continuationTextSimilarity(left: String, right: String): Double {
            fun grams(value: String): Set<String> {
                val simplified = TextNormalizer.normalizeQuestionText(value)
                    .lowercase()
                    .replace(LATEX_CMD_REGEX, "")
                    .replace(NON_LETTER_DIGIT_REGEX, "")
                val out = HashSet<String>()
                for (i in 0..(simplified.length - 3)) {
                    out.add(simplified.substring(i, i + 3))
                }
                return out
            }
            val a = grams(left)
            val b = grams(right)
            if (a.isEmpty() || b.isEmpty()) return 0.0
            var intersection = 0
            for (g in a) if (g in b) intersection += 1
            return intersection.toDouble() / min(a.size, b.size).toDouble()
        }

        fun dryRunSummary(
            modeLabel: String,
            paperId: String?,
            search: SearchOptions?,
            config: CrawlerConfig,
        ): String {
            val reqPlan = when {
                !paperId.isNullOrBlank() -> "详情 paperId=$paperId"
                !search?.keyword.isNullOrBlank() -> "搜索 keyword=${search.keyword}"
                else -> "试卷列表筛选"
            }
            val textModeDesc = when (config.pdfTextMode) {
                PdfTextMode.OFF -> "不使用"
                PdfTextMode.HINT -> "作为 AI 转录参考"
                PdfTextMode.AUTO -> "纯文字题直接解析，其余作为 AI 转录参考"
            }
            return buildString {
                appendLine("模式：$modeLabel")
                appendLine("请求计划：$reqPlan（纯原生 HTTPS 直连，无浏览器/Termux）")
                appendLine("预计列表请求：${if (paperId != null) 0 else 1}")
                appendLine("预计每张试卷：2 个请求（/api/product/detail + /api/public/filepreview）")
                appendLine("本地渲染倍率：${config.pdfRenderScale}x")
                appendLine("PDF 文字层：$textModeDesc")
                appendLine("AI 预算上限：${config.maxVisionRequestsPerRun} 次请求 / ${config.maxVisionImagesPerRun} 张图片")
                append("资料下载：禁止（MAX_DOWNLOADS_PER_DAY=0，额度消耗 0）")
            }
        }
    }
}

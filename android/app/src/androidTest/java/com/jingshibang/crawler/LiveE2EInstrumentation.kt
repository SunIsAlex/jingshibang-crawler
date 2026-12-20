package com.jingshibang.crawler

import android.Manifest
import android.app.Activity
import android.app.Instrumentation
import android.content.pm.PackageManager
import android.os.Bundle
import com.jingshibang.crawler.ai.AiPaperFinder
import com.jingshibang.crawler.config.StudySceneMode
import com.jingshibang.crawler.data.AppDatabase
import com.jingshibang.crawler.data.PaperRecordInput
import com.jingshibang.crawler.data.Repository
import com.jingshibang.crawler.data.StudyRepository
import com.jingshibang.crawler.model.AnswerSource
import com.jingshibang.crawler.model.ExtractedOption
import com.jingshibang.crawler.model.ExtractedQuestion
import com.jingshibang.crawler.model.PracticeSessionFilter
import com.jingshibang.crawler.model.QuestionType
import com.jingshibang.crawler.model.ScratchpadLevel
import com.jingshibang.crawler.model.SubQuestionType
import com.jingshibang.crawler.network.JingshibangClient
import com.jingshibang.crawler.network.JingshibangHttp
import com.jingshibang.crawler.network.RequestSafetyGuard
import com.jingshibang.crawler.network.RequestScheduler
import com.jingshibang.crawler.pdf.AndroidPdfDocument
import com.jingshibang.crawler.study.AnswerGrader
import com.jingshibang.crawler.study.TargetedPracticeEngine
import com.jingshibang.crawler.ui.components.DuoSound
import com.jingshibang.crawler.ui.components.DuoSoundPlayer
import kotlinx.coroutines.runBlocking
import java.io.File

/**
 * Zero-dependency on-device live E2E test runner executed via `am instrument`.
 * Supports `-e mode feedback` (fast audio/haptics + grading verification) and
 * default full paper reclean + AI finder verification.
 */
class LiveE2EInstrumentation : Instrumentation() {
    private var launchArgs: Bundle? = null

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        launchArgs = arguments
        start()
    }

    override fun onStart() {
        super.onStart()
        val out = Bundle()
        try {
            waitForIdleSync()
            val app = targetContext.applicationContext as JingshibangApp
            val container = runCatching { app.container }.getOrElse {
                runOnMainSync { app.onCreate() }
                app.container
            }

            when (launchArgs?.getString("mode")) {
                "feedback" -> {
                    val report = runFeedbackE2E(app, container)
                    out.putString("e2e_report", report)
                    finish(Activity.RESULT_OK, out)
                    return
                }
                "paper_scope" -> {
                    val report = runPaperScopeE2E(app, container)
                    out.putString("e2e_report", report)
                    finish(Activity.RESULT_OK, out)
                    return
                }
                "reclean_183718" -> {
                    val report = runRecleanPaperE2E(container, "183718")
                    out.putString("e2e_report", report)
                    finish(Activity.RESULT_OK, out)
                    return
                }
                "multichoice" -> {
                    val report = runMultiChoiceE2E(container)
                    out.putString("e2e_report", report)
                    finish(Activity.RESULT_OK, out)
                    return
                }
            }

            val cfg = container.settingsStore.current
            val stages = mutableListOf<String>()

            val report = runBlocking {
                val sb = StringBuilder()
                // 1. Live test: recleanLocalPaper("199480") with real DeepSeek multimodal Vision + figure cropping + consistency check
                val outcome = container.crawlerEngine.recleanLocalPaper(
                    paperRemoteId = "199480",
                    config = cfg,
                    onProgress = { prog ->
                        if (stages.lastOrNull() != prog.stage) stages.add(prog.stage)
                    },
                )
                sb.appendLine("RECLEAN_STATUS=${outcome.status}")
                sb.appendLine("RECLEAN_MSG=${outcome.message}")
                sb.appendLine("VISION_REQS=${outcome.vision.requests}, CACHE_HITS=${outcome.vision.cacheHits}, FAILED=${outcome.vision.failed}")

                val qs = container.studyRepository.listQuestionsForPaper("199480")
                sb.appendLine("TOTAL_SAVED_QUESTIONS=${qs.size}")
                val withAssets = qs.count { it.assets.any { a -> File(a.localPath).exists() } }
                val withCrop = qs.count { !it.questionCropPath.isNullOrBlank() && File(it.questionCropPath).exists() }
                val withAns = qs.count { !it.answer.isNullOrBlank() }
                val withAna = qs.count { !it.analysis.isNullOrBlank() }
                val spuriousHint = qs.count { !it.blankHint.isNullOrBlank() }
                sb.appendLine("WITH_ASSETS=$withAssets, WITH_CROP=$withCrop, WITH_ANS=$withAns, WITH_ANA=$withAna, SPURIOUS_BLANK_HINT=$spuriousHint")

                for (q in qs.take(10)) {
                    val assetFiles = q.assets.count { File(it.localPath).exists() }
                    sb.appendLine(
                        "Q#${q.questionNo} | type=${q.questionType.wire} | sub=${q.subType.wire} | diff=${q.difficultyLevel} | sp=${q.scratchpadLevel.level} | assets=$assetFiles | ans=${q.answer ?: "NONE"} | stem=${q.stemMarkdown.replace("\n", " ").take(55)} | ana=${q.analysis?.replace("\n", " ")?.take(45) ?: "NONE"}",
                    )
                }

                // 2. Live test: AiPaperFinder for a chemistry weak node ("反应速率·化学平衡与水溶液")
                val token = container.authManager.requireAuthToken()
                val guard = RequestSafetyGuard()
                val http = JingshibangHttp(
                    token = token,
                    guard = guard,
                    scheduler = RequestScheduler(200L, 400L, cfg.requestRetries),
                    timeoutMs = cfg.httpTimeoutMs,
                    maxPdfBytes = cfg.pdfMaxBytes,
                )
                val client = JingshibangClient(http, guard, container.dirs, cfg.pdfRenderScale, AndroidPdfDocument)
                val findRes = AiPaperFinder(cfg).findBestPapers(
                    subject = "化学",
                    goalDescription = "反应速率·化学平衡与水溶液",
                    sceneMode = StudySceneMode.COMMUTE,
                    existingPaperIds = setOf("199480"),
                    maxPick = 1,
                    searchExecutor = { opts -> client.discover(opts) },
                )
                sb.appendLine("AI_FIND_QUERIES=${findRes.executedQueries.joinToString(" -> ")}")
                sb.appendLine("AI_FIND_CANDIDATES=${findRes.allCandidates.size}")
                sb.appendLine("AI_FIND_PICKED=${findRes.selectedPapers.joinToString { "${it.id}:${it.storeName}" }}")
                sb.appendLine("AI_FIND_REASON=${findRes.reason}")
                sb.toString()
            }

            out.putString("e2e_report", report)
            finish(Activity.RESULT_OK, out)
        } catch (t: Throwable) {
            out.putString("e2e_error", "${t.javaClass.simpleName}: ${t.message}\n${t.stackTraceToString().take(1200)}")
            finish(Activity.RESULT_CANCELED, out)
        }
    }

    private fun runFeedbackE2E(app: JingshibangApp, container: AppContainer): String {
        val sb = StringBuilder()
        val prevEnabled = DuoSoundPlayer.enabled
        val prevHaptics = DuoSoundPlayer.hapticsEnabled
        try {
            DuoSoundPlayer.enabled = true
            DuoSoundPlayer.hapticsEnabled = true
            DuoSoundPlayer.preload(app)

            val deadline = System.currentTimeMillis() + 2500L
            while (DuoSoundPlayer.loadedSoundCount() < DuoSound.entries.size && System.currentTimeMillis() < deadline) {
                Thread.sleep(50L)
            }
            val loaded = DuoSoundPlayer.loadedSoundCount()
            val expected = DuoSound.entries.size
            val vibratePerm = app.checkSelfPermission(Manifest.permission.VIBRATE) == PackageManager.PERMISSION_GRANTED
            val hasVibrator = DuoSoundPlayer.hasDeviceVibrator(app)

            sb.appendLine("LOADED_SOUNDS=$loaded/$expected")
            sb.appendLine("VIBRATE_PERMISSION=$vibratePerm")
            sb.appendLine("HAS_VIBRATOR=$hasVibrator")
            require(loaded == expected) { "SoundPool only loaded $loaded/$expected sounds" }
            require(vibratePerm) { "VIBRATE permission not granted" }
            require(hasVibrator) { "Device vibrator not available" }

            // Verify real question grading pairs with CORRECT / WRONG audio + haptics
            val sampleQ = container.studyRepository.listQuestionsForPaper("199480").firstOrNull { !it.answer.isNullOrBlank() }
            if (sampleQ != null) {
                val expected = AnswerGrader.stripExplanatoryNotes(sampleQ.answer.orEmpty())
                val wrongAns = if (expected.equals("A", ignoreCase = true)) "D" else "A"
                val rightCheck = AnswerGrader.grade(sampleQ.questionType, sampleQ.answer, expected).isCorrect
                val wrongCheck = AnswerGrader.grade(sampleQ.questionType, sampleQ.answer, wrongAns).isCorrect
                sb.appendLine("GRADE_CHECK_Q=${sampleQ.questionNo} | right=$rightCheck | wrong=$wrongCheck")
                require(rightCheck && !wrongCheck) {
                    "Unexpected grade result on Q#${sampleQ.questionNo}: right=$rightCheck, wrong=$wrongCheck"
                }
            }

            val correctStream = DuoSoundPlayer.play(app, DuoSound.CORRECT, withHaptic = true)
            Thread.sleep(320L)
            val wrongStream = DuoSoundPlayer.play(app, DuoSound.WRONG, withHaptic = true)
            Thread.sleep(320L)
            val streakStream = DuoSoundPlayer.play(app, DuoSound.STREAK, withHaptic = true)
            Thread.sleep(320L)
            val applauseStream = DuoSoundPlayer.play(app, DuoSound.APPLAUSE, withHaptic = true)
            Thread.sleep(220L)

            sb.appendLine("STREAMS=CORRECT:$correctStream,WRONG:$wrongStream,STREAK:$streakStream,APPLAUSE:$applauseStream")
            require(correctStream > 0 && wrongStream > 0 && streakStream > 0 && applauseStream > 0) {
                "Expected positive SoundPool streamIds, got CORRECT=$correctStream WRONG=$wrongStream STREAK=$streakStream APPLAUSE=$applauseStream"
            }

            // Verify muted commute mode silences audio while keeping haptic vibration active
            DuoSoundPlayer.enabled = false
            val mutedStream = DuoSoundPlayer.play(app, DuoSound.CORRECT, withHaptic = true)
            val mutedVibrate = DuoSoundPlayer.vibrate(app, DuoSound.WRONG)
            sb.appendLine("MUTED_MODE=stream:$mutedStream,vibrate:$mutedVibrate")
            require(mutedStream == 0 && mutedVibrate) {
                "Expected mutedStream==0 and mutedVibrate==true, got stream=$mutedStream vibrate=$mutedVibrate"
            }

            return sb.toString()
        } finally {
            DuoSoundPlayer.enabled = prevEnabled
            DuoSoundPlayer.hapticsEnabled = prevHaptics
        }
    }

    private fun runPaperScopeE2E(app: JingshibangApp, container: AppContainer): String {
        val sb = StringBuilder()

        // Part A: Read-only verification on real user DB (zero writes!)
        val realPapers = container.repository.listAllPapers()
        sb.appendLine("REAL_PAPERS=${realPapers.joinToString { "${it.remoteId}(${it.subject},q=${it.questionCount})" }}")
        val realWithQ = realPapers.firstOrNull { it.questionCount > 0 }
        val realEmptyPdf = realPapers.firstOrNull { it.questionCount == 0 }

        if (realWithQ != null) {
            val planSingle = container.targetedEngine.buildSession(
                PracticeSessionFilter(
                    subject = realWithQ.subject ?: "化学",
                    sceneMode = StudySceneMode.DESK,
                    paperRemoteIds = setOf(realWithQ.remoteId),
                    count = 8,
                ),
            )
            sb.appendLine("REAL_SINGLE_SCOPE=${realWithQ.remoteId} | count=${planSingle.questions.size} | title=${planSingle.title} | allMatch=${planSingle.questions.all { it.paperRemoteId == realWithQ.remoteId }}")
            require(planSingle.questions.isNotEmpty()) { "Expected questions from ${realWithQ.remoteId}" }
            require(planSingle.questions.all { it.paperRemoteId == realWithQ.remoteId }) { "Leaked questions outside ${realWithQ.remoteId}" }
            require(planSingle.title.contains("限定 1 份卷")) { "Title missing scope tag: ${planSingle.title}" }
        }
        if (realEmptyPdf != null) {
            val planEmpty = container.targetedEngine.buildSession(
                PracticeSessionFilter(
                    subject = realEmptyPdf.subject ?: "化学",
                    sceneMode = StudySceneMode.DESK,
                    paperRemoteIds = setOf(realEmptyPdf.remoteId),
                    count = 8,
                ),
            )
            sb.appendLine("REAL_EMPTY_PDF_SCOPE=${realEmptyPdf.remoteId} | count=${planEmpty.questions.size} | hint=${planEmpty.supplySuggestion?.reason}")
            require(planEmpty.questions.isEmpty()) { "Expected 0 questions for unparsed PDF ${realEmptyPdf.remoteId}, got ${planEmpty.questions.size}" }
            require(planEmpty.supplySuggestion?.reason?.contains("尚未 AI 切题入库") == true) {
                "Expected unparsed PDF hint, got ${planEmpty.supplySuggestion?.reason}"
            }
        }

        // Part B: Multi-paper isolation test on temporary SQLite DB in cacheDir
        val tempDbFile = File(app.cacheDir, "paper_scope_e2e_${System.currentTimeMillis()}.db")
        val tempDb = AppDatabase(app, tempDbFile)
        try {
            val repo = Repository(tempDb)
            val studyRepo = StudyRepository(tempDb, repo)
            studyRepo.ensureSyllabusSeeded()
            val engine = TargetedPracticeEngine(studyRepo)
            val chemNode = studyRepo.listKnowledgeNodes("化学").first().code

            fun insertPaperWithQuestions(remoteId: String, title: String, count: Int): List<Long> {
                val pRes = repo.upsertPaper(
                    PaperRecordInput(
                        remoteId = remoteId,
                        title = title,
                        year = 2026,
                        region = "北京",
                        grade = "高三",
                        subject = "化学",
                        sourceUrl = "https://example.com/$remoteId",
                        contentHash = "hash_$remoteId",
                    ),
                )
                return (1..count).map { idx ->
                    val qRes = repo.saveQuestion(
                        paperId = pRes.id,
                        question = ExtractedQuestion(
                            number = idx.toString(),
                            type = QuestionType.SINGLE_CHOICE,
                            stemMarkdown = "[$remoteId] 化学测试题 $idx",
                            options = listOf(
                                ExtractedOption("A", "选项A"),
                                ExtractedOption("B", "选项B"),
                            ),
                            confidence = 0.99,
                        ),
                        sourcePages = listOf(1),
                        cropPath = null,
                        finalConfidence = 0.99,
                    )
                    studyRepo.updateQuestionStudyMetadata(
                        questionId = qRes.id,
                        answer = "A",
                        analysis = "解析 $remoteId-$idx",
                        answerSource = AnswerSource.PAPER,
                        difficultyLevel = 2,
                        subType = SubQuestionType.CHEM_CONCEPT,
                        scratchpadLevel = ScratchpadLevel.NONE,
                    )
                    studyRepo.setQuestionTags(qRes.id, listOf(chemNode), 2, "test")
                    qRes.id
                }
            }

            val qIdsA = insertPaperWithQuestions("P_A", "2026海淀一模化学", 4)
            val qIdsB = insertPaperWithQuestions("P_B", "2026西城二模化学", 4)
            val qIdsC = insertPaperWithQuestions("P_C", "2026东城期末化学", 4)

            // Mark one question in P_A and one in P_B as due for review right now
            val pastIso = "2020-01-01T00:00:00Z"
            tempDb.writableDatabase.execSQL(
                "INSERT INTO review_schedule(question_id, stability, difficulty, next_review_at, reps, lapses, status, updated_at) VALUES(?, 1.0, 5.0, ?, 0, 1, 'relearning', ?)",
                arrayOf<Any>(qIdsA.first(), pastIso, pastIso),
            )
            tempDb.writableDatabase.execSQL(
                "INSERT INTO review_schedule(question_id, stability, difficulty, next_review_at, reps, lapses, status, updated_at) VALUES(?, 1.0, 5.0, ?, 0, 1, 'relearning', ?)",
                arrayOf<Any>(qIdsB.first(), pastIso, pastIso),
            )

            // 1. Targeted session scoped to P_A only
            val planA = engine.buildSession(
                PracticeSessionFilter(subject = "化学", sceneMode = StudySceneMode.COMMUTE, paperRemoteIds = setOf("P_A"), count = 8),
            )
            require(planA.questions.size == 4 && planA.questions.all { it.paperRemoteId == "P_A" }) {
                "planA failed: ${planA.questions.map { it.paperRemoteId }}"
            }

            // 2. Targeted session scoped to {P_A, P_C} -> excludes P_B
            val planAC = engine.buildSession(
                PracticeSessionFilter(subject = "化学", sceneMode = StudySceneMode.COMMUTE, paperRemoteIds = setOf("P_A", "P_C"), count = 10),
            )
            val acRemoteIds = planAC.questions.map { it.paperRemoteId }.toSet()
            require(planAC.questions.size == 8 && acRemoteIds == setOf("P_A", "P_C")) {
                "planAC failed: size=${planAC.questions.size}, papers=$acRemoteIds"
            }

            // 3. Node drill scoped to P_B only
            val planNodeB = engine.buildSession(
                PracticeSessionFilter(subject = "化学", sceneMode = StudySceneMode.COMMUTE, nodeCode = chemNode, paperRemoteIds = setOf("P_B"), count = 8),
            )
            require(planNodeB.questions.size == 4 && planNodeB.questions.all { it.paperRemoteId == "P_B" }) {
                "planNodeB failed: ${planNodeB.questions.map { it.paperRemoteId }}"
            }

            // 4. Due review scoped to P_A -> excludes due question in P_B
            val planDueA = engine.buildSession(
                PracticeSessionFilter(subject = "化学", sceneMode = StudySceneMode.COMMUTE, onlyDueReview = true, paperRemoteIds = setOf("P_A"), count = 10),
            )
            require(planDueA.questions.size == 1 && planDueA.questions.first().paperRemoteId == "P_A") {
                "planDueA failed: ${planDueA.questions.map { it.paperRemoteId }}"
            }

            // 5. Unscoped draws from all 3 papers
            val planAll = engine.buildSession(
                PracticeSessionFilter(subject = "化学", sceneMode = StudySceneMode.COMMUTE, count = 12),
            )
            val allRemoteIds = planAll.questions.map { it.paperRemoteId }.toSet()
            require(planAll.questions.size == 12 && allRemoteIds == setOf("P_A", "P_B", "P_C")) {
                "planAll failed: size=${planAll.questions.size}, papers=$allRemoteIds"
            }

            sb.appendLine("TEMP_MULTI_PAPER_E2E=PASS (singleA=4/4, pairAC=8/8 excl B, nodeB=4/4, dueA=1/1 excl B, all=12/12)")
        } finally {
            runCatching { tempDb.close() }
            tempDbFile.delete()
            File("${tempDbFile.absolutePath}-wal").delete()
            File("${tempDbFile.absolutePath}-shm").delete()
        }

        return sb.toString()
    }

    private fun runRecleanPaperE2E(container: AppContainer, remoteId: String): String = runBlocking {
        val cfg = container.settingsStore.current
        val sb = StringBuilder()
        val outcome = container.crawlerEngine.recleanLocalPaper(
            paperRemoteId = remoteId,
            config = cfg,
            onProgress = {},
        )
        sb.appendLine("RECLEAN_STATUS=${outcome.status}")
        sb.appendLine("RECLEAN_MSG=${outcome.message}")
        sb.appendLine("VISION_REQS=${outcome.vision.requests}, CACHE_HITS=${outcome.vision.cacheHits}, FAILED=${outcome.vision.failed}")

        val qs = container.studyRepository.listQuestionsForPaper(remoteId)
        sb.appendLine("TOTAL_SAVED=${qs.size}")
        val withAns = qs.count { !it.answer.isNullOrBlank() }
        val uncertainCount = qs.count { it.questionNo.contains("UNCERTAIN", ignoreCase = true) }
        val choiceIncomplete = qs.filter {
            (it.questionType == QuestionType.SINGLE_CHOICE || it.questionType == QuestionType.MULTIPLE_CHOICE) && it.options.size < 4
        }.map { "${it.questionNo}(opts=${it.options.size})" }
        sb.appendLine("WITH_ANS=$withAns/${qs.size}, UNCERTAIN_ROWS=$uncertainCount, INCOMPLETE_CHOICES=$choiceIncomplete")

        for (q in qs) {
            val assetCnt = q.assets.count { File(it.localPath).exists() }
            sb.appendLine(
                "Q#${q.questionNo} | type=${q.questionType.wire} | opts=${q.options.size} | assets=$assetCnt | ans=${q.answer ?: "NONE"} | stem=${q.stemMarkdown.replace("\n", " ").take(46)}",
            )
        }
        val q2 = qs.firstOrNull { it.questionNo == "2" }
        val q6 = qs.firstOrNull { it.questionNo == "6" }
        val q7 = qs.firstOrNull { it.questionNo == "7" }
        require(qs.size >= 14) { "Expected at least 14 questions for $remoteId, got ${qs.size}" }
        require(uncertainCount == 0) { "Found $uncertainCount UNCERTAIN garbage rows" }
        require(q2 != null && q2.options.size == 4) {
            "Expected Q#2 with 4 options (A/B/C/D), got opts=${q2?.options?.map { it.label }}"
        }
        require(q6 != null && q6.answer == "A") {
            "Expected Q#6 with official answer A, got ans=${q6?.answer}"
        }
        require(q7 != null && q7.options.size == 4 && q7.answer == "B") {
            "Expected Q#7 with 4 options and answer B, got opts=${q7?.options?.size}, ans=${q7?.answer}, assets=${q7?.assets?.size}"
        }
        sb.toString()
    }

    private fun runMultiChoiceE2E(container: AppContainer): String {
        val sb = StringBuilder()
        val qs = container.studyRepository.listQuestionsForPaper("183718")
        require(qs.isNotEmpty()) { "Paper 183718 has no questions" }
        val byNo = qs.associateBy { it.questionNo }

        for ((no, expectedAns, expectMulti) in listOf(
            Triple("1", "D", false),
            Triple("15", "CD", true),
            Triple("16", "AD", true),
            Triple("19", "ABC", true),
        )) {
            val q = byNo[no] ?: error("Missing Q#$no in 183718")
            val isMulti = AnswerGrader.isMultipleChoice(q.questionType, q.stemMarkdown, q.answer, q.options.isNotEmpty())
            val extracted = AnswerGrader.extractChoiceAnswer(q.questionType, q.answer, q.options.isNotEmpty())
            val gradeOk = AnswerGrader.grade(q.questionType, q.answer, expectedAns, hasOptions = q.options.isNotEmpty()).isCorrect
            val gradeBad = AnswerGrader.grade(q.questionType, q.answer, if (expectedAns == "A") "B" else "A", hasOptions = q.options.isNotEmpty()).isCorrect
            sb.appendLine("Q#$no | type=${q.questionType.wire} | opts=${q.options.size} | isMulti=$isMulti | extracted=$extracted | gradeOk=$gradeOk | gradeBad=$gradeBad")
            require(isMulti == expectMulti) { "Q#$no expected isMulti=$expectMulti, got $isMulti" }
            require(extracted == expectedAns) { "Q#$no expected choice=$expectedAns, got $extracted" }
            require(gradeOk && !gradeBad) { "Q#$no grading failed: ok=$gradeOk, bad=$gradeBad" }
        }
        return sb.toString()
    }
}

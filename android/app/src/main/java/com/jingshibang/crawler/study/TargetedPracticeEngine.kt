package com.jingshibang.crawler.study

import com.jingshibang.crawler.config.StudySceneMode
import com.jingshibang.crawler.data.StudyRepository
import com.jingshibang.crawler.model.PracticeSessionFilter
import com.jingshibang.crawler.model.SearchOptions
import com.jingshibang.crawler.model.StudyQuestion
import com.jingshibang.crawler.model.SubQuestionType
import com.jingshibang.crawler.model.TargetedPrescription
import kotlin.math.ceil

data class SupplySuggestion(
    val reason: String,
    val searchOptions: SearchOptions,
)

data class PracticePlanResult(
    val title: String,
    val mode: String, // "targeted" | "prescription" | "topic" | "paper_sim" | "mistake_review"
    val questions: List<StudyQuestion>,
    val activePrescriptionId: Long? = null,
    val rationale: String,
    val supplySuggestion: SupplySuggestion? = null,
)

class TargetedPracticeEngine(
    private val studyRepository: StudyRepository,
) {
    fun buildSession(filter: PracticeSessionFilter): PracticePlanResult {
        // 1. Paper simulation mode
        if (!filter.paperRemoteId.isNullOrBlank()) {
            val all = studyRepository.listQuestionsForPaper(filter.paperRemoteId)
            val filtered = if (filter.sceneMode == StudySceneMode.COMMUTE) {
                all.filter { it.scratchpadLevel.level == 0 }.ifEmpty { all }
            } else {
                all
            }
            val title = filtered.firstOrNull()?.paperTitle ?: "试卷模拟"
            return PracticePlanResult(
                title = title,
                mode = "paper_sim",
                questions = filtered,
                rationale = if (filter.sceneMode == StudySceneMode.COMMUTE) {
                    "套卷模拟（已按通勤模式优先筛选免草稿题目）"
                } else {
                    "完整套卷模拟"
                },
            )
        }

        val scopedPaperIds = filter.paperRemoteIds
        val scopeTag = if (scopedPaperIds.isNotEmpty()) "限定 ${scopedPaperIds.size} 份卷" else null

        // 2. Due spaced-repetition review mode
        if (filter.onlyDueReview) {
            val due = studyRepository.listDueReviewQuestions(
                subject = filter.subject,
                sceneMode = filter.sceneMode,
                limit = filter.count,
                paperRemoteIds = scopedPaperIds,
            )
            val supply = if (due.isEmpty() && scopedPaperIds.isNotEmpty()) {
                buildScopedEmptySuggestion(filter, scopedPaperIds, "所选 ${scopedPaperIds.size} 份卷子中暂无今日到期的待复习错题")
            } else {
                null
            }
            return PracticePlanResult(
                title = buildString {
                    append("${filter.subject}·错题回炉 (${filter.sceneMode.shortLabel})")
                    if (scopeTag != null) append(" · $scopeTag")
                },
                mode = "mistake_review",
                questions = due,
                rationale = buildString {
                    if (scopeTag != null) append("[$scopeTag] ")
                    append("基于 FSRS 间隔重复调度，优先复习今日到期且符合当前场景的错题")
                },
                supplySuggestion = supply,
            )
        }

        // 3. Explicit AI Prescription mode
        if (filter.prescriptionId != null) {
            val prescription = studyRepository.listActivePrescriptions(filter.subject)
                .firstOrNull { it.id == filter.prescriptionId }
            if (prescription != null) {
                return buildForPrescription(prescription, filter)
            }
        }

        // 4. Explicit knowledge node / topic drill
        if (!filter.nodeCode.isNullOrBlank()) {
            val qs = studyRepository.listCandidateQuestions(
                subject = filter.subject,
                sceneMode = filter.sceneMode,
                minDifficulty = filter.minDifficulty,
                maxDifficulty = filter.maxDifficulty,
                subTypes = filter.subTypes,
                nodeCodes = setOf(filter.nodeCode),
                paperRemoteIds = scopedPaperIds,
                limit = filter.count,
            )
            val nodeName = studyRepository.listKnowledgeNodes(filter.subject)
                .firstOrNull { it.code == filter.nodeCode }?.name ?: filter.nodeCode
            val supply = if (qs.size < 3) {
                if (scopedPaperIds.isNotEmpty()) {
                    buildScopedEmptySuggestion(
                        filter,
                        scopedPaperIds,
                        "所选 ${scopedPaperIds.size} 份卷子中「$nodeName」符合当前场景的题目仅 ${qs.size} 道，可取消或扩大卷子范围",
                    )
                } else {
                    SupplySuggestion(
                        reason = "本地「$nodeName」符合当前场景的真题仅 ${qs.size} 道，建议从菁师帮补充北京真题",
                        searchOptions = SearchOptions(
                            subject = filter.subject,
                            grade = "高三",
                            region = "北京",
                            keyword = nodeName.substringAfter('·').take(8),
                        ),
                    )
                }
            } else {
                null
            }
            return PracticePlanResult(
                title = buildString {
                    append("${filter.subject}·专项：$nodeName")
                    if (scopeTag != null) append(" ($scopeTag)")
                },
                mode = "topic",
                questions = qs,
                rationale = buildString {
                    if (scopeTag != null) append("[$scopeTag] ")
                    append("按考纲节点「$nodeName」+ 难度 ${filter.minDifficulty}~${filter.maxDifficulty} + ${filter.sceneMode.shortLabel} 筛选")
                },
                supplySuggestion = supply,
            )
        }

        // 5. Daily AI Targeted Session (Scene-Constrained 60 / 25 / 15)
        val analytics = studyRepository.buildSubjectAnalytics(filter.subject)
        val targetCount = filter.count.coerceIn(1, 30)
        val picked = linkedMapOf<Long, StudyQuestion>()

        val weakQuota = ceil(targetCount * 0.60).toInt()
        val reviewQuota = maxOf(1, (targetCount * 0.15).toInt())

        // 5a. 60% Weakest nodes & active prescriptions
        val activePrescription = analytics.activePrescriptions.firstOrNull()
        if (activePrescription != null) {
            val pSubTypes = activePrescription.subTypes.map { SubQuestionType.fromWire(it) }
                .filter { it != SubQuestionType.GENERAL }.toSet()
            val pQuestions = studyRepository.listCandidateQuestions(
                subject = filter.subject,
                sceneMode = filter.sceneMode,
                minDifficulty = maxOf(filter.minDifficulty, activePrescription.diffMin),
                maxDifficulty = minOf(filter.maxDifficulty, activePrescription.diffMax),
                subTypes = filter.subTypes.ifEmpty { pSubTypes },
                nodeCodes = activePrescription.nodeCodes.toSet(),
                paperRemoteIds = scopedPaperIds,
                limit = weakQuota,
            )
            for (q in pQuestions) picked[q.id] = q
        }

        if (picked.size < weakQuota) {
            val weakNodes = analytics.masteryRows
                .sortedWith(compareBy<com.jingshibang.crawler.model.KnowledgeMasteryRow> { it.masteryScore }.thenByDescending { it.node.examWeight })
                .take(3)
                .map { it.node.code }
                .toSet()
            if (weakNodes.isNotEmpty()) {
                val weakQs = studyRepository.listCandidateQuestions(
                    subject = filter.subject,
                    sceneMode = filter.sceneMode,
                    minDifficulty = filter.minDifficulty,
                    maxDifficulty = filter.maxDifficulty,
                    subTypes = filter.subTypes,
                    nodeCodes = weakNodes,
                    paperRemoteIds = scopedPaperIds,
                    limit = weakQuota - picked.size + 4,
                )
                for (q in weakQs) {
                    if (picked.size >= weakQuota) break
                    picked[q.id] = q
                }
            }
        }

        // 5b. 15% FSRS due reviews matching current scene
        val dueQs = studyRepository.listDueReviewQuestions(
            subject = filter.subject,
            sceneMode = filter.sceneMode,
            limit = reviewQuota + 2,
            paperRemoteIds = scopedPaperIds,
        )
        var addedReview = 0
        for (q in dueQs) {
            if (addedReview >= reviewQuota || picked.size >= targetCount) break
            if (q.id !in picked) {
                picked[q.id] = q
                addedReview += 1
            }
        }

        // 5c. 25% + backfill from mid-mastery / general scene-compatible pool
        if (picked.size < targetCount) {
            val pool = studyRepository.listCandidateQuestions(
                subject = filter.subject,
                sceneMode = filter.sceneMode,
                minDifficulty = filter.minDifficulty,
                maxDifficulty = filter.maxDifficulty,
                subTypes = filter.subTypes,
                paperRemoteIds = scopedPaperIds,
                limit = targetCount * 2,
            )
            for (q in pool) {
                if (picked.size >= targetCount) break
                picked[q.id] = q
            }
        }

        val finalList = picked.values.toList()
        val supply = if (finalList.size < 3) {
            if (scopedPaperIds.isNotEmpty()) {
                buildScopedEmptySuggestion(
                    filter,
                    scopedPaperIds,
                    "所选 ${scopedPaperIds.size} 份卷子中符合「${filter.sceneMode.shortLabel} / 难度 ${filter.minDifficulty}~${filter.maxDifficulty}★」的题目仅 ${finalList.size} 道，可切换桌面模式或放宽筛选条件",
                )
            } else {
                val kw = activePrescription?.searchKeywords?.firstOrNull()
                    ?: if (filter.subject == "英语") "北京高三英语" else "北京高三${filter.subject}"
                SupplySuggestion(
                    reason = "本地「${filter.subject} · ${filter.sceneMode.shortLabel}」可用题目仅 ${finalList.size} 道，点击一键从菁师帮补充北京真题",
                    searchOptions = SearchOptions(subject = filter.subject, grade = "高三", keyword = kw),
                )
            }
        } else {
            null
        }

        val rationale = buildString {
            if (scopedPaperIds.isNotEmpty()) {
                val singleTitle = if (scopedPaperIds.size == 1) {
                    finalList.firstOrNull()?.paperTitle?.take(22)
                } else {
                    null
                }
                if (singleTitle != null) {
                    append("限定试卷「$singleTitle」 · ")
                } else {
                    append("限定 ${scopedPaperIds.size} 份指定试卷 · ")
                }
            }
            append("${filter.sceneMode.label} · 难度 ${filter.minDifficulty}~${filter.maxDifficulty} 级")
            if (activePrescription != null) {
                append(" · 优先消化处方「${activePrescription.rootCauseLabel}」(${activePrescription.currentStreak}/${activePrescription.targetStreak})")
            }
        }
        return PracticePlanResult(
            title = if (scopeTag != null) "${filter.subject}·AI 靶向特训 ($scopeTag)" else "${filter.subject}·AI 靶向特训",
            mode = "targeted",
            questions = finalList,
            activePrescriptionId = activePrescription?.id,
            rationale = rationale,
            supplySuggestion = supply,
        )
    }

    private fun buildScopedEmptySuggestion(
        filter: PracticeSessionFilter,
        scopedPaperIds: Set<String>,
        fallbackReason: String,
    ): SupplySuggestion {
        val totalParsedInScope = studyRepository.countQuestionsInPapers(scopedPaperIds)
        val reason = if (totalParsedInScope == 0) {
            "所选 ${scopedPaperIds.size} 份卷子目前仅下载了 PDF、尚未 AI 切题入库，请先在范围选择弹窗或题库详情中点击「AI 切题入库」"
        } else {
            fallbackReason
        }
        return SupplySuggestion(
            reason = reason,
            searchOptions = SearchOptions(subject = filter.subject, grade = "高三", region = "北京"),
        )
    }

    private fun buildForPrescription(
        prescription: TargetedPrescription,
        filter: PracticeSessionFilter,
    ): PracticePlanResult {
        val scopedPaperIds = filter.paperRemoteIds
        val pSubTypes = prescription.subTypes
            .map { SubQuestionType.fromWire(it) }
            .filter { it != SubQuestionType.GENERAL }
            .toSet()

        // Try strict node + subType + diff + scene match first, then gently relax subType/diff while preserving sceneMode & paper scope
        var qs = studyRepository.listCandidateQuestions(
            subject = prescription.subject,
            sceneMode = filter.sceneMode,
            minDifficulty = prescription.diffMin,
            maxDifficulty = prescription.diffMax,
            subTypes = pSubTypes,
            nodeCodes = prescription.nodeCodes.toSet(),
            paperRemoteIds = scopedPaperIds,
            limit = filter.count,
        )
        if (qs.size < filter.count) {
            val broader = studyRepository.listCandidateQuestions(
                subject = prescription.subject,
                sceneMode = filter.sceneMode,
                minDifficulty = 1,
                maxDifficulty = 5,
                nodeCodes = prescription.nodeCodes.toSet(),
                paperRemoteIds = scopedPaperIds,
                limit = filter.count * 2,
            )
            val merged = LinkedHashMap<Long, StudyQuestion>()
            qs.forEach { merged[it.id] = it }
            broader.forEach { if (merged.size < filter.count) merged[it.id] = it }
            qs = merged.values.toList()
        }

        val supply = if (qs.size < 3) {
            if (scopedPaperIds.isNotEmpty()) {
                buildScopedEmptySuggestion(
                    filter,
                    scopedPaperIds,
                    "所选 ${scopedPaperIds.size} 份卷子中匹配处方「${prescription.rootCauseLabel}」的题目仅 ${qs.size} 道，可取消卷子范围限定",
                )
            } else {
                val kw = prescription.searchKeywords.firstOrNull() ?: "北京高三${prescription.subject}"
                SupplySuggestion(
                    reason = "处方「${prescription.rootCauseLabel}」本地仅匹配到 ${qs.size} 道 ${filter.sceneMode.shortLabel} 真题，可去菁师帮拉卷或由 AI 生成同类变式",
                    searchOptions = SearchOptions(subject = prescription.subject, grade = "高三", keyword = kw),
                )
            }
        } else {
            null
        }

        val scopePrefix = if (scopedPaperIds.isNotEmpty()) "[限定 ${scopedPaperIds.size} 份卷] " else ""
        return PracticePlanResult(
            title = "靶向处方 · ${prescription.rootCauseLabel}",
            mode = "prescription",
            questions = qs,
            activePrescriptionId = prescription.id,
            rationale = "${scopePrefix}针对病根「${prescription.specificFlaw}」按 ${filter.sceneMode.shortLabel} 精准选练（连对 ${prescription.targetStreak} 题自动销号）",
            supplySuggestion = supply,
        )
    }
}

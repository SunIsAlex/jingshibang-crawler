package com.jingshibang.crawler.model

import com.jingshibang.crawler.config.StudySceneMode
import org.json.JSONArray
import org.json.JSONObject

enum class ScratchpadLevel(val level: Int, val label: String, val shortLabel: String) {
    NONE(0, "免草稿（心算/阅读直出）", "免草稿"),
    LIGHT(1, "轻草稿（屏幕简画即可）", "轻草稿"),
    HEAVY(2, "需纸笔（复杂演算）", "需纸笔"),
    ;

    companion object {
        fun fromLevel(v: Int): ScratchpadLevel = entries.firstOrNull { it.level == v } ?: LIGHT
    }
}

enum class AnswerSource(val wire: String, val badge: String) {
    PAPER("paper", "原卷答案"),
    AI_GENERATED("ai_generated", "AI 参考"),
    NONE("", "暂无答案"),
    ;

    companion object {
        fun fromWire(v: String?): AnswerSource = entries.firstOrNull { it.wire == v } ?: NONE
    }
}

enum class SubQuestionType(
    val wire: String,
    val zhName: String,
    val subject: String,
    val defaultScratchpad: Int,
    val defaultSeconds: Int,
) {
    // English
    CLOZE("cloze", "完形填空", "英语", 0, 45),
    GRAMMAR_CLOZE("grammar_cloze", "语法填空", "英语", 0, 40),
    READING_DETAIL("reading_detail", "阅读细节", "英语", 0, 75),
    READING_MAIN("reading_main", "阅读主旨/标题", "英语", 0, 80),
    READING_7CHOOSE5("reading_7choose5", "七选五", "英语", 0, 70),
    // Physics
    PHY_CONCEPT("phy_concept", "物理概念定性", "物理", 0, 60),
    PHY_GRAPH("phy_graph", "图像/实验分析", "物理", 0, 90),
    PHY_CALC_SHORT("phy_calc_short", "短计算/填空", "物理", 1, 120),
    PHY_CALC_ESSAY("phy_calc_essay", "综合计算大题", "物理", 2, 300),
    // Chemistry
    CHEM_CONCEPT("chem_concept", "化学概念/STSE", "化学", 0, 50),
    CHEM_EQUATION("chem_equation", "方程式判断", "化学", 0, 65),
    CHEM_PROCESS("chem_process", "工艺/实验探究", "化学", 1, 180),
    CHEM_CALC("chem_calc", "平衡/滴定计算", "化学", 2, 240),
    // Biology
    BIO_CONCEPT("bio_concept", "生物概念辨析", "生物", 0, 50),
    BIO_DIAGRAM("bio_diagram", "图解/曲线分析", "生物", 0, 80),
    BIO_GENETICS("bio_genetics", "遗传推导计算", "生物", 2, 180),
    BIO_EXPERIMENT("bio_experiment", "实验探究大题", "生物", 1, 200),
    // Fallback
    GENERAL("general", "综合题", "通用", 1, 120),
    ;

    companion object {
        fun fromWire(value: String?): SubQuestionType =
            entries.firstOrNull { it.wire == value } ?: GENERAL

        fun forSubject(subject: String): List<SubQuestionType> =
            entries.filter { it.subject == subject }
    }
}

data class PassageGroup(
    val id: Long,
    val paperId: Long,
    val sectionType: String, // "cloze" | "grammar_cloze" | "reading"
    val label: String,       // "A", "B", "C", "D", "完形", "语法填空A"
    val title: String?,
    val paragraphs: List<String>,
    val passageText: String,
    val overview: String?,
)

data class KnowledgeNode(
    val id: Long,
    val code: String,
    val subject: String,
    val parentCode: String?,
    val name: String,
    val examWeight: Int,
)

data class KnowledgeMasteryRow(
    val node: KnowledgeNode,
    val masteryScore: Double,
    val totalAttempts: Int,
    val correctAttempts: Int,
    val topErrorType: String?,
    val questionCount: Int,
    val unseenCount: Int,
)

data class StudyQuestion(
    val id: Long,
    val paperId: Long,
    val paperRemoteId: String,
    val paperTitle: String,
    val subject: String,
    val questionNo: String,
    val questionType: QuestionType,
    val subType: SubQuestionType,
    val difficultyLevel: Int,         // 1..5
    val scratchpadLevel: ScratchpadLevel,
    val estimatedSec: Int,
    val stemMarkdown: String,
    val options: List<ExtractedOption>,
    val assets: List<AssetRecord>,
    val questionCropPath: String?,
    val answer: String?,
    val analysis: String?,
    val answerSource: AnswerSource,
    val blankHint: String?,
    val passageGroup: PassageGroup?,
    val subIndex: Int?,
    val nodeCodes: List<String>,
    val nodeNames: List<String>,
) {
    val difficultyLabel: String
        get() = when (difficultyLevel.coerceIn(1, 5)) {
            1 -> "★☆☆☆☆ 基础"
            2 -> "★★☆☆☆ 常规"
            3 -> "★★★☆☆ 中档"
            4 -> "★★★★☆ 拔高"
            else -> "★★★★★ 压轴"
        }
}

data class PracticeSessionFilter(
    val subject: String,
    val sceneMode: StudySceneMode,
    val minDifficulty: Int = 1,
    val maxDifficulty: Int = 5,
    val subTypes: Set<SubQuestionType> = emptySet(),
    val nodeCode: String? = null,
    val prescriptionId: Long? = null,
    val paperRemoteId: String? = null,
    val paperRemoteIds: Set<String> = emptySet(),
    val count: Int = 8,
    val onlyDueReview: Boolean = false,
)

data class MistakeDiagnosis(
    val rootCauseCategory: String,
    val rootCauseLabel: String,
    val specificFlaw: String,
    val confusedPair: String?,
    val microSkills: List<String>,
    val recommendedNodeCodes: List<String>,
    val targetSubTypes: List<String>,
    val targetDiffMin: Int,
    val targetDiffMax: Int,
    val searchKeywords: List<String>,
    val coachingTip: String,
) {
    fun toJson(): String = JSONObject().apply {
        put("root_cause_category", rootCauseCategory)
        put("root_cause_label", rootCauseLabel)
        put("specific_flaw", specificFlaw)
        if (confusedPair != null) put("confused_pair", confusedPair)
        put("micro_skills", JSONArray(microSkills))
        put("recommended_node_codes", JSONArray(recommendedNodeCodes))
        put("target_sub_types", JSONArray(targetSubTypes))
        put("target_diff_min", targetDiffMin)
        put("target_diff_max", targetDiffMax)
        put("search_keywords", JSONArray(searchKeywords))
        put("coaching_tip", coachingTip)
    }.toString()

    companion object {
        fun fromJson(raw: String): MistakeDiagnosis? {
            return try {
                val obj = JSONObject(raw)
                fun listOfStrings(key: String): List<String> {
                    val arr = obj.optJSONArray(key) ?: return emptyList()
                    return (0 until arr.length()).mapNotNull { i -> arr.optString(i).takeIf { it.isNotBlank() } }
                }
                MistakeDiagnosis(
                    rootCauseCategory = obj.optString("root_cause_category", "concept_gap"),
                    rootCauseLabel = obj.optString("root_cause_label", "概念/知识点薄弱"),
                    specificFlaw = obj.optString("specific_flaw", ""),
                    confusedPair = obj.optString("confused_pair", "").takeIf { it.isNotBlank() && it != "null" },
                    microSkills = listOfStrings("micro_skills"),
                    recommendedNodeCodes = listOfStrings("recommended_node_codes"),
                    targetSubTypes = listOfStrings("target_sub_types"),
                    targetDiffMin = obj.optInt("target_diff_min", 1).coerceIn(1, 5),
                    targetDiffMax = obj.optInt("target_diff_max", 3).coerceIn(1, 5),
                    searchKeywords = listOfStrings("search_keywords"),
                    coachingTip = obj.optString("coaching_tip", ""),
                )
            } catch (_: Throwable) {
                null
            }
        }
    }
}

data class TargetedPrescription(
    val id: Long,
    val subject: String,
    val sourceQuestionId: Long?,
    val rootCauseLabel: String,
    val specificFlaw: String,
    val confusedPair: String?,
    val nodeCodes: List<String>,
    val subTypes: List<String>,
    val diffMin: Int,
    val diffMax: Int,
    val searchKeywords: List<String>,
    val targetStreak: Int,
    val currentStreak: Int,
    val status: String, // "active" | "resolved"
    val createdAt: String,
)

data class MistakeRecord(
    val attemptId: Long,
    val question: StudyQuestion,
    val lastUserAnswer: String,
    val lastPhotoPath: String?,
    val errorType: String?,
    val aiFeedback: String?,
    val diagnosis: MistakeDiagnosis?,
    val nextReviewAt: String?,
    val lapses: Int,
    val attemptedAt: String,
)

data class PracticeAttemptInput(
    val sessionId: Long,
    val questionId: Long,
    val userAnswer: String,
    val photoPath: String? = null,
    val isCorrect: Boolean,
    val durationSec: Int,
    val hintsUsed: Int = 0,
    val errorType: String? = null,
    val aiFeedback: String? = null,
    val diagnosis: MistakeDiagnosis? = null,
)

data class SubjectAnalytics(
    val subject: String,
    val totalQuestions: Int,
    val commuteFriendlyCount: Int,
    val attemptedCount: Int,
    val totalAttempts: Int,
    val correctAttempts: Int,
    val dueReviewCount: Int,
    val activePrescriptions: List<TargetedPrescription>,
    val masteryRows: List<KnowledgeMasteryRow>,
    val errorBreakdown: Map<String, Int>,
    val difficultyAccuracy: Map<Int, Pair<Int, Int>>, // level -> (correct, total)
    val subTypeAccuracy: Map<SubQuestionType, Pair<Int, Int>>,
)

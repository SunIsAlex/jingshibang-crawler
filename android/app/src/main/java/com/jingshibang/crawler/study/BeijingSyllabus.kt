package com.jingshibang.crawler.study

import com.jingshibang.crawler.model.QuestionType
import com.jingshibang.crawler.model.ScratchpadLevel
import com.jingshibang.crawler.model.SubQuestionType

data class SyllabusNodeSeed(
    val code: String,
    val subject: String,
    val parentCode: String?,
    val name: String,
    val examWeight: Int,
    val keywords: List<String>,
)

data class HeuristicQuestionMeta(
    val subType: SubQuestionType,
    val difficultyLevel: Int,
    val scratchpadLevel: ScratchpadLevel,
    val estimatedSec: Int,
    val nodeCodes: List<String>,
    val sourceTier: String,
)

object BeijingSyllabus {
    val SUPPORTED_SUBJECTS = listOf("英语", "物理", "化学", "生物")

    val NODES: List<SyllabusNodeSeed> = listOf(
        // ---- 高中英语（北京卷核心考纲）----
        SyllabusNodeSeed("ENG_CLOZE_CONTEXT", "英语", null, "完形填空·语境逻辑与情感线索", 9, listOf("完形", "cloze", "上下文", "逻辑")),
        SyllabusNodeSeed("ENG_CLOZE_VOCAB", "英语", null, "完形填空·高频动词/名词/形容词辨析", 8, listOf("词义辨析", "搭配", "短语")),
        SyllabusNodeSeed("ENG_GRAM_NONFINITE", "英语", null, "语法填空·非谓语动词(to do/doing/done)", 10, listOf("非谓语", "分词", "不定式", "动名词")),
        SyllabusNodeSeed("ENG_GRAM_TENSE", "英语", null, "语法填空·时态与被动语态", 9, listOf("时态", "语态", "被动", "完成时")),
        SyllabusNodeSeed("ENG_GRAM_CLAUSE", "英语", null, "语法填空·定语/名词性/状语从句", 9, listOf("从句", "which", "that", "where", "what", "although", "unless")),
        SyllabusNodeSeed("ENG_GRAM_MORPH", "英语", null, "语法填空·词性转换/冠词/介词/代词", 8, listOf("词性转换", "介词", "冠词", "代词", "比较级")),
        SyllabusNodeSeed("ENG_READ_DETAIL", "英语", null, "阅读理解·细节定位与同义替换", 8, listOf("according to", "which of the following", "细节")),
        SyllabusNodeSeed("ENG_READ_MAIN", "英语", null, "阅读理解·主旨大意与最佳标题", 10, listOf("best title", "main idea", "mainly about", "purpose", "主旨", "标题")),
        SyllabusNodeSeed("ENG_READ_INFER", "英语", null, "阅读理解·推理判断与作者态度", 9, listOf("infer", "imply", "attitude", "suggest", "推理")),
        SyllabusNodeSeed("ENG_READ_7C5", "英语", null, "阅读七选五·段际衔接与指代", 8, listOf("七选五", "衔接", "过渡")),

        // ---- 高中物理（北京卷核心考纲）----
        SyllabusNodeSeed("PHY_KINEMATICS", "物理", null, "运动学与图像(v-t/x-t)", 7, listOf("匀变速", "加速度", "v-t", "x-t", "位移", "自由落体", "平抛")),
        SyllabusNodeSeed("PHY_NEWTON_FORCE", "物理", null, "受力分析与牛顿运动定律", 9, listOf("摩擦力", "弹力", "平衡", "牛顿", "加速度", "连接体", "斜面", "受力")),
        SyllabusNodeSeed("PHY_CIRCULAR_GRAV", "物理", null, "圆周运动与万有引力天体", 8, listOf("向心力", "圆周", "万有引力", "卫星", "轨道", "宇宙速度", "开普勒")),
        SyllabusNodeSeed("PHY_WORK_MOMENTUM", "物理", null, "功与能·动能定理·动量守恒", 10, listOf("动能定理", "机械能", "动量", "碰撞", "冲量", "弹簧", "板块")),
        SyllabusNodeSeed("PHY_ELECTRIC", "物理", null, "静电场与恒定电路", 9, listOf("电场", "电势", "等势面", "电容器", "欧姆", "电动势", "内阻", "电路")),
        SyllabusNodeSeed("PHY_MAGNETIC", "物理", null, "磁场与带电粒子偏转", 9, listOf("磁场", "洛伦兹", "安培力", "磁感应强度", "回旋", "质谱仪")),
        SyllabusNodeSeed("PHY_EM_INDUCTION", "物理", null, "电磁感应与交变电流", 10, listOf("电磁感应", "楞次", "法拉第", "磁通量", "导体棒", "变压器", "交流电")),
        SyllabusNodeSeed("PHY_WAVE_OPTICS", "物理", null, "机械波·光学·热学与原子物理", 8, listOf("简谐", "波速", "干涉", "衍射", "折射", "全反射", "光电效应", "核反应", "理想气体", "热力学")),
        SyllabusNodeSeed("PHY_EXPERIMENT", "物理", null, "北京物理实验与误差探究", 9, listOf("游标卡尺", "螺旋测微器", "打点计时器", "多用电表", "伏安法", "实验")),

        // ---- 高中化学（北京卷核心考纲）----
        SyllabusNodeSeed("CHEM_STSE_CONCEPT", "化学", null, "化学与生活(STSE)及物质分类", 7, listOf("STSE", "材料", "环境", "胶体", "同分异构", "阿伏加德罗", "mol")),
        SyllabusNodeSeed("CHEM_REDOX_ION", "化学", null, "离子反应与氧化还原方程式", 9, listOf("离子方程式", "氧化还原", "氧化剂", "还原剂", "离子共存", "电子转移")),
        SyllabusNodeSeed("CHEM_PERIODIC_STRUCT", "化学", null, "元素周期律与物质结构性质", 8, listOf("周期表", "原子半径", "电负性", "杂化", "氢键", "晶体", "配合物")),
        SyllabusNodeSeed("CHEM_ELECTRO", "化学", null, "电化学(原电池/电解池/腐蚀)", 10, listOf("原电池", "电解池", "阳极", "阴极", "负极", "正极", "质子交换膜", "燃料电池")),
        SyllabusNodeSeed("CHEM_EQUILIBRIUM", "化学", null, "反应速率·化学平衡与水溶液", 10, listOf("平衡常数", "转化率", "勒夏特列", "pH", "水解", "电离", "Ksp", "滴定", "ΔH")),
        SyllabusNodeSeed("CHEM_INORGANIC_PROC", "化学", null, "元素化合物与工业流程", 9, listOf("浸出", "滤渣", "焙烧", "流程", "铁", "铜", "铝", "氮", "硫", "氯")),
        SyllabusNodeSeed("CHEM_ORGANIC", "化学", null, "有机化学结构·反应与合成", 9, listOf("官能团", "取代", "加成", "消去", "酯化", "高分子", "合成路线", "苯")),
        SyllabusNodeSeed("CHEM_EXPERIMENT", "化学", null, "北京化学实验探究与现象解释", 10, listOf("实验装置", "现象", "检验", "除杂", "对比实验", "探究")),

        // ---- 高中生物（北京卷核心考纲）----
        SyllabusNodeSeed("BIO_CELL_STRUCT", "生物", null, "细胞分子组成与结构运输", 7, listOf("蛋白质", "核酸", "细胞膜", "细胞器", "主动运输", "协助扩散", "渗透", "ATP")),
        SyllabusNodeSeed("BIO_METABOLISM", "生物", null, "酶·细胞呼吸与光合作用", 10, listOf("酶", "呼吸作用", "线粒体", "光合作用", "叶绿体", "光反应", "暗反应", "CO2")),
        SyllabusNodeSeed("BIO_CELL_CYCLE", "生物", null, "有丝分裂·减数分裂与细胞分化", 8, listOf("有丝分裂", "减数分裂", "染色体", "同源染色体", "分化", "凋亡", "癌变")),
        SyllabusNodeSeed("BIO_GENETICS", "生物", null, "遗传规律·伴性遗传与分子遗传", 10, listOf("孟德尔", "自由组合", "伴性", "系谱图", "DNA", "转录", "翻译", "基因突变", "PCR")),
        SyllabusNodeSeed("BIO_HOMEOSTASIS", "生物", null, "神经·体液·免疫调节与植物激素", 10, listOf("突触", "动作电位", "反射弧", "激素", "反馈", "免疫", "T细胞", "抗体", "生长素")),
        SyllabusNodeSeed("BIO_ECOLOGY", "生物", null, "种群·群落与生态系统", 8, listOf("种群", "K值", "演替", "食物链", "能量流动", "碳循环", "生物多样性")),
        SyllabusNodeSeed("BIO_BIOTECH_EXP", "生物", null, "基因工程·细胞工程与实验探究", 9, listOf("限制酶", "质粒", "载体", "单克隆抗体", "组织培养", "对照组", "自变量", "实验")),
    )

    fun nodesForSubject(subject: String): List<SyllabusNodeSeed> =
        NODES.filter { it.subject == subject }

    fun inferPaperTier(title: String): String = when {
        title.contains("高考真题") -> "gaokao"
        title.contains("二模") -> "mock2"
        title.contains("一模") -> "mock1"
        title.contains("期末") || title.contains("期中") -> "term"
        else -> "school"
    }

    fun inferSubject(paperSubject: String?, paperTitle: String): String {
        val raw = "${paperSubject.orEmpty()} $paperTitle"
        return when {
            raw.contains("英语") || raw.contains("English", ignoreCase = true) -> "英语"
            raw.contains("物理") -> "物理"
            raw.contains("化学") -> "化学"
            raw.contains("生物") -> "生物"
            raw.contains("数学") -> "数学"
            else -> paperSubject?.takeIf { it.isNotBlank() } ?: "英语"
        }
    }

    fun inferQuestionMeta(
        subject: String,
        paperTitle: String,
        questionType: QuestionType,
        stemMarkdown: String,
        optionsCount: Int,
        hasImages: Boolean,
        explicitSubType: SubQuestionType? = null,
    ): HeuristicQuestionMeta {
        val tier = inferPaperTier(paperTitle)
        val combined = stemMarkdown.lowercase()

        val subType = explicitSubType ?: when (subject) {
            "英语" -> when {
                questionType == QuestionType.FILL_BLANK -> SubQuestionType.GRAMMAR_CLOZE
                Regex("""best title|main idea|mainly about|purpose|主旨|标题""", RegexOption.IGNORE_CASE).containsMatchIn(stemMarkdown) ->
                    SubQuestionType.READING_MAIN
                questionType == QuestionType.SINGLE_CHOICE && stemMarkdown.length < 40 -> SubQuestionType.CLOZE
                else -> SubQuestionType.READING_DETAIL
            }
            "物理" -> when {
                questionType == QuestionType.SHORT_ANSWER || questionType == QuestionType.PROOF -> SubQuestionType.PHY_CALC_ESSAY
                questionType == QuestionType.FILL_BLANK -> SubQuestionType.PHY_CALC_SHORT
                hasImages || Regex("""图|实验|图像|曲线|装置""").containsMatchIn(stemMarkdown) -> SubQuestionType.PHY_GRAPH
                else -> SubQuestionType.PHY_CONCEPT
            }
            "化学" -> when {
                questionType == QuestionType.SHORT_ANSWER || questionType == QuestionType.PROOF -> SubQuestionType.CHEM_PROCESS
                Regex("""离子方程式|化学方程式|电极反应|热化学""").containsMatchIn(stemMarkdown) -> SubQuestionType.CHEM_EQUATION
                Regex("""计算|浓度|转化率|Ksp|滴定|平衡常数""").containsMatchIn(stemMarkdown) && questionType != QuestionType.SINGLE_CHOICE ->
                    SubQuestionType.CHEM_CALC
                else -> SubQuestionType.CHEM_CONCEPT
            }
            "生物" -> when {
                questionType == QuestionType.SHORT_ANSWER -> SubQuestionType.BIO_EXPERIMENT
                Regex("""系谱|基因型|概率|杂交|F2|比例""").containsMatchIn(stemMarkdown) -> SubQuestionType.BIO_GENETICS
                hasImages || Regex("""图|曲线|过程|示意图""").containsMatchIn(stemMarkdown) -> SubQuestionType.BIO_DIAGRAM
                else -> SubQuestionType.BIO_CONCEPT
            }
            else -> SubQuestionType.GENERAL
        }

        // Scratchpad level: 0 = commute/mental friendly, 1 = light screen scratch, 2 = paper & pen
        val heavyCalcPattern = Regex("""求[：:\s]|计算|推导|证明|分\s*\)?\s*$|\(\s*1\s*\)|（\s*1\s*）|写出.*过程""")
        val hasHeavyLatex = Regex("""\\frac|\\int|\\sum|\\sqrt""").findAll(stemMarkdown).count() >= 3
        val scratchpad = when {
            subject == "英语" -> ScratchpadLevel.NONE
            questionType == QuestionType.SHORT_ANSWER || questionType == QuestionType.PROOF -> ScratchpadLevel.HEAVY
            subType.defaultScratchpad == 2 -> ScratchpadLevel.HEAVY
            (questionType == QuestionType.SINGLE_CHOICE || questionType == QuestionType.MULTIPLE_CHOICE || questionType == QuestionType.TRUE_FALSE) &&
                !heavyCalcPattern.containsMatchIn(stemMarkdown) && !hasHeavyLatex -> {
                if (subType == SubQuestionType.PHY_CALC_SHORT || subType == SubQuestionType.CHEM_CALC) {
                    ScratchpadLevel.LIGHT
                } else {
                    ScratchpadLevel.NONE
                }
            }
            hasHeavyLatex -> ScratchpadLevel.HEAVY
            else -> ScratchpadLevel.fromLevel(subType.defaultScratchpad)
        }

        // Difficulty heuristic 1..5
        var diff = when (tier) {
            "gaokao" -> 3
            "mock2" -> 3
            "mock1" -> 3
            else -> 2
        }
        if (questionType == QuestionType.MULTIPLE_CHOICE) diff += 1
        if (questionType == QuestionType.SHORT_ANSWER || questionType == QuestionType.PROOF) diff += 1
        if (subType == SubQuestionType.READING_MAIN || subType == SubQuestionType.PHY_CALC_ESSAY || subType == SubQuestionType.BIO_GENETICS) {
            diff += 1
        }
        if (subType == SubQuestionType.CHEM_CONCEPT || subType == SubQuestionType.BIO_CONCEPT) {
            diff -= 1
        }
        diff = diff.coerceIn(1, 5)

        val subjectNodes = nodesForSubject(subject)
        val scopedNodes = if (subject == "英语") {
            val prefix = when (subType) {
                SubQuestionType.CLOZE -> "ENG_CLOZE_"
                SubQuestionType.GRAMMAR_CLOZE -> "ENG_GRAM_"
                SubQuestionType.READING_DETAIL, SubQuestionType.READING_MAIN, SubQuestionType.READING_7CHOOSE5 -> "ENG_READ_"
                else -> null
            }
            if (prefix != null) subjectNodes.filter { it.code.startsWith(prefix) } else subjectNodes
        } else {
            subjectNodes
        }
        val matchedCodes = scopedNodes.filter { node ->
            node.keywords.any { kw -> combined.contains(kw.lowercase()) }
        }.take(2).map { it.code }
        val finalNodes = if (matchedCodes.isNotEmpty()) {
            matchedCodes
        } else {
            val fallback = when (subType) {
                SubQuestionType.CLOZE -> "ENG_CLOZE_CONTEXT"
                SubQuestionType.GRAMMAR_CLOZE -> "ENG_GRAM_NONFINITE"
                SubQuestionType.READING_MAIN -> "ENG_READ_MAIN"
                SubQuestionType.READING_DETAIL -> "ENG_READ_DETAIL"
                SubQuestionType.READING_7CHOOSE5 -> "ENG_READ_7C5"
                else -> subjectNodes.firstOrNull()?.code
            }
            listOfNotNull(fallback)
        }

        val estSec = when {
            scratchpad == ScratchpadLevel.NONE -> subType.defaultSeconds.coerceAtMost(90)
            scratchpad == ScratchpadLevel.LIGHT -> subType.defaultSeconds.coerceIn(60, 180)
            else -> subType.defaultSeconds.coerceAtLeast(180)
        }

        return HeuristicQuestionMeta(
            subType = subType,
            difficultyLevel = diff,
            scratchpadLevel = scratchpad,
            estimatedSec = estSec,
            nodeCodes = finalNodes,
            sourceTier = tier,
        )
    }
}

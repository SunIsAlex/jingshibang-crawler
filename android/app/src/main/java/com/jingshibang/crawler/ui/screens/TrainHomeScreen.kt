package com.jingshibang.crawler.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DirectionsBus
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.LibraryBooks
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.jingshibang.crawler.config.StudySceneMode
import com.jingshibang.crawler.model.PaperSummaryRow
import com.jingshibang.crawler.model.SearchOptions
import com.jingshibang.crawler.model.SubQuestionType
import com.jingshibang.crawler.model.SubjectAnalytics
import com.jingshibang.crawler.model.TargetedPrescription
import com.jingshibang.crawler.study.BeijingSyllabus
import com.jingshibang.crawler.ui.components.DuoButton
import com.jingshibang.crawler.ui.components.DuoButtonStyle
import com.jingshibang.crawler.ui.components.DuoCard
import com.jingshibang.crawler.ui.components.DuoChip
import com.jingshibang.crawler.ui.components.DuoCompactButton
import com.jingshibang.crawler.ui.components.DuoMascotBanner
import com.jingshibang.crawler.ui.components.DuoOwlMood
import com.jingshibang.crawler.ui.components.DuoProgressBar
import com.jingshibang.crawler.ui.components.DuoSound
import com.jingshibang.crawler.ui.components.DuoSoundPlayer
import com.jingshibang.crawler.ui.theme.DuoPalette
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TrainHomeScreen(
    activeSubject: String,
    sceneMode: StudySceneMode,
    analytics: SubjectAnalytics,
    localPapers: List<PaperSummaryRow>,
    selectedPaperIds: Set<String>,
    aiCleaningPaperId: String?,
    aiCleanStageText: String?,
    isAiTagging: Boolean,
    autoSupplyStatus: String?,
    onSelectSubject: (String) -> Unit,
    onSelectSceneMode: (StudySceneMode) -> Unit,
    onUpdatePaperScope: (Set<String>) -> Unit,
    onCleanPaperWithAi: (PaperSummaryRow) -> Unit,
    onCleanPapersWithAi: (List<PaperSummaryRow>) -> Unit,
    onStartTargetedPractice: (minDiff: Int, maxDiff: Int, subTypes: Set<SubQuestionType>) -> Unit,
    onStartDueReview: () -> Unit,
    onStartNodeDrill: (String) -> Unit,
    onStartPrescriptionDrill: (TargetedPrescription) -> Unit,
    onResolvePrescription: (Long) -> Unit,
    onBatchAiTag: () -> Unit,
    onAiAutoFindAndCrawl: (subject: String, goal: String) -> Unit,
    onGoSupplySearch: (SearchOptions) -> Unit,
) {
    val context = LocalContext.current
    var showFilterPanel by remember { mutableStateOf(false) }
    var showPaperScopeDialog by remember { mutableStateOf(false) }
    var minDiff by remember { mutableIntStateOf(1) }
    var maxDiff by remember { mutableIntStateOf(5) }
    var selectedSubTypes by remember(activeSubject) { mutableStateOf(emptySet<SubQuestionType>()) }

    val subjectPapers = remember(localPapers, activeSubject) {
        localPapers.filter { paper ->
            paper.subject?.contains(activeSubject) == true || paper.title.contains(activeSubject)
        }
    }
    val otherPapers = remember(localPapers, subjectPapers) {
        val ids = subjectPapers.map { it.remoteId }.toSet()
        localPapers.filter { it.remoteId !in ids }
    }
    val readySubjectPapers = remember(subjectPapers) {
        subjectPapers.filter { it.questionCount > 0 }
    }
    val selectedPapers = remember(localPapers, selectedPaperIds) {
        localPapers.filter { it.remoteId in selectedPaperIds }
    }
    val selectedQuestionCount = remember(selectedPapers) {
        selectedPapers.sumOf { it.questionCount }
    }

    val subjectSubTypes = remember(activeSubject) { SubQuestionType.forSubject(activeSubject) }
    val weakNodes = remember(analytics.masteryRows) {
        analytics.masteryRows
            .sortedWith(
                compareByDescending<com.jingshibang.crawler.model.KnowledgeMasteryRow> { it.questionCount > 0 }
                    .thenBy { it.masteryScore }
                    .thenByDescending { it.node.examWeight },
            )
            .take(5)
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(DuoPalette.White),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // 0. Duolingo Horizontal Category Filter Tabs (.filter-tabs)
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (subj in BeijingSyllabus.SUPPORTED_SUBJECTS) {
                    DuoChip(
                        label = "高中$subj",
                        selected = activeSubject == subj,
                        onClick = {
                            DuoSoundPlayer.play(context, DuoSound.TAP)
                            onSelectSubject(subj)
                        },
                    )
                }
            }
        }

        // 1. Duolingo Owl Mascot + Speech Bubble Banner
        item {
            val headline = if (sceneMode == StudySceneMode.COMMUTE) {
                "通勤免草稿模式已就绪！"
            } else {
                "桌面纸笔演练模式已就绪！"
            }
            val sub = if (sceneMode == StudySceneMode.COMMUTE) {
                "仅推心算/阅读/概念/图像题 · 高中$activeSubject 免草稿 ${analytics.commuteFriendlyCount}/${analytics.totalQuestions} 道"
            } else {
                "全题型开放（含计算大题与手写拍照批改）· 本地共 ${analytics.totalQuestions} 道真题"
            }
            DuoMascotBanner(
                headline = headline,
                subtitle = sub,
                mood = if (analytics.activePrescriptions.isNotEmpty()) DuoOwlMood.THINKING else DuoOwlMood.IDLE,
            )
        }

        // 1.5 Live AI Autonomous Find & Clean Progress Banner
        val activeProgressBanner = autoSupplyStatus?.takeIf { it.isNotBlank() }
            ?: aiCleanStageText?.takeIf { it.isNotBlank() }
        if (activeProgressBanner != null) {
            item {
                DuoCard(
                    containerColor = DuoPalette.BlueLight,
                    borderColor = DuoPalette.Blue,
                    lipColor = DuoPalette.BlueDark,
                    lipDepth = 3.dp,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.5.dp,
                            color = DuoPalette.Blue,
                        )
                        Text(
                            text = activeProgressBanner,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = DuoPalette.BlueDark,
                        )
                    }
                }
            }
        }

        // 2. Scene Switcher + Main 3D Action Deck
        item {
            DuoCard(
                containerColor = DuoPalette.Gray100,
                borderColor = DuoPalette.Gray200,
                lipColor = DuoPalette.Gray200,
                lipDepth = 3.dp,
                cornerRadius = 18.dp,
                contentPadding = PaddingValues(14.dp),
            ) {
                // Commute vs Desk tactile 3D switch buttons
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    DuoButton(
                        onClick = {
                            DuoSoundPlayer.play(context, DuoSound.TAP)
                            onSelectSceneMode(StudySceneMode.COMMUTE)
                        },
                        style = if (sceneMode == StudySceneMode.COMMUTE) DuoButtonStyle.BLUE else DuoButtonStyle.WHITE,
                        lipDepth = 3.dp,
                        cornerRadius = 13.dp,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 9.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Outlined.DirectionsBus, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("通勤免草稿", fontSize = 13.5.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1)
                    }
                    DuoButton(
                        onClick = {
                            DuoSoundPlayer.play(context, DuoSound.TAP)
                            onSelectSceneMode(StudySceneMode.DESK)
                        },
                        style = if (sceneMode == StudySceneMode.DESK) DuoButtonStyle.BLUE else DuoButtonStyle.WHITE,
                        lipDepth = 3.dp,
                        cornerRadius = 13.dp,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 9.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Outlined.EditNote, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("桌面纸笔", fontSize = 13.5.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1)
                    }
                }

                Spacer(Modifier.height(10.dp))

                // Paper Scope Selector Strip (choose which downloaded papers to drill from)
                val isScoped = selectedPapers.isNotEmpty()
                Surface(
                    color = if (isScoped) DuoPalette.BlueLight else DuoPalette.White,
                    shape = RoundedCornerShape(13.dp),
                    border = BorderStroke(1.5.dp, if (isScoped) DuoPalette.Blue else DuoPalette.Gray200),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            DuoSoundPlayer.play(context, DuoSound.TAP)
                            showPaperScopeDialog = true
                        },
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            Icons.Outlined.LibraryBooks,
                            contentDescription = null,
                            tint = if (isScoped) DuoPalette.BlueDark else DuoPalette.Gray400,
                            modifier = Modifier.size(18.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (isScoped) {
                                    "已限定 ${selectedPapers.size} 份卷子（共 $selectedQuestionCount 题）"
                                } else {
                                    val unparsed = subjectPapers.size - readySubjectPapers.size
                                    if (unparsed > 0) {
                                        "出题范围：全部卷子（${readySubjectPapers.size} 份可刷，另有 $unparsed 份待切题）"
                                    } else {
                                        "出题范围：全部卷子（${readySubjectPapers.size} 份 · ${analytics.totalQuestions} 题）"
                                    }
                                },
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = if (isScoped) DuoPalette.BlueDark else DuoPalette.Gray500,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (isScoped) {
                                val preview = selectedPapers.take(2).joinToString("、") { it.title } +
                                    if (selectedPapers.size > 2) " 等 ${selectedPapers.size} 份" else ""
                                Text(
                                    text = preview,
                                    fontSize = 11.5.sp,
                                    color = DuoPalette.Gray500,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        if (isScoped) {
                            Surface(
                                color = DuoPalette.White,
                                shape = RoundedCornerShape(8.dp),
                                border = BorderStroke(1.dp, DuoPalette.Blue),
                                modifier = Modifier.clickable {
                                    DuoSoundPlayer.play(context, DuoSound.TAP)
                                    onUpdatePaperScope(emptySet())
                                },
                            ) {
                                Text(
                                    text = "清空",
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = DuoPalette.BlueDark,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                )
                            }
                        }
                        Surface(
                            color = if (isScoped) DuoPalette.Blue else DuoPalette.BlueLight,
                            shape = RoundedCornerShape(8.dp),
                        ) {
                            Text(
                                text = if (isScoped) "修改" else "框定卷子",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = if (isScoped) DuoPalette.White else DuoPalette.BlueDark,
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                            )
                        }
                    }
                }

                val unparsedSelected = remember(selectedPapers) {
                    selectedPapers.filter { it.questionCount == 0 }
                }
                val unparsedSubjectPapers = remember(subjectPapers) {
                    subjectPapers.filter { it.questionCount == 0 }
                }
                val isAiCleaningAny = aiCleaningPaperId != null

                Spacer(Modifier.height(10.dp))

                // Big Primary CTA — switches to one-tap AI Cut-In when scoped papers are unparsed PDFs
                if (isScoped && selectedQuestionCount == 0 && unparsedSelected.isNotEmpty()) {
                    DuoButton(
                        onClick = {
                            DuoSoundPlayer.play(context, DuoSound.TAP)
                            onCleanPapersWithAi(unparsedSelected)
                        },
                        enabled = !isAiCleaningAny,
                        style = DuoButtonStyle.BLUE,
                        lipDepth = 4.dp,
                        cornerRadius = 15.dp,
                        contentPadding = PaddingValues(vertical = 14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        if (isAiCleaningAny) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.5.dp,
                                color = DuoPalette.White,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "DeepSeek AI 切题入库中...",
                                fontSize = 15.5.sp,
                                fontWeight = FontWeight.ExtraBold,
                            )
                        } else {
                            Icon(Icons.Outlined.AutoAwesome, contentDescription = null, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "✨ AI 切题入库（${unparsedSelected.size} 份已选 PDF）",
                                fontSize = 15.5.sp,
                                fontWeight = FontWeight.ExtraBold,
                            )
                        }
                    }
                } else {
                    DuoButton(
                        onClick = {
                            DuoSoundPlayer.play(context, DuoSound.TAP)
                            onStartTargetedPractice(minDiff, maxDiff, selectedSubTypes)
                        },
                        style = DuoButtonStyle.GREEN,
                        lipDepth = 4.dp,
                        cornerRadius = 15.dp,
                        contentPadding = PaddingValues(vertical = 14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(22.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (isScoped) {
                                "开始限定范围 AI 特训（${selectedPapers.size} 份卷）"
                            } else {
                                "开始今日 AI 靶向特训"
                            },
                            fontSize = 16.sp,
                            fontWeight = FontWeight.ExtraBold,
                        )
                    }

                    val pendingToClean = if (isScoped) unparsedSelected else unparsedSubjectPapers
                    if (pendingToClean.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        DuoButton(
                            onClick = {
                                DuoSoundPlayer.play(context, DuoSound.TAP)
                                onCleanPapersWithAi(pendingToClean)
                            },
                            enabled = !isAiCleaningAny,
                            style = DuoButtonStyle.BLUE_SOFT,
                            lipDepth = 3.dp,
                            cornerRadius = 13.dp,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Outlined.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = if (isAiCleaningAny) {
                                    "DeepSeek AI 切题入库中..."
                                } else {
                                    "✨ 有 ${pendingToClean.size} 份已下载 PDF 未切题 · 一键 AI 切题入库"
                                },
                                fontSize = 13.sp,
                                fontWeight = FontWeight.ExtraBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))

                // Secondary tactile 3D row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DuoButton(
                        onClick = {
                            DuoSoundPlayer.play(context, DuoSound.TAP)
                            onStartDueReview()
                        },
                        enabled = analytics.dueReviewCount > 0,
                        style = if (analytics.dueReviewCount > 0) DuoButtonStyle.ORANGE else DuoButtonStyle.WHITE,
                        lipDepth = 3.dp,
                        cornerRadius = 13.dp,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("错题回炉 (${analytics.dueReviewCount})", fontSize = 13.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1)
                    }
                    DuoButton(
                        onClick = {
                            DuoSoundPlayer.play(context, DuoSound.TAP)
                            onBatchAiTag()
                        },
                        enabled = !isAiTagging,
                        style = DuoButtonStyle.BLUE_SOFT,
                        lipDepth = 3.dp,
                        cornerRadius = 13.dp,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Outlined.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (isAiTagging) "AI 标注中..." else "AI 精细打标", fontSize = 13.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1)
                    }
                    DuoButton(
                        onClick = {
                            DuoSoundPlayer.play(context, DuoSound.TAP)
                            showFilterPanel = !showFilterPanel
                        },
                        style = if (showFilterPanel) DuoButtonStyle.BLUE else DuoButtonStyle.WHITE,
                        lipDepth = 3.dp,
                        cornerRadius = 13.dp,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                        modifier = Modifier.width(52.dp),
                    ) {
                        Icon(Icons.Outlined.Tune, contentDescription = "难度与题型筛选", modifier = Modifier.size(18.dp))
                    }
                }

                if (showFilterPanel) {
                    Spacer(Modifier.height(12.dp))
                    Text("难度星级筛选", fontSize = 12.5.sp, fontWeight = FontWeight.ExtraBold, color = DuoPalette.Gray400)
                    Spacer(Modifier.height(6.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val presets = listOf(
                            Triple("全部 1~5★", 1, 5),
                            Triple("基础 1~2★", 1, 2),
                            Triple("中档 2~3★", 2, 3),
                            Triple("拔高 3~4★", 3, 4),
                            Triple("压轴 4~5★", 4, 5),
                        )
                        for ((label, lo, hi) in presets) {
                            DuoChip(
                                label = label,
                                selected = minDiff == lo && maxDiff == hi,
                                onClick = { minDiff = lo; maxDiff = hi },
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Text("专项题型（可多选，不选则智能混刷）", fontSize = 12.5.sp, fontWeight = FontWeight.ExtraBold, color = DuoPalette.Gray400)
                    Spacer(Modifier.height(6.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        for (st in subjectSubTypes) {
                            val checked = st in selectedSubTypes
                            val commuteTag = if (st.defaultScratchpad == 0) " · 免草稿" else ""
                            DuoChip(
                                label = "${st.zhName}$commuteTag",
                                selected = checked,
                                onClick = {
                                    selectedSubTypes = if (checked) selectedSubTypes - st else selectedSubTypes + st
                                },
                            )
                        }
                    }
                }
            }
        }

        // 3. Empty supply callout if local bank has no questions
        if (analytics.totalQuestions == 0) {
            item {
                DuoCard(
                    containerColor = DuoPalette.BlueLight,
                    borderColor = DuoPalette.Blue,
                    lipColor = DuoPalette.BlueDark,
                    lipDepth = 3.dp,
                ) {
                    Text(
                        "本地「高中$activeSubject」题库还没有题目",
                        fontSize = 15.5.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = DuoPalette.BlueDark,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "让 DeepSeek AI 自动在菁师帮检索、精选最新北京名校真题，并完成采集与 AI 深度清洗入库！",
                        fontSize = 13.sp,
                        color = DuoPalette.Gray500,
                    )
                    Spacer(Modifier.height(10.dp))
                    DuoButton(
                        onClick = {
                            DuoSoundPlayer.play(context, DuoSound.TAP)
                            onAiAutoFindAndCrawl(activeSubject, "北京高三$activeSubject 高频核心真题")
                        },
                        enabled = autoSupplyStatus == null,
                        style = DuoButtonStyle.GREEN,
                        lipDepth = 4.dp,
                    ) {
                        Icon(Icons.Outlined.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("✨ AI 自动找一套北京$activeSubject 真题并入库", fontSize = 14.sp, fontWeight = FontWeight.ExtraBold)
                    }
                    Spacer(Modifier.height(8.dp))
                    DuoButton(
                        onClick = {
                            onGoSupplySearch(
                                SearchOptions(
                                    subject = activeSubject,
                                    grade = "高三",
                                ),
                            )
                        },
                        style = DuoButtonStyle.WHITE,
                        lipDepth = 3.dp,
                    ) {
                        Icon(Icons.Outlined.Search, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("手动去菁师帮挑卷", fontSize = 13.sp, fontWeight = FontWeight.ExtraBold)
                    }
                }
            }
        }

        // 4. Active AI Targeted Prescriptions
        if (analytics.activePrescriptions.isNotEmpty()) {
            item {
                Text(
                    "AI 错题靶向处方（${analytics.activePrescriptions.size} 条待消方）",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = DuoPalette.Gray500,
                )
            }
            items(analytics.activePrescriptions, key = { it.id }) { p ->
                DuoCard(
                    containerColor = DuoPalette.White,
                    borderColor = DuoPalette.Orange,
                    lipColor = DuoPalette.OrangeDark,
                    lipDepth = 3.dp,
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = DuoPalette.OrangeLight,
                        ) {
                            Text(
                                "处方 · ${p.rootCauseLabel}",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = DuoPalette.OrangeDark,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                        Text(
                            "连对 ${p.currentStreak}/${p.targetStreak} 销号",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = DuoPalette.Gray400,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(p.specificFlaw, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = DuoPalette.Gray500)
                    if (!p.confusedPair.isNullOrBlank()) {
                        Spacer(Modifier.height(3.dp))
                        Text("易混辨析：${p.confusedPair}", fontSize = 12.5.sp, fontWeight = FontWeight.Bold, color = DuoPalette.BlueDark)
                    }
                    Spacer(Modifier.height(8.dp))
                    DuoProgressBar(
                        progress = (p.currentStreak.toFloat() / p.targetStreak.coerceAtLeast(1)).coerceIn(0f, 1f),
                        height = 10.dp,
                        fillColor = DuoPalette.Orange,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        DuoCompactButton(
                            text = "靶向消方",
                            style = DuoButtonStyle.GREEN,
                            onClick = {
                                DuoSoundPlayer.play(context, DuoSound.TAP)
                                onStartPrescriptionDrill(p)
                            },
                        )
                        DuoCompactButton(
                            text = "✨ AI 找题",
                            style = DuoButtonStyle.BLUE_SOFT,
                            enabled = autoSupplyStatus == null,
                            onClick = {
                                DuoSoundPlayer.play(context, DuoSound.TAP)
                                val kw = p.searchKeywords.firstOrNull().orEmpty()
                                onAiAutoFindAndCrawl(p.subject, "${p.rootCauseLabel} ${p.specificFlaw} $kw")
                            },
                        )
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { onResolvePrescription(p.id) }) {
                            Text("已掌握", color = DuoPalette.Gray400, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        // 5. Weak Knowledge Nodes Top 5 (Duolingo Unit Path Cards)
        item {
            Text(
                "北京考纲薄弱考点 Top 5（高中$activeSubject）",
                fontSize = 16.sp,
                fontWeight = FontWeight.ExtraBold,
                color = DuoPalette.Gray500,
            )
        }
        items(weakNodes, key = { it.node.code }) { row ->
            val pct = row.masteryScore.roundToInt().coerceIn(0, 100)
            val barColor = when {
                pct >= 75 -> DuoPalette.Green
                pct >= 45 -> DuoPalette.Orange
                else -> DuoPalette.Red
            }
            DuoCard(
                containerColor = DuoPalette.White,
                borderColor = DuoPalette.Gray200,
                lipColor = DuoPalette.Gray200,
                lipDepth = 3.dp,
                contentPadding = PaddingValues(13.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            row.node.name,
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = DuoPalette.Gray500,
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            "掌握度 $pct% · 本地 ${row.questionCount} 题（未刷 ${row.unseenCount}）",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = DuoPalette.Gray400,
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    if (row.questionCount > 0) {
                        DuoCompactButton(
                            text = "专项练",
                            style = DuoButtonStyle.GREEN,
                            onClick = {
                                DuoSoundPlayer.play(context, DuoSound.TAP)
                                onStartNodeDrill(row.node.code)
                            },
                        )
                    } else {
                        DuoCompactButton(
                            text = "✨ AI 找题",
                            style = DuoButtonStyle.BLUE,
                            enabled = autoSupplyStatus == null,
                            onClick = {
                                DuoSoundPlayer.play(context, DuoSound.TAP)
                                onAiAutoFindAndCrawl(activeSubject, row.node.name)
                            },
                        )
                    }
                }
                Spacer(Modifier.height(9.dp))
                DuoProgressBar(
                    progress = pct / 100f,
                    height = 11.dp,
                    fillColor = barColor,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        // 6. Quick Beijing Supply Shortcuts
        item {
            DuoCard(
                containerColor = DuoPalette.Gray50,
                borderColor = DuoPalette.Gray200,
                lipColor = DuoPalette.Gray200,
                lipDepth = 2.dp,
            ) {
                Text(
                    "北京名校真题快速补库（菁师帮）",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = DuoPalette.Gray500,
                )
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val shortcuts = when (activeSubject) {
                        "英语" -> listOf("北京 高三 英语 语法填空", "海淀 一模 英语", "西城 二模 英语", "北京高考 英语 阅读")
                        "物理" -> listOf("海淀 一模 物理", "西城 二模 物理", "北京高考 物理 真题", "北京 高三 物理 电磁感应")
                        "化学" -> listOf("海淀 一模 化学", "西城 二模 化学", "北京高考 化学 电化学", "北京 高三 化学 实验探究")
                        else -> listOf("海淀 一模 生物", "西城 二模 生物", "北京高考 生物 遗传", "北京 高三 生物 稳态调节")
                    }
                    for (kw in shortcuts) {
                        DuoChip(
                            label = kw,
                            selected = false,
                            onClick = {
                                DuoSoundPlayer.play(context, DuoSound.TAP)
                                onGoSupplySearch(SearchOptions(subject = activeSubject, grade = "高三", keyword = kw))
                            },
                        )
                    }
                }
            }
        }
    }

    if (showPaperScopeDialog) {
        PaperScopePickerDialog(
            activeSubject = activeSubject,
            subjectPapers = subjectPapers,
            otherPapers = otherPapers,
            initialSelectedIds = selectedPaperIds,
            aiCleaningPaperId = aiCleaningPaperId,
            aiCleanStageText = aiCleanStageText,
            onCleanPaperWithAi = onCleanPaperWithAi,
            onDismiss = { showPaperScopeDialog = false },
            onConfirm = { picked ->
                onUpdatePaperScope(picked)
                showPaperScopeDialog = false
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PaperScopePickerDialog(
    activeSubject: String,
    subjectPapers: List<PaperSummaryRow>,
    otherPapers: List<PaperSummaryRow>,
    initialSelectedIds: Set<String>,
    aiCleaningPaperId: String?,
    aiCleanStageText: String?,
    onCleanPaperWithAi: (PaperSummaryRow) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: (Set<String>) -> Unit,
) {
    val context = LocalContext.current
    var draftIds by remember(initialSelectedIds) { mutableStateOf(initialSelectedIds) }
    var showOtherSubjects by remember { mutableStateOf(subjectPapers.isEmpty() && otherPapers.isNotEmpty()) }

    val displayedPapers = remember(subjectPapers, otherPapers, showOtherSubjects) {
        if (showOtherSubjects) subjectPapers + otherPapers else subjectPapers
    }
    val allLocalById = remember(subjectPapers, otherPapers) {
        (subjectPapers + otherPapers).associateBy { it.remoteId }
    }
    val readySubjectIds = remember(subjectPapers) {
        subjectPapers.filter { it.questionCount > 0 }.map { it.remoteId }.toSet()
    }
    val draftPapers = draftIds.mapNotNull { allLocalById[it] }
    val draftQuestionCount = draftPapers.sumOf { it.questionCount }
    val hasUnparsedInDraft = draftPapers.any { it.questionCount == 0 }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            color = DuoPalette.White,
            shape = RoundedCornerShape(22.dp),
            border = BorderStroke(2.dp, DuoPalette.Gray200),
            shadowElevation = 10.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "框定特训出题范围",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = DuoPalette.Gray500,
                        )
                        Text(
                            text = "勾选要刷的已下载卷子；不选则从高中$activeSubject 全部已入库卷子出题",
                            fontSize = 12.sp,
                            color = DuoPalette.Gray400,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .clickable(onClick = onDismiss),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Outlined.Close, contentDescription = "关闭", tint = DuoPalette.Gray400)
                    }
                }

                Spacer(Modifier.height(10.dp))

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    DuoChip(
                        label = "全部卷子（不限）",
                        selected = draftIds.isEmpty(),
                        onClick = {
                            DuoSoundPlayer.play(context, DuoSound.TAP)
                            draftIds = emptySet()
                        },
                    )
                    if (readySubjectIds.isNotEmpty()) {
                        DuoChip(
                            label = "全选可刷卷 (${readySubjectIds.size})",
                            selected = draftIds == readySubjectIds,
                            onClick = {
                                DuoSoundPlayer.play(context, DuoSound.TAP)
                                draftIds = readySubjectIds
                            },
                        )
                    }
                    if (otherPapers.isNotEmpty()) {
                        DuoChip(
                            label = if (showOtherSubjects) "仅看高中$activeSubject" else "显示其他学科 (${otherPapers.size})",
                            selected = showOtherSubjects,
                            onClick = {
                                DuoSoundPlayer.play(context, DuoSound.TAP)
                                showOtherSubjects = !showOtherSubjects
                            },
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))
                HorizontalDivider(color = DuoPalette.Gray200)
                Spacer(Modifier.height(8.dp))

                if (displayedPapers.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 28.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "本地暂无高中$activeSubject 已下载卷子，请先在「题库 → 菁师帮北京补卷」采集或下载卷子",
                            fontSize = 13.sp,
                            color = DuoPalette.Gray400,
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 340.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(displayedPapers, key = { it.remoteId }) { paper ->
                            val checked = paper.remoteId in draftIds
                            val isCleaning = aiCleaningPaperId == paper.remoteId
                            val hasQuestions = paper.questionCount > 0
                            Surface(
                                color = if (checked) DuoPalette.BlueLight else DuoPalette.Gray50,
                                shape = RoundedCornerShape(14.dp),
                                border = BorderStroke(
                                    width = if (checked) 2.dp else 1.5.dp,
                                    color = if (checked) DuoPalette.Blue else DuoPalette.Gray200,
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        DuoSoundPlayer.play(context, DuoSound.TAP)
                                        draftIds = if (checked) draftIds - paper.remoteId else draftIds + paper.remoteId
                                    },
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(11.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.Top,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .padding(top = 2.dp)
                                                .size(22.dp)
                                                .clip(CircleShape)
                                                .background(if (checked) DuoPalette.Green else DuoPalette.White)
                                                .let { mod ->
                                                    if (checked) mod else mod.background(DuoPalette.White)
                                                },
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Surface(
                                                color = if (checked) DuoPalette.Green else DuoPalette.White,
                                                shape = CircleShape,
                                                border = BorderStroke(
                                                    2.dp,
                                                    if (checked) DuoPalette.GreenDark else DuoPalette.Gray300,
                                                ),
                                                modifier = Modifier.fillMaxSize(),
                                            ) {
                                                if (checked) {
                                                    Box(contentAlignment = Alignment.Center) {
                                                        Icon(
                                                            Icons.Outlined.Check,
                                                            contentDescription = null,
                                                            tint = DuoPalette.White,
                                                            modifier = Modifier.size(14.dp),
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = paper.title,
                                                fontSize = 13.5.sp,
                                                fontWeight = FontWeight.ExtraBold,
                                                color = DuoPalette.Gray500,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Spacer(Modifier.height(4.dp))
                                            FlowRow(
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                            ) {
                                                Surface(
                                                    color = if (hasQuestions) DuoPalette.GreenLight else DuoPalette.OrangeLight,
                                                    shape = RoundedCornerShape(7.dp),
                                                ) {
                                                    Text(
                                                        text = if (hasQuestions) "${paper.questionCount} 题 · 可刷" else "仅 PDF · 未切题",
                                                        fontSize = 11.sp,
                                                        fontWeight = FontWeight.ExtraBold,
                                                        color = if (hasQuestions) DuoPalette.GreenText else DuoPalette.OrangeDark,
                                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                                    )
                                                }
                                                paper.subject?.takeIf { it.isNotBlank() }?.let { s ->
                                                    Surface(
                                                        color = DuoPalette.White,
                                                        shape = RoundedCornerShape(7.dp),
                                                        border = BorderStroke(1.dp, DuoPalette.Gray200),
                                                    ) {
                                                        Text(
                                                            text = s,
                                                            fontSize = 11.sp,
                                                            fontWeight = FontWeight.Bold,
                                                            color = DuoPalette.Gray400,
                                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                        )
                                                    }
                                                }
                                                paper.year?.let { y ->
                                                    Surface(
                                                        color = DuoPalette.White,
                                                        shape = RoundedCornerShape(7.dp),
                                                        border = BorderStroke(1.dp, DuoPalette.Gray200),
                                                    ) {
                                                        Text(
                                                            text = "${y}年",
                                                            fontSize = 11.sp,
                                                            fontWeight = FontWeight.Bold,
                                                            color = DuoPalette.Gray400,
                                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }

                                    if (!hasQuestions) {
                                        if (isCleaning) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                modifier = Modifier.padding(start = 32.dp),
                                            ) {
                                                CircularProgressIndicator(
                                                    modifier = Modifier.size(15.dp),
                                                    strokeWidth = 2.dp,
                                                    color = DuoPalette.Blue,
                                                )
                                                Text(
                                                    text = aiCleanStageText ?: "AI 正在切题与清洗...",
                                                    fontSize = 11.5.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = DuoPalette.BlueDark,
                                                )
                                            }
                                        } else {
                                            Row(
                                                modifier = Modifier.padding(start = 32.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                DuoCompactButton(
                                                    text = "✨ AI 切题入库",
                                                    style = DuoButtonStyle.BLUE,
                                                    enabled = aiCleaningPaperId == null,
                                                    onClick = {
                                                        DuoSoundPlayer.play(context, DuoSound.TAP)
                                                        onCleanPaperWithAi(paper)
                                                    },
                                                )
                                                Text(
                                                    text = "切题后即可参与特训",
                                                    fontSize = 11.sp,
                                                    color = DuoPalette.Gray400,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))
                HorizontalDivider(color = DuoPalette.Gray200)
                Spacer(Modifier.height(10.dp))

                Text(
                    text = if (draftIds.isEmpty()) {
                        "当前：不限范围（从高中$activeSubject 全部可刷卷智能出题）"
                    } else {
                        "已选 ${draftIds.size} 份卷 · 共 $draftQuestionCount 道可刷题" +
                            if (hasUnparsedInDraft) "（含未切题 PDF，建议先点 AI 切题）" else ""
                    },
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (hasUnparsedInDraft) DuoPalette.OrangeDark else DuoPalette.Gray400,
                )

                Spacer(Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    DuoButton(
                        onClick = onDismiss,
                        style = DuoButtonStyle.WHITE,
                        lipDepth = 3.dp,
                        contentPadding = PaddingValues(vertical = 11.dp),
                        modifier = Modifier.weight(0.42f),
                    ) {
                        Text("取消", fontSize = 14.5.sp, fontWeight = FontWeight.ExtraBold)
                    }
                    DuoButton(
                        onClick = {
                            DuoSoundPlayer.play(context, DuoSound.TAP)
                            onConfirm(draftIds)
                        },
                        style = DuoButtonStyle.GREEN,
                        lipDepth = 4.dp,
                        contentPadding = PaddingValues(vertical = 11.dp),
                        modifier = Modifier.weight(0.58f),
                    ) {
                        Text(
                            text = if (draftIds.isEmpty()) "确认（全部卷子）" else "确认限定 ${draftIds.size} 份",
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.ExtraBold,
                        )
                    }
                }
            }
        }
    }
}

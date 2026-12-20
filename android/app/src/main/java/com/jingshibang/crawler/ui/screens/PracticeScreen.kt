package com.jingshibang.crawler.ui.screens

import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Draw
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.VolumeOff
import androidx.compose.material.icons.outlined.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.jingshibang.crawler.config.StudySceneMode
import com.jingshibang.crawler.model.AnswerSource
import com.jingshibang.crawler.model.MistakeDiagnosis
import com.jingshibang.crawler.model.QuestionType
import com.jingshibang.crawler.model.ScratchpadLevel
import com.jingshibang.crawler.model.StudyQuestion
import com.jingshibang.crawler.model.SubQuestionType
import com.jingshibang.crawler.study.AnswerGrader
import com.jingshibang.crawler.ui.components.DuoButton
import com.jingshibang.crawler.ui.components.DuoButtonStyle
import com.jingshibang.crawler.ui.components.DuoCard
import com.jingshibang.crawler.ui.components.DuoChip
import com.jingshibang.crawler.ui.components.DuoChoiceTile
import com.jingshibang.crawler.ui.components.DuoCompactButton
import com.jingshibang.crawler.ui.components.DuoMascotBanner
import com.jingshibang.crawler.ui.components.DuoOwlMascot
import com.jingshibang.crawler.ui.components.DuoOwlMood
import com.jingshibang.crawler.ui.components.DuoProgressBar
import com.jingshibang.crawler.ui.components.DuoSound
import com.jingshibang.crawler.ui.components.DuoSoundPlayer
import com.jingshibang.crawler.ui.components.DuoStatBox
import com.jingshibang.crawler.ui.components.KatexMarkdownText
import com.jingshibang.crawler.ui.components.ScratchpadDialog
import com.jingshibang.crawler.ui.theme.DuoPalette
import kotlinx.coroutines.delay
import java.io.File
import kotlin.math.roundToInt

data class ActivePracticeState(
    val sessionId: Long,
    val title: String,
    val rationale: String,
    val sceneMode: StudySceneMode,
    val activePrescriptionId: Long? = null,
    val questions: List<StudyQuestion>,
    val currentIndex: Int = 0,
    val userAnswers: Map<Long, String> = emptyMap(),
    val eliminatedOptions: Map<Long, Set<String>> = emptyMap(),
    val submitted: Map<Long, Boolean> = emptyMap(),
    val attemptIds: Map<Long, Long> = emptyMap(),
    val hints: Map<Long, List<String>> = emptyMap(),
    val diagnoses: Map<Long, MistakeDiagnosis> = emptyMap(),
    val aiFeedbacks: Map<Long, String> = emptyMap(),
    val aiLoadingText: String? = null,
    val wordLookupText: String? = null,
    val finished: Boolean = false,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PracticeScreen(
    state: ActivePracticeState,
    soundEnabled: Boolean,
    onToggleSound: () -> Unit,
    onExit: () -> Unit,
    onAnswerChange: (Long, String) -> Unit,
    onToggleEliminateOption: (Long, String) -> Unit,
    onSubmitCurrent: (Int) -> Unit,
    onSelfMarkSubjective: (Boolean, Int) -> Unit,
    onGradePhoto: (ByteArray, Int) -> Unit,
    onRequestHint: () -> Unit,
    onGenerateFallbackAnswer: () -> Unit,
    onAnalyzeMistake: () -> Unit,
    onPracticeSimilarFromDiagnosis: (StudyQuestion, MistakeDiagnosis?) -> Unit,
    onGenerateVariantAndAppend: (StudyQuestion, MistakeDiagnosis?) -> Unit,
    onExplainWord: (String, String) -> Unit,
    onDismissWordLookup: () -> Unit,
    onUpdateQuestionTagOverride: (Long, ScratchpadLevel, Int) -> Unit,
    onNextQuestion: () -> Unit,
    onPrevQuestion: () -> Unit,
) {
    val context = LocalContext.current
    val question = state.questions.getOrNull(state.currentIndex) ?: return
    val isSubmitted = question.id in state.submitted
    val isCorrect = state.submitted[question.id]
    val currentAnswer = state.userAnswers[question.id].orEmpty()
    val eliminated = state.eliminatedOptions[question.id].orEmpty()
    val hints = state.hints[question.id].orEmpty()
    val diagnosis = state.diagnoses[question.id]
    val aiFeedback = state.aiFeedbacks[question.id]
    val isAiBusy = !state.aiLoadingText.isNullOrBlank()
    val sessionXp = state.submitted.values.count { it } * 10

    var elapsedSec by remember(question.id) { mutableIntStateOf(0) }
    var totalElapsedSec by remember(state.sessionId) { mutableIntStateOf(0) }
    var consecutiveCorrect by remember(state.sessionId) { mutableIntStateOf(0) }
    val playedFeedbackIds = remember(state.sessionId) { mutableSetOf<Long>() }
    var showScratchpad by remember { mutableStateOf(false) }
    var showWordLookupDialog by remember { mutableStateOf(false) }
    var wordLookupQuery by remember { mutableStateOf("") }
    var showTagEditDialog by remember { mutableStateOf(false) }
    var zoomImagePath by remember { mutableStateOf<String?>(null) }
    var passageExpanded by remember(question.passageGroup?.id) { mutableStateOf(true) }
    var showOriginalCrop by remember(question.id) { mutableStateOf(false) }
    var showSummaryModal by remember(state.sessionId) { mutableStateOf(false) }
    val displayBlankHint = question.blankHint?.takeIf {
        question.subject == "英语" && (question.questionType == QuestionType.FILL_BLANK || question.subType == SubQuestionType.GRAMMAR_CLOZE)
    }

    LaunchedEffect(question.id, isSubmitted) {
        if (!isSubmitted) {
            while (true) {
                delay(1000L)
                elapsedSec += 1
                totalElapsedSec += 1
            }
        }
    }

    // Play authentic Duolingo sound + haptic feedback once per newly submitted question
    LaunchedEffect(question.id, isSubmitted, isCorrect) {
        if (isSubmitted && isCorrect != null && playedFeedbackIds.add(question.id)) {
            if (isCorrect) {
                consecutiveCorrect += 1
                val sound = if (consecutiveCorrect >= 3 && consecutiveCorrect % 3 == 0) {
                    DuoSound.STREAK
                } else {
                    DuoSound.CORRECT
                }
                DuoSoundPlayer.play(context, sound, withHaptic = true)
            } else {
                consecutiveCorrect = 0
                DuoSoundPlayer.play(context, DuoSound.WRONG, withHaptic = true)
            }
        }
    }

    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            val bytes = runCatching {
                context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            }.getOrNull()
            if (bytes != null && bytes.isNotEmpty()) {
                onGradePhoto(bytes, elapsedSec.coerceAtLeast(1))
            }
        }
    }

    val progress = ((state.currentIndex + if (isSubmitted) 1 else 0).toFloat() / state.questions.size.coerceAtLeast(1))
        .coerceIn(0.04f, 1f)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(DuoPalette.White),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // 1. Duolingo Clean Header (.app-header)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(DuoPalette.White),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    IconButton(onClick = onExit, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Outlined.Close, contentDescription = "退出练习", tint = DuoPalette.Gray400)
                    }
                    DuoProgressBar(
                        progress = progress,
                        height = 14.dp,
                        fillColor = DuoPalette.Green,
                        modifier = Modifier.weight(1f),
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(DuoPalette.BlueLight)
                            .padding(horizontal = 7.dp, vertical = 4.dp),
                    ) {
                        Icon(Icons.Outlined.Bolt, contentDescription = null, tint = DuoPalette.Blue, modifier = Modifier.size(14.dp))
                        Text("$sessionXp", fontSize = 12.5.sp, fontWeight = FontWeight.ExtraBold, color = DuoPalette.BlueDark)
                    }
                    IconButton(onClick = onToggleSound, modifier = Modifier.size(32.dp)) {
                        Icon(
                            if (soundEnabled) Icons.Outlined.VolumeUp else Icons.Outlined.VolumeOff,
                            contentDescription = "音效",
                            tint = if (soundEnabled) DuoPalette.Blue else DuoPalette.Gray300,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                    IconButton(onClick = { showTagEditDialog = true }, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Outlined.Tune, contentDescription = "校正标签", tint = DuoPalette.Gray400, modifier = Modifier.size(19.dp))
                    }
                    IconButton(onClick = { showScratchpad = true }, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Outlined.Draw, contentDescription = "草稿板", tint = DuoPalette.Gray400, modifier = Modifier.size(19.dp))
                    }
                }
                HorizontalDivider(thickness = 1.5.dp, color = DuoPalette.Gray200)
            }

            // 2. Main Scrollable Practice Body (.main-content)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val promptHeading = when {
                    question.subType == SubQuestionType.GRAMMAR_CLOZE -> "填入恰当的词形"
                    question.questionType == QuestionType.SINGLE_CHOICE -> "选择最佳选项"
                    question.questionType == QuestionType.MULTIPLE_CHOICE -> "选择全部正确选项（多选）"
                    question.questionType == QuestionType.FILL_BLANK -> "在横线处填入正确答案"
                    question.questionType == QuestionType.TRUE_FALSE -> "判断正误"
                    else -> "完成下面这道综合题"
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = promptHeading,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = DuoPalette.Gray500,
                    )
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = DuoPalette.Gray100,
                    ) {
                        Text(
                            text = "${state.currentIndex + 1}/${state.questions.size} · ${question.subType.zhName}",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = DuoPalette.Gray400,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }

                // Meta tags row
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    MetaBadge(
                        text = question.difficultyLabel,
                        bg = DuoPalette.YellowLight,
                        fg = DuoPalette.YellowDark,
                    )
                    MetaBadge(
                        text = question.scratchpadLevel.shortLabel,
                        bg = if (question.scratchpadLevel == ScratchpadLevel.NONE) DuoPalette.GreenLight else DuoPalette.OrangeLight,
                        fg = if (question.scratchpadLevel == ScratchpadLevel.NONE) DuoPalette.GreenText else DuoPalette.OrangeDark,
                    )
                    MetaBadge(
                        text = "用时 ${formatTimer(elapsedSec)}",
                        bg = DuoPalette.Gray100,
                        fg = DuoPalette.Gray400,
                    )
                    question.nodeNames.take(1).forEach { nodeName ->
                        MetaBadge(
                            text = nodeName.substringAfter('·'),
                            bg = DuoPalette.BlueLight,
                            fg = DuoPalette.BlueDark,
                        )
                    }
                }

                // Mascot + Speech Bubble (.duo-character-section)
                val owlMood = when {
                    isSubmitted && isCorrect == true -> DuoOwlMood.HAPPY
                    isSubmitted && isCorrect == false -> DuoOwlMood.SAD
                    isAiBusy -> DuoOwlMood.THINKING
                    else -> DuoOwlMood.IDLE
                }
                val bubbleTitle = when {
                    isSubmitted && isCorrect == true -> "答对啦！继续保持这种手感！"
                    isSubmitted && isCorrect == false -> "没关系，看完解析就能吃透这个考点！"
                    !displayBlankHint.isNullOrBlank() -> "提示词：$displayBlankHint（注意词性、时态与非谓语变化）"
                    question.subject == "英语" -> "先抓上下文逻辑与关键词，再果断作答！"
                    else -> "审清题干条件，需要演算可点右上角草稿板"
                }
                DuoMascotBanner(
                    headline = bubbleTitle,
                    subtitle = question.paperTitle.take(34),
                    mood = owlMood,
                )

                // Associated English Passage Card
                val passage = question.passageGroup
                if (passage != null) {
                    DuoCard(
                        containerColor = DuoPalette.White,
                        borderColor = DuoPalette.Gray200,
                        lipColor = DuoPalette.Gray200,
                        lipDepth = 2.dp,
                        contentPadding = PaddingValues(13.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "${passage.label} · 原文语篇",
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = DuoPalette.BlueDark,
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                TextButton(
                                    onClick = { showWordLookupDialog = true },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                ) {
                                    Icon(Icons.Outlined.Translate, contentDescription = null, modifier = Modifier.size(15.dp), tint = DuoPalette.Blue)
                                    Spacer(Modifier.width(3.dp))
                                    Text("查词/长难句", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = DuoPalette.BlueDark)
                                }
                                TextButton(
                                    onClick = { passageExpanded = !passageExpanded },
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                                ) {
                                    Text(if (passageExpanded) "收起" else "展开", fontSize = 12.sp, color = DuoPalette.Gray400)
                                }
                            }
                        }
                        if (passageExpanded) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = passage.passageText,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                                lineHeight = 25.sp,
                                color = DuoPalette.Gray500,
                            )
                        }
                    }
                }

                // Question Stem Card (.cloze-card)
                DuoCard(
                    containerColor = DuoPalette.Gray100,
                    borderColor = DuoPalette.Gray200,
                    lipColor = DuoPalette.Gray200,
                    lipDepth = 0.dp,
                    cornerRadius = 18.dp,
                    contentPadding = PaddingValues(16.dp),
                ) {
                    if (!displayBlankHint.isNullOrBlank()) {
                        Surface(
                            shape = RoundedCornerShape(9.dp),
                            color = DuoPalette.BlueLight,
                            border = BorderStroke(1.5.dp, DuoPalette.Blue.copy(alpha = 0.45f)),
                        ) {
                            Text(
                                text = "括号提示词：$displayBlankHint",
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = DuoPalette.BlueDark,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                    }

                    KatexMarkdownText(
                        markdown = question.stemMarkdown,
                        fontSizeSp = 17f,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    val imgFiles = question.assets.mapNotNull { a -> File(a.localPath).takeIf { it.exists() } }
                    val cropFallback = question.questionCropPath?.let { File(it) }?.takeIf { it.exists() }
                    val displayFiles = when {
                        imgFiles.isNotEmpty() -> imgFiles
                        showOriginalCrop && cropFallback != null -> listOf(cropFallback)
                        else -> emptyList()
                    }
                    if (displayFiles.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        displayFiles.forEach { file ->
                            val bmp = remember(file.absolutePath) { BitmapFactory.decodeFile(file.absolutePath) }
                            if (bmp != null) {
                                Image(
                                    bitmap = bmp.asImageBitmap(),
                                    contentDescription = "题图（点击放大）",
                                    contentScale = ContentScale.FillWidth,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .border(1.5.dp, DuoPalette.Gray200, RoundedCornerShape(12.dp))
                                        .background(DuoPalette.White)
                                        .clickable { zoomImagePath = file.absolutePath },
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    "点击图片可全屏放大查看",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = DuoPalette.Gray400,
                                )
                                Spacer(Modifier.height(4.dp))
                            }
                        }
                    } else if (cropFallback != null) {
                        Spacer(Modifier.height(8.dp))
                        DuoCompactButton(
                            text = "🖼 查看原卷原图",
                            style = DuoButtonStyle.WHITE,
                            onClick = { showOriginalCrop = true },
                        )
                    }
                }

                // 3. Interactive Answer Area
                when {
                    question.options.isNotEmpty() -> {
                        val autoMulti = remember(question.id, question.questionType, question.stemMarkdown, question.answer) {
                            AnswerGrader.isMultipleChoice(
                                questionType = question.questionType,
                                stemMarkdown = question.stemMarkdown,
                                expectedAnswer = question.answer,
                                hasOptions = true,
                            )
                        }
                        var isMulti by remember(question.id, autoMulti) { mutableStateOf(autoMulti) }
                        val expectedChoiceLetters = remember(question.id, question.questionType, question.answer) {
                            AnswerGrader.extractChoiceAnswer(question.questionType, question.answer, hasOptions = true)
                                .orEmpty()
                                .uppercase()
                                .toSet()
                        }
                        val selectedLetters = currentAnswer.uppercase().filter { it in 'A'..'H' }.toSet()

                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            // Mode bar: clearly indicates Multi-select vs Single-select & allows 1-tap toggle
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Surface(
                                    color = if (isMulti) DuoPalette.BlueLight else DuoPalette.Gray100,
                                    shape = RoundedCornerShape(9.dp),
                                    border = BorderStroke(1.5.dp, if (isMulti) DuoPalette.Blue else DuoPalette.Gray200),
                                ) {
                                    Text(
                                        text = if (isMulti) {
                                            val chosen = selectedLetters.sorted().joinToString("、")
                                            if (chosen.isNotEmpty()) "☑ 多选题 · 已选：$chosen" else "☑ 多选题 · 可选多个选项"
                                        } else {
                                            "◉ 单选题"
                                        },
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = if (isMulti) DuoPalette.BlueDark else DuoPalette.Gray400,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                    )
                                }
                                if (!isSubmitted) {
                                    Surface(
                                        color = DuoPalette.White,
                                        shape = RoundedCornerShape(9.dp),
                                        border = BorderStroke(1.dp, DuoPalette.Gray200),
                                        modifier = Modifier.clickable {
                                            DuoSoundPlayer.play(context, DuoSound.TAP)
                                            isMulti = !isMulti
                                            if (!isMulti && selectedLetters.size > 1) {
                                                onAnswerChange(question.id, selectedLetters.sorted().first().toString())
                                            }
                                        },
                                    ) {
                                        Text(
                                            text = if (isMulti) "切为单选" else "切换多选",
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.ExtraBold,
                                            color = DuoPalette.BlueDark,
                                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                        )
                                    }
                                }
                            }

                            for (opt in question.options) {
                                val optChar = opt.label.trim().uppercase().firstOrNull()
                                val selected = optChar != null && optChar in selectedLetters
                                val isElim = opt.label in eliminated
                                val isRightOpt = isSubmitted && optChar != null && optChar in expectedChoiceLetters

                                DuoChoiceTile(
                                    label = opt.label,
                                    selected = selected,
                                    eliminated = isElim,
                                    isSubmitted = isSubmitted,
                                    isCorrectOption = isRightOpt,
                                    onClick = {
                                        if (isSubmitted || optChar == null) return@DuoChoiceTile
                                        DuoSoundPlayer.play(context, DuoSound.TAP)
                                        val nextVal = if (isMulti) {
                                            val set = selectedLetters.toMutableSet()
                                            if (optChar in set) set.remove(optChar) else set.add(optChar)
                                            set.sorted().joinToString("")
                                        } else {
                                            optChar.toString()
                                        }
                                        onAnswerChange(question.id, nextVal)
                                    },
                                    onToggleEliminate = { onToggleEliminateOption(question.id, opt.label) },
                                ) {
                                    if (opt.markdown.contains("$")) {
                                        KatexMarkdownText(
                                            markdown = opt.markdown,
                                            fontSizeSp = 15.5f,
                                            modifier = Modifier.weight(1f),
                                        )
                                    } else {
                                        Text(
                                            text = opt.markdown,
                                            fontSize = 15.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = when {
                                                isElim -> DuoPalette.Gray300
                                                selected && !isSubmitted -> DuoPalette.BlueDark
                                                else -> DuoPalette.Gray500
                                            },
                                            textDecoration = if (isElim) TextDecoration.LineThrough else TextDecoration.None,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                }
                            }
                        }
                    }

                    question.questionType == QuestionType.TRUE_FALSE -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            for ((label, wire) in listOf("正确 ✓" to "正确", "错误 ✕" to "错误")) {
                                val selected = currentAnswer == wire
                                DuoButton(
                                    onClick = {
                                        if (!isSubmitted) {
                                            DuoSoundPlayer.play(context, DuoSound.TAP)
                                            onAnswerChange(question.id, wire)
                                        }
                                    },
                                    style = if (selected) DuoButtonStyle.BLUE else DuoButtonStyle.WHITE,
                                    lipDepth = 3.dp,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(label, fontSize = 15.sp, fontWeight = FontWeight.ExtraBold)
                                }
                            }
                        }
                    }

                    question.questionType == QuestionType.FILL_BLANK -> {
                        val isFilled = currentAnswer.isNotBlank()
                        OutlinedTextField(
                            value = currentAnswer,
                            onValueChange = { if (!isSubmitted) onAnswerChange(question.id, it) },
                            label = {
                                Text(
                                    if (!question.blankHint.isNullOrBlank()) "输入 ${question.blankHint} 的正确形式" else "输入填空答案",
                                    fontWeight = FontWeight.Bold,
                                )
                            },
                            singleLine = true,
                            readOnly = isSubmitted,
                            shape = RoundedCornerShape(14.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = DuoPalette.Blue,
                                unfocusedBorderColor = if (isFilled) DuoPalette.Blue else DuoPalette.Gray300,
                                focusedContainerColor = DuoPalette.White,
                                unfocusedContainerColor = if (isFilled) DuoPalette.BlueLight else DuoPalette.White,
                                focusedTextColor = DuoPalette.BlueDark,
                                unfocusedTextColor = DuoPalette.Gray500,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    else -> {
                        OutlinedTextField(
                            value = currentAnswer,
                            onValueChange = { if (!isSubmitted) onAnswerChange(question.id, it) },
                            label = { Text("输入解题要点 / 最终结论（或拍照由 DeepSeek 视觉批改）") },
                            minLines = 3,
                            maxLines = 6,
                            readOnly = isSubmitted,
                            shape = RoundedCornerShape(14.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = DuoPalette.Blue,
                                unfocusedBorderColor = DuoPalette.Gray200,
                                focusedContainerColor = DuoPalette.White,
                                unfocusedContainerColor = DuoPalette.Gray50,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (!isSubmitted) {
                            DuoButton(
                                onClick = { photoPicker.launch("image/*") },
                                enabled = !isAiBusy,
                                style = DuoButtonStyle.BLUE_SOFT,
                                lipDepth = 3.dp,
                            ) {
                                Icon(Icons.Outlined.CameraAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("拍照上传手写过程 · AI 逐步骤批改", fontSize = 14.sp, fontWeight = FontWeight.ExtraBold)
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                DuoButton(
                                    onClick = { onSelfMarkSubjective(true, elapsedSec.coerceAtLeast(1)) },
                                    style = DuoButtonStyle.GREEN,
                                    lipDepth = 3.dp,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("自评：做对了", fontSize = 14.sp, fontWeight = FontWeight.ExtraBold)
                                }
                                DuoButton(
                                    onClick = { onSelfMarkSubjective(false, elapsedSec.coerceAtLeast(1)) },
                                    style = DuoButtonStyle.RED,
                                    lipDepth = 3.dp,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("自评：没做对", fontSize = 14.sp, fontWeight = FontWeight.ExtraBold)
                                }
                            }
                        }
                    }
                }

                // 4. Socratic Progressive Hints + Missing Answer Fallback
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val nextHintLevel = (hints.size + 1).coerceAtMost(3)
                    DuoCompactButton(
                        text = if (hints.isEmpty()) "💡 思路提示 (1/3)" else "💡 更进一步 ($nextHintLevel/3)",
                        style = DuoButtonStyle.WHITE,
                        enabled = !isAiBusy && hints.size < 3,
                        onClick = onRequestHint,
                    )
                    if (question.answer.isNullOrBlank()) {
                        DuoCompactButton(
                            text = "✨ AI 补全答案",
                            style = DuoButtonStyle.BLUE_SOFT,
                            enabled = !isAiBusy,
                            onClick = onGenerateFallbackAnswer,
                        )
                    }
                }

                if (hints.isNotEmpty()) {
                    DuoCard(
                        containerColor = DuoPalette.YellowLight,
                        borderColor = DuoPalette.Yellow,
                        lipColor = DuoPalette.YellowDark,
                        lipDepth = 2.dp,
                        contentPadding = PaddingValues(12.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.Outlined.Lightbulb, contentDescription = null, tint = DuoPalette.YellowDark, modifier = Modifier.size(16.dp))
                            Text("AI 渐进启发", fontSize = 13.sp, fontWeight = FontWeight.ExtraBold, color = DuoPalette.YellowDark)
                        }
                        Spacer(Modifier.height(6.dp))
                        hints.forEachIndexed { idx, h ->
                            Text("第 ${idx + 1} 级：$h", fontSize = 13.sp, color = DuoPalette.Gray500, lineHeight = 20.sp)
                            if (idx < hints.lastIndex) Spacer(Modifier.height(4.dp))
                        }
                    }
                }

                if (isAiBusy) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.5.dp, color = DuoPalette.Blue)
                        Text(state.aiLoadingText.orEmpty(), fontSize = 13.sp, fontWeight = FontWeight.Bold, color = DuoPalette.BlueDark)
                    }
                }

                Spacer(Modifier.height(if (isSubmitted) 295.dp else 20.dp))
            }

            // 5. Bottom Floating Action Bar (.bottom-bar)
            if (!isSubmitted) {
                Column(modifier = Modifier.fillMaxWidth().background(DuoPalette.White)) {
                    HorizontalDivider(thickness = 1.5.dp, color = DuoPalette.Gray200)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        DuoButton(
                            onClick = {
                                DuoSoundPlayer.play(context, DuoSound.TAP)
                                if (state.currentIndex > 0) onPrevQuestion() else onNextQuestion()
                            },
                            style = DuoButtonStyle.WHITE,
                            lipDepth = 3.dp,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                            modifier = Modifier.weight(0.38f),
                        ) {
                            Text(
                                if (state.currentIndex > 0) "上一题" else "跳过",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.ExtraBold,
                            )
                        }
                        val canSubmitObjective = (question.options.isNotEmpty() ||
                            question.questionType == QuestionType.FILL_BLANK ||
                            question.questionType == QuestionType.TRUE_FALSE) && currentAnswer.isNotBlank()
                        DuoButton(
                            onClick = { onSubmitCurrent(elapsedSec.coerceAtLeast(1)) },
                            enabled = canSubmitObjective,
                            style = DuoButtonStyle.GREEN,
                            lipDepth = 4.dp,
                            contentPadding = PaddingValues(vertical = 12.dp),
                            modifier = Modifier.weight(0.62f),
                        ) {
                            Text("检 查", fontSize = 16.sp, fontWeight = FontWeight.ExtraBold)
                        }
                    }
                }
            }
        }

        // 6. Authentic Duolingo Sliding Feedback Sheet (.feedback-sheet)
        AnimatedVisibility(
            visible = isSubmitted,
            enter = slideInVertically(animationSpec = tween(280)) { it },
            exit = slideOutVertically(animationSpec = tween(220)) { it },
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            val ok = isCorrect == true
            val sheetBg = if (ok) DuoPalette.GreenLight else DuoPalette.RedLight
            val accentColor = if (ok) DuoPalette.Green else DuoPalette.Red
            val titleColor = if (ok) DuoPalette.GreenText else DuoPalette.RedText
            val displayAnswer = question.answer?.let { AnswerGrader.stripExplanatoryNotes(it) } ?: "暂无答案"
            val extractedChoiceAns = AnswerGrader.extractChoiceAnswer(
                question.questionType,
                question.answer,
                hasOptions = question.options.isNotEmpty(),
            )
            val isLongAnswer = displayAnswer.length > 42 || displayAnswer.contains("\n")

            Surface(
                color = sheetBg,
                shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
                shadowElevation = 14.dp,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .background(accentColor),
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(DuoPalette.White)
                                    .border(2.5.dp, accentColor, CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    if (ok) Icons.Outlined.Check else Icons.Outlined.Close,
                                    contentDescription = null,
                                    tint = accentColor,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (ok) "太棒了！+10 XP" else "再接再厉",
                                    fontSize = 19.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = titleColor,
                                )
                                when {
                                    isLongAnswer -> {
                                        Text(
                                            text = if (!extractedChoiceAns.isNullOrBlank()) {
                                                "选择题参考答案：$extractedChoiceAns（完整答案见下方）"
                                            } else {
                                                "完整参考答案与解析见下方"
                                            },
                                            fontSize = 13.5.sp,
                                            fontWeight = FontWeight.ExtraBold,
                                            color = DuoPalette.Gray500,
                                        )
                                    }
                                    displayAnswer.contains("$") -> {
                                        KatexMarkdownText(
                                            markdown = "正确答案：$displayAnswer",
                                            fontSizeSp = 14f,
                                        )
                                    }
                                    else -> {
                                        Text(
                                            text = "正确答案：$displayAnswer",
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.ExtraBold,
                                            color = DuoPalette.Gray500,
                                        )
                                    }
                                }
                            }
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = DuoPalette.White,
                            ) {
                                Text(
                                    question.answerSource.badge,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = if (question.answerSource == AnswerSource.AI_GENERATED) DuoPalette.OrangeDark else DuoPalette.GreenText,
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                )
                            }
                        }

                        // Scrollable White Explanation & AI Diagnosis Card (.explanation-card)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 240.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(DuoPalette.White.copy(alpha = 0.96f))
                                .verticalScroll(rememberScrollState())
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (isLongAnswer) {
                                Text("参考答案", fontSize = 12.5.sp, fontWeight = FontWeight.ExtraBold, color = titleColor)
                                KatexMarkdownText(markdown = displayAnswer, fontSizeSp = 13.5f)
                                HorizontalDivider(color = DuoPalette.Gray200)
                            }
                            if (!aiFeedback.isNullOrBlank()) {
                                Text("AI 逐步骤批改", fontSize = 12.5.sp, fontWeight = FontWeight.ExtraBold, color = DuoPalette.BlueDark)
                                KatexMarkdownText(markdown = aiFeedback, fontSizeSp = 13.5f)
                            }
                            if (!question.analysis.isNullOrBlank()) {
                                Text("详细解析", fontSize = 12.5.sp, fontWeight = FontWeight.ExtraBold, color = DuoPalette.Gray400)
                                KatexMarkdownText(markdown = question.analysis, fontSizeSp = 13.5f)
                            } else if (!question.answer.isNullOrBlank() && question.answer != displayAnswer) {
                                Text(question.answer, fontSize = 13.5.sp, color = DuoPalette.Gray500)
                            }

                            if (!ok) {
                                if (diagnosis != null) {
                                    HorizontalDivider(color = DuoPalette.Gray200)
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Icon(Icons.Outlined.Psychology, contentDescription = null, tint = DuoPalette.Blue, modifier = Modifier.size(16.dp))
                                        Text(
                                            "AI 病根：${diagnosis.rootCauseLabel}",
                                            fontSize = 13.5.sp,
                                            fontWeight = FontWeight.ExtraBold,
                                            color = DuoPalette.BlueDark,
                                        )
                                    }
                                    Text(diagnosis.specificFlaw, fontSize = 13.sp, color = DuoPalette.Gray500)
                                    if (!diagnosis.confusedPair.isNullOrBlank()) {
                                        Text("易混辨析：${diagnosis.confusedPair}", fontSize = 12.5.sp, fontWeight = FontWeight.Bold, color = DuoPalette.OrangeDark)
                                    }
                                    if (diagnosis.coachingTip.isNotBlank()) {
                                        Text("避坑建议：${diagnosis.coachingTip}", fontSize = 12.5.sp, color = DuoPalette.Gray400)
                                    }
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        DuoCompactButton(
                                            text = "靶向练同类真题",
                                            style = DuoButtonStyle.BLUE,
                                            onClick = { onPracticeSimilarFromDiagnosis(question, diagnosis) },
                                        )
                                        DuoCompactButton(
                                            text = "AI 出同类变式",
                                            style = DuoButtonStyle.BLUE_SOFT,
                                            enabled = !isAiBusy,
                                            onClick = { onGenerateVariantAndAppend(question, diagnosis) },
                                        )
                                    }
                                } else {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        DuoCompactButton(
                                            text = "✨ AI 诊断错因并生成处方",
                                            style = DuoButtonStyle.BLUE,
                                            enabled = !isAiBusy,
                                            onClick = onAnalyzeMistake,
                                        )
                                        DuoCompactButton(
                                            text = "AI 出同类变式",
                                            style = DuoButtonStyle.WHITE,
                                            enabled = !isAiBusy,
                                            onClick = { onGenerateVariantAndAppend(question, null) },
                                        )
                                    }
                                }
                            }
                        }

                        val isLast = state.currentIndex >= state.questions.lastIndex
                        DuoButton(
                            onClick = {
                                if (isLast) {
                                    DuoSoundPlayer.play(context, DuoSound.APPLAUSE)
                                    showSummaryModal = true
                                } else {
                                    DuoSoundPlayer.play(context, DuoSound.TAP)
                                    onNextQuestion()
                                }
                            },
                            style = if (ok) DuoButtonStyle.GREEN else DuoButtonStyle.RED,
                            lipDepth = 4.dp,
                            contentPadding = PaddingValues(vertical = 13.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = if (isLast) "查看本组战绩" else "继 续",
                                fontSize = 16.sp,
                                fontWeight = FontWeight.ExtraBold,
                            )
                        }
                    }
                }
            }
        }
    }

    if (showScratchpad) {
        ScratchpadDialog(onDismiss = { showScratchpad = false })
    }

    // Lesson Complete Summary Modal (.summary-modal-card)
    if (showSummaryModal) {
        val total = state.questions.size.coerceAtLeast(1)
        val right = state.submitted.values.count { it }
        val accPct = (right * 100.0 / total).roundToInt()
        Dialog(onDismissRequest = {
            showSummaryModal = false
            onExit()
        }) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = DuoPalette.White,
                shadowElevation = 16.dp,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(22.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    DuoOwlMascot(mood = DuoOwlMood.HAPPY, modifier = Modifier.size(96.dp))
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "单元练习完成！",
                        fontSize = 22.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = DuoPalette.YellowDark,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "保持节奏，每天进步一点点！",
                        fontSize = 13.5.sp,
                        color = DuoPalette.Gray400,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(16.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        DuoStatBox("$accPct%", "正确率", DuoPalette.GreenDark, Modifier.weight(1f))
                        DuoStatBox("+${right * 10}", "经验值 XP", DuoPalette.YellowDark, Modifier.weight(1f))
                        DuoStatBox(formatTimer(totalElapsedSec), "总用时", DuoPalette.Orange, Modifier.weight(1f))
                    }
                    Spacer(Modifier.height(18.dp))
                    DuoButton(
                        onClick = {
                            showSummaryModal = false
                            onExit()
                        },
                        style = DuoButtonStyle.GREEN,
                        lipDepth = 4.dp,
                    ) {
                        Text("完成并返回训练", fontSize = 16.sp, fontWeight = FontWeight.ExtraBold)
                    }
                }
            }
        }
    }

    // Contextual English Word / Sentence Lookup Dialog
    if (showWordLookupDialog || state.wordLookupText != null) {
        AlertDialog(
            containerColor = DuoPalette.White,
            onDismissRequest = {
                showWordLookupDialog = false
                onDismissWordLookup()
            },
            title = { Text("语境查词 / 长难句拆解", fontWeight = FontWeight.ExtraBold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = wordLookupQuery,
                        onValueChange = { wordLookupQuery = it },
                        label = { Text("输入原文中的生词、短语或句子") },
                        singleLine = false,
                        maxLines = 3,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (!state.wordLookupText.isNullOrBlank()) {
                        Surface(
                            color = DuoPalette.BlueLight,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                state.wordLookupText,
                                fontSize = 13.5.sp,
                                color = DuoPalette.Gray500,
                                modifier = Modifier.padding(10.dp),
                            )
                        }
                    }
                }
            },
            confirmButton = {
                DuoCompactButton(
                    text = "AI 语境解析",
                    style = DuoButtonStyle.BLUE,
                    enabled = wordLookupQuery.isNotBlank() && !isAiBusy,
                    onClick = {
                        val ctx = question.passageGroup?.passageText ?: question.stemMarkdown
                        onExplainWord(wordLookupQuery.trim(), ctx)
                    },
                )
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showWordLookupDialog = false
                        onDismissWordLookup()
                    },
                ) { Text("关闭") }
            },
        )
    }

    // Manual Difficulty / Scratchpad Override Dialog
    if (showTagEditDialog) {
        var editDiff by remember(question.id) { mutableIntStateOf(question.difficultyLevel) }
        var editScratch by remember(question.id) { mutableStateOf(question.scratchpadLevel) }
        AlertDialog(
            containerColor = DuoPalette.White,
            onDismissRequest = { showTagEditDialog = false },
            title = { Text("校正本题难度与草稿标签", fontWeight = FontWeight.ExtraBold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("难度星级", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = DuoPalette.Gray400)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (d in 1..5) {
                            DuoChip(
                                label = "${d}★",
                                selected = editDiff == d,
                                onClick = { editDiff = d },
                            )
                        }
                    }
                    Text("草稿需求（决定通勤免草稿模式是否推送）", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = DuoPalette.Gray400)
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (lvl in ScratchpadLevel.entries) {
                            DuoChip(
                                label = lvl.label,
                                selected = editScratch == lvl,
                                onClick = { editScratch = lvl },
                            )
                        }
                    }
                }
            },
            confirmButton = {
                DuoCompactButton(
                    text = "保存校正",
                    style = DuoButtonStyle.GREEN,
                    onClick = {
                        onUpdateQuestionTagOverride(question.id, editScratch, editDiff)
                        showTagEditDialog = false
                    },
                )
            },
            dismissButton = {
                TextButton(onClick = { showTagEditDialog = false }) { Text("取消") }
            },
        )
    }

    // Image Zoom Dialog
    val zoomPath = zoomImagePath
    if (zoomPath != null) {
        val bmp = remember(zoomPath) { BitmapFactory.decodeFile(zoomPath) }
        if (bmp != null) {
            Dialog(onDismissRequest = { zoomImagePath = null }) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = DuoPalette.White,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { zoomImagePath = null },
                ) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = "放大题图",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(8.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun MetaBadge(text: String, bg: Color, fg: Color) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = bg,
    ) {
        Text(
            text = text,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.ExtraBold,
            color = fg,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

private fun formatTimer(sec: Int): String {
    val m = sec / 60
    val s = sec % 60
    return "$m:${s.toString().padStart(2, '0')}"
}

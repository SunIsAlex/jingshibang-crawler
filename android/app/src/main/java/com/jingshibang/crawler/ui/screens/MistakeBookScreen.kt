package com.jingshibang.crawler.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.DirectionsBus
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jingshibang.crawler.model.MistakeDiagnosis
import com.jingshibang.crawler.model.MistakeRecord
import com.jingshibang.crawler.model.ScratchpadLevel
import com.jingshibang.crawler.model.StudyQuestion
import com.jingshibang.crawler.study.AnswerGrader
import com.jingshibang.crawler.ui.components.DuoButton
import com.jingshibang.crawler.ui.components.DuoButtonStyle
import com.jingshibang.crawler.ui.components.DuoCard
import com.jingshibang.crawler.ui.components.DuoChip
import com.jingshibang.crawler.ui.components.DuoCompactButton
import com.jingshibang.crawler.ui.components.DuoMascotBanner
import com.jingshibang.crawler.ui.components.DuoOwlMood
import com.jingshibang.crawler.ui.components.DuoSound
import com.jingshibang.crawler.ui.components.DuoSoundPlayer
import com.jingshibang.crawler.ui.theme.DuoPalette

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MistakeBookScreen(
    activeSubject: String,
    commuteOnly: Boolean,
    mistakes: List<MistakeRecord>,
    isClusterAnalyzing: Boolean,
    onToggleCommuteOnly: () -> Unit,
    onClusterDiagnoseAll: () -> Unit,
    onAnalyzeSingleMistake: (MistakeRecord) -> Unit,
    onRedoMistake: (StudyQuestion) -> Unit,
    onPracticeSimilar: (StudyQuestion, MistakeDiagnosis?) -> Unit,
) {
    val context = LocalContext.current

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(DuoPalette.White),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            DuoCard(
                containerColor = DuoPalette.Gray100,
                borderColor = DuoPalette.Gray200,
                lipColor = DuoPalette.Gray200,
                lipDepth = 3.dp,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "高中$activeSubject · 智能错题本",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = DuoPalette.Gray500,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "共 ${mistakes.size} 道待攻克错题 · 支持 AI 聚类出靶向处方",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = DuoPalette.Gray400,
                        )
                    }
                    DuoChip(
                        label = "仅免草稿",
                        selected = commuteOnly,
                        onClick = {
                            DuoSoundPlayer.play(context, DuoSound.TAP)
                            onToggleCommuteOnly()
                        },
                    )
                }
                Spacer(Modifier.height(10.dp))
                DuoButton(
                    onClick = {
                        DuoSoundPlayer.play(context, DuoSound.TAP)
                        onClusterDiagnoseAll()
                    },
                    enabled = mistakes.isNotEmpty() && !isClusterAnalyzing,
                    style = DuoButtonStyle.BLUE,
                    lipDepth = 4.dp,
                ) {
                    Icon(Icons.Outlined.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        if (isClusterAnalyzing) "DeepSeek 正在聚类诊断..." else "AI 聚类分析全部错题 · 生成靶向处方",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.ExtraBold,
                    )
                }
            }
        }

        if (mistakes.isEmpty()) {
            item {
                DuoMascotBanner(
                    headline = if (commuteOnly) "当前没有通勤免草稿错题！" else "错题本干干净净！",
                    subtitle = if (commuteOnly) "可以关闭「仅免草稿」查看全部错题，或继续刷题积累。" else "去「训练」页刷一组北京真题，做错的题会自动收录到这里。",
                    mood = DuoOwlMood.HAPPY,
                )
            }
        } else {
            items(mistakes, key = { it.question.id }) { m ->
                val cleanAns = m.question.answer?.let { AnswerGrader.stripExplanatoryNotes(it) } ?: "暂无"
                DuoCard(
                    containerColor = DuoPalette.White,
                    borderColor = DuoPalette.Gray200,
                    lipColor = DuoPalette.Gray200,
                    lipDepth = 3.dp,
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Surface(shape = RoundedCornerShape(8.dp), color = DuoPalette.BlueLight) {
                                Text(
                                    m.question.subType.zhName,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = DuoPalette.BlueDark,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                )
                            }
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = if (m.question.scratchpadLevel == ScratchpadLevel.NONE) DuoPalette.GreenLight else DuoPalette.OrangeLight,
                            ) {
                                Text(
                                    m.question.scratchpadLevel.shortLabel,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = if (m.question.scratchpadLevel == ScratchpadLevel.NONE) DuoPalette.GreenText else DuoPalette.OrangeDark,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                )
                            }
                        }
                        Text(
                            "错 ${m.lapses} 次 · ${m.question.difficultyLevel}★",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = DuoPalette.Red,
                        )
                    }

                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = m.question.stemMarkdown.take(150),
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = DuoPalette.Gray500,
                        lineHeight = 21.sp,
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            "我的作答：${m.lastUserAnswer.ifBlank { "(空)" }}",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = DuoPalette.RedText,
                        )
                        Text(
                            "正确答案：$cleanAns",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = DuoPalette.GreenText,
                        )
                    }

                    val diag = m.diagnosis
                    if (diag != null) {
                        Spacer(Modifier.height(8.dp))
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = DuoPalette.BlueLight.copy(alpha = 0.7f),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                    Icon(Icons.Outlined.Psychology, contentDescription = null, tint = DuoPalette.BlueDark, modifier = Modifier.size(15.dp))
                                    Text(
                                        "AI 病根：${diag.rootCauseLabel}",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = DuoPalette.BlueDark,
                                    )
                                }
                                Text(diag.specificFlaw, fontSize = 12.5.sp, color = DuoPalette.Gray500)
                                if (!diag.confusedPair.isNullOrBlank()) {
                                    Text("易混点：${diag.confusedPair}", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = DuoPalette.OrangeDark)
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(10.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        DuoCompactButton(
                            text = "重做本题",
                            style = DuoButtonStyle.GREEN,
                            onClick = {
                                DuoSoundPlayer.play(context, DuoSound.TAP)
                                onRedoMistake(m.question)
                            },
                        )
                        DuoCompactButton(
                            text = "靶向练同类",
                            style = DuoButtonStyle.BLUE,
                            onClick = {
                                DuoSoundPlayer.play(context, DuoSound.TAP)
                                onPracticeSimilar(m.question, diag)
                            },
                        )
                        if (diag == null) {
                            DuoCompactButton(
                                text = "AI 诊断",
                                style = DuoButtonStyle.WHITE,
                                onClick = {
                                    DuoSoundPlayer.play(context, DuoSound.TAP)
                                    onAnalyzeSingleMistake(m)
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

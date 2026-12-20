package com.jingshibang.crawler.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jingshibang.crawler.model.SubjectAnalytics
import com.jingshibang.crawler.study.BeijingSyllabus
import com.jingshibang.crawler.ui.components.DuoCard
import com.jingshibang.crawler.ui.components.DuoChip
import com.jingshibang.crawler.ui.components.DuoProgressBar
import com.jingshibang.crawler.ui.components.DuoSound
import com.jingshibang.crawler.ui.components.DuoSoundPlayer
import com.jingshibang.crawler.ui.components.DuoStatBox
import com.jingshibang.crawler.ui.theme.DuoPalette
import kotlin.math.roundToInt

@Composable
fun AnalyticsScreen(
    activeSubject: String,
    analytics: SubjectAnalytics,
    onSelectSubject: (String) -> Unit,
) {
    val context = LocalContext.current
    val accuracyPct = if (analytics.totalAttempts > 0) {
        (analytics.correctAttempts * 100.0 / analytics.totalAttempts).roundToInt()
    } else {
        0
    }
    val xp = analytics.correctAttempts * 10

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(DuoPalette.White),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Subject pills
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

        // Authentic Duolingo 6-tile Progress Stats Grid (.progress-stats-grid)
        item {
            DuoCard(
                containerColor = DuoPalette.White,
                borderColor = DuoPalette.Gray200,
                lipColor = DuoPalette.Gray200,
                lipDepth = 3.dp,
            ) {
                Text(
                    "📊 学习进度与成就（高中$activeSubject）",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = DuoPalette.Gray500,
                )
                Spacer(Modifier.height(12.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DuoStatBox("${analytics.totalAttempts}", "总练习次数", DuoPalette.Blue, Modifier.weight(1f))
                    DuoStatBox("$accuracyPct%", "综合正确率", DuoPalette.GreenDark, Modifier.weight(1f))
                    DuoStatBox("$xp XP", "累计经验", DuoPalette.YellowDark, Modifier.weight(1f))
                }
                Spacer(Modifier.height(8.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DuoStatBox("${analytics.commuteFriendlyCount}/${analytics.totalQuestions}", "免草稿题库", DuoPalette.Green, Modifier.weight(1f))
                    DuoStatBox("${analytics.dueReviewCount}", "今日待回炉", DuoPalette.Red, Modifier.weight(1f))
                    DuoStatBox("${analytics.activePrescriptions.size}", "待消处方", DuoPalette.Orange, Modifier.weight(1f))
                }
            }
        }

        // Accuracy by Difficulty
        if (analytics.difficultyAccuracy.isNotEmpty()) {
            item {
                DuoCard(
                    containerColor = DuoPalette.White,
                    borderColor = DuoPalette.Gray200,
                    lipColor = DuoPalette.Gray200,
                    lipDepth = 3.dp,
                ) {
                    Text("各难度星级正确率", fontSize = 15.sp, fontWeight = FontWeight.ExtraBold, color = DuoPalette.Gray500)
                    Spacer(Modifier.height(10.dp))
                    for ((diff, pair) in analytics.difficultyAccuracy) {
                        val pct = if (pair.second > 0) (pair.first * 100.0 / pair.second).roundToInt() else 0
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("${diff}★ 难度", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = DuoPalette.Gray500)
                            Text("${pair.first}/${pair.second} ($pct%)", fontSize = 13.sp, fontWeight = FontWeight.ExtraBold, color = DuoPalette.BlueDark)
                        }
                        Spacer(Modifier.height(4.dp))
                        DuoProgressBar(
                            progress = pct / 100f,
                            height = 10.dp,
                            fillColor = if (pct >= 75) DuoPalette.Green else if (pct >= 50) DuoPalette.Orange else DuoPalette.Red,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                }
            }
        }

        // Accuracy by Sub-Type
        if (analytics.subTypeAccuracy.isNotEmpty()) {
            item {
                DuoCard(
                    containerColor = DuoPalette.White,
                    borderColor = DuoPalette.Gray200,
                    lipColor = DuoPalette.Gray200,
                    lipDepth = 3.dp,
                ) {
                    Text("分题型正确率", fontSize = 15.sp, fontWeight = FontWeight.ExtraBold, color = DuoPalette.Gray500)
                    Spacer(Modifier.height(10.dp))
                    for ((st, pair) in analytics.subTypeAccuracy) {
                        val pct = if (pair.second > 0) (pair.first * 100.0 / pair.second).roundToInt() else 0
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(st.zhName, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = DuoPalette.Gray500)
                            Text("${pair.first}/${pair.second} ($pct%)", fontSize = 13.sp, fontWeight = FontWeight.ExtraBold, color = DuoPalette.GreenText)
                        }
                        Spacer(Modifier.height(4.dp))
                        DuoProgressBar(
                            progress = pct / 100f,
                            height = 10.dp,
                            fillColor = DuoPalette.Blue,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                }
            }
        }

        // Mistake Root-Cause Breakdown
        if (analytics.errorBreakdown.isNotEmpty()) {
            item {
                DuoCard(
                    containerColor = DuoPalette.White,
                    borderColor = DuoPalette.Red.copy(alpha = 0.45f),
                    lipColor = DuoPalette.RedLight,
                    lipDepth = 3.dp,
                ) {
                    Text("AI 错因结构分布", fontSize = 15.sp, fontWeight = FontWeight.ExtraBold, color = DuoPalette.RedText)
                    Spacer(Modifier.height(8.dp))
                    for ((err, cnt) in analytics.errorBreakdown) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(err, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = DuoPalette.Gray500)
                            Text("$cnt 次", fontSize = 13.sp, fontWeight = FontWeight.ExtraBold, color = DuoPalette.Red)
                        }
                        Spacer(Modifier.height(4.dp))
                    }
                }
            }
        }

        // Full Beijing Syllabus Mastery Tree
        item {
            Text(
                "北京考纲知识点掌握度全览（高中$activeSubject）",
                fontSize = 16.sp,
                fontWeight = FontWeight.ExtraBold,
                color = DuoPalette.Gray500,
            )
        }
        items(analytics.masteryRows, key = { it.node.code }) { row ->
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
                lipDepth = 2.dp,
                contentPadding = PaddingValues(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        row.node.name,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = DuoPalette.Gray500,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        "$pct%",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = barColor,
                    )
                }
                Spacer(Modifier.height(6.dp))
                DuoProgressBar(
                    progress = pct / 100f,
                    height = 10.dp,
                    fillColor = barColor,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "题库 ${row.questionCount} 题 · 已练 ${row.totalAttempts} 次（对 ${row.correctAttempts}）${row.topErrorType?.let { " · 高频错因：$it" }.orEmpty()}",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = DuoPalette.Gray400,
                )
            }
        }
    }
}

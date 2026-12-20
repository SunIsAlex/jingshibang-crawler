package com.jingshibang.crawler.ui.screens

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jingshibang.crawler.crawler.CrawlJobState
import com.jingshibang.crawler.model.CrawlRunRecord
import com.jingshibang.crawler.util.LogEntry
import com.jingshibang.crawler.util.LogLevel

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TasksScreen(
    jobState: CrawlJobState,
    logs: List<LogEntry>,
    runs: List<CrawlRunRecord>,
    onCancelJob: () -> Unit,
    onClearLogs: () -> Unit,
    onCopiedMessage: (String) -> Unit,
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    val clipboard = LocalClipboardManager.current

    Column(modifier = Modifier.fillMaxSize()) {
        PrimaryTabRow(selectedTabIndex = selectedTab) {
            Tab(
                selected = selectedTab == 0,
                onClick = { selectedTab = 0 },
                text = { Text("当前任务与日志") },
            )
            Tab(
                selected = selectedTab == 1,
                onClick = { selectedTab = 1 },
                text = { Text("采集历史 (${runs.size})") },
            )
        }

        if (selectedTab == 0) {
            Column(modifier = Modifier.fillMaxSize().padding(12.dp)) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (jobState.running) jobState.title else (jobState.title.ifBlank { "当前无运行中任务" }),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = if (jobState.running) jobState.progress.stage else (jobState.lastMessage ?: "可在「发现」页面选择试卷开始"),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (jobState.running) {
                                FilledTonalButton(
                                    onClick = onCancelJob,
                                    colors = ButtonDefaults.filledTonalButtonColors(
                                        containerColor = MaterialTheme.colorScheme.error.copy(alpha = 0.14f),
                                        contentColor = MaterialTheme.colorScheme.error,
                                    ),
                                ) {
                                    Icon(Icons.Outlined.Stop, contentDescription = null)
                                    Spacer(Modifier.width(4.dp))
                                    Text("停止")
                                }
                            }
                        }

                        if (jobState.running) {
                            Spacer(Modifier.height(10.dp))
                            val totalPages = jobState.progress.totalPages
                            if (totalPages > 0) {
                                LinearProgressIndicator(
                                    progress = { (jobState.progress.currentPage.toFloat() / totalPages.toFloat()).coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    "${jobState.progress.currentPaperTitle} · 第 ${jobState.progress.currentPage}/$totalPages 页",
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            } else {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            }
                        }

                        Spacer(Modifier.height(10.dp))
                        val s = jobState.progress.summary
                        val n = jobState.progress.network
                        val v = jobState.progress.vision
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            StatPill("网络请求 ${n.requests}")
                            StatPill("已存 PDF ${s.savedPdfs + s.pdfPapers}")
                            StatPill("新增题目 ${s.newQuestions}")
                            StatPill("PDF直出(0 AI) ${s.textOnlyQuestions}")
                            StatPill("AI请求 ${v.requests}")
                            StatPill("AI缓存 ${v.cacheHits}")
                            StatPill("下载额度 0")
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        "运行日志（已自动脱敏 · ${logs.size} 条）",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Row {
                        TextButton(
                            onClick = {
                                val text = logs.joinToString("\n") { it.formatLine() }
                                clipboard.setText(AnnotatedString(text))
                                onCopiedMessage("已复制 ${logs.size} 条日志")
                            },
                            enabled = logs.isNotEmpty(),
                        ) {
                            Icon(Icons.Outlined.ContentCopy, contentDescription = null)
                            Spacer(Modifier.width(4.dp))
                            Text("复制")
                        }
                        TextButton(onClick = onClearLogs, enabled = logs.isNotEmpty()) {
                            Icon(Icons.Outlined.DeleteOutline, contentDescription = null)
                            Spacer(Modifier.width(4.dp))
                            Text("清空")
                        }
                    }
                }

                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = Color(0xFF0F172A),
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                ) {
                    if (logs.isEmpty()) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text("暂无日志", color = Color(0xFF94A3B8), style = MaterialTheme.typography.bodySmall)
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            reverseLayout = true,
                        ) {
                            items(logs.asReversed()) { entry ->
                                val color = when (entry.level) {
                                    LogLevel.ERROR -> Color(0xFFFCA5A5)
                                    LogLevel.WARN -> Color(0xFFFCD34D)
                                    LogLevel.INFO -> Color(0xFFE2E8F0)
                                    LogLevel.DEBUG -> Color(0xFF94A3B8)
                                }
                                Text(
                                    text = entry.formatLine(),
                                    color = color,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    lineHeight = 15.sp,
                                )
                            }
                        }
                    }
                }
            }
        } else {
            if (runs.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("暂无历史采集记录", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(runs, key = { it.id }) { run ->
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text("运行 #${run.id}", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        run.startedAt.take(19).replace('T', ' '),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    "新增试卷 ${run.newPapers} · 新增题目 ${run.newQuestions} · 重复 ${run.duplicateQuestions}",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                Text(
                                    "网络请求 ${run.networkRequests} · AI 请求 ${run.visionRequests} · AI 缓存 ${run.visionCacheHits} · 失败 ${run.failedRequests}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatPill(text: String) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(6.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

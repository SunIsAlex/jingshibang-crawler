package com.jingshibang.crawler.ui.screens

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jingshibang.crawler.model.PaperSummaryRow
import com.jingshibang.crawler.model.QuestionWithDetails
import com.jingshibang.crawler.ui.LibraryUiState
import com.jingshibang.crawler.ui.components.DuoButton
import com.jingshibang.crawler.ui.components.DuoButtonStyle
import com.jingshibang.crawler.ui.components.DuoCompactButton
import com.jingshibang.crawler.ui.components.DuoSound
import com.jingshibang.crawler.ui.components.DuoSoundPlayer
import com.jingshibang.crawler.ui.components.LocalImageThumbnail
import com.jingshibang.crawler.ui.theme.DuoPalette

@Composable
fun LibraryScreen(
    state: LibraryUiState,
    scopedPaperIds: Set<String> = emptySet(),
    onTogglePaperInScope: (PaperSummaryRow) -> Unit = {},
    onClearPaperScope: () -> Unit = {},
    onStartScopedTraining: (Set<String>) -> Unit = {},
    onCleanPaperWithAi: (PaperSummaryRow) -> Unit = {},
    onCleanPapersWithAi: (List<PaperSummaryRow>) -> Unit = {},
    onOpenPaper: (PaperSummaryRow) -> Unit,
    onTopicSearch: (String) -> Unit,
    onExportTopicZip: (String, Boolean) -> Unit,
) {
    val context = LocalContext.current
    var selectedTab by remember { mutableIntStateOf(0) }
    val scopedPapers = remember(state.papers, scopedPaperIds) {
        state.papers.filter { it.remoteId in scopedPaperIds }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        PrimaryTabRow(selectedTabIndex = selectedTab) {
            Tab(
                selected = selectedTab == 0,
                onClick = { selectedTab = 0 },
                text = { Text("已存试卷 (${state.papers.size})") },
            )
            Tab(
                selected = selectedTab == 1,
                onClick = { selectedTab = 1 },
                text = { Text("专题汇编") },
            )
        }

        if (selectedTab == 0) {
            if (state.papers.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        "本地题库为空，请先在「发现」页获取 PDF 或采集试卷",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(state.papers, key = { it.remoteId }) { paper ->
                        val inScope = paper.remoteId in scopedPaperIds
                        LibraryPaperCard(
                            paper = paper,
                            inScope = inScope,
                            isCleaningThis = state.aiCleaningPaperId == paper.remoteId,
                            isAnyCleaning = state.aiCleaningPaperId != null,
                            cleanStageText = state.aiCleanStageText,
                            onCleanWithAi = {
                                DuoSoundPlayer.play(context, DuoSound.TAP)
                                onCleanPaperWithAi(paper)
                            },
                            onToggleScope = {
                                DuoSoundPlayer.play(context, DuoSound.TAP)
                                onTogglePaperInScope(paper)
                            },
                            onClick = { onOpenPaper(paper) },
                        )
                    }
                }
                if (scopedPapers.isNotEmpty()) {
                    val totalScopedQuestions = scopedPapers.sumOf { it.questionCount }
                    val unparsedScoped = scopedPapers.filter { it.questionCount == 0 }
                    Column(modifier = Modifier.fillMaxWidth()) {
                        HorizontalDivider(thickness = 1.5.dp, color = DuoPalette.Gray200)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            DuoButton(
                                onClick = {
                                    DuoSoundPlayer.play(context, DuoSound.TAP)
                                    onClearPaperScope()
                                },
                                style = DuoButtonStyle.WHITE,
                                lipDepth = 3.dp,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                            ) {
                                Text("清空", fontSize = 13.5.sp, fontWeight = FontWeight.ExtraBold)
                            }
                            if (totalScopedQuestions == 0 && unparsedScoped.isNotEmpty()) {
                                DuoButton(
                                    onClick = {
                                        DuoSoundPlayer.play(context, DuoSound.TAP)
                                        onCleanPapersWithAi(unparsedScoped)
                                    },
                                    enabled = state.aiCleaningPaperId == null,
                                    style = DuoButtonStyle.BLUE,
                                    lipDepth = 4.dp,
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(Icons.Outlined.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        text = if (state.aiCleaningPaperId != null) {
                                            "AI 切题入库中..."
                                        } else {
                                            "✨ AI 切题入库（${unparsedScoped.size} 份 PDF）"
                                        },
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        maxLines = 1,
                                    )
                                }
                            } else {
                                DuoButton(
                                    onClick = {
                                        DuoSoundPlayer.play(context, DuoSound.TAP)
                                        onStartScopedTraining(scopedPaperIds)
                                    },
                                    style = DuoButtonStyle.GREEN,
                                    lipDepth = 4.dp,
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        text = "限定 ${scopedPapers.size} 份卷特训（$totalScopedQuestions 题）",
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        } else {
            TopicAssemblyPane(
                keyword = state.topicKeyword,
                questions = state.topicQuestions,
                onSearch = onTopicSearch,
                onExportZip = onExportTopicZip,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LibraryPaperCard(
    paper: PaperSummaryRow,
    inScope: Boolean,
    isCleaningThis: Boolean,
    isAnyCleaning: Boolean,
    cleanStageText: String?,
    onCleanWithAi: () -> Unit,
    onToggleScope: () -> Unit,
    onClick: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (inScope) DuoPalette.BlueLight else MaterialTheme.colorScheme.surface,
        ),
        border = if (inScope) BorderStroke(1.5.dp, DuoPalette.Blue) else BorderStroke(1.dp, DuoPalette.Gray200),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Text(
                    text = paper.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                Surface(
                    color = if (inScope) DuoPalette.Blue else DuoPalette.White,
                    shape = RoundedCornerShape(9.dp),
                    border = BorderStroke(1.5.dp, if (inScope) DuoPalette.BlueDark else DuoPalette.Gray200),
                    modifier = Modifier.clickable(onClick = onToggleScope),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        if (inScope) {
                            Icon(
                                Icons.Outlined.Check,
                                contentDescription = null,
                                tint = DuoPalette.White,
                                modifier = Modifier.size(13.dp),
                            )
                        }
                        Text(
                            text = if (inScope) "已入特训" else "+ 框入特训",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = if (inScope) DuoPalette.White else DuoPalette.BlueDark,
                        )
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                ChipBadge("ID ${paper.remoteId}", highlighted = false)
                ChipBadge("题目 ${paper.questionCount} 道", highlighted = paper.questionCount > 0)
                if (paper.pdfPageCount > 0) {
                    ChipBadge("PDF ${paper.pdfPageCount} 页 (文字层 ${paper.textLayerPages})", highlighted = true)
                }
                paper.subject?.let { ChipBadge(it, highlighted = false) }
                paper.grade?.let { ChipBadge(it, highlighted = false) }
                paper.region?.let { ChipBadge(it, highlighted = false) }
            }
            if (paper.questionCount == 0 && !paper.pdfPath.isNullOrBlank()) {
                Spacer(Modifier.height(8.dp))
                if (isCleaningThis) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = DuoPalette.Blue,
                        )
                        Text(
                            text = cleanStageText ?: "DeepSeek AI 正在切题入库...",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = DuoPalette.BlueDark,
                        )
                    }
                } else {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        DuoCompactButton(
                            text = "✨ AI 切题入库",
                            style = DuoButtonStyle.BLUE,
                            enabled = !isAnyCleaning,
                            onClick = onCleanWithAi,
                        )
                        Text(
                            text = "切题识别后即可参与特训",
                            fontSize = 11.5.sp,
                            color = DuoPalette.Gray400,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ChipBadge(text: String, highlighted: Boolean) {
    Surface(
        color = if (highlighted) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
        shape = MaterialTheme.shapes.extraSmall,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = if (highlighted) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun TopicAssemblyPane(
    keyword: String,
    questions: List<QuestionWithDetails>,
    onSearch: (String) -> Unit,
    onExportZip: (String, Boolean) -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize().padding(12.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = keyword,
                onValueChange = onSearch,
                modifier = Modifier.weight(1f),
                singleLine = true,
                label = { Text("输入专题关键词（如 对数、导数、英语）") },
                leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "匹配去重题目：${questions.size} 道",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
            FilledTonalButton(
                onClick = { onExportZip(keyword, true) },
                enabled = questions.isNotEmpty(),
            ) {
                Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("存到下载")
            }
            Button(
                onClick = { onExportZip(keyword, false) },
                enabled = questions.isNotEmpty(),
            ) {
                Icon(Icons.Outlined.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("分享 ZIP")
            }
        }
        Spacer(Modifier.height(8.dp))
        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(questions, key = { it.id }) { q ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            "${q.questionNo}. [${q.questionType.zhTitle}]",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(q.stemMarkdown, style = MaterialTheme.typography.bodyMedium)
                        for (opt in q.options) {
                            Text(
                                "${opt.label}. ${opt.markdown}",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(start = 8.dp, top = 2.dp),
                            )
                        }
                        for (asset in q.assets) {
                            Spacer(Modifier.height(6.dp))
                            LocalImageThumbnail(
                                filePath = asset.localPath,
                                contentDescription = "题图",
                                modifier = Modifier.fillMaxWidth().height(160.dp),
                            )
                        }
                        if (q.sourceTitles.isNotEmpty()) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "来源：${q.sourceTitles.joinToString("；")}",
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

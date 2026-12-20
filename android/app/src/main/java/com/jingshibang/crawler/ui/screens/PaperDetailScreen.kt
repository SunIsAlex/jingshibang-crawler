package com.jingshibang.crawler.ui.screens

import androidx.activity.compose.BackHandler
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Crop
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jingshibang.crawler.model.PaperSummaryRow
import com.jingshibang.crawler.model.QuestionWithDetails
import com.jingshibang.crawler.ui.components.DuoButton
import com.jingshibang.crawler.ui.components.DuoButtonStyle
import com.jingshibang.crawler.ui.components.DuoCard
import com.jingshibang.crawler.ui.components.KatexMarkdownText
import com.jingshibang.crawler.ui.components.LocalImageThumbnail
import com.jingshibang.crawler.ui.components.PdfViewerPane
import com.jingshibang.crawler.ui.components.ZoomableImageDialog
import com.jingshibang.crawler.ui.theme.DuoPalette
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PaperDetailScreen(
    paper: PaperSummaryRow,
    questions: List<QuestionWithDetails>,
    aiCleanStageText: String?,
    onBack: () -> Unit,
    onStartPracticePaper: () -> Unit,
    onAiRecleanPaper: () -> Unit,
    onExportMdZip: (includeAnswer: Boolean, saveToDownloads: Boolean) -> Unit,
    onExportJson: (includeAnswer: Boolean, saveToDownloads: Boolean) -> Unit,
    onExportPdf: (saveToDownloads: Boolean) -> Unit,
    onRefineAssets: () -> Unit,
    onRefreshCrawl: () -> Unit,
    onDelete: () -> Unit,
) {
    BackHandler(onBack = onBack)

    var selectedTab by remember { mutableIntStateOf(if (questions.isNotEmpty()) 0 else 1) }
    var menuExpanded by remember { mutableStateOf(false) }
    var includeAnswer by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var zoomedImage by remember { mutableStateOf<Pair<String, String>?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        paper.title,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleMedium,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(onClick = { menuExpanded = true }) {
                        Icon(Icons.Outlined.MoreVert, contentDescription = "更多操作")
                    }
                    DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                        DropdownMenuItem(
                            text = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text("导出含答案", modifier = Modifier.weight(1f))
                                    Spacer(Modifier.width(8.dp))
                                    Switch(checked = includeAnswer, onCheckedChange = { includeAnswer = it })
                                }
                            },
                            onClick = { includeAnswer = !includeAnswer },
                        )
                        DropdownMenuItem(
                            text = { Text("分享 Markdown ZIP") },
                            leadingIcon = { Icon(Icons.Outlined.Share, null) },
                            onClick = { menuExpanded = false; onExportMdZip(includeAnswer, false) },
                            enabled = questions.isNotEmpty(),
                        )
                        DropdownMenuItem(
                            text = { Text("保存 Markdown ZIP 到下载") },
                            leadingIcon = { Icon(Icons.Outlined.Download, null) },
                            onClick = { menuExpanded = false; onExportMdZip(includeAnswer, true) },
                            enabled = questions.isNotEmpty(),
                        )
                        DropdownMenuItem(
                            text = { Text("保存 JSON 到下载") },
                            leadingIcon = { Icon(Icons.Outlined.Download, null) },
                            onClick = { menuExpanded = false; onExportJson(includeAnswer, true) },
                            enabled = questions.isNotEmpty(),
                        )
                        DropdownMenuItem(
                            text = { Text("保存原卷 PDF 到下载") },
                            leadingIcon = { Icon(Icons.Outlined.Download, null) },
                            onClick = { menuExpanded = false; onExportPdf(true) },
                            enabled = !paper.pdfPath.isNullOrBlank(),
                        )
                        DropdownMenuItem(
                            text = { Text("分享原卷 PDF") },
                            leadingIcon = { Icon(Icons.Outlined.Share, null) },
                            onClick = { menuExpanded = false; onExportPdf(false) },
                            enabled = !paper.pdfPath.isNullOrBlank(),
                        )
                        DropdownMenuItem(
                            text = { Text("AI 精裁题图 (assets refine)") },
                            leadingIcon = { Icon(Icons.Outlined.Crop, null) },
                            onClick = { menuExpanded = false; onRefineAssets() },
                            enabled = questions.isNotEmpty(),
                        )
                        DropdownMenuItem(
                            text = { Text("重新采集整卷 (--refresh)") },
                            leadingIcon = { Icon(Icons.Outlined.Refresh, null) },
                            onClick = { menuExpanded = false; onRefreshCrawl() },
                        )
                        DropdownMenuItem(
                            text = { Text("删除该试卷", color = MaterialTheme.colorScheme.error) },
                            leadingIcon = { Icon(Icons.Outlined.Delete, null, tint = MaterialTheme.colorScheme.error) },
                            onClick = { menuExpanded = false; confirmDelete = true },
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            PrimaryTabRow(selectedTabIndex = selectedTab) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = { Text("题目 (${questions.size})") },
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = { Text("原卷 PDF (${paper.pdfPageCount}页)") },
                )
            }

            val isCleaning = !aiCleanStageText.isNullOrBlank()
            if (isCleaning) {
                DuoCard(
                    containerColor = DuoPalette.BlueLight,
                    borderColor = DuoPalette.Blue,
                    lipColor = DuoPalette.BlueDark,
                    lipDepth = 2.dp,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.5.dp, color = DuoPalette.Blue)
                        Text(
                            aiCleanStageText.orEmpty(),
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = DuoPalette.BlueDark,
                        )
                    }
                }
            } else if (questions.isEmpty() && !paper.pdfPath.isNullOrBlank()) {
                DuoCard(
                    containerColor = DuoPalette.BlueLight,
                    borderColor = DuoPalette.Blue,
                    lipColor = DuoPalette.BlueDark,
                    lipDepth = 2.dp,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "仅已下载原卷 PDF，尚未切题入库",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = DuoPalette.BlueDark,
                            )
                            Text(
                                "AI 识别切题与答案后即可加入特训刷题",
                                fontSize = 11.5.sp,
                                color = DuoPalette.Gray500,
                            )
                        }
                        DuoButton(
                            onClick = onAiRecleanPaper,
                            style = DuoButtonStyle.BLUE,
                            lipDepth = 3.dp,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        ) {
                            Icon(Icons.Outlined.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("AI 切题入库", fontSize = 13.sp, fontWeight = FontWeight.ExtraBold)
                        }
                    }
                }
            }

            if (selectedTab == 0) {
                if (questions.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize().padding(20.dp), contentAlignment = Alignment.Center) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(
                                "该试卷尚未解析题目（当前仅保存了原卷 PDF）",
                                fontWeight = FontWeight.Bold,
                                color = DuoPalette.Gray400,
                            )
                            if (!paper.pdfPath.isNullOrBlank()) {
                                DuoButton(
                                    onClick = onAiRecleanPaper,
                                    enabled = !isCleaning,
                                    style = DuoButtonStyle.BLUE,
                                    lipDepth = 4.dp,
                                ) {
                                    Icon(Icons.Outlined.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        if (isCleaning) "DeepSeek AI 清洗中..." else "用 DeepSeek AI 清洗解析本地 PDF",
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                    )
                                }
                            }
                            DuoButton(
                                onClick = onRefreshCrawl,
                                enabled = !isCleaning,
                                style = DuoButtonStyle.WHITE,
                                lipDepth = 3.dp,
                            ) {
                                Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("联网重新采集并识别整卷", fontSize = 14.sp, fontWeight = FontWeight.ExtraBold)
                            }
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        item {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                DuoButton(
                                    onClick = onStartPracticePaper,
                                    style = DuoButtonStyle.GREEN,
                                    lipDepth = 4.dp,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Icon(Icons.Outlined.PlayArrow, contentDescription = null)
                                    Spacer(Modifier.width(6.dp))
                                    Text("开始刷这套试卷 (${questions.size} 题)", fontSize = 15.5.sp, fontWeight = FontWeight.ExtraBold)
                                }
                                if (!paper.pdfPath.isNullOrBlank()) {
                                    DuoButton(
                                        onClick = onAiRecleanPaper,
                                        enabled = !isCleaning,
                                        style = DuoButtonStyle.BLUE_SOFT,
                                        lipDepth = 3.dp,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Icon(Icons.Outlined.AutoAwesome, contentDescription = null, modifier = Modifier.size(17.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            if (isCleaning) "AI 正在清洗中..." else "✨ AI 深度清洗重解析（清除脏尾巴/分离解析/补全漏题）",
                                            fontSize = 13.5.sp,
                                            fontWeight = FontWeight.ExtraBold,
                                        )
                                    }
                                }
                            }
                        }
                        items(questions, key = { it.id }) { q ->
                            Card(
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(modifier = Modifier.padding(14.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            "第 ${q.questionNo} 题 · ${q.questionType.zhTitle}",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                            q.extractionMethod?.let { DetailChip(it) }
                                            q.visionConfidence?.let { conf ->
                                                DetailChip(String.format(Locale.US, "%.0f%%", conf * 100.0))
                                            }
                                        }
                                    }
                                    Spacer(Modifier.height(6.dp))
                                    KatexMarkdownText(text = q.stemMarkdown, style = MaterialTheme.typography.bodyMedium)
                                    for (opt in q.options) {
                                        KatexMarkdownText(
                                            text = "${opt.label}. ${opt.markdown}",
                                            style = MaterialTheme.typography.bodyMedium,
                                            modifier = Modifier.padding(start = 8.dp, top = 4.dp),
                                        )
                                    }
                                    for (asset in q.assets) {
                                        Spacer(Modifier.height(8.dp))
                                        LocalImageThumbnail(
                                            filePath = asset.localPath,
                                            contentDescription = "第 ${q.questionNo} 题原图",
                                            modifier = Modifier.fillMaxWidth().height(180.dp),
                                            onClick = { zoomedImage = asset.localPath to "第 ${q.questionNo} 题原图" },
                                        )
                                    }
                                    if (!q.questionCropPath.isNullOrBlank()) {
                                        Spacer(Modifier.height(6.dp))
                                        TextButton(
                                            onClick = { zoomedImage = q.questionCropPath to "第 ${q.questionNo} 题原始裁切" },
                                            contentPadding = PaddingValues(0.dp),
                                        ) {
                                            Text("查看整题原始裁切图", style = MaterialTheme.typography.labelSmall)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                val pdfPath = paper.pdfPath
                if (pdfPath.isNullOrBlank()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("未找到原卷 PDF 文件")
                    }
                } else {
                    PdfViewerPane(pdfPath = pdfPath)
                }
            }
        }
    }

    val z = zoomedImage
    if (z != null) {
        ZoomableImageDialog(filePath = z.first, title = z.second, onDismiss = { zoomedImage = null })
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("确认删除") },
            text = { Text("将从本地题库删除《${paper.title}》及其独占题目关联，原 PDF 缓存也会不再关联。是否继续？") },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; onDelete() }) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun DetailChip(text: String) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = MaterialTheme.shapes.extraSmall,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

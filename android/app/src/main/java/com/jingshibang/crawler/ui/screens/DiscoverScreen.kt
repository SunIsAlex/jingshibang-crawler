package com.jingshibang.crawler.ui.screens

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jingshibang.crawler.model.PaperListItem
import com.jingshibang.crawler.ui.DiscoverUiState
import com.jingshibang.crawler.ui.components.DuoButton
import com.jingshibang.crawler.ui.components.DuoButtonStyle
import com.jingshibang.crawler.ui.components.DuoCard
import com.jingshibang.crawler.ui.theme.DuoPalette

private val SUBJECTS = listOf("数学", "英语", "物理", "化学", "生物", "语文", "历史", "地理", "政治")
private val GRADES = listOf("高三", "高二", "高一", "初三", "初二", "初一")
private val YEARS = listOf("2026", "2025", "2024", "2023", "2022", "2021")
private val REGIONS = listOf("北京", "海淀", "西城", "东城", "朝阳", "丰台", "石景山", "通州", "顺义", "昌平", "大兴")

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DiscoverScreen(
    state: DiscoverUiState,
    loggedIn: Boolean,
    onKeywordChange: (String) -> Unit,
    onDirectIdChange: (String) -> Unit,
    onSelectSubject: (String) -> Unit,
    onSelectGrade: (String) -> Unit,
    onSelectYear: (String) -> Unit,
    onSelectRegion: (String) -> Unit,
    onClearFilters: () -> Unit,
    onToggleFilters: () -> Unit,
    onSearch: (Int) -> Unit,
    onAiSmartDiscover: () -> Unit,
    onShowDryRun: () -> Unit,
    onDismissDryRun: () -> Unit,
    onToggleSelectPaper: (String) -> Unit,
    onToggleSelectAll: () -> Unit,
    onFetchPdf: (PaperListItem) -> Unit,
    onCrawlPaper: (PaperListItem) -> Unit,
    onBatchFetchPdf: () -> Unit,
    onBatchCrawl: () -> Unit,
    onDirectFetchPdf: () -> Unit,
    onDirectCrawl: () -> Unit,
    onResumeCheckpoint: () -> Unit,
    onClearCheckpoint: () -> Unit,
    onGoSettings: () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    val activeFilters = buildList {
        if (state.subject.isNotBlank()) add("学科: ${state.subject}")
        if (state.grade.isNotBlank()) add("年级: ${state.grade}")
        if (state.year.isNotBlank()) add("年份: ${state.year}")
        if (state.region.isNotBlank()) add("地区: ${state.region}")
    }

    Column(modifier = Modifier.fillMaxSize()) {
        if (!loggedIn) {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "尚未登录菁师帮，请先微信扫码授权",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onGoSettings) {
                        Text("去登录")
                    }
                }
            }
        }

        if (state.checkpoint != null) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "检测到未完成的断点任务",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            "关键词: ${state.checkpoint.keyword ?: "筛选"} · 第 ${state.checkpoint.page ?: 1} 页 · ID ${state.checkpoint.paperId ?: "-"}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    TextButton(onClick = onResumeCheckpoint) { Text("继续") }
                    IconButton(onClick = onClearCheckpoint, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Outlined.Close, contentDescription = "清除断点", modifier = Modifier.size(18.dp))
                    }
                }
            }
        }

        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = state.keyword,
                    onValueChange = onKeywordChange,
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    label = { Text("关键词搜索（如 对数函数、北京高三英语）") },
                    leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = {
                        focusManager.clearFocus()
                        onSearch(1)
                    }),
                )
                FilledTonalButton(
                    onClick = onToggleFilters,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 14.dp),
                ) {
                    Icon(Icons.Outlined.FilterList, contentDescription = "筛选")
                }
            }

            Spacer(Modifier.height(8.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = {
                        focusManager.clearFocus()
                        onSearch(1)
                    },
                    enabled = !state.isLoading && !state.aiFindRunning,
                ) {
                    Text("搜索")
                }
                DuoButton(
                    onClick = {
                        focusManager.clearFocus()
                        onAiSmartDiscover()
                    },
                    enabled = !state.isLoading && !state.aiFindRunning,
                    style = DuoButtonStyle.BLUE,
                    lipDepth = 3.dp,
                    cornerRadius = 13.dp,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Outlined.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(
                        if (state.aiFindRunning) "AI 正在找卷..." else "✨ AI 自动找卷",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.ExtraBold,
                        maxLines = 1,
                    )
                }
                OutlinedButton(
                    onClick = onShowDryRun,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                ) {
                    Text("预演", maxLines = 1)
                }
                if (state.results.isNotEmpty()) {
                    IconButton(onClick = onToggleSelectAll) {
                        Icon(Icons.Outlined.SelectAll, contentDescription = "全选/取消全选")
                    }
                }
            }

            if (activeFilters.isNotEmpty() && !state.showFilters) {
                Spacer(Modifier.height(6.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    for (tag in activeFilters) {
                        AssistChip(
                            onClick = onToggleFilters,
                            label = { Text(tag, style = MaterialTheme.typography.labelSmall) },
                        )
                    }
                    TextButton(
                        onClick = onClearFilters,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    ) {
                        Text("清除筛选", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }

            AnimatedVisibility(visible = state.showFilters) {
                Column(modifier = Modifier.padding(top = 8.dp)) {
                    FilterRowGroup("学科", SUBJECTS, state.subject, onSelectSubject)
                    FilterRowGroup("年级", GRADES, state.grade, onSelectGrade)
                    FilterRowGroup("年份", YEARS, state.year, onSelectYear)
                    FilterRowGroup("地区", REGIONS, state.region, onSelectRegion)

                    Spacer(Modifier.height(6.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = state.directPaperId,
                            onValueChange = onDirectIdChange,
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                            label = { Text("按 Paper ID 直接处理") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        )
                        FilledTonalButton(
                            onClick = onDirectFetchPdf,
                            enabled = state.directPaperId.isNotBlank(),
                        ) {
                            Text("PDF")
                        }
                        Button(
                            onClick = onDirectCrawl,
                            enabled = state.directPaperId.isNotBlank(),
                        ) {
                            Text("采集")
                        }
                    }
                }
            }
        }

        HorizontalDivider()

        if (state.error != null && state.results.isNotEmpty()) {
            Surface(
                color = MaterialTheme.colorScheme.error.copy(alpha = 0.14f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = state.error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }

        if (!state.aiFindStatusText.isNullOrBlank()) {
            DuoCard(
                containerColor = DuoPalette.BlueLight,
                borderColor = DuoPalette.Blue,
                lipColor = DuoPalette.BlueDark,
                lipDepth = 2.dp,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.5.dp, color = DuoPalette.Blue)
                    Text(
                        text = state.aiFindStatusText,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = DuoPalette.BlueDark,
                    )
                }
            }
        }

        if (!state.aiFindRecommendation.isNullOrBlank() && state.results.isNotEmpty()) {
            DuoCard(
                containerColor = DuoPalette.GreenLight.copy(alpha = 0.7f),
                borderColor = DuoPalette.Green,
                lipColor = DuoPalette.GreenDark,
                lipDepth = 2.dp,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                contentPadding = PaddingValues(11.dp),
            ) {
                Text(
                    text = "✨ AI 选卷理由：${state.aiFindRecommendation}",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = DuoPalette.GreenText,
                )
            }
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when {
                state.isLoading || state.aiFindRunning -> {
                    CircularProgressIndicator(modifier = Modifier.align(Alignment.Center), color = DuoPalette.Blue)
                }
                state.error != null && state.results.isEmpty() -> {
                    Column(
                        modifier = Modifier.align(Alignment.Center).padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = state.error,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        DuoButton(
                            onClick = onAiSmartDiscover,
                            style = DuoButtonStyle.BLUE,
                            lipDepth = 4.dp,
                        ) {
                            Icon(Icons.Outlined.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("✨ 让 DeepSeek AI 自动拆词找卷", fontSize = 14.5.sp, fontWeight = FontWeight.ExtraBold)
                        }
                    }
                }
                state.results.isEmpty() -> {
                    Column(
                        modifier = Modifier.align(Alignment.Center).padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text("输入关键词或展开筛选条件检索试卷", style = MaterialTheme.typography.bodyLarge)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "支持直接获取原卷 PDF（0 AI 消耗）或结构化采集题目（纯文字题免 AI，公式/图题自动视觉转 LaTeX）",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                else -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(state.results, key = { it.id }) { item ->
                            DiscoverPaperCard(
                                item = item,
                                selected = item.id in state.selectedIds,
                                aiRecommended = item.id in state.aiRecommendedIds,
                                onToggleSelect = { onToggleSelectPaper(item.id) },
                                onFetchPdf = { onFetchPdf(item) },
                                onCrawl = { onCrawlPaper(item) },
                            )
                        }
                        item {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                OutlinedButton(
                                    onClick = { onSearch((state.page - 1).coerceAtLeast(1)) },
                                    enabled = state.page > 1 && !state.isLoading,
                                ) {
                                    Text("上一页")
                                }
                                Text("第 ${state.page} 页 (${state.results.size} 份)", style = MaterialTheme.typography.bodySmall)
                                OutlinedButton(
                                    onClick = { onSearch(state.page + 1) },
                                    enabled = state.results.size >= 20 && !state.isLoading,
                                ) {
                                    Text("下一页")
                                }
                            }
                        }
                    }
                }
            }
        }

        if (state.selectedIds.isNotEmpty()) {
            Surface(
                tonalElevation = 4.dp,
                shadowElevation = 6.dp,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "已选 ${state.selectedIds.size} 份",
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.weight(1f),
                    )
                    FilledTonalButton(onClick = onBatchFetchPdf) {
                        Icon(Icons.Outlined.PictureAsPdf, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("批量原卷 PDF")
                    }
                    Button(onClick = onBatchCrawl) {
                        Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("批量采集")
                    }
                }
            }
        }
    }

    if (state.dryRunText != null) {
        AlertDialog(
            onDismissRequest = onDismissDryRun,
            title = { Text("请求预演（Dry Run）") },
            text = { Text(state.dryRunText, style = MaterialTheme.typography.bodyMedium) },
            confirmButton = {
                TextButton(onClick = onDismissDryRun) { Text("知道了") }
            },
        )
    }
}

@Composable
private fun FilterRowGroup(
    label: String,
    options: List<String>,
    selected: String,
    onSelect: (String) -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            "$label:",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(end = 2.dp),
        )
        for (opt in options) {
            FilterChip(
                selected = selected == opt,
                onClick = { onSelect(opt) },
                label = { Text(opt, style = MaterialTheme.typography.labelMedium) },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DiscoverPaperCard(
    item: PaperListItem,
    selected: Boolean,
    aiRecommended: Boolean = false,
    onToggleSelect: () -> Unit,
    onFetchPdf: () -> Unit,
    onCrawl: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (aiRecommended) DuoPalette.BlueLight.copy(alpha = 0.45f) else MaterialTheme.colorScheme.surface,
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Checkbox(
                    checked = selected,
                    onCheckedChange = { onToggleSelect() },
                )
                Column(modifier = Modifier.weight(1f).padding(top = 4.dp)) {
                    Text(
                        text = item.storeName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(4.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (aiRecommended) {
                            Surface(
                                shape = androidx.compose.foundation.shape.RoundedCornerShape(6.dp),
                                color = DuoPalette.Blue,
                            ) {
                                Text(
                                    "✨ AI 精选",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = DuoPalette.White,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                )
                            }
                        }
                        MetaBadge("ID ${item.id}")
                        if (item.storeSubject.isNotBlank()) MetaBadge(item.storeSubject)
                        if (item.storeGrade.isNotBlank()) MetaBadge(item.storeGrade)
                        if (item.district.isNotBlank()) MetaBadge(item.district)
                        if (item.haveAnswer.isNotBlank()) MetaBadge(item.haveAnswer)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilledTonalButton(
                    onClick = onFetchPdf,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Icon(Icons.Outlined.PictureAsPdf, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("原卷 PDF")
                }
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = onCrawl,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                ) {
                    Icon(Icons.Outlined.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("采集题目")
                }
            }
        }
    }
}

@Composable
private fun MetaBadge(text: String) {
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

package com.jingshibang.crawler.ui.screens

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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.jingshibang.crawler.model.ExtractedOption
import com.jingshibang.crawler.model.ReviewQuestionItem
import com.jingshibang.crawler.ui.components.LocalImageThumbnail
import com.jingshibang.crawler.ui.components.ZoomableImageDialog
import java.util.Locale

@Composable
fun ReviewScreen(
    items: List<ReviewQuestionItem>,
    onConfirm: (Long) -> Unit,
    onSaveAndConfirm: (Long, String, List<ExtractedOption>) -> Unit,
) {
    var zoomedImage by remember { mutableStateOf<Pair<String, String>?>(null) }

    if (items.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
                Text("暂无待复核题目", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(6.dp))
                Text(
                    "低置信度或二次验证存疑的题目会进入这里，方便对照原题裁切图进行人工核验",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(items, key = { it.questionId }) { item ->
            ReviewItemCard(
                item = item,
                onConfirm = { onConfirm(item.questionId) },
                onSaveAndConfirm = { stem, opts -> onSaveAndConfirm(item.questionId, stem, opts) },
                onZoomImage = { path, title -> zoomedImage = path to title },
            )
        }
    }

    val z = zoomedImage
    if (z != null) {
        ZoomableImageDialog(filePath = z.first, title = z.second, onDismiss = { zoomedImage = null })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReviewItemCard(
    item: ReviewQuestionItem,
    onConfirm: () -> Unit,
    onSaveAndConfirm: (String, List<ExtractedOption>) -> Unit,
    onZoomImage: (String, String) -> Unit,
) {
    var editing by remember(item.questionId) { mutableStateOf(false) }
    var stemDraft by remember(item.questionId, item.stemMarkdown) { mutableStateOf(item.stemMarkdown) }
    val optionDrafts = remember(item.questionId, item.options) {
        mutableStateListOf(*item.options.toTypedArray())
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "题目 #${item.questionId} · ${item.questionType.zhTitle}",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    ReviewBadge("置信度 ${String.format(Locale.US, "%.0f%%", item.visionConfidence * 100.0)}")
                    ReviewBadge(item.extractionMethod ?: "vision")
                    ReviewBadge(item.reviewStatus)
                }
            }

            if (!item.questionCropPath.isNullOrBlank()) {
                Spacer(Modifier.height(8.dp))
                Text("原题裁切图（点击放大对照）：", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(4.dp))
                LocalImageThumbnail(
                    filePath = item.questionCropPath,
                    contentDescription = "原题裁切图",
                    modifier = Modifier.fillMaxWidth().height(160.dp),
                    onClick = { onZoomImage(item.questionCropPath, "题目 #${item.questionId} 原图") },
                )
            }

            if (!item.formulaCropPath.isNullOrBlank()) {
                Spacer(Modifier.height(8.dp))
                Text("局部公式复核：", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
                LocalImageThumbnail(
                    filePath = item.formulaCropPath,
                    contentDescription = "公式局部图",
                    modifier = Modifier.fillMaxWidth().height(90.dp),
                    onClick = { onZoomImage(item.formulaCropPath, "题目 #${item.questionId} 公式局部") },
                )
                item.formulaMarkdown?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
                }
            }

            Spacer(Modifier.height(8.dp))
            if (!editing) {
                Text(item.stemMarkdown, style = MaterialTheme.typography.bodyMedium)
                for (opt in item.options) {
                    Text(
                        "${opt.label}. ${opt.markdown}",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(start = 8.dp, top = 4.dp),
                    )
                }
            } else {
                OutlinedTextField(
                    value = stemDraft,
                    onValueChange = { stemDraft = it },
                    label = { Text("题干 Markdown / LaTeX") },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 3,
                )
                optionDrafts.forEachIndexed { idx, opt ->
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = opt.markdown,
                        onValueChange = { optionDrafts[idx] = opt.copy(markdown = it) },
                        label = { Text("选项 ${opt.label}") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                if (!editing) {
                    OutlinedButton(onClick = { editing = true }) {
                        Icon(Icons.Outlined.Edit, contentDescription = null)
                        Spacer(Modifier.width(4.dp))
                        Text("修正文本")
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = onConfirm) {
                        Icon(Icons.Outlined.Check, contentDescription = null)
                        Spacer(Modifier.width(4.dp))
                        Text("确认忠实转录")
                    }
                } else {
                    TextButton(onClick = { editing = false }) { Text("取消") }
                    Spacer(Modifier.width(8.dp))
                    FilledTonalButton(onClick = {
                        editing = false
                        onSaveAndConfirm(stemDraft, optionDrafts.toList())
                    }) {
                        Text("保存并确认")
                    }
                }
            }
        }
    }
}

@Composable
private fun ReviewBadge(text: String) {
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

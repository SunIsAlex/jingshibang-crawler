package com.jingshibang.crawler.ui.screens

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.jingshibang.crawler.config.CrawlerConfig
import com.jingshibang.crawler.config.PdfTextMode
import com.jingshibang.crawler.config.ThinkingParamMode
import com.jingshibang.crawler.ui.AuthUiState
import com.jingshibang.crawler.ui.StorageSummary
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    authUi: AuthUiState,
    config: CrawlerConfig,
    storage: StorageSummary,
    onStartQrLogin: (Boolean) -> Unit,
    onCancelQrPolling: () -> Unit,
    onSaveQrToGallery: () -> Unit,
    onShareQrImage: () -> Unit,
    onImportToken: (String) -> Unit,
    onImportAuthJson: (String) -> Unit,
    onLogout: () -> Unit,
    onUpdateConfig: ((CrawlerConfig) -> CrawlerConfig) -> Unit,
    onTestDeepSeek: () -> Unit,
    onTestVision: () -> Unit,
    onExportDb: () -> Unit,
    onClearCaches: () -> Unit,
) {
    var showImportDialog by remember { mutableStateOf(false) }
    var showApiKey by remember { mutableStateOf(false) }
    var showDeepSeekKey by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 1. WeChat QR Auth Card
        item {
            SettingsCard("菁师帮账号登录（无需浏览器 / Termux）") {
                val st = authUi.status
                val statusSummary = when {
                    st.valid -> {
                        val expStr = st.tokenExpiresAtMs?.let {
                            SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(Date(it))
                        } ?: "未知"
                        val nick = st.nickname?.let { "（$it）" }.orEmpty()
                        "状态：已登录$nick · 有效期至 $expStr"
                    }
                    st.exists && st.expired -> "状态：登录凭证已过期，请重新扫码"
                    else -> "状态：未登录"
                }
                Text(
                    statusSummary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (st.valid) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.secondary,
                    fontWeight = FontWeight.Medium,
                )

                Spacer(Modifier.height(10.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = { onStartQrLogin(authUi.qrPngBytes != null) },
                        enabled = !authUi.qrLoading,
                    ) {
                        Icon(Icons.Outlined.QrCode2, contentDescription = null)
                        Spacer(Modifier.width(4.dp))
                        Text(if (authUi.qrPngBytes == null) "获取微信扫码二维码" else "刷新二维码")
                    }
                    OutlinedButton(onClick = { showImportDialog = true }) {
                        Text("导入 Token / JSON")
                    }
                    if (st.exists) {
                        TextButton(onClick = onLogout) {
                            Text("退出登录", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }

                if (authUi.qrLoading) {
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("正在获取二维码...", style = MaterialTheme.typography.bodySmall)
                    }
                }

                val qrBytes = authUi.qrPngBytes
                if (qrBytes != null) {
                    val bmp = remember(qrBytes) { BitmapFactory.decodeByteArray(qrBytes, 0, qrBytes.size) }
                    Spacer(Modifier.height(12.dp))
                    if (bmp != null) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = "微信扫码登录二维码",
                                modifier = Modifier
                                    .size(210.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color.White)
                                    .padding(8.dp),
                            )
                            Spacer(Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilledTonalButton(onClick = onSaveQrToGallery) {
                                    Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("存相册后微信扫")
                                }
                                OutlinedButton(onClick = onShareQrImage) {
                                    Icon(Icons.Outlined.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("分享")
                                }
                                if (authUi.qrPolling) {
                                    TextButton(onClick = onCancelQrPolling) { Text("暂停轮询") }
                                }
                            }
                        }
                    }
                }

                if (authUi.qrStatusText.isNotBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        authUi.qrStatusText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // 1.5 Official DeepSeek Text AI Engine (Default: deepseek-flash)
        item {
            SettingsCard("AI 靶向与错题诊断引擎（默认官方 DeepSeek）") {
                OutlinedTextField(
                    value = config.aiApiUrl,
                    onValueChange = { v -> onUpdateConfig { it.copy(aiApiUrl = v) } },
                    label = { Text("DEEPSEEK_API_URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = config.aiApiKey,
                    onValueChange = { v -> onUpdateConfig { it.copy(aiApiKey = v) } },
                    label = { Text("DEEPSEEK_API_KEY") },
                    singleLine = true,
                    visualTransformation = if (showDeepSeekKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showDeepSeekKey = !showDeepSeekKey }) {
                            Icon(
                                if (showDeepSeekKey) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                contentDescription = "显示/隐藏 Key",
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = config.aiModel,
                    onValueChange = { v -> onUpdateConfig { it.copy(aiModel = v) } },
                    label = { Text("DEEPSEEK_MODEL（默认 deepseek-flash）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(6.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (preset in listOf("deepseek-flash", "deepseek-chat", "deepseek-reasoner")) {
                        FilterChip(
                            selected = config.aiModel == preset,
                            onClick = { onUpdateConfig { it.copy(aiModel = preset, aiApiUrl = "https://api.deepseek.com/v1") } },
                            label = { Text(preset) },
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                FilledTonalButton(
                    onClick = onTestDeepSeek,
                    enabled = !authUi.deepSeekProbeLoading,
                ) {
                    Text(if (authUi.deepSeekProbeLoading) "测试中..." else "测试 DeepSeek 连接")
                }
                if (authUi.deepSeekProbeText.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        authUi.deepSeekProbeText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // 2. Vision API Configuration (Defaults to DeepSeek multimodal deepseek-flash)
        item {
            SettingsCard("视觉大模型配置（默认 DeepSeek 多模态）") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "复用上方 DeepSeek 接口与 Key（推荐）",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            "仅需填一次 DeepSeek Key，同时用于 PDF 切题、公式核验与手写拍照批改",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(
                        checked = config.visionUseDeepSeek,
                        onCheckedChange = { useDs ->
                            onUpdateConfig {
                                it.copy(
                                    visionUseDeepSeek = useDs,
                                    visionModel = if (useDs && !it.visionModel.contains("deepseek", ignoreCase = true)) {
                                        "deepseek-flash"
                                    } else {
                                        it.visionModel
                                    },
                                )
                            }
                        },
                    )
                }

                Spacer(Modifier.height(8.dp))
                if (config.visionUseDeepSeek) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "当前视觉接口：${config.effectiveVisionApiUrl} · Key：${if (config.effectiveVisionApiKey.isNotBlank()) "已复用 DeepSeek Key" else "未填写（请在上方填入 DEEPSEEK_API_KEY）"}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(10.dp),
                        )
                    }
                } else {
                    OutlinedTextField(
                        value = config.apiUrl,
                        onValueChange = { v -> onUpdateConfig { it.copy(apiUrl = v) } },
                        label = { Text("VISION_API_URL（OpenAI 兼容接口）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = config.apiKey,
                        onValueChange = { v -> onUpdateConfig { it.copy(apiKey = v) } },
                        label = { Text("VISION_API_KEY") },
                        singleLine = true,
                        visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { showApiKey = !showApiKey }) {
                                Icon(
                                    if (showApiKey) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                    contentDescription = "显示/隐藏 Key",
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = config.visionModel,
                    onValueChange = { v -> onUpdateConfig { it.copy(visionModel = v) } },
                    label = { Text("VISION_MODEL（默认 deepseek-flash）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(6.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = config.visionModel == "deepseek-flash",
                        onClick = {
                            onUpdateConfig {
                                it.copy(
                                    visionModel = "deepseek-flash",
                                    visionUseDeepSeek = true,
                                )
                            }
                        },
                        label = { Text("deepseek-flash (推荐)") },
                    )
                    FilterChip(
                        selected = config.visionModel == "Qwen/Qwen3-VL-32B-Instruct",
                        onClick = {
                            onUpdateConfig {
                                it.copy(
                                    visionModel = "Qwen/Qwen3-VL-32B-Instruct",
                                    visionUseDeepSeek = false,
                                )
                            }
                        },
                        label = { Text("Qwen3-VL-32B") },
                    )
                }
                if (config.visionModel.equals("deepseek-chat", ignoreCase = true) ||
                    config.visionModel.equals("deepseek-reasoner", ignoreCase = true)
                ) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "提示：DeepSeek 官方接口中仅 deepseek-flash 原生支持图片多模态输入，deepseek-chat/reasoner 为纯文本模型。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("禁用思考过程 (VISION_DISABLE_THINKING)", style = MaterialTheme.typography.bodySmall)
                    Switch(
                        checked = config.visionDisableThinking,
                        onCheckedChange = { v -> onUpdateConfig { it.copy(visionDisableThinking = v) } },
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text("Thinking 参数模式", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (mode in ThinkingParamMode.entries) {
                        FilterChip(
                            selected = config.visionThinkingParamMode == mode,
                            onClick = { onUpdateConfig { it.copy(visionThinkingParamMode = mode) } },
                            label = { Text(mode.wire) },
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(
                        onClick = onTestVision,
                        enabled = !authUi.visionProbeLoading,
                    ) {
                        Text(if (authUi.visionProbeLoading) "测试中..." else "测试视觉 API 连接")
                    }
                }
                if (authUi.visionProbeText.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        authUi.visionProbeText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // 3. Crawler & PDF Settings
        item {
            SettingsCard("PDF 解析与采集安全参数") {
                Text("PDF 文字层策略 (PDF_TEXT_MODE)", style = MaterialTheme.typography.labelMedium)
                Spacer(Modifier.height(4.dp))
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (mode in PdfTextMode.entries) {
                        FilterChip(
                            selected = config.pdfTextMode == mode,
                            onClick = { onUpdateConfig { it.copy(pdfTextMode = mode) } },
                            label = { Text("${mode.wire} · ${mode.label}") },
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))
                Text(
                    "PDF 本地渲染倍率：${String.format(Locale.US, "%.1fx", config.pdfRenderScale)} (~${(72 * config.pdfRenderScale).roundToInt()} DPI)",
                    style = MaterialTheme.typography.bodySmall,
                )
                Slider(
                    value = config.pdfRenderScale,
                    onValueChange = { v ->
                        val snapped = (v * 2f).roundToInt() / 2f
                        onUpdateConfig { it.copy(pdfRenderScale = snapped) }
                    },
                    valueRange = 1.5f..3.5f,
                    steps = 3,
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = config.maxVisionRequestsPerRun.toString(),
                        onValueChange = { v ->
                            v.toIntOrNull()?.let { n -> onUpdateConfig { it.copy(maxVisionRequestsPerRun = n) } }
                        },
                        label = { Text("单次 AI 请求上限") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = config.maxVisionImagesPerRun.toString(),
                        onValueChange = { v ->
                            v.toIntOrNull()?.let { n -> onUpdateConfig { it.copy(maxVisionImagesPerRun = n) } }
                        },
                        label = { Text("单次 AI 图片上限") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f),
                    )
                }

                Spacer(Modifier.height(10.dp))
                Surface(
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        "安全守则已锁定：MAX_DOWNLOADS_PER_DAY = 0，请求白名单仅允许预览接口，永不触发付费/扣额资料下载，遇到 401/403/429 立即停止并保存断点。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.padding(10.dp),
                    )
                }
            }
        }

        // 4. Storage & Export
        item {
            SettingsCard("本地存储与数据库维护") {
                val mb = String.format(Locale.US, "%.2f MB", storage.totalBytes / (1024.0 * 1024.0))
                Text(
                    "已缓存 PDF：${storage.pdfCount} 份 · 本地占用：$mb",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = onExportDb) {
                        Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("导出 SQLite 数据库")
                    }
                    OutlinedButton(onClick = onClearCaches) {
                        Text("清理缓存")
                    }
                }
            }
        }
    }

    if (showImportDialog) {
        ImportAuthDialog(
            onDismiss = { showImportDialog = false },
            onImportToken = { token ->
                showImportDialog = false
                onImportToken(token)
            },
            onImportJson = { json ->
                showImportDialog = false
                onImportAuthJson(json)
            },
        )
    }
}

@Composable
private fun SettingsCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            content()
        }
    }
}

@Composable
private fun ImportAuthDialog(
    onDismiss: () -> Unit,
    onImportToken: (String) -> Unit,
    onImportJson: (String) -> Unit,
) {
    var input by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("导入登录凭证") },
        text = {
            Column {
                Text(
                    "可粘贴 JWT Token，或粘贴桌面端 .local/auth-state.json 完整内容：",
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 4,
                    maxLines = 8,
                    label = { Text("Token 或 JSON") },
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val trimmed = input.trim()
                    if (trimmed.startsWith("{")) onImportJson(trimmed) else onImportToken(trimmed)
                },
                enabled = input.isNotBlank(),
            ) {
                Text("导入")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

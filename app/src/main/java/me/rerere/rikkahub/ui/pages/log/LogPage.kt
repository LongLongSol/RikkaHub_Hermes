package me.rerere.rikkahub.ui.pages.log

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Process
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.common.android.LogEntry
import me.rerere.common.android.Logging
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Copy01
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.File02
import me.rerere.hugeicons.stroke.Refresh01
import me.rerere.hugeicons.stroke.Share04
import me.rerere.rikkahub.BuildConfig
import me.rerere.rikkahub.R
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.JsonTree
import me.rerere.rikkahub.ui.components.ui.switchItem
import me.rerere.rikkahub.ui.hooks.rememberSharedPreferenceBoolean
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.ui.theme.JetbrainsMono
import me.rerere.rikkahub.utils.CrashHandler
import me.rerere.rikkahub.utils.JsonInstantPretty
import me.rerere.rikkahub.utils.plus
import java.io.File
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private const val PREF_KEY_LOGGING_ENABLED = "log_page_request_logging_enabled"
private const val MAX_LOGCAT_LINES = 600
private const val MAX_EXPORT_REQUEST_BODY_CHARS = 8_000

private enum class LogLevel(val code: String) {
    ERROR("ERROR"),
    WARN("WARN"),
    INFO("INFO"),
}

private data class DisplayLogItem(
    val key: String,
    val timestamp: Long,
    val timestampText: String,
    val level: LogLevel,
    val source: String,
    val summary: String,
    val detailBody: String? = null,
    val requestLog: LogEntry.RequestLog? = null,
    val repeatCount: Int = 1,
)

private val LOGCAT_THREADTIME_REGEX =
    Regex("""^(\d{2}-\d{2}\s+\d{2}:\d{2}:\d{2}\.\d{3})\s+\d+\s+\d+\s+([VDIWEFA])\s+([^:]+?)\s*:\s?(.*)$""")

// 崩溃定位无用的系统框架 / UI 交互 / 渲染 / 遥测 INFO 日志标签（WARN/ERROR 仍保留）
private val NOISY_INFO_LOGCAT_TAGS = setOf(
    // UI 交互、输入法、窗口焦点
    "ViewRootImpl",
    "InputMethodManager",
    "InsetsController",
    "InsetsSourceConsumer",
    "ImeTracker",
    "ImeFocusController",
    "WindowOnBackDispatcher",
    "WindowManager",
    "InputTransport",
    "GestureDetector",
    "AutofillManager",
    "AssistStructure",
    "DecorView",
    "Dialog",
    "Toast",
    "RecyclerView",
    // 渲染与帧调度
    "Choreographer",
    "OpenGLRenderer",
    "HWUI",
    "BLASTBufferQueue",
    "SurfaceComposerClient",
    "BufferQueueProducer",
    "SurfaceView",
    "libEGL",
    "Adreno",
    "AdrenoGLES",
    "AdrenoGLES-0",
    "Mali",
    "Gralloc",
    "Gralloc4",
    "GraphicBuffer",
    "Vulkan",
    "Skia",
    "RenderThread",
    "FrameTracker",
    "Timeline",
    "VRI",
    // 运行时例行输出、Binder、统计与初始化噪声
    "art",
    "zygote",
    "zygote64",
    "ProfileInstaller",
    "CompatChangeReporter",
    "CompatibilityChangeReporter",
    "TrafficStats",
    "ConnectivityManager",
    "NetworkSecurityConfig",
    "ResourceType",
    "ResourcesManager",
    "AssetManager",
    "LoadedApk",
    "ActivityThread",
    "ApplicationLoaders",
    "nativeloader",
    "libc",
    "Binder",
    "Parcel",
    "AudioManager",
    "FA",
    "FA-SVC",
    "FirebaseAnalytics",
    "FirebaseSessions",
    "FirebaseCrashlytics",
    "TransportRuntime",
    "DynamiteModule",
    "GooglePlayServicesUtil",
    "GmsClient",
    "WM-WorkerWrapper",
    "WM-PackageManagerHelper",
    "Koin",
    // 应用内常规 UI 交互状态提示
    "ImagePickButton",
    "CustomTtsState",
)

private val NOISY_INFO_LOGCAT_TAG_PREFIXES = listOf(
    "VRI[",
    "ViewRootImpl",
    "Adreno",
    "BLASTBuffer",
    "Gralloc",
    "Koin",
    "WM-",
)

// 常规轮询 / 心跳 / 健康检查接口（仅在 2xx 成功且无错时过滤，失败请求一律保留）
private val NOISY_HTTP_POLLING_PATHS = listOf(
    "/health",
    "/healthz",
    "/ready",
    "/readyz",
    "/live",
    "/livez",
    "/ping",
    "/heartbeat",
    "/status",
    "/processes",
    "/metrics",
    "/api/events",
)

// 成功加载的静态图片/字体/样式资源（失败请求一律保留）
private val NOISY_STATIC_ASSET_EXTENSIONS = listOf(
    ".png",
    ".jpg",
    ".jpeg",
    ".webp",
    ".gif",
    ".svg",
    ".ico",
    ".woff",
    ".woff2",
    ".ttf",
    ".css",
)

// 导出 HTTP 请求日志时剔除低信号传输头
private val NOISY_HTTP_HEADERS = setOf(
    "accept-encoding",
    "accept-language",
    "user-agent",
    "connection",
    "keep-alive",
    "cache-control",
    "pragma",
    "vary",
    "etag",
    "date",
    "age",
    "server",
    "via",
    "alt-svc",
    "strict-transport-security",
    "x-content-type-options",
    "x-frame-options",
    "x-xss-protection",
    "cf-cache-status",
    "cf-ray",
    "nel",
    "report-to",
    "transfer-encoding",
    "content-encoding",
    "sec-ch-ua",
    "sec-ch-ua-mobile",
    "sec-ch-ua-platform",
    "sec-fetch-dest",
    "sec-fetch-mode",
    "sec-fetch-site",
)

private val SENSITIVE_HTTP_HEADERS = setOf(
    "authorization",
    "cookie",
    "set-cookie",
    "proxy-authorization",
    "x-api-key",
    "api-key",
)

@Composable
fun LogPage() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    val initialLoggingEnabled = remember { Logging.isRequestLoggingEnabled() }
    var requestLoggingEnabled by rememberSharedPreferenceBoolean(
        keyForBoolean = PREF_KEY_LOGGING_ENABLED,
        defaultValue = initialLoggingEnabled,
    )
    LaunchedEffect(requestLoggingEnabled) {
        Logging.setRequestLoggingEnabled(requestLoggingEnabled)
    }

    var logs by remember { mutableStateOf<List<DisplayLogItem>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var isExporting by remember { mutableStateOf(false) }

    suspend fun reloadLogs() {
        isLoading = true
        logs = withContext(Dispatchers.IO) {
            collectFilteredLogs(context)
        }
        isLoading = false
    }

    LaunchedEffect(Unit) {
        reloadLogs()
    }

    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(R.string.log_page_title)) },
                navigationIcon = { BackButton() },
                actions = {
                    IconButton(
                        enabled = !isLoading && !isExporting,
                        onClick = { scope.launch { reloadLogs() } },
                    ) {
                        Icon(
                            imageVector = HugeIcons.Refresh01,
                            contentDescription = stringResource(R.string.log_page_refresh),
                        )
                    }
                    IconButton(
                        enabled = logs.isNotEmpty() && !isExporting,
                        onClick = {
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    Logging.clear()
                                    runCatching {
                                        ProcessBuilder("logcat", "-c")
                                            .redirectErrorStream(true)
                                            .start()
                                            .waitFor()
                                    }
                                }
                                logs = emptyList()
                            }
                        },
                    ) {
                        Icon(
                            imageVector = HugeIcons.Delete01,
                            contentDescription = stringResource(R.string.log_page_clear),
                        )
                    }
                },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = CustomColors.topBarColors.containerColor,
    ) { contentPadding ->
        UnifiedLogList(
            logs = logs,
            isLoading = isLoading,
            isExporting = isExporting,
            requestLoggingEnabled = requestLoggingEnabled,
            onRequestLoggingChange = { enabled ->
                requestLoggingEnabled = enabled
                Logging.setRequestLoggingEnabled(enabled)
            },
            onExportClick = {
                if (logs.isEmpty() || isExporting) return@UnifiedLogList
                scope.launch {
                    isExporting = true
                    runCatching {
                        val exportFile = withContext(Dispatchers.IO) {
                            writeExportLogFile(
                                context = context,
                                logs = logs,
                                requestLoggingEnabled = requestLoggingEnabled,
                            )
                        }
                        shareExportedLogFile(context, exportFile)
                    }.onFailure { error ->
                        Toast.makeText(
                            context,
                            context.getString(R.string.log_page_export_failed, error.message.orEmpty()),
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                    isExporting = false
                }
            },
            contentPadding = contentPadding,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
private fun UnifiedLogList(
    logs: List<DisplayLogItem>,
    isLoading: Boolean,
    isExporting: Boolean,
    requestLoggingEnabled: Boolean,
    onRequestLoggingChange: (Boolean) -> Unit,
    onExportClick: () -> Unit,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    var selectedRequestLog by remember { mutableStateOf<LogEntry.RequestLog?>(null) }
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )
    val scope = rememberCoroutineScope()

    LazyColumn(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = contentPadding + PaddingValues(horizontal = 16.dp, vertical = 12.dp),
    ) {
        item(key = "logging_controls") {
            LoggingControlsSection(
                enabled = requestLoggingEnabled,
                onEnabledChange = onRequestLoggingChange,
                logCount = logs.size,
                isExporting = isExporting,
                onExportClick = onExportClick,
            )
        }

        if (logs.isEmpty() && !isLoading) {
            item(key = "empty_logs") {
                EmptyLogStateCard()
            }
        } else {
            items(
                items = logs,
                key = { it.key },
                contentType = { if (it.requestLog != null) "request" else "text" },
            ) { item ->
                val requestLog = item.requestLog
                if (requestLog != null) {
                    RequestLogCard(
                        item = item,
                        log = requestLog,
                        onClick = {
                            selectedRequestLog = requestLog
                            scope.launch { sheetState.show() }
                        },
                    )
                } else {
                    DiagnosticLogCard(item = item)
                }
            }
        }
    }

    selectedRequestLog?.let { log ->
        ModalBottomSheet(
            onDismissRequest = { selectedRequestLog = null },
            sheetState = sheetState,
        ) {
            RequestLogDetail(log)
        }
    }
}

@Composable
private fun LoggingControlsSection(
    enabled: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    logCount: Int,
    isExporting: Boolean,
    onExportClick: () -> Unit,
) {
    val hasLogs = logCount > 0
    CardGroup {
        switchItem(
            checked = enabled,
            onCheckedChange = onEnabledChange,
            leadingContent = {
                CardGroupIcon(
                    icon = HugeIcons.File02,
                    containerColor = if (enabled) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHighest
                    },
                    contentColor = if (enabled) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            },
            headlineContent = {
                Text(stringResource(R.string.log_page_record_logs))
            },
            supportingContent = {
                if (enabled) {
                    Text(stringResource(R.string.log_page_record_logs_enabled_desc))
                } else {
                    Text(
                        text = stringResource(R.string.log_page_record_logs_disabled_desc),
                        color = MaterialTheme.colorScheme.error,
                        fontWeight = FontWeight.Medium,
                    )
                }
            },
        )
        formItem {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (hasLogs) {
                        stringResource(R.string.log_page_entries_count, logCount)
                    } else {
                        stringResource(R.string.log_page_export_empty_hint)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                Spacer(modifier = Modifier.width(12.dp))
                Button(
                    onClick = onExportClick,
                    enabled = hasLogs && !isExporting,
                ) {
                    if (isExporting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Icon(
                            imageVector = HugeIcons.Share04,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.log_page_export_all))
                }
            }
        }
    }
}

@Composable
private fun EmptyLogStateCard() {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = CustomColors.listItemColors.containerColor,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = stringResource(R.string.log_page_empty_title),
                style = MaterialTheme.typography.titleSmallEmphasized,
            )
            Text(
                text = stringResource(R.string.log_page_empty_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun RequestLogCard(
    item: DisplayLogItem,
    log: LogEntry.RequestLog,
    onClick: () -> Unit,
) {
    val dateFormat = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        colors = CustomColors.cardColorsOnSurfaceContainer,
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LevelBadge(item.level)
                    Text(
                        text = log.method,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    if (item.repeatCount > 1) {
                        Text(
                            text = "×${item.repeatCount}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Text(
                    text = dateFormat.format(Date(log.timestamp)),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Text(
                text = log.url,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = JetbrainsMono,
                maxLines = 2,
            )

            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                log.responseCode?.let { code ->
                    Text(
                        text = "Status: $code",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (code in 200..299) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.error
                        },
                    )
                }
                log.durationMs?.let { duration ->
                    Text(
                        text = "${duration}ms",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            log.error?.let { error ->
                Text(
                    text = "Error: $error",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun DiagnosticLogCard(item: DisplayLogItem) {
    val dateFormat = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CustomColors.cardColorsOnSurfaceContainer,
    ) {
        SelectionContainer {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f),
                    ) {
                        LevelBadge(item.level)
                        Text(
                            text = item.source,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                        )
                        if (item.repeatCount > 1) {
                            Text(
                                text = "×${item.repeatCount}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Text(
                        text = dateFormat.format(Date(item.timestamp)),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = item.summary,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = JetbrainsMono,
                )
            }
        }
    }
}

@Composable
private fun LevelBadge(level: LogLevel) {
    val containerColor = when (level) {
        LogLevel.ERROR -> MaterialTheme.colorScheme.errorContainer
        LogLevel.WARN -> MaterialTheme.colorScheme.tertiaryContainer
        LogLevel.INFO -> MaterialTheme.colorScheme.secondaryContainer
    }
    val contentColor = when (level) {
        LogLevel.ERROR -> MaterialTheme.colorScheme.onErrorContainer
        LogLevel.WARN -> MaterialTheme.colorScheme.onTertiaryContainer
        LogLevel.INFO -> MaterialTheme.colorScheme.onSecondaryContainer
    }
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = containerColor,
        contentColor = contentColor,
    ) {
        Text(
            text = level.code,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun RequestLogDetail(log: LogEntry.RequestLog) {
    val dateFormat = remember { SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US) }
    val clipboard = LocalClipboard.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    SelectionContainer {
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text(
                    text = "Request Details",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
            }

            item {
                DetailSection("Time", dateFormat.format(Date(log.timestamp)))
            }

            item {
                DetailSection("URL", log.url)
            }

            item {
                DetailSection("Method", log.method)
            }

            log.responseCode?.let { code ->
                item {
                    DetailSection("Status Code", code.toString())
                }
            }

            log.durationMs?.let { duration ->
                item {
                    DetailSection("Duration", "${duration}ms")
                }
            }

            log.error?.let { error ->
                item {
                    DetailSection("Error", error)
                }
            }

            val filteredReqHeaders = filterDiagnosticHeaders(log.requestHeaders)
            if (filteredReqHeaders.isNotEmpty()) {
                item {
                    HorizontalDivider()
                    Text(
                        text = "Request Headers",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
                filteredReqHeaders.forEach { (key, value) ->
                    item {
                        HeaderItem(key, value)
                    }
                }
            }

            log.requestBody?.let { body ->
                item {
                    HorizontalDivider()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "Request Body",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                        IconButton(
                            onClick = {
                                scope.launch {
                                    try {
                                        clipboard.setClipEntry(
                                            ClipEntry(ClipData.newPlainText("Request Body", body))
                                        )
                                    } catch (_: RuntimeException) {
                                        // 内容过大时 Binder 会抛出 TransactionTooLargeException (被包装为 RuntimeException)
                                        Toast.makeText(
                                            context,
                                            "Copy failed: content too large for clipboard",
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                    }
                                }
                            },
                        ) {
                            Icon(
                                imageVector = HugeIcons.Copy01,
                                contentDescription = stringResource(R.string.copy),
                            )
                        }
                    }
                    val jsonElement = remember(body) {
                        runCatching { JsonInstantPretty.parseToJsonElement(body) }.getOrNull()
                    }
                    if (jsonElement != null) {
                        JsonTree(
                            json = jsonElement,
                            modifier = Modifier.padding(top = 4.dp),
                            initialExpandLevel = 2,
                        )
                    } else {
                        Text(
                            text = body,
                            fontFamily = JetbrainsMono,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
            }

            val filteredResHeaders = filterDiagnosticHeaders(log.responseHeaders)
            if (filteredResHeaders.isNotEmpty()) {
                item {
                    HorizontalDivider()
                    Text(
                        text = "Response Headers",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
                filteredResHeaders.forEach { (key, value) ->
                    item {
                        HeaderItem(key, value)
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailSection(label: String, value: String) {
    Column {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontFamily = JetbrainsMono,
        )
    }
}

@Composable
private fun HeaderItem(key: String, value: String) {
    Column(modifier = Modifier.padding(vertical = 2.dp)) {
        Text(
            text = key,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = JetbrainsMono,
        )
    }
}

private fun collectFilteredLogs(context: Context): List<DisplayLogItem> {
    val exportTimeFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    val collected = mutableListOf<DisplayLogItem>()

    // 1. 最近一次未捕获崩溃堆栈（如有）
    CrashHandler.getStackTrace(context)?.takeIf { it.isNotBlank() }?.let { stackTrace ->
        val now = System.currentTimeMillis()
        collected += DisplayLogItem(
            key = "crash_last",
            timestamp = now,
            timestampText = exportTimeFormat.format(Date(now)),
            level = LogLevel.ERROR,
            source = "CrashHandler",
            summary = stackTrace.trim(),
        )
    }

    // 2. 应用内 Logging 缓冲（文本日志 + 过滤后的 HTTP 请求日志）
    Logging.getRecentLogs().forEach { entry ->
        when (entry) {
            is LogEntry.TextLog -> {
                val message = entry.message.trim()
                if (message.isNotEmpty()) {
                    val level = inferTextLogLevel(message)
                    collected += DisplayLogItem(
                        key = "inapp_${entry.id}",
                        timestamp = entry.timestamp,
                        timestampText = exportTimeFormat.format(Date(entry.timestamp)),
                        level = level,
                        source = entry.tag,
                        summary = message,
                    )
                }
            }

            is LogEntry.RequestLog -> {
                if (shouldKeepRequestLog(entry)) {
                    val level = inferRequestLogLevel(entry)
                    collected += DisplayLogItem(
                        key = "req_${entry.id}",
                        timestamp = entry.timestamp,
                        timestampText = exportTimeFormat.format(Date(entry.timestamp)),
                        level = level,
                        source = entry.tag,
                        summary = formatRequestSummary(entry),
                        detailBody = formatRequestExportDetail(entry),
                        requestLog = entry,
                    )
                }
            }
        }
    }

    // 3. 当前进程 logcat（仅保留 I/W/E/F，过滤 UI 交互/渲染/框架噪声）
    collected += readFilteredProcessLogcat(exportTimeFormat)

    // 按时间倒序展示，并折叠连续重复条目
    val sorted = collected.sortedByDescending { it.timestamp }
    return collapseConsecutiveDuplicates(sorted)
}

private fun shouldKeepRequestLog(log: LogEntry.RequestLog): Boolean {
    // 失败、异常或非 2xx 响应一律保留，用于排查故障
    if (log.error != null || log.responseCode == null || log.responseCode !in 200..299) {
        return true
    }
    if (log.url.contains("models.dev/api.json", ignoreCase = true)) {
        return false
    }
    val path = runCatching { URI(log.url).path.orEmpty().lowercase(Locale.US) }
        .getOrElse { log.url.lowercase(Locale.US) }
    if (NOISY_HTTP_POLLING_PATHS.any { suffix -> path == suffix || path.endsWith(suffix) }) {
        return false
    }
    if (NOISY_STATIC_ASSET_EXTENSIONS.any { ext -> path.endsWith(ext) }) {
        return false
    }
    return true
}

private fun inferRequestLogLevel(log: LogEntry.RequestLog): LogLevel {
    val code = log.responseCode
    return when {
        log.error != null -> LogLevel.ERROR
        code == null -> LogLevel.WARN
        code >= 500 -> LogLevel.ERROR
        code >= 400 -> LogLevel.WARN
        else -> LogLevel.INFO
    }
}

private fun inferTextLogLevel(message: String): LogLevel {
    val lower = message.lowercase(Locale.US)
    return when {
        "exception" in lower || "error" in lower || "failed" in lower || "out of memory" in lower -> LogLevel.ERROR
        "warn" in lower || "timeout" in lower || "stopped" in lower -> LogLevel.WARN
        else -> LogLevel.INFO
    }
}

private fun formatRequestSummary(log: LogEntry.RequestLog): String = buildString {
    append(log.method).append(' ').append(log.url)
    log.responseCode?.let { append(" -> ").append(it) }
    log.durationMs?.let { append(" (").append(it).append("ms)") }
    log.error?.let { append(" | error=").append(it) }
}

private fun filterDiagnosticHeaders(headers: Map<String, String>): Map<String, String> {
    if (headers.isEmpty()) return emptyMap()
    val result = linkedMapOf<String, String>()
    headers.forEach { (key, value) ->
        val lower = key.lowercase(Locale.US)
        if (lower in NOISY_HTTP_HEADERS) return@forEach
        result[key] = if (lower in SENSITIVE_HTTP_HEADERS) "██" else value
    }
    return result
}

private fun formatRequestExportDetail(log: LogEntry.RequestLog): String? {
    val lines = mutableListOf<String>()
    val reqHeaders = filterDiagnosticHeaders(log.requestHeaders)
    if (reqHeaders.isNotEmpty()) {
        lines += "Request-Headers: " + reqHeaders.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }
    val resHeaders = filterDiagnosticHeaders(log.responseHeaders)
    if (resHeaders.isNotEmpty()) {
        lines += "Response-Headers: " + resHeaders.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }
    log.requestBody?.takeIf { it.isNotBlank() }?.let { body ->
        val trimmed = if (body.length > MAX_EXPORT_REQUEST_BODY_CHARS) {
            body.take(MAX_EXPORT_REQUEST_BODY_CHARS) + "... [truncated ${body.length - MAX_EXPORT_REQUEST_BODY_CHARS} chars]"
        } else {
            body
        }
        lines += "Request-Body: $trimmed"
    }
    return lines.takeIf { it.isNotEmpty() }?.joinToString("\n")
}

private fun readFilteredProcessLogcat(exportTimeFormat: SimpleDateFormat): List<DisplayLogItem> {
    val pid = Process.myPid().toString()
    val result = mutableListOf<DisplayLogItem>()
    val now = System.currentTimeMillis()
    val currentYear = Calendar.getInstance().get(Calendar.YEAR)
    val parseFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)

    var process: java.lang.Process? = null
    runCatching {
        process = ProcessBuilder(
            "logcat",
            "-d",
            "-t",
            MAX_LOGCAT_LINES.toString(),
            "-v",
            "threadtime",
            "--pid=$pid",
        )
            .redirectErrorStream(true)
            .start()
        process?.inputStream?.bufferedReader()?.use { reader ->
            var index = 0
            reader.forEachLine { rawLine ->
                val match = LOGCAT_THREADTIME_REGEX.matchEntire(rawLine) ?: return@forEachLine
                val levelChar = match.groupValues[2]
                // 丢弃 Verbose / Debug 级别噪声
                val level = when (levelChar) {
                    "E", "F", "A" -> LogLevel.ERROR
                    "W" -> LogLevel.WARN
                    "I" -> LogLevel.INFO
                    else -> return@forEachLine
                }
                val tag = match.groupValues[3].trim()
                val message = match.groupValues[4].trim()
                if (!shouldKeepLogcatEntry(level, tag, message)) return@forEachLine

                val monthDayTime = match.groupValues[1]
                val timestamp = parseLogcatTimestamp(parseFormat, currentYear, monthDayTime, now)
                result += DisplayLogItem(
                    key = "logcat_${index++}_${timestamp}_$tag",
                    timestamp = timestamp,
                    timestampText = exportTimeFormat.format(Date(timestamp)),
                    level = level,
                    source = tag,
                    summary = message,
                )
            }
        }
    }
    runCatching { process?.destroy() }
    return result
}

private fun shouldKeepLogcatEntry(level: LogLevel, tag: String, message: String): Boolean {
    if (message.isEmpty()) return false
    if (level == LogLevel.ERROR || level == LogLevel.WARN) return true
    if (tag in NOISY_INFO_LOGCAT_TAGS) return false
    if (NOISY_INFO_LOGCAT_TAG_PREFIXES.any { prefix -> tag.startsWith(prefix) }) return false
    if (message.startsWith("incrementLaunchCount:")) return false
    return true
}

private fun parseLogcatTimestamp(
    format: SimpleDateFormat,
    currentYear: Int,
    monthDayTime: String,
    now: Long,
): Long {
    val parsed = runCatching { format.parse("$currentYear-$monthDayTime")?.time }.getOrNull() ?: return now
    // 跨年回溯场景修正年份
    return if (parsed > now + 86_400_000L) {
        runCatching { format.parse("${currentYear - 1}-$monthDayTime")?.time }.getOrNull() ?: parsed
    } else {
        parsed
    }
}

private fun collapseConsecutiveDuplicates(items: List<DisplayLogItem>): List<DisplayLogItem> {
    if (items.size <= 1) return items
    val collapsed = mutableListOf<DisplayLogItem>()
    for (item in items) {
        val prev = collapsed.lastOrNull()
        if (
            prev != null &&
            prev.level == item.level &&
            prev.source == item.source &&
            prev.summary == item.summary &&
            prev.detailBody == item.detailBody
        ) {
            collapsed[collapsed.lastIndex] = prev.copy(repeatCount = prev.repeatCount + item.repeatCount)
        } else {
            collapsed += item
        }
    }
    return collapsed
}

private fun writeExportLogFile(
    context: Context,
    logs: List<DisplayLogItem>,
    requestLoggingEnabled: Boolean,
): File {
    val now = Date()
    val fileTimestamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(now)
    val exportTimestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(now)

    val exportDir = File(context.cacheDir, "logs").apply { mkdirs() }
    exportDir.listFiles()?.forEach { it.delete() }
    val exportFile = File(exportDir, "rikkahub-log-$fileTimestamp.txt")

    // 导出文件按时间正序排列，便于按发生顺序复现问题
    val chronological = logs.sortedBy { it.timestamp }
    val content = buildString {
        appendLine("# RikkaHub Diagnostic Log")
        appendLine("# App: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) | Device: ${Build.MANUFACTURER} ${Build.MODEL} | Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
        appendLine("# Exported: $exportTimestamp | Entries: ${chronological.size} | RequestLogging: ${if (requestLoggingEnabled) "ON" else "OFF"}")
        appendLine("# Format: [Timestamp] [Level] [Source] Message")
        appendLine("------------------------------------------------------------------------")
        chronological.forEach { item ->
            val repeatSuffix = if (item.repeatCount > 1) " (×${item.repeatCount})" else ""
            appendLine("[${item.timestampText}] [${item.level.code}] [${item.source}] ${item.summary}$repeatSuffix")
            item.detailBody?.lines()?.forEach { detailLine ->
                appendLine("  $detailLine")
            }
        }
    }

    exportFile.writeText(content, Charsets.UTF_8)
    return exportFile
}

private fun shareExportedLogFile(context: Context, exportFile: File) {
    val uri = FileProvider.getUriForFile(
        context,
        "${context.packageName}.fileprovider",
        exportFile,
    )
    val shareIntent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, exportFile.name)
        clipData = ClipData.newUri(context.contentResolver, exportFile.name, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    try {
        context.startActivity(
            Intent.createChooser(
                shareIntent,
                context.getString(R.string.log_page_export_share_title),
            )
        )
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(
            context,
            context.getString(R.string.log_page_export_no_app),
            Toast.LENGTH_SHORT,
        ).show()
    }
}

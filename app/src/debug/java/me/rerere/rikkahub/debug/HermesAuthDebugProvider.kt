package me.rerere.rikkahub.debug

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.Process
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.providers.hermes.HermesAuthClient
import me.rerere.ai.provider.providers.hermes.HermesAuthCredential
import me.rerere.ai.provider.providers.hermes.HermesCredentialStore
import me.rerere.ai.provider.providers.hermes.HermesWireTrace
import me.rerere.ai.provider.providers.hermes.normalizeHermesWorkspaceName
import me.rerere.rikkahub.data.datastore.DEFAULT_ASSISTANT_ID
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.getCurrentAssistant
import me.rerere.rikkahub.data.hermes.HermesAuthManager
import me.rerere.rikkahub.data.hermes.HermesSessionHub
import me.rerere.rikkahub.data.hermes.hermesWorkspaceFolderId
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.data.repository.FolderRepository
import me.rerere.rikkahub.service.ChatService
import okhttp3.OkHttpClient
import okhttp3.Request
import org.koin.core.context.GlobalContext
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.util.ArrayDeque
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.uuid.Uuid

/**
 * Debug-only ContentProvider that allows `adb shell` (UID 2000 / root / self) to:
 * - list configured Hermes providers (redacted, no secrets),
 * - probe gateway health from inside the emulator,
 * - stream a Hermes username/password payload over `adb shell content write` stdin (zero argv, zero disk)
 *   into [HermesCredentialStore] (Android Keystore AES-256-GCM) and sync [SettingsStore],
 * - read back sanitized import status via `adb shell content read`.
 *
 * Registered only in `app/src/debug/AndroidManifest.xml`; never packaged in release builds.
 */
class HermesAuthDebugProvider : ContentProvider() {

    @Serializable
    private data class ImportPayload(
        val providerId: String = "",
        val providerName: String = "",
        val username: String = "",
        val password: String = "",
        val verify: Boolean = true,
        val verifyBaseUrl: String = "",
        val updateBaseUrl: Boolean = false,
        val createIfMissing: Boolean = false,
        val selectAsDefault: Boolean = false,
    )

    @Serializable
    private data class ImportStatus(
        val ok: Boolean,
        val providerId: String = "",
        val providerDisplayName: String = "",
        val username: String = "",
        val verified: Boolean = false,
        val statusTitle: String = "",
        val statusSubtitle: String = "",
        val error: String = "",
    )

    @Serializable
    private data class ProviderSummary(
        val id: String,
        val name: String,
        val enabled: Boolean,
        val baseUrl: String,
        val username: String,
        val loggedIn: Boolean,
        val statusTitle: String,
        val statusSubtitle: String,
    )

    @Serializable
    private data class ProvidersResponse(
        val ok: Boolean,
        val providers: List<ProviderSummary> = emptyList(),
        val error: String = "",
    )

    @Serializable
    private data class ProbeResponse(
        val ok: Boolean,
        val providerId: String = "",
        val baseUrl: String = "",
        val healthCode: Int = 0,
        val error: String = "",
    )

    @Serializable
    private data class ProjectSummary(
        val id: String,
        val name: String,
        val sortIndex: Int,
    )

    @Serializable
    private data class ProjectsResponse(
        val ok: Boolean,
        val assistantId: String = "",
        val targetProjectOverride: String = "",
        val projects: List<ProjectSummary> = emptyList(),
        val error: String = "",
    )

    private class InFlightImport {
        val latch = CountDownLatch(1)
        @Volatile
        var status: ImportStatus = ImportStatus(ok = false, error = "导入尚未完成")
    }

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val executor = Executors.newCachedThreadPool()
    private val lastImport = AtomicReference<InFlightImport?>(null)
    private val traceLock = Any()
    private val traceLines = ArrayDeque<String>()

    /** Dedicated HTTP client with zero logging interceptors so passwords/tokens never touch logcat. */
    private val noLogClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    override fun onCreate(): Boolean {
        HermesWireTrace.sink = ::appendTrace
        return true
    }

    private fun appendTrace(entry: JsonObject) {
        val line = entry.toString()
        synchronized(traceLock) {
            if (traceLines.size >= MAX_TRACE_LINES) {
                traceLines.removeFirst()
            }
            traceLines.addLast(line)
        }
    }

    private fun snapshotTrace(): String = synchronized(traceLock) {
        if (traceLines.isEmpty()) "" else traceLines.joinToString("\n", postfix = "\n")
    }

    private fun clearTrace(): Int = synchronized(traceLock) {
        val count = traceLines.size
        traceLines.clear()
        count
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        enforceShellOrSelf()
        val appContext = requireAppContext()
        val path = uri.path.orEmpty().trim('/')
        return when {
            path == "credential" && mode.contains('w') -> openCredentialWritePipe(appContext)
            path == "status" && !mode.contains('w') -> {
                val wait = uri.getQueryParameter("wait") == "1"
                val status = readImportStatus(wait)
                pipeJson(json.encodeToString(status))
            }
            path == "providers" && !mode.contains('w') -> {
                val response = buildProvidersResponse(appContext)
                pipeJson(json.encodeToString(response))
            }
            path == "probe" && !mode.contains('w') -> {
                val providerId = uri.getQueryParameter("providerId").orEmpty()
                val overrideUrl = uri.getQueryParameter("baseUrl").orEmpty()
                val response = runProbe(providerId, overrideUrl)
                pipeJson(json.encodeToString(response))
            }
            path == "trace" && !mode.contains('w') -> {
                pipeJson(snapshotTrace())
            }
            path == "projects" && !mode.contains('w') -> {
                val assistantIdParam = uri.getQueryParameter("assistantId").orEmpty()
                val response = buildProjectsResponse(assistantIdParam)
                pipeJson(json.encodeToString(response))
            }
            else -> throw FileNotFoundException("Unsupported debug auth path or mode: /$path ($mode)")
        }
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        enforceShellOrSelf()
        val appContext = requireAppContext()
        return when (method) {
            "clear" -> {
                val result = clearCredential(appContext, arg.orEmpty())
                Bundle().apply {
                    putBoolean("ok", result.first)
                    putString("message", result.second)
                }
            }
            "clear_trace" -> {
                val cleared = clearTrace()
                Bundle().apply {
                    putBoolean("ok", true)
                    putInt("cleared", cleared)
                }
            }
            "set_project" -> setDebugProject(
                projectName = arg,
                assistantIdRaw = extras?.getString("assistant_id"),
                pinForNewSessions = extras?.getBoolean("pin", true) ?: true,
            )
            "clear_project" -> setDebugProject(
                projectName = null,
                assistantIdRaw = extras?.getString("assistant_id"),
                pinForNewSessions = true,
            )
            "move_conversation" -> moveDebugConversation(
                conversationIdRaw = arg.orEmpty(),
                projectName = extras?.getString("project"),
            )
            "sync_sessions" -> runDebugSync(assistantIdRaw = arg)
            else -> throw UnsupportedOperationException("Unsupported debug auth method: $method")
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? {
        enforceShellOrSelf()
        return null
    }

    override fun getType(uri: Uri): String {
        enforceShellOrSelf()
        return "application/json"
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? {
        enforceShellOrSelf()
        throw UnsupportedOperationException("Use content write on /credential")
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
        enforceShellOrSelf()
        throw UnsupportedOperationException("Use content call --method clear")
    }

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
        enforceShellOrSelf()
        throw UnsupportedOperationException("Use content write on /credential")
    }

    private fun openCredentialWritePipe(appContext: Context): ParcelFileDescriptor {
        val pipe = ParcelFileDescriptor.createPipe()
        val readFd = pipe[0]
        val writeFd = pipe[1]
        val flight = InFlightImport()
        lastImport.set(flight)

        executor.execute {
            var rawBytes: ByteArray? = null
            val secretsToScrub = mutableListOf<String>()
            try {
                rawBytes = readBoundedBytes(readFd, MAX_PAYLOAD_BYTES)
                val payload = json.decodeFromString<ImportPayload>(rawBytes.toString(Charsets.UTF_8))
                if (payload.password.isNotBlank()) secretsToScrub.add(payload.password)
                flight.status = importCredential(appContext, payload)
            } catch (e: Throwable) {
                flight.status = ImportStatus(
                    ok = false,
                    error = sanitizeError(e.message ?: e::class.java.simpleName, secretsToScrub),
                )
            } finally {
                rawBytes?.fill(0)
                runCatching { readFd.close() }
                flight.latch.countDown()
            }
        }
        return writeFd
    }

    private fun readImportStatus(wait: Boolean): ImportStatus {
        val flight = lastImport.get() ?: return ImportStatus(ok = false, error = "尚未执行凭据导入")
        if (wait) {
            val done = flight.latch.await(IMPORT_WAIT_SECONDS, TimeUnit.SECONDS)
            if (!done) {
                return ImportStatus(ok = false, error = "等待 App 写入加密凭据超时（${IMPORT_WAIT_SECONDS}s）")
            }
        }
        return flight.status
    }

    private fun importCredential(appContext: Context, payload: ImportPayload): ImportStatus {
        val username = payload.username.trim()
        val password = payload.password
        if (username.isBlank()) {
            return ImportStatus(ok = false, error = "导入载荷缺少 username")
        }
        if (password.isEmpty()) {
            return ImportStatus(ok = false, error = "导入载荷缺少 password")
        }

        val settingsStore = settingsStore()
        val settings = runBlocking { settingsStore.awaitLoaded() }
        val existingTarget = resolveHermesProvider(settings.providers, payload.providerId)
        val createdProvider = if (existingTarget == null && payload.createIfMissing) {
            val initialUrl = payload.verifyBaseUrl.trim().ifBlank { ProviderSetting.Hermes().baseUrl }
            val initialName = payload.providerName.trim().ifBlank { "Hermes" }
            ProviderSetting.Hermes(
                id = payload.providerId.trim().takeIf { it.isNotBlank() }?.let { runCatching { Uuid.parse(it) }.getOrNull() }
                    ?: Uuid.random(),
                name = initialName,
                baseUrl = initialUrl,
                models = listOf(Model(modelId = "hermes", displayName = "Hermes")),
                enabled = true,
            )
        } else {
            null
        }
        val target = existingTarget ?: createdProvider
            ?: return ImportStatus(
                ok = false,
                error = if (payload.providerId.isBlank()) {
                    "App 中尚未配置任何 Hermes 提供商"
                } else {
                    "App 中找不到指定的 Hermes 提供商（${payload.providerId}）"
                },
            )
        val resolvedId = target.id.toString()

        var verified = false
        var sessionToken = ""
        val verifyUrl = payload.verifyBaseUrl.trim().ifBlank { target.baseUrl.trim() }
        if (payload.verify) {
            if (verifyUrl.isBlank()) {
                return ImportStatus(ok = false, error = "未配置 Hermes 服务器地址，无法验证凭据")
            }
            val login = runBlocking {
                HermesAuthClient.loginWithPassword(verifyUrl, username, password, noLogClient)
            }
            runBlocking {
                HermesAuthClient.verifyWsConnection(verifyUrl, login.sessionToken, noLogClient)
            }
            sessionToken = login.sessionToken
            verified = true
        }

        val credential = HermesAuthCredential(
            username = username,
            password = password,
        )
        val newBaseUrl = if (payload.updateBaseUrl && verifyUrl.isNotBlank()) verifyUrl else target.baseUrl
        val newName = payload.providerName.trim().ifBlank { target.name }

        // 先更新 SettingsStore（保证 baseUrl / 模型 / 默认助手已指向新地址），再写 Keystore 触发同步，避免同步读到旧地址。
        runBlocking {
            settingsStore.update { old ->
                val defaultModel = target.models.firstOrNull() ?: Model(modelId = "hermes", displayName = "Hermes")
                val updatedProviders = if (existingTarget != null) {
                    old.providers.map { p ->
                        if (p.id == target.id && p is ProviderSetting.Hermes) {
                            p.copy(
                                name = newName,
                                baseUrl = newBaseUrl,
                                apiKey = "",
                                enabled = true,
                                models = p.models.ifEmpty { listOf(defaultModel) },
                            )
                        } else {
                            p
                        }
                    }
                } else {
                    old.providers + target.copy(
                        name = newName,
                        baseUrl = newBaseUrl,
                        apiKey = "",
                        enabled = true,
                        models = target.models.ifEmpty { listOf(defaultModel) },
                    )
                }
                val resolvedModelId = updatedProviders
                    .filterIsInstance<ProviderSetting.Hermes>()
                    .firstOrNull { it.id == target.id }
                    ?.models
                    ?.firstOrNull()
                    ?.id
                if (payload.selectAsDefault && resolvedModelId != null) {
                    val updatedAssistants = old.assistants.map { a ->
                        if (a.id == DEFAULT_ASSISTANT_ID) {
                            a.copy(
                                chatModelId = resolvedModelId,
                                hermesProviderId = target.id,
                                hermesProfileName = "default",
                            )
                        } else {
                            a
                        }
                    }
                    old.copy(
                        providers = updatedProviders,
                        assistants = updatedAssistants,
                        chatModelId = resolvedModelId,
                        assistantId = DEFAULT_ASSISTANT_ID,
                    )
                } else {
                    old.copy(providers = updatedProviders)
                }
            }
        }

        val store = HermesCredentialStore.forContext(appContext)
        store.save(
            providerId = resolvedId,
            credential = credential,
            baseUrl = newBaseUrl,
            sessionToken = sessionToken,
        )

        val loaded = store.load(resolvedId)
            ?: return ImportStatus(ok = false, error = "凭据写入后 Keystore 解密回读失败")
        if (loaded.username != credential.username || loaded.password != credential.password) {
            return ImportStatus(ok = false, error = "凭据写入后回读校验不一致")
        }
        HermesAuthManager.clearMessage(resolvedId)

        val (title, subtitle) = HermesAuthManager.describeCredential(loaded, "")
        return ImportStatus(
            ok = true,
            providerId = resolvedId,
            providerDisplayName = newName,
            username = loaded.username,
            verified = verified,
            statusTitle = title,
            statusSubtitle = subtitle,
        )
    }

    private fun buildProvidersResponse(appContext: Context): ProvidersResponse = runCatching {
        val settings = runBlocking { settingsStore().awaitLoaded() }
        val store = HermesCredentialStore.forContext(appContext)
        val rows = settings.providers.filterIsInstance<ProviderSetting.Hermes>().map { p ->
            val pid = p.id.toString()
            val cred = store.load(pid)
            val (title, subtitle) = HermesAuthManager.describeCredential(cred, p.apiKey)
            ProviderSummary(
                id = pid,
                name = p.name,
                enabled = p.enabled,
                baseUrl = p.baseUrl,
                username = cred?.username.orEmpty(),
                loggedIn = cred != null,
                statusTitle = title,
                statusSubtitle = subtitle,
            )
        }
        ProvidersResponse(ok = true, providers = rows)
    }.getOrElse { e ->
        ProvidersResponse(ok = false, error = sanitizeError(e.message ?: "读取提供商配置失败", emptyList()))
    }

    private fun runProbe(providerId: String, overrideUrl: String): ProbeResponse = runCatching {
        val settings = runBlocking { settingsStore().awaitLoaded() }
        val target = resolveHermesProvider(settings.providers, providerId)
        val rawUrl = overrideUrl.trim().ifBlank { target?.baseUrl?.trim().orEmpty() }.trimEnd('/')
        if (rawUrl.isBlank()) {
            return ProbeResponse(ok = false, error = "未找到可用的 Hermes 服务器地址")
        }
        val healthCode = noLogClient.newCall(
            Request.Builder().url("$rawUrl/api/health").get().build(),
        ).execute().use { it.code }
        if (healthCode !in 200..299) {
            return ProbeResponse(
                ok = false,
                providerId = target?.id?.toString().orEmpty(),
                baseUrl = rawUrl,
                healthCode = healthCode,
                error = "模拟器访问 $rawUrl/api/health 返回 HTTP $healthCode",
            )
        }
        ProbeResponse(
            ok = true,
            providerId = target?.id?.toString().orEmpty(),
            baseUrl = rawUrl,
            healthCode = healthCode,
        )
    }.getOrElse { e ->
        ProbeResponse(
            ok = false,
            error = sanitizeError(e.message ?: "模拟器探测网关失败", emptyList()),
        )
    }

    private fun clearCredential(appContext: Context, providerId: String): Pair<Boolean, String> = runCatching {
        val settingsStore = settingsStore()
        val settings = runBlocking { settingsStore.awaitLoaded() }
        val target = resolveHermesProvider(settings.providers, providerId)
            ?: return false to "未找到 Hermes 提供商"
        val resolvedId = target.id.toString()
        HermesCredentialStore.forContext(appContext).clear(resolvedId)
        runBlocking {
            settingsStore.update { old ->
                old.copy(
                    providers = old.providers.map { p ->
                        if (p.id == target.id && p is ProviderSetting.Hermes) p.copy(apiKey = "") else p
                    },
                )
            }
        }
        HermesAuthManager.clearMessage(resolvedId)
        true to "已清除本地加密凭据（$resolvedId）"
    }.getOrElse { e ->
        false to sanitizeError(e.message ?: "清除凭据失败", emptyList())
    }

    private fun resolveHermesProvider(providers: List<ProviderSetting>, requestedId: String): ProviderSetting.Hermes? {
        val hermesList = providers.filterIsInstance<ProviderSetting.Hermes>()
        if (requestedId.isNotBlank()) {
            return hermesList.firstOrNull { it.id.toString() == requestedId.trim() }
        }
        return hermesList.firstOrNull { it.enabled } ?: hermesList.firstOrNull()
    }

    private fun pipeJson(text: String): ParcelFileDescriptor {
        val pipe = ParcelFileDescriptor.createPipe()
        val readFd = pipe[0]
        val writeFd = pipe[1]
        executor.execute {
            runCatching {
                ParcelFileDescriptor.AutoCloseOutputStream(writeFd).use { out ->
                    out.write(text.toByteArray(Charsets.UTF_8))
                    out.flush()
                }
            }
        }
        return readFd
    }

    private fun readBoundedBytes(fd: ParcelFileDescriptor, limitBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        try {
            ParcelFileDescriptor.AutoCloseInputStream(fd).use { input ->
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > limitBytes) {
                        throw IOException("导入载荷超过大小限制")
                    }
                    out.write(buf, 0, n)
                }
            }
        } finally {
            buf.fill(0)
        }
        return out.toByteArray()
    }

    private fun sanitizeError(message: String, secrets: List<String>): String {
        var clean = message.replace('\n', ' ').replace('\r', ' ').trim()
        for (secret in secrets) {
            if (secret.length >= 4 && clean.contains(secret)) {
                clean = clean.replace(secret, "[REDACTED]")
            }
        }
        clean = BEARER_REGEX.replace(clean, "Bearer [REDACTED]")
        return clean.take(240).ifBlank { "未知错误" }
    }

    private fun buildProjectsResponse(assistantIdRaw: String): ProjectsResponse = runCatching {
        val settings = runBlocking { settingsStore().awaitLoaded() }
        val assistantId = assistantIdRaw.trim()
            .takeIf { it.isNotEmpty() }
            ?.let { runCatching { Uuid.parse(it) }.getOrNull() }
            ?: settings.getCurrentAssistant().id
        val folders = runBlocking { folderRepository().getFoldersOfAssistantOnce(assistantId) }
        ProjectsResponse(
            ok = true,
            assistantId = assistantId.toString(),
            targetProjectOverride = hermesSessionHub().targetProjectOverride.value.orEmpty(),
            projects = folders.map { folder ->
                ProjectSummary(
                    id = folder.id.toString(),
                    name = folder.name,
                    sortIndex = folder.sortIndex,
                )
            },
        )
    }.getOrElse { e ->
        ProjectsResponse(
            ok = false,
            error = sanitizeError(e.message ?: "读取项目列表失败", emptyList()),
        )
    }

    private fun setDebugProject(
        projectName: String?,
        assistantIdRaw: String?,
        pinForNewSessions: Boolean,
    ): Bundle = runCatching {
        val parsedAssistantId = assistantIdRaw?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { runCatching { Uuid.parse(it) }.getOrNull() }
        val targetAssistantId = parsedAssistantId
            ?: runBlocking { settingsStore().awaitLoaded().getCurrentAssistant().id }
        val folder = runBlocking {
            hermesSessionHub().selectOrCreateProject(
                projectName = projectName,
                assistantId = targetAssistantId,
                pinForNewSessions = pinForNewSessions,
            )
        }
        Bundle().apply {
            putBoolean("ok", true)
            putString("assistant_id", targetAssistantId.toString())
            putString("project", folder?.name.orEmpty())
            putString("folder_id", folder?.id?.toString().orEmpty())
            putBoolean("pinned", pinForNewSessions && folder != null)
            putString(
                "message",
                if (folder != null) {
                    "已切换到项目 ${folder.name}（${folder.id}）"
                } else {
                    "已切回默认项目"
                },
            )
        }
    }.getOrElse { e ->
        Bundle().apply {
            putBoolean("ok", false)
            putString("error", sanitizeError(e.message ?: "设置项目失败", emptyList()))
        }
    }

    private fun moveDebugConversation(
        conversationIdRaw: String,
        projectName: String?,
    ): Bundle = runCatching {
        val convId = runCatching { Uuid.parse(conversationIdRaw.trim()) }.getOrNull()
            ?: return@runCatching Bundle().apply {
                putBoolean("ok", false)
                putString("error", "无效的 conversationId：$conversationIdRaw")
            }
        val conversation = runBlocking {
            chatService().getConversation(convId) ?: conversationRepository().getConversationById(convId)
        } ?: return@runCatching Bundle().apply {
            putBoolean("ok", false)
            putString("error", "找不到会话：$convId")
        }
        val normalized = normalizeHermesWorkspaceName(projectName)
        val folder = runBlocking {
            val target = normalized?.let { name ->
                folderRepository().getOrCreateFolder(
                    assistantId = conversation.assistantId,
                    name = name,
                    preferredId = hermesWorkspaceFolderId(conversation.assistantId, name),
                )
            }
            chatService().moveConversationToFolder(convId, target?.id)
            target
        }
        Bundle().apply {
            putBoolean("ok", true)
            putString("conversation_id", convId.toString())
            putString("project", folder?.name.orEmpty())
            putString("folder_id", folder?.id?.toString().orEmpty())
            putString(
                "message",
                if (folder != null) {
                    "已将会话 $convId 归入项目 ${folder.name}"
                } else {
                    "已将会话 $convId 移回默认项目"
                },
            )
        }
    }.getOrElse { e ->
        Bundle().apply {
            putBoolean("ok", false)
            putString("error", sanitizeError(e.message ?: "移动会话项目失败", emptyList()))
        }
    }

    private fun runDebugSync(assistantIdRaw: String?): Bundle = runCatching {
        val parsedAssistantId = assistantIdRaw?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { runCatching { Uuid.parse(it) }.getOrNull() }
        runBlocking {
            hermesSessionHub().syncProfilesAndSessions(parsedAssistantId)
        }
        val err = hermesSessionHub().syncError.value
        Bundle().apply {
            putBoolean("ok", err == null)
            putString("error", err.orEmpty())
            putString("message", if (err == null) "同步完成" else "同步失败：$err")
        }
    }.getOrElse { e ->
        Bundle().apply {
            putBoolean("ok", false)
            putString("error", sanitizeError(e.message ?: "触发同步失败", emptyList()))
        }
    }

    private fun settingsStore(): SettingsStore = GlobalContext.get().get()

    private fun hermesSessionHub(): HermesSessionHub = GlobalContext.get().get()

    private fun folderRepository(): FolderRepository = GlobalContext.get().get()

    private fun conversationRepository(): ConversationRepository = GlobalContext.get().get()

    private fun chatService(): ChatService = GlobalContext.get().get()

    private fun requireAppContext(): Context =
        context?.applicationContext ?: throw IllegalStateException("ContentProvider context unavailable")

    private fun enforceShellOrSelf() {
        val uid = Binder.getCallingUid()
        if (uid != Process.SHELL_UID && uid != Process.ROOT_UID && uid != Process.myUid()) {
            throw SecurityException("HermesAuthDebugProvider is restricted to adb shell / root / self")
        }
    }

    companion object {
        private const val MAX_PAYLOAD_BYTES = 64 * 1024
        private const val MAX_TRACE_LINES = 5000
        private const val IMPORT_WAIT_SECONDS = 35L
        private val BEARER_REGEX = Regex("(?i)Bearer\\s+[A-Za-z0-9._~+/=-]+")
    }
}

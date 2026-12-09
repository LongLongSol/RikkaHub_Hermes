package me.rerere.rikkahub.ui.pages.setting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.providers.hermes.HermesAuthClient
import me.rerere.ui.toast.ToastType
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Alert01
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.ServerStack01
import me.rerere.hugeicons.stroke.View
import me.rerere.hugeicons.stroke.ViewOff
import me.rerere.rikkahub.BuildConfig
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.hermes.HermesConnectResult
import me.rerere.rikkahub.data.hermes.auth.HermesOnboardingProgress
import me.rerere.rikkahub.data.hermes.auth.HermesPkceAuth
import me.rerere.rikkahub.data.hermes.auth.HermesPkceAuthResult
import me.rerere.rikkahub.data.hermes.auth.HermesPkceAuthSession
import me.rerere.rikkahub.data.hermes.auth.HermesPkceErrorReason
import me.rerere.rikkahub.data.hermes.auth.HermesPkceSessionStartResult
import me.rerere.rikkahub.data.hermes.auth.LoopbackCallbackPayload
import me.rerere.rikkahub.data.hermes.completeHermesPkceOnboarding
import me.rerere.rikkahub.data.hermes.findPrimaryHermesProvider
import me.rerere.rikkahub.data.hermes.formatMessage
import me.rerere.rikkahub.data.remote.toProxyOrNull
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.switchItem
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.pages.onboarding.v3.HermesWebViewAuthOverlay
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.ui.theme.JetbrainsMono
import me.rerere.rikkahub.utils.plus
import okhttp3.OkHttpClient
import okhttp3.Request
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject

private const val PROXY_TEST_URL = "https://www.google.com/generate_204"
private const val BROWSER_RETURN_GRACE_MS = 1_200L

@Composable
fun SettingPreferencesNetworkPage(vm: SettingVM = koinViewModel()) {
    val activityContext = LocalContext.current
    val appContext = activityContext.applicationContext
    val lifecycleOwner = LocalLifecycleOwner.current
    val httpClient = koinInject<OkHttpClient>()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val authSnapshot by remember(appContext) {
        HermesPkceAuth.authState(appContext)
    }.collectAsStateWithLifecycle()
    val defaultHermesUrl = remember { ProviderSetting.Hermes().baseUrl }
    val hermesProvider = remember(settings, authSnapshot) {
        findPrimaryHermesProvider(settings, appContext)
    }
    val authStatus = remember(authSnapshot, settings, hermesProvider) {
        HermesPkceAuth.resolveAuthStatus(authSnapshot, settings, hermesProvider)
    }
    var hermesServerUrl by remember(hermesProvider?.id, authStatus.baseUrl) {
        mutableStateOf(
            authStatus.baseUrl.takeIf { it.isNotBlank() }
                ?: hermesProvider?.baseUrl?.takeIf { it.isNotBlank() }
                ?: defaultHermesUrl
        )
    }
    var hermesAuthorizing by remember { mutableStateOf(false) }
    var hermesSyncStage by remember { mutableStateOf<HermesOnboardingProgress?>(null) }
    var hermesErrorMessage by remember { mutableStateOf<String?>(null) }
    var hermesAuthJob by remember { mutableStateOf<Job?>(null) }
    var hermesExchangeJob by remember { mutableStateOf<Job?>(null) }
    var returnGraceJob by remember { mutableStateOf<Job?>(null) }
    var browserLaunched by remember { mutableStateOf(false) }
    var pausedInBrowser by remember { mutableStateOf(false) }
    var activeWebViewSession by remember { mutableStateOf<HermesPkceAuthSession?>(null) }
    var webViewExchanging by remember { mutableStateOf(false) }

    val activeLoopbackPort by HermesPkceAuth.activeLoopbackPort.collectAsStateWithLifecycle()
    val activeLoopbackConnections by HermesPkceAuth.activeLoopbackConnectionCount.collectAsStateWithLifecycle()

    val isHermesBusy = hermesAuthorizing || hermesSyncStage != null
    val hermesServerUrlInvalid = hermesServerUrl.isNotBlank() && !HermesAuthClient.isValidServerUrl(hermesServerUrl)
    val canReloginHermes = !isHermesBusy &&
        hermesServerUrl.isNotBlank() &&
        !hermesServerUrlInvalid

    var userAgent by remember(settings.networkSetting.userAgent) {
        mutableStateOf(settings.networkSetting.userAgent)
    }
    var proxyUrl by remember(settings.networkSetting.proxyUrl) {
        mutableStateOf(settings.networkSetting.proxyUrl)
    }
    var proxyUsername by remember(settings.networkSetting.proxyUsername) {
        mutableStateOf(settings.networkSetting.proxyUsername)
    }
    var proxyPassword by remember(settings.networkSetting.proxyPassword) {
        mutableStateOf(settings.networkSetting.proxyPassword)
    }
    var proxyUrlDraft by remember { mutableStateOf("") }
    var proxyUsernameDraft by remember { mutableStateOf("") }
    var proxyPasswordDraft by remember { mutableStateOf("") }
    var proxyPasswordVisible by remember { mutableStateOf(false) }
    var proxyDialogVisible by remember { mutableStateOf(false) }
    val defaultUserAgent = "RikkaHub-Android/${BuildConfig.VERSION_NAME}"
    val proxyUrlInvalid = proxyUrlDraft.isNotBlank() && proxyUrlDraft.toProxyOrNull() == null
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val scope = rememberCoroutineScope()
    val resources = LocalResources.current
    val toaster = LocalToaster.current
    var proxyTesting by remember { mutableStateOf(false) }

    fun cancelHermesAuthorization(showNoCallbackError: Boolean) {
        returnGraceJob?.cancel()
        returnGraceJob = null
        val pendingAuth = hermesAuthJob
        hermesAuthJob = null
        val pendingExchange = hermesExchangeJob
        hermesExchangeJob = null
        browserLaunched = false
        pausedInBrowser = false
        webViewExchanging = false
        activeWebViewSession?.close()
        activeWebViewSession = null
        pendingAuth?.cancel()
        pendingExchange?.cancel()
        hermesAuthorizing = false
        if (showNoCallbackError) {
            hermesErrorMessage = resources.getString(R.string.hermes_onboarding_error_no_callback)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            returnGraceJob?.cancel()
            hermesAuthJob?.cancel()
            hermesExchangeJob?.cancel()
            activeWebViewSession?.close()
            activeWebViewSession = null
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> {
                    if (hermesAuthorizing && browserLaunched) {
                        pausedInBrowser = true
                    }
                }
                Lifecycle.Event.ON_RESUME -> {
                    if (hermesAuthorizing && pausedInBrowser) {
                        returnGraceJob?.cancel()
                        returnGraceJob = scope.launch {
                            delay(BROWSER_RETURN_GRACE_MS)
                            if (hermesAuthorizing) {
                                cancelHermesAuthorization(showNoCallbackError = true)
                            }
                        }
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    suspend fun handleHermesAuthResult(authResult: HermesPkceAuthResult) {
        returnGraceJob?.cancel()
        returnGraceJob = null
        browserLaunched = false
        pausedInBrowser = false
        webViewExchanging = false
        activeWebViewSession?.close()
        activeWebViewSession = null
        hermesAuthorizing = false

        when (authResult) {
            is HermesPkceAuthResult.Failure -> {
                hermesErrorMessage = listOfNotNull(
                    authResult.message,
                    authResult.detail?.takeIf { it.isNotBlank() && it != authResult.message },
                ).joinToString("：")
            }
            is HermesPkceAuthResult.Success -> {
                hermesSyncStage = HermesOnboardingProgress.HANDSHAKING
                try {
                    val connectResult = completeHermesPkceOnboarding(
                        token = authResult.token,
                        onProgress = { stage -> hermesSyncStage = stage },
                    )
                    when (connectResult) {
                        is HermesConnectResult.Success -> {
                            hermesErrorMessage = null
                            val displayName = connectResult.username.trim()
                            val toastText = if (displayName.isNotEmpty()) {
                                resources.getString(R.string.hermes_gateway_status_connected_user, displayName)
                            } else {
                                resources.getString(R.string.hermes_gateway_status_connected)
                            }
                            toaster.show(toastText, type = ToastType.Success)
                        }
                        is HermesConnectResult.Failure -> {
                            hermesErrorMessage = connectResult.formatMessage(appContext)
                        }
                    }
                } finally {
                    hermesSyncStage = null
                }
            }
        }
    }

    fun reloginHermes() {
        if (isHermesBusy || !canReloginHermes) return
        val normalizedUrl = hermesServerUrl.trim().trimEnd('/')
        hermesServerUrl = normalizedUrl
        hermesErrorMessage = null
        hermesSyncStage = null
        browserLaunched = false
        pausedInBrowser = false
        webViewExchanging = false
        returnGraceJob?.cancel()
        returnGraceJob = null
        hermesExchangeJob?.cancel()
        hermesExchangeJob = null
        activeWebViewSession?.close()
        activeWebViewSession = null
        hermesAuthorizing = true

        hermesAuthJob?.cancel()
        hermesAuthJob = scope.launch {
            try {
                val session = when (val started = HermesPkceAuth.startAuthorizationSession(normalizedUrl)) {
                    is HermesPkceSessionStartResult.Ready -> started.session
                    is HermesPkceSessionStartResult.Failure -> {
                        handleHermesAuthResult(started.failure)
                        return@launch
                    }
                }
                activeWebViewSession = session

                // 后台保持回环监听活跃：实时统计外部连接数，并兼容用户在内嵌页切去系统浏览器后的回环回传
                val payload = try {
                    session.awaitLoopbackCallback(timeoutMs = HermesPkceAuth.WEBVIEW_LOOPBACK_TIMEOUT_MS)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    null
                }

                if (payload != null && session.claimCallback()) {
                    webViewExchanging = true
                    session.close()
                    val authResult = session.completeCallback(
                        code = payload.code,
                        state = payload.state,
                        error = payload.error,
                        errorDescription = payload.errorDescription,
                        httpClient = httpClient,
                    )
                    handleHermesAuthResult(authResult)
                }
            } catch (e: CancellationException) {
                throw e
            } finally {
                hermesAuthJob = null
            }
        }
    }

    fun handleWebViewCallbackIntercepted(payload: LoopbackCallbackPayload) {
        val session = activeWebViewSession ?: return
        if (!session.claimCallback()) return
        webViewExchanging = true
        hermesAuthJob?.cancel()
        hermesAuthJob = null
        session.close()

        hermesExchangeJob?.cancel()
        hermesExchangeJob = scope.launch {
            try {
                val authResult = session.completeCallback(
                    code = payload.code,
                    state = payload.state,
                    error = payload.error,
                    errorDescription = payload.errorDescription,
                    httpClient = httpClient,
                )
                handleHermesAuthResult(authResult)
            } catch (e: CancellationException) {
                throw e
            } finally {
                hermesExchangeJob = null
            }
        }
    }

    fun openCurrentWebViewSessionInBrowser() {
        val session = activeWebViewSession ?: return
        val launchResult = HermesPkceAuth.launchAuthorizationBrowser(activityContext, session.authorizeUrl)
        if (launchResult.isFailure) {
            scope.launch {
                handleHermesAuthResult(
                    HermesPkceAuthResult.Failure(
                        reason = HermesPkceErrorReason.BROWSER_UNAVAILABLE,
                        message = "无法打开系统浏览器，请确认设备已安装浏览器应用",
                        detail = launchResult.exceptionOrNull()?.message,
                    ),
                )
            }
        }
    }

    fun reloginHermesInBrowser() {
        if (isHermesBusy || !canReloginHermes) return
        val normalizedUrl = hermesServerUrl.trim().trimEnd('/')
        hermesServerUrl = normalizedUrl
        hermesErrorMessage = null
        hermesSyncStage = null
        browserLaunched = false
        pausedInBrowser = false
        webViewExchanging = false
        returnGraceJob?.cancel()
        returnGraceJob = null
        hermesExchangeJob?.cancel()
        hermesExchangeJob = null
        activeWebViewSession?.close()
        activeWebViewSession = null
        hermesAuthorizing = true

        hermesAuthJob?.cancel()
        hermesAuthJob = scope.launch {
            try {
                val authResult = HermesPkceAuth.authorizeInBrowser(
                    context = activityContext,
                    baseUrl = normalizedUrl,
                    httpClient = httpClient,
                    onBrowserLaunched = { browserLaunched = true },
                )
                handleHermesAuthResult(authResult)
            } catch (e: CancellationException) {
                throw e
            } finally {
                if (!webViewExchanging) {
                    hermesAuthorizing = false
                }
                hermesAuthJob = null
            }
        }
    }

    fun updateUserAgent(value: String) {
        userAgent = value
        vm.updateSettings {
            it.copy(
                networkSetting = it.networkSetting.copy(userAgent = value),
            )
        }
    }

    fun saveProxy() {
        vm.updateSettings {
            it.copy(
                networkSetting = it.networkSetting.copy(
                    proxyUrl = proxyUrlDraft,
                    proxyUsername = proxyUsernameDraft,
                    proxyPassword = proxyPasswordDraft,
                ),
            )
        }
    }

    fun resetProxy() {
        proxyUrlDraft = ""
        proxyUsernameDraft = ""
        proxyPasswordDraft = ""
    }

    fun testProxy() {
        val proxy = proxyUrl.toProxyOrNull() ?: return
        if (proxyTesting) return
        proxyTesting = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val testClient = httpClient.newBuilder()
                        .proxy(proxy)
                        .connectTimeout(10, TimeUnit.SECONDS)
                        .readTimeout(10, TimeUnit.SECONDS)
                        .callTimeout(15, TimeUnit.SECONDS)
                        .build()
                    testClient.newCall(
                        Request.Builder()
                            .url(PROXY_TEST_URL)
                            .head()
                            .build()
                    ).execute().use { response ->
                        if (response.code != 204) {
                            throw IOException("HTTP ${response.code} ${response.message}")
                        }
                    }
                }
            }
            result.onSuccess {
                toaster.show(
                    resources.getString(R.string.backup_page_connection_success),
                    type = ToastType.Success,
                )
            }.onFailure { error ->
                toaster.show(
                    resources.getString(
                        R.string.backup_page_connection_failed,
                        error.message.orEmpty(),
                    ),
                    type = ToastType.Error,
                )
            }
            proxyTesting = false
        }
    }

    if (proxyDialogVisible) {
        AlertDialog(
            onDismissRequest = { proxyDialogVisible = false },
            modifier = Modifier.imePadding(),
            title = {
                Text(stringResource(R.string.setting_page_preferences_network_proxy))
            },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = proxyUrlDraft,
                        onValueChange = { proxyUrlDraft = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = {
                            Text(stringResource(R.string.setting_page_preferences_network_proxy))
                        },
                        placeholder = { Text("http://127.0.0.1:7890") },
                        supportingText = {
                            Text(
                                stringResource(
                                    if (proxyUrlInvalid) {
                                        R.string.setting_page_preferences_network_proxy_invalid
                                    } else {
                                        R.string.setting_page_preferences_network_proxy_desc
                                    }
                                )
                            )
                        },
                        isError = proxyUrlInvalid,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        singleLine = true,
                    )
                    OutlinedTextField(
                        value = proxyUsernameDraft,
                        onValueChange = { proxyUsernameDraft = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.backup_page_username)) },
                        singleLine = true,
                    )
                    OutlinedTextField(
                        value = proxyPasswordDraft,
                        onValueChange = { proxyPasswordDraft = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.backup_page_password)) },
                        visualTransformation = if (proxyPasswordVisible) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        trailingIcon = {
                            IconButton(
                                onClick = { proxyPasswordVisible = !proxyPasswordVisible },
                            ) {
                                Icon(
                                    imageVector = if (proxyPasswordVisible) {
                                        HugeIcons.ViewOff
                                    } else {
                                        HugeIcons.View
                                    },
                                    contentDescription = null,
                                )
                            }
                        },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        singleLine = true,
                    )
                    TextButton(
                        onClick = ::resetProxy,
                        modifier = Modifier.align(Alignment.End),
                        enabled = proxyUrlDraft.isNotEmpty() ||
                            proxyUsernameDraft.isNotEmpty() ||
                            proxyPasswordDraft.isNotEmpty(),
                    ) {
                        Text(stringResource(R.string.setting_model_page_reset_to_default))
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        saveProxy()
                        proxyDialogVisible = false
                    },
                    enabled = !proxyUrlInvalid,
                ) {
                    Text(stringResource(R.string.common_confirm))
                }
            },
        )
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            topBar = {
                LargeFlexibleTopAppBar(
                    title = { Text(stringResource(R.string.setting_page_preferences_network)) },
                    navigationIcon = { BackButton() },
                    scrollBehavior = scrollBehavior,
                    colors = CustomColors.topBarColors,
                )
            },
            modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
            containerColor = CustomColors.topBarColors.containerColor,
        ) { contentPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .imePadding(),
            contentPadding = contentPadding + PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(key = "hermesGateway") {
                val formattedExpiry = remember(authStatus.expiresAtEpochMs) {
                    HermesPkceAuth.formatTokenExpiry(authStatus.expiresAtEpochMs)
                }
                val isConnectedHealthy = !isHermesBusy &&
                    hermesErrorMessage == null &&
                    authStatus.isLoggedIn &&
                    !authStatus.isExpired

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    CardGroup(
                        title = {
                            Text(stringResource(R.string.setting_page_preferences_network_hermes_gateway))
                        },
                    ) {
                        item(
                            leadingContent = {
                                when {
                                    isHermesBusy -> ContainedLoadingIndicator(modifier = Modifier.size(40.dp))
                                    hermesErrorMessage != null -> CardGroupIcon(
                                        icon = HugeIcons.Alert01,
                                        containerColor = MaterialTheme.colorScheme.errorContainer,
                                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                                    )
                                    isConnectedHealthy -> CardGroupIcon(
                                        icon = HugeIcons.ServerStack01,
                                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                    )
                                    else -> CardGroupIcon(
                                        icon = HugeIcons.ServerStack01,
                                        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            },
                            headlineContent = {
                                when {
                                    hermesAuthorizing -> Text(
                                        stringResource(R.string.hermes_gateway_status_authorizing)
                                    )
                                    hermesSyncStage != null -> Text(
                                        hermesSyncStage?.statusLabel
                                            ?: stringResource(R.string.hermes_gateway_status_connecting)
                                    )
                                    hermesErrorMessage != null -> Text(
                                        text = stringResource(R.string.hermes_gateway_status_failed),
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                    authStatus.isLoggedIn && authStatus.displayIdentity != null -> Text(
                                        stringResource(
                                            R.string.hermes_gateway_status_connected_user,
                                            authStatus.displayIdentity,
                                        )
                                    )
                                    authStatus.isLoggedIn -> Text(
                                        stringResource(R.string.hermes_gateway_status_connected)
                                    )
                                    else -> Text(
                                        stringResource(R.string.hermes_gateway_status_not_logged_in)
                                    )
                                }
                            },
                            supportingContent = {
                                when {
                                    hermesAuthorizing -> Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(
                                            stringResource(R.string.hermes_gateway_status_authorizing_desc)
                                        )
                                        activeLoopbackPort?.let { port ->
                                            Text(
                                                text = stringResource(
                                                    R.string.hermes_gateway_loopback_diag,
                                                    port,
                                                    activeLoopbackConnections,
                                                ),
                                                style = MaterialTheme.typography.labelSmall.copy(
                                                    fontFamily = JetbrainsMono,
                                                ),
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                    hermesSyncStage != null -> Text(
                                        stringResource(R.string.hermes_gateway_status_syncing_desc)
                                    )
                                    hermesErrorMessage != null -> Text(
                                        text = hermesErrorMessage.orEmpty(),
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                    authStatus.isLoggedIn -> Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        val displayUrl = authStatus.baseUrl.ifBlank { hermesServerUrl.trim() }
                                        if (displayUrl.isNotBlank()) {
                                            Text(displayUrl)
                                        }
                                        when {
                                            authStatus.isLegacyFallback -> Text(
                                                stringResource(R.string.hermes_gateway_status_legacy_token)
                                            )
                                            formattedExpiry != null && authStatus.isExpired -> Text(
                                                text = stringResource(
                                                    R.string.hermes_gateway_token_expired,
                                                    formattedExpiry,
                                                ),
                                                color = MaterialTheme.colorScheme.error,
                                            )
                                            formattedExpiry != null -> Text(
                                                stringResource(
                                                    R.string.hermes_gateway_token_expiry,
                                                    formattedExpiry,
                                                )
                                            )
                                            else -> Text(
                                                stringResource(R.string.hermes_gateway_token_no_expiry)
                                            )
                                        }
                                    }
                                    else -> Text(
                                        stringResource(R.string.hermes_gateway_status_not_logged_in_desc)
                                    )
                                }
                            },
                        )

                        formItem(
                            headlineContent = { Text(stringResource(R.string.hermes_server_url)) },
                        ) {
                            OutlinedTextField(
                                value = hermesServerUrl,
                                onValueChange = {
                                    hermesServerUrl = it
                                    if (hermesErrorMessage != null) {
                                        hermesErrorMessage = null
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                                enabled = !isHermesBusy,
                                placeholder = { Text(defaultHermesUrl) },
                                isError = hermesServerUrlInvalid,
                                supportingText = if (hermesServerUrlInvalid) {
                                    { Text(stringResource(R.string.hermes_gateway_error_invalid_url)) }
                                } else null,
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Uri,
                                    imeAction = ImeAction.Done,
                                ),
                                keyboardActions = KeyboardActions(
                                    onDone = {
                                        if (canReloginHermes) reloginHermes()
                                    },
                                ),
                                singleLine = true,
                            )
                        }

                        formItem {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Button(
                                    onClick = ::reloginHermes,
                                    enabled = canReloginHermes,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    if (isHermesBusy) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.Center,
                                        ) {
                                            LoadingIndicator(modifier = Modifier.size(20.dp))
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Text(
                                                when {
                                                    hermesAuthorizing -> stringResource(
                                                        R.string.hermes_gateway_status_authorizing
                                                    )
                                                    hermesSyncStage != null -> hermesSyncStage?.statusLabel
                                                        ?: stringResource(R.string.hermes_gateway_status_connecting)
                                                    else -> stringResource(R.string.hermes_gateway_relogin)
                                                }
                                            )
                                        }
                                    } else {
                                        Text(stringResource(R.string.hermes_gateway_relogin))
                                    }
                                }
                                if (hermesAuthorizing) {
                                    OutlinedButton(
                                        onClick = { cancelHermesAuthorization(showNoCallbackError = false) },
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text(stringResource(R.string.hermes_gateway_cancel_auth))
                                    }
                                } else {
                                    OutlinedButton(
                                        onClick = ::reloginHermesInBrowser,
                                        enabled = canReloginHermes,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text(stringResource(R.string.hermes_gateway_open_in_browser))
                                    }
                                }
                            }
                        }
                    }

                    Text(
                        text = stringResource(R.string.setting_page_preferences_network_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
            }
            item {
                CardGroup {
                    switchItem(
                        checked = settings.networkSetting.enableAutoRetry,
                        onCheckedChange = { enabled ->
                            vm.updateSettings {
                                it.copy(
                                    networkSetting = it.networkSetting.copy(
                                        enableAutoRetry = enabled,
                                    ),
                                )
                            }
                        },
                        supportingContent = {
                            Text(stringResource(R.string.setting_page_preferences_network_auto_retry_desc))
                        },
                        headlineContent = {
                            Text(stringResource(R.string.setting_page_preferences_network_auto_retry))
                        },
                    )
                }
            }
            item {
                CardGroup(
                    title = {
                        Text(stringResource(R.string.setting_page_preferences_network_user_agent))
                    },
                ) {
                    formItem {
                        OutlinedTextField(
                            value = userAgent,
                            onValueChange = ::updateUserAgent,
                            modifier = Modifier.fillMaxWidth(),
                            placeholder = { Text(defaultUserAgent) },
                            supportingText = {
                                Text(
                                    stringResource(
                                        R.string.setting_page_preferences_network_user_agent_desc,
                                        defaultUserAgent,
                                    )
                                )
                            },
                            singleLine = true,
                        )
                        TextButton(
                            onClick = { updateUserAgent("") },
                            modifier = Modifier.align(Alignment.End),
                            enabled = userAgent.isNotEmpty(),
                        ) {
                            Text(stringResource(R.string.setting_model_page_reset_to_default))
                        }
                    }
                }
            }
            item {
                CardGroup(
                    title = {
                        Text(stringResource(R.string.setting_page_preferences_network_proxy))
                    },
                ) {
                    item(
                        onClick = {
                            proxyUrlDraft = proxyUrl
                            proxyUsernameDraft = proxyUsername
                            proxyPasswordDraft = proxyPassword
                            proxyPasswordVisible = false
                            proxyDialogVisible = true
                        },
                        headlineContent = {
                            Text(stringResource(R.string.setting_page_config))
                        },
                        supportingContent = {
                            Text(
                                if (proxyUrl.isBlank()) {
                                    stringResource(
                                        R.string.setting_page_preferences_network_proxy_desc
                                    )
                                } else {
                                    proxyUrl
                                }
                            )
                        },
                        trailingContent = {
                            Icon(HugeIcons.ArrowRight01, contentDescription = null)
                        },
                    )
                    item(
                        headlineContent = {
                            Text(stringResource(R.string.setting_provider_page_test_connection))
                        },
                        trailingContent = {
                            FilledTonalButton(
                                onClick = ::testProxy,
                                enabled = proxyUrl.toProxyOrNull() != null && !proxyTesting,
                            ) {
                                if (proxyTesting) {
                                    LoadingIndicator(modifier = Modifier.size(24.dp))
                                } else {
                                    Text(stringResource(R.string.setting_provider_page_test))
                                }
                            }
                        },
                    )
                }
            }
        }
        }

        val currentWebViewSession = activeWebViewSession
        if (hermesAuthorizing && currentWebViewSession != null) {
            HermesWebViewAuthOverlay(
                session = currentWebViewSession,
                isExchanging = webViewExchanging,
                onCallbackIntercepted = ::handleWebViewCallbackIntercepted,
                onOpenInSystemBrowser = ::openCurrentWebViewSessionInBrowser,
                onCancel = { cancelHermesAuthorization(showNoCallbackError = false) },
            )
        }
    }
}

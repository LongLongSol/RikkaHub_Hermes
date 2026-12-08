package me.rerere.rikkahub.ui.pages.setting

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.providers.hermes.HermesAuthClient
import me.rerere.ai.provider.providers.hermes.HermesCredentialStore
import me.rerere.ui.toast.ToastType
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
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
import me.rerere.rikkahub.data.hermes.HermesGatewayInput
import me.rerere.rikkahub.data.hermes.completeHermesOnboarding
import me.rerere.rikkahub.data.hermes.findPrimaryHermesProvider
import me.rerere.rikkahub.data.hermes.localizedMessage
import me.rerere.rikkahub.data.remote.toProxyOrNull
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.switchItem
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.utils.plus
import okhttp3.OkHttpClient
import okhttp3.Request
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject

private const val PROXY_TEST_URL = "https://www.google.com/generate_204"

@Composable
fun SettingPreferencesNetworkPage(vm: SettingVM = koinViewModel()) {
    val context = LocalContext.current.applicationContext
    val httpClient = koinInject<OkHttpClient>()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val credVersion by HermesCredentialStore.version.collectAsStateWithLifecycle()
    val defaultHermesUrl = remember { ProviderSetting.Hermes().baseUrl }
    val hermesProvider = remember(settings, credVersion) {
        findPrimaryHermesProvider(settings, context)
    }
    val storedHermesCredential = remember(hermesProvider?.id, credVersion) {
        hermesProvider?.let { HermesCredentialStore.forContext(context).load(it.id.toString()) }
    }
    var hermesServerUrl by remember(hermesProvider?.id, hermesProvider?.baseUrl) {
        mutableStateOf(hermesProvider?.baseUrl?.takeIf { it.isNotBlank() } ?: defaultHermesUrl)
    }
    var hermesUsername by remember(hermesProvider?.id, storedHermesCredential?.username) {
        mutableStateOf(storedHermesCredential?.username.orEmpty())
    }
    var hermesPassword by remember(hermesProvider?.id, storedHermesCredential?.password) {
        mutableStateOf(storedHermesCredential?.password.orEmpty())
    }
    var hermesPasswordVisible by remember { mutableStateOf(false) }
    var hermesConnecting by remember { mutableStateOf(false) }
    var hermesConnectResult by remember { mutableStateOf<HermesConnectResult?>(null) }
    val hermesServerUrlInvalid = hermesServerUrl.isNotBlank() && !HermesAuthClient.isValidServerUrl(hermesServerUrl)
    val canConnectHermes = !hermesConnecting &&
        hermesServerUrl.isNotBlank() &&
        hermesUsername.isNotBlank() &&
        hermesPassword.isNotEmpty()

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

    fun connectHermes() {
        if (hermesConnecting) return
        hermesConnecting = true
        hermesConnectResult = null
        scope.launch {
            val result = completeHermesOnboarding(
                HermesGatewayInput(
                    serverUrl = hermesServerUrl,
                    username = hermesUsername,
                    password = hermesPassword,
                )
            )
            hermesConnectResult = result
            hermesConnecting = false
            if (result is HermesConnectResult.Success) {
                toaster.show(
                    resources.getString(R.string.hermes_gateway_status_connected_user, result.username),
                    type = ToastType.Success,
                )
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
                val failureResult = hermesConnectResult as? HermesConnectResult.Failure
                val successResult = hermesConnectResult as? HermesConnectResult.Success
                val connectedUsername = successResult?.username
                    ?: storedHermesCredential?.username?.takeIf { it.isNotBlank() }
                val hasLegacyToken = connectedUsername == null && hermesProvider?.apiKey?.isNotBlank() == true
                val isConnected = !hermesConnecting && failureResult == null &&
                    (connectedUsername != null || hasLegacyToken)

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    CardGroup(
                        title = {
                            Text(stringResource(R.string.setting_page_preferences_network_hermes_gateway))
                        },
                    ) {
                        item(
                            leadingContent = {
                                when {
                                    hermesConnecting -> ContainedLoadingIndicator(modifier = Modifier.size(40.dp))
                                    failureResult != null -> CardGroupIcon(
                                        icon = HugeIcons.Alert01,
                                        containerColor = MaterialTheme.colorScheme.errorContainer,
                                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                                    )
                                    isConnected -> CardGroupIcon(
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
                                    hermesConnecting -> Text(stringResource(R.string.hermes_gateway_status_connecting))
                                    failureResult != null -> Text(
                                        text = stringResource(R.string.hermes_gateway_status_failed),
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                    connectedUsername != null -> Text(
                                        stringResource(R.string.hermes_gateway_status_connected_user, connectedUsername)
                                    )
                                    hasLegacyToken -> Text(stringResource(R.string.hermes_gateway_status_connected))
                                    else -> Text(stringResource(R.string.hermes_gateway_status_disconnected))
                                }
                            },
                            supportingContent = {
                                when {
                                    hermesConnecting -> Text(
                                        stringResource(R.string.hermes_gateway_status_connecting_desc)
                                    )
                                    failureResult != null -> Text(
                                        text = failureResult.localizedMessage(),
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                    connectedUsername != null -> Text(
                                        hermesProvider?.baseUrl?.takeIf { it.isNotBlank() }
                                            ?: hermesServerUrl.trim()
                                    )
                                    hasLegacyToken -> Text(
                                        stringResource(R.string.hermes_gateway_status_legacy_token)
                                    )
                                    else -> Text(
                                        stringResource(R.string.hermes_gateway_status_disconnected_desc)
                                    )
                                }
                            },
                        )

                        formItem(
                            headlineContent = { Text(stringResource(R.string.hermes_server_url)) },
                        ) {
                            OutlinedTextField(
                                value = hermesServerUrl,
                                onValueChange = { hermesServerUrl = it },
                                modifier = Modifier.fillMaxWidth(),
                                enabled = !hermesConnecting,
                                placeholder = { Text(defaultHermesUrl) },
                                isError = hermesServerUrlInvalid,
                                supportingText = if (hermesServerUrlInvalid) {
                                    { Text(stringResource(R.string.hermes_gateway_error_invalid_url)) }
                                } else null,
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Uri,
                                    imeAction = ImeAction.Next,
                                ),
                                singleLine = true,
                            )
                        }

                        formItem(
                            headlineContent = { Text(stringResource(R.string.hermes_username)) },
                        ) {
                            OutlinedTextField(
                                value = hermesUsername,
                                onValueChange = { hermesUsername = it },
                                modifier = Modifier.fillMaxWidth(),
                                enabled = !hermesConnecting,
                                placeholder = {
                                    Text(stringResource(R.string.hermes_gateway_username_placeholder))
                                },
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                                singleLine = true,
                            )
                        }

                        formItem(
                            headlineContent = { Text(stringResource(R.string.hermes_password)) },
                        ) {
                            OutlinedTextField(
                                value = hermesPassword,
                                onValueChange = { hermesPassword = it },
                                modifier = Modifier.fillMaxWidth(),
                                enabled = !hermesConnecting,
                                placeholder = {
                                    Text(stringResource(R.string.hermes_gateway_password_placeholder))
                                },
                                visualTransformation = if (hermesPasswordVisible) {
                                    VisualTransformation.None
                                } else {
                                    PasswordVisualTransformation()
                                },
                                trailingIcon = {
                                    IconButton(
                                        onClick = { hermesPasswordVisible = !hermesPasswordVisible },
                                    ) {
                                        Icon(
                                            imageVector = if (hermesPasswordVisible) {
                                                HugeIcons.ViewOff
                                            } else {
                                                HugeIcons.View
                                            },
                                            contentDescription = null,
                                        )
                                    }
                                },
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Password,
                                    imeAction = ImeAction.Done,
                                ),
                                keyboardActions = KeyboardActions(
                                    onDone = {
                                        if (canConnectHermes) connectHermes()
                                    },
                                ),
                                singleLine = true,
                            )
                        }

                        formItem {
                            Button(
                                onClick = ::connectHermes,
                                enabled = canConnectHermes,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                if (hermesConnecting) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.Center,
                                    ) {
                                        LoadingIndicator(modifier = Modifier.size(20.dp))
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(stringResource(R.string.hermes_gateway_status_connecting))
                                    }
                                } else {
                                    Text(stringResource(R.string.hermes_gateway_connect))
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
}

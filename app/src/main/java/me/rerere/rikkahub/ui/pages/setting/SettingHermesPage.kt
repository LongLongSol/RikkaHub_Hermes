package me.rerere.rikkahub.ui.pages.setting

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.ai.provider.ProviderSetting
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.data.hermes.HermesManager
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.theme.CustomColors
import okhttp3.OkHttpClient
import org.koin.compose.koinInject

/**
 * 设置 → 模型与服务 → 连接到 Hermes。
 *
 * v1：一条运行时会话，连上、发文本、流式看回答。会话不落库，重启即失效。
 */
@Composable
fun SettingHermesPage() {
    val nav = LocalNavController.current
    val context = LocalContext.current
    val allProviders = LocalSettings.current.providers
    val authVersion by me.rerere.ai.provider.providers.hermes.HermesCredentialStore.version.collectAsStateWithLifecycle()
    val providers = remember(allProviders, authVersion) {
        allProviders.filterIsInstance<ProviderSetting.Hermes>()
            .filter {
                it.enabled && me.rerere.ai.provider.providers.hermes.HermesAuthClient.hasStoredCredential(context, it)
            }
    }
    val config by HermesManager.config.collectAsStateWithLifecycle()
    val status by HermesManager.status.collectAsStateWithLifecycle()
    val error by HermesManager.error.collectAsStateWithLifecycle()
    val messages by HermesManager.messages.collectAsStateWithLifecycle()

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val okHttpClient = koinInject<OkHttpClient>()
    val listState = rememberLazyListState()

    var username by remember { mutableStateOf("long") }
    var password by remember { mutableStateOf("") }
    var input by remember { mutableStateOf("") }

    val connected = status == HermesManager.Status.Ready || status == HermesManager.Status.Streaming
    val busy = status == HermesManager.Status.Connecting || status == HermesManager.Status.Streaming

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.lastIndex)
    }

    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(R.string.setting_hermes)) },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .imePadding(),
        ) {
            providers.forEach { provider ->
                TextButton(onClick = { nav.navigate(Screen.HermesSessions(provider.id.toString())) }) {
                    Text("${provider.name} 会话列表")
                }
            }
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = when (status) {
                            HermesManager.Status.Idle -> stringResource(R.string.hermes_status_idle)
                            HermesManager.Status.Connecting -> stringResource(R.string.hermes_status_connecting)
                            HermesManager.Status.Ready -> stringResource(R.string.hermes_status_ready)
                            HermesManager.Status.Streaming -> stringResource(R.string.hermes_status_streaming)
                            HermesManager.Status.Error -> stringResource(R.string.hermes_status_error)
                        },
                        style = MaterialTheme.typography.titleSmall,
                    )

                    OutlinedTextField(
                        value = config.baseUrl,
                        onValueChange = { v -> HermesManager.updateConfig { it.copy(baseUrl = v) } },
                        label = { Text(stringResource(R.string.hermes_server_url)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = config.issuer,
                        onValueChange = { v -> HermesManager.updateConfig { it.copy(issuer = v) } },
                        label = { Text(stringResource(R.string.hermes_issuer)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                val authUrl = HermesManager.authorizeUrl()
                                runCatching {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(authUrl)))
                                }
                            },
                            enabled = !connected && !busy,
                        ) { Text(stringResource(R.string.hermes_login_keycloak)) }

                        TextButton(onClick = { HermesManager.disconnect() }, enabled = connected) {
                            Text(stringResource(R.string.hermes_disconnect))
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = username,
                            onValueChange = { username = it },
                            label = { Text(stringResource(R.string.hermes_username)) },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = password,
                            onValueChange = { password = it },
                            label = { Text(stringResource(R.string.hermes_password)) },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = { HermesManager.connectWithPassword(username, password, okHttpClient) },
                            enabled = !connected && !busy,
                        ) { Text(stringResource(R.string.hermes_connect_password)) }
                    }

                    error?.let {
                        Text(
                            text = it,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }

            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(messages) { msg ->
                    Box(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = if (msg.streaming && msg.text.isEmpty()) "…" else msg.text,
                            modifier = Modifier
                                .align(if (msg.fromUser) Alignment.CenterEnd else Alignment.CenterStart)
                                .background(
                                    color = if (msg.fromUser) MaterialTheme.colorScheme.primaryContainer
                                    else MaterialTheme.colorScheme.surfaceContainerHighest,
                                    shape = RoundedCornerShape(12.dp),
                                )
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    placeholder = { Text(stringResource(R.string.hermes_input_hint)) },
                    modifier = Modifier.weight(1f),
                    maxLines = 4,
                )
                Button(
                    onClick = {
                        HermesManager.send(input)
                        input = ""
                    },
                    enabled = connected && input.isNotBlank(),
                ) { Text(stringResource(R.string.hermes_send)) }
            }
        }
    }
}
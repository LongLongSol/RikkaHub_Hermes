package me.rerere.rikkahub.ui.pages.hermescron

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import me.rerere.ai.provider.providers.hermes.HermesGateway
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.MoreVertical
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.getCurrentAssistant
import me.rerere.rikkahub.data.hermes.HermesCronJob
import me.rerere.rikkahub.data.hermes.HermesCronJobs
import me.rerere.rikkahub.data.hermes.resolveHermesTarget
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.cardGroupItemShape
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.theme.CustomColors
import okhttp3.OkHttpClient
import org.koin.compose.koinInject

@Composable
fun HermesCronPage() {
    val settings = LocalSettings.current
    val target = settings.resolveHermesTarget(settings.getCurrentAssistant())
    if (target == null) {
        Scaffold(topBar = { CronTopAppBar() }) { innerPadding ->
            Box(
                modifier = Modifier.fillMaxSize().padding(innerPadding).padding(24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(stringResource(R.string.hermes_cron_page_requires_hermes))
            }
        }
    } else {
        val context = LocalContext.current.applicationContext
        val client = koinInject<OkHttpClient>()
        val gateway = remember(context, target.provider, client, target.profileName) {
            HermesGateway.Cron(context, target.provider, client, target.profileName)
        }
        DisposableEffect(gateway) {
            onDispose { gateway.close() }
        }
        key(gateway) {
            CronJobList(remember { HermesCronJobs(gateway) })
        }
    }
}

@Composable
private fun CronTopAppBar() {
    TopAppBar(
        title = { Text(stringResource(R.string.hermes_cron_page_title)) },
        navigationIcon = { BackButton() },
        colors = CustomColors.topBarColors,
    )
}

@Composable
private fun CronJobList(repository: HermesCronJobs) {
    val scope = rememberCoroutineScope()
    var jobs by remember { mutableStateOf<List<HermesCronJob>?>(null) }
    var loading by remember { mutableStateOf(true) }
    var mutating by remember { mutableStateOf(false) }
    var loadError by remember { mutableStateOf<Exception?>(null) }
    var mutationError by remember { mutableStateOf<Exception?>(null) }
    var creating by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<HermesCronJob?>(null) }

    suspend fun loadJobs() {
        loading = true
        loadError = null
        try {
            jobs = repository.list()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            loadError = error
        } finally {
            loading = false
        }
    }

    fun mutate(onChanged: () -> Unit = {}, action: suspend () -> Unit) {
        if (loading || mutating || loadError != null) return
        mutating = true
        mutationError = null
        scope.launch {
            try {
                action()
                onChanged()
                loadJobs()
            } catch (error: CancellationException) {
                throw error
            } catch (error: HermesGateway.Cron.JobSavedException) {
                onChanged()
                mutationError = error
                loadJobs()
            } catch (error: Exception) {
                mutationError = error
            } finally {
                mutating = false
            }
        }
    }

    LaunchedEffect(repository) { loadJobs() }

    val loadedJobs = jobs
    val canMutate = loadedJobs != null && !loading && !mutating && loadError == null
    Scaffold(topBar = { CronTopAppBar() }) { innerPadding ->
        if (loadedJobs == null && loading) {
            Column(
                modifier = Modifier.fillMaxSize().padding(innerPadding).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CircularProgressIndicator()
                Text(stringResource(R.string.hermes_cron_page_loading))
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(innerPadding),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (loadedJobs != null) {
                    item {
                        Column(
                            modifier = Modifier.padding(bottom = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FilledTonalButton(
                                onClick = {
                                    mutationError = null
                                    creating = true
                                },
                                enabled = canMutate,
                            ) {
                                Text(stringResource(R.string.hermes_cron_page_create))
                            }
                            if (loading || mutating) LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                    }
                }
                loadError?.let { failure ->
                    item {
                        Column(Modifier.padding(vertical = 8.dp)) {
                            CronError(stringResource(R.string.hermes_cron_page_load_failed), failure)
                            TextButton(onClick = {
                                if (!loading && !mutating) {
                                    loading = true
                                    scope.launch { loadJobs() }
                                }
                            }) {
                                Text(stringResource(R.string.hermes_cron_page_retry))
                            }
                        }
                    }
                }
                if (!creating) {
                    mutationError?.let { failure ->
                        item { CronError(stringResource(R.string.hermes_cron_page_action_failed), failure) }
                    }
                }
                if (loadedJobs?.isEmpty() == true && loadError == null) {
                    item {
                        Text(
                            stringResource(R.string.hermes_cron_page_empty),
                            modifier = Modifier.padding(16.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (loadedJobs != null) {
                    itemsIndexed(loadedJobs, key = { _, job -> job.id }) { index, job ->
                        CronJobRow(
                            job = job,
                            modifier = Modifier.clip(cardGroupItemShape(index, loadedJobs.size)),
                            actionsEnabled = canMutate,
                            onToggle = { mutate { repository.setEnabled(job.id, !job.enabled) } },
                            onDelete = { pendingDelete = job },
                        )
                    }
                }
            }
        }
    }

    if (creating) {
        CreateCronJobDialog(
            busy = mutating,
            error = mutationError,
            onDismiss = {
                creating = false
                mutationError = null
            },
            onCreate = { name, schedule, prompt ->
                mutate(onChanged = { creating = false }) { repository.add(name, schedule, prompt) }
            },
        )
    }

    pendingDelete?.let { job ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.hermes_cron_page_delete_title)) },
            text = { Text(stringResource(R.string.hermes_cron_page_delete_message, job.name)) },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text(stringResource(R.string.cancel)) }
            },
            confirmButton = {
                Button(
                    enabled = canMutate,
                    onClick = {
                        pendingDelete = null
                        mutate { repository.remove(job.id) }
                    },
                ) { Text(stringResource(R.string.delete)) }
            },
        )
    }
}

@Composable
private fun CronJobRow(
    job: HermesCronJob,
    modifier: Modifier,
    actionsEnabled: Boolean,
    onToggle: () -> Unit,
    onDelete: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val status = when {
        job.state == "completed" -> R.string.hermes_cron_page_completed
        job.state == "error" -> R.string.hermes_cron_page_error
        job.enabled -> R.string.hermes_cron_page_enabled
        else -> R.string.hermes_cron_page_paused
    }
    val toggleLabel = if (job.enabled) R.string.hermes_cron_page_pause else R.string.hermes_cron_page_resume
    ListItem(
        modifier = modifier.clickable(enabled = actionsEnabled) { expanded = true },
        overlineContent = { Text(stringResource(status)) },
        headlineContent = { Text(job.name, style = MaterialTheme.typography.titleSmallEmphasized) },
        supportingContent = {
            Column {
                Text(job.schedule)
                job.nextRunAt?.let { Text(stringResource(R.string.hermes_cron_page_next_run, it)) }
            }
        },
        trailingContent = {
            Box {
                Icon(HugeIcons.MoreVertical, contentDescription = null)
                DropdownMenu(expanded = expanded && actionsEnabled, onDismissRequest = { expanded = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(toggleLabel)) },
                        onClick = {
                            expanded = false
                            onToggle()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.delete)) },
                        onClick = {
                            expanded = false
                            onDelete()
                        },
                    )
                }
            }
        },
        colors = CustomColors.listItemColors,
    )
}

@Composable
private fun CreateCronJobDialog(
    busy: Boolean,
    error: Exception?,
    onDismiss: () -> Unit,
    onCreate: (name: String, schedule: String, prompt: String) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var schedule by remember { mutableStateOf("") }
    var prompt by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(R.string.hermes_cron_page_create)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.hermes_cron_page_name)) },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy,
                    singleLine = true,
                )
                OutlinedTextField(
                    value = schedule,
                    onValueChange = { schedule = it },
                    label = { Text(stringResource(R.string.hermes_cron_page_schedule)) },
                    supportingText = { Text(stringResource(R.string.hermes_cron_page_schedule_example)) },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy,
                    singleLine = true,
                )
                OutlinedTextField(
                    value = prompt,
                    onValueChange = { prompt = it },
                    label = { Text(stringResource(R.string.hermes_cron_page_prompt)) },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy,
                    minLines = 3,
                )
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { CronError(stringResource(R.string.hermes_cron_page_action_failed), it) }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text(stringResource(R.string.cancel)) }
        },
        confirmButton = {
            Button(
                onClick = { onCreate(name.trim(), schedule.trim(), prompt) },
                enabled = !busy && name.isNotBlank() && schedule.isNotBlank() && prompt.isNotBlank(),
            ) { Text(stringResource(R.string.add)) }
        },
    )
}

@Composable
private fun CronError(message: String, error: Exception) {
    val color = MaterialTheme.colorScheme.error
    Column {
        Text(message, color = color)
        error.message?.takeIf { it.isNotBlank() }?.let { Text(it, color = color) }
    }
}

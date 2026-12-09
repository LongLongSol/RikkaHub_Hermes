package me.rerere.rikkahub.ui.pages.assistant.detail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import me.rerere.rikkahub.R
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.pages.assistant.AssistantVM
import me.rerere.rikkahub.ui.pages.assistant.HermesProfilesUiState
import me.rerere.rikkahub.ui.theme.CustomColors
import org.koin.androidx.compose.koinViewModel

@Composable
fun AssistantCreatePage(
    assistantVm: AssistantVM = koinViewModel(),
) {
    val navController = LocalNavController.current
    val scope = rememberCoroutineScope()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val profilesState by assistantVm.profilesState.collectAsStateWithLifecycle()

    var nameInput by remember { mutableStateOf("") }
    var profileInput by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        assistantVm.refreshProfiles()
    }

    val availableProfiles = (profilesState as? HermesProfilesUiState.Ready)?.profiles.orEmpty()
    val canSave = nameInput.isNotBlank() && !saving

    fun submit() {
        if (!canSave) return
        saving = true
        scope.launch {
            val createdId = assistantVm.createAssistantAndSelect(
                name = nameInput,
                profileName = profileInput,
            )
            saving = false
            if (createdId != null) {
                navController.popBackStack()
            }
        }
    }

    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = {
                    Text(stringResource(R.string.setting_page_assistant_create))
                },
                navigationIcon = {
                    BackButton()
                },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = CustomColors.topBarColors.containerColor,
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(innerPadding)
                .padding(bottom = 24.dp)
                .imePadding(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            CardGroup {
                formItem(
                    headlineContent = { Text(stringResource(R.string.assistant_page_name)) },
                ) {
                    OutlinedTextField(
                        value = nameInput,
                        onValueChange = { nameInput = it },
                        placeholder = { Text(stringResource(R.string.assistant_create_name_placeholder)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    )
                }

                formItem(
                    headlineContent = { Text(stringResource(R.string.assistant_create_profile_label)) },
                    supportingContent = { Text(stringResource(R.string.assistant_create_profile_desc)) },
                ) {
                    OutlinedTextField(
                        value = profileInput,
                        onValueChange = { profileInput = it },
                        placeholder = { Text(stringResource(R.string.assistant_create_profile_placeholder)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { submit() }),
                    )

                    if (availableProfiles.isNotEmpty()) {
                        Text(
                            text = stringResource(R.string.assistant_create_profile_existing_hint),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            availableProfiles.forEach { profile ->
                                val selected = profileInput.trim().equals(profile.profileName, ignoreCase = true)
                                FilterChip(
                                    selected = selected,
                                    onClick = {
                                        profileInput = if (selected) "" else profile.profileName
                                        if (!selected && nameInput.isBlank()) {
                                            nameInput = profile.chatbotName
                                        }
                                    },
                                    label = {
                                        Text(
                                            if (profile.chatbotName.equals(profile.profileName, ignoreCase = true)) {
                                                profile.profileName
                                            } else {
                                                "${profile.chatbotName} (${profile.profileName})"
                                            },
                                        )
                                    },
                                )
                            }
                        }
                    }
                }
            }

            Button(
                onClick = { submit() },
                enabled = canSave,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.assistant_page_save))
            }
        }
    }
}

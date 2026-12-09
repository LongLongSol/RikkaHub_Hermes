package me.rerere.rikkahub.ui.pages.setting

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Add01
import me.rerere.hugeicons.stroke.AiMagic
import me.rerere.hugeicons.stroke.Alert01
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.Brain02
import me.rerere.hugeicons.stroke.ChartColumn
import me.rerere.hugeicons.stroke.Clapping01
import me.rerere.hugeicons.stroke.Database02
import me.rerere.hugeicons.stroke.Edit03
import me.rerere.hugeicons.stroke.GlobalSearch
import me.rerere.hugeicons.stroke.Image02
import me.rerere.hugeicons.stroke.Internet
import me.rerere.hugeicons.stroke.Megaphone01
import me.rerere.hugeicons.stroke.Notification01
import me.rerere.hugeicons.stroke.PaintBoard
import me.rerere.hugeicons.stroke.Refresh03
import me.rerere.hugeicons.stroke.ServerStack01
import me.rerere.hugeicons.stroke.Sun01
import me.rerere.hugeicons.stroke.Tick01
import me.rerere.hugeicons.stroke.Touch01
import me.rerere.hugeicons.stroke.Voice
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.getCurrentAssistant
import me.rerere.rikkahub.data.datastore.isNotConfigured
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.data.hermes.HERMES_DEFAULT_PROFILE_KEY
import me.rerere.rikkahub.data.hermes.HermesChatbotProfile
import me.rerere.rikkahub.data.hermes.HermesProfileDirectory
import me.rerere.rikkahub.data.hermes.dedupeHermesProfileAssistants
import me.rerere.rikkahub.data.hermes.resolveAssistantDisplayName
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Avatar
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.UIAvatar
import me.rerere.rikkahub.ui.components.ui.permission.LocalNetworkPermissionCard
import me.rerere.rikkahub.ui.components.ui.permission.NotificationPermissionCard
import me.rerere.rikkahub.ui.components.ui.permission.rememberLocalNetworkPermissionState
import me.rerere.rikkahub.ui.components.ui.permission.rememberNotificationPermissionState
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.pages.assistant.ASSISTANT_CREATE_ROUTE_KEY
import me.rerere.rikkahub.ui.pages.assistant.AssistantSettingDestination
import me.rerere.rikkahub.ui.pages.assistant.AssistantVM
import me.rerere.rikkahub.ui.pages.assistant.HermesProfilesUiState
import me.rerere.rikkahub.ui.pages.assistant.assistantDetailRouteKey
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.utils.plus
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject
import java.util.concurrent.atomic.AtomicBoolean

private val SETTING_ASSISTANT_CANDIDATE_ROW_HEIGHT = 56.dp
private const val SETTING_ASSISTANT_CANDIDATE_VISIBLE_ROWS = 3
private val SETTING_ASSISTANT_CANDIDATE_BOX_HEIGHT =
    SETTING_ASSISTANT_CANDIDATE_ROW_HEIGHT * SETTING_ASSISTANT_CANDIDATE_VISIBLE_ROWS
private const val ASSISTANT_EXPAND_ANIM_MS = 200

/**
 * 一次性跳转提示：从抽屉助手行的铅笔图标进入设置页时，自动滚动到「模型与服务（助手）」分区。
 */
object SettingPageNavigationHint {
    private val focusModelServices = AtomicBoolean(false)

    fun requestFocusModelServices() {
        focusModelServices.set(true)
    }

    internal fun consumeFocusModelServices(): Boolean = focusModelServices.getAndSet(false)
}

@Composable
fun SettingPage(
    vm: SettingVM = koinViewModel(),
    assistantVm: AssistantVM = koinViewModel(),
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val listState = rememberLazyListState()
    val navController = LocalNavController.current
    val settings by vm.settings.collectAsStateWithLifecycle()
    val profilesState by assistantVm.profilesState.collectAsStateWithLifecycle()
    val filesManager: FilesManager = koinInject()
    val localNetworkPermission = rememberLocalNetworkPermissionState()
    val notificationPermission = rememberNotificationPermissionState()
    var assistantMenuExpanded by remember { mutableStateOf(false) }
    var showRenameAssistantDialog by remember { mutableStateOf(false) }
    var renameAssistantInput by remember { mutableStateOf("") }

    val modelServicesItemIndex =
        (if (settings.isNotConfigured()) 1 else 0) +
            (if (localNetworkPermission?.allRequiredPermissionsGranted == false) 1 else 0) +
            (if (notificationPermission?.allRequiredPermissionsGranted == false) 1 else 0) +
            1 // item("preferences")

    LaunchedEffect(Unit) {
        assistantVm.refreshProfiles()
        if (SettingPageNavigationHint.consumeFocusModelServices()) {
            listState.scrollToItem(modelServicesItemIndex)
        }
    }

    val currentAssistant = remember(settings) { settings.getCurrentAssistant() }
    val currentAssistantId = currentAssistant.id.toString()
    val activeHermesProfile = remember(settings, profilesState) {
        val ready = profilesState as? HermesProfilesUiState.Ready ?: return@remember null
        val activeKey = HermesProfileDirectory.activeProfileKey(settings, ready.provider)
            ?: return@remember null
        ready.profiles.firstOrNull { it.profileKey == activeKey }
    }
    val defaultAssistantName = stringResource(R.string.assistant_page_default_assistant)
    val currentAssistantDisplayName = resolveAssistantDisplayName(
        assistant = currentAssistant,
        fallbackDefaultName = defaultAssistantName,
        profileBotTitle = activeHermesProfile?.chatbotName,
    )
    val currentAssistantProfileLabel = activeHermesProfile?.profileName
        ?: currentAssistant.hermesProfileName?.takeIf { it.isNotBlank() }
        ?: HERMES_DEFAULT_PROFILE_KEY

    fun toggleAssistantMenu() {
        val next = !assistantMenuExpanded
        assistantMenuExpanded = next
        if (next && (
                profilesState is HermesProfilesUiState.Error ||
                    profilesState is HermesProfilesUiState.NotConnected ||
                    profilesState is HermesProfilesUiState.Empty
                )
        ) {
            assistantVm.refreshProfiles()
        }
    }

    if (showRenameAssistantDialog) {
        val canSaveRename = renameAssistantInput.isNotBlank()
        AlertDialog(
            onDismissRequest = { showRenameAssistantDialog = false },
            title = { Text(stringResource(R.string.setting_page_assistant_rename)) },
            text = {
                OutlinedTextField(
                    value = renameAssistantInput,
                    onValueChange = { renameAssistantInput = it },
                    label = { Text(stringResource(R.string.assistant_page_name)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            if (canSaveRename) {
                                assistantVm.updateCurrentAssistantName(renameAssistantInput)
                                showRenameAssistantDialog = false
                            }
                        },
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = canSaveRename,
                    onClick = {
                        assistantVm.updateCurrentAssistantName(renameAssistantInput)
                        showRenameAssistantDialog = false
                    },
                ) {
                    Text(stringResource(R.string.assistant_page_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { showRenameAssistantDialog = false }) {
                    Text(stringResource(R.string.assistant_page_cancel))
                }
            },
        )
    }

    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = {
                    Text(text = stringResource(R.string.settings))
                },
                navigationIcon = {
                    BackButton()
                },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors
            )
        },
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = CustomColors.topBarColors.containerColor
    ) { innerPadding ->
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = innerPadding + PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (settings.isNotConfigured()) {
                item {
                    ProviderConfigWarningCard(
                        onClick = { navController.navigate(Screen.QuickStart) }
                    )
                }
            }

            if (localNetworkPermission?.allRequiredPermissionsGranted == false) {
                item("localNetworkPermission") {
                    LocalNetworkPermissionCard(permissionState = localNetworkPermission)
                }
            }

            if (notificationPermission?.allRequiredPermissionsGranted == false) {
                item("notificationPermission") {
                    NotificationPermissionCard(permissionState = notificationPermission)
                }
            }

            item("preferences") {
                val containerColor = MaterialTheme.colorScheme.primaryContainer
                val contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                CardGroup {
                    item(
                        onClick = { navController.navigate(Screen.SettingPreferencesTheme) },
                        leadingContent = { CardGroupIcon(HugeIcons.Sun01, containerColor = containerColor, contentColor = contentColor) },
                        headlineContent = { Text(stringResource(R.string.setting_page_preferences_theme)) },
                        supportingContent = { Text(stringResource(R.string.setting_page_preferences_theme_desc)) },
                    )
                    item(
                        onClick = { navController.navigate(Screen.SettingPreferencesNotification) },
                        leadingContent = { CardGroupIcon(HugeIcons.Notification01, containerColor = containerColor, contentColor = contentColor) },
                        headlineContent = { Text(stringResource(R.string.setting_page_preferences_notification)) },
                        supportingContent = { Text(stringResource(R.string.setting_page_preferences_notification_desc)) },
                    )
                    item(
                        onClick = { navController.navigate(Screen.SettingPreferencesGeneral) },
                        leadingContent = { CardGroupIcon(HugeIcons.Touch01, containerColor = containerColor, contentColor = contentColor) },
                        headlineContent = { Text(stringResource(R.string.setting_page_preferences_general)) },
                        supportingContent = { Text(stringResource(R.string.setting_page_preferences_general_desc)) },
                    )
                    item(
                        onClick = { navController.navigate(Screen.SettingPreferencesUI) },
                        leadingContent = { CardGroupIcon(HugeIcons.PaintBoard, containerColor = containerColor, contentColor = contentColor) },
                        headlineContent = { Text(stringResource(R.string.setting_page_preferences_ui)) },
                        supportingContent = { Text(stringResource(R.string.setting_page_preferences_ui_desc)) },
                    )
                    item(
                        onClick = { navController.navigate(Screen.SettingPreferencesNetwork) },
                        leadingContent = { CardGroupIcon(HugeIcons.Internet, containerColor = containerColor, contentColor = contentColor) },
                        headlineContent = { Text(stringResource(R.string.setting_page_preferences_network)) },
                        supportingContent = { Text(stringResource(R.string.setting_page_preferences_network_desc)) },
                    )
                }
            }

            item("modelServices") {
                val containerColor = MaterialTheme.colorScheme.tertiaryContainer
                val contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                CardGroup(
                    title = { Text(stringResource(R.string.setting_page_model_and_services)) },
                ) {
                    formItem {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(MaterialTheme.shapes.medium)
                                    .clickable { toggleAssistantMenu() }
                                    .padding(vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                            ) {
                                Crossfade(
                                    targetState = currentAssistantDisplayName to currentAssistant.avatar,
                                    animationSpec = tween(durationMillis = 220),
                                    label = "settingAssistantAvatar",
                                ) { (avatarName, avatarValue) ->
                                    UIAvatar(
                                        name = avatarName,
                                        value = avatarValue,
                                        shape = CircleShape,
                                        modifier = Modifier.size(44.dp),
                                        onUpdate = { avatar ->
                                            assistantVm.updateCurrentAssistantAvatar(
                                                avatar = avatar,
                                                filesManager = filesManager,
                                            )
                                        },
                                    )
                                }

                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Crossfade(
                                            targetState = currentAssistantDisplayName,
                                            animationSpec = tween(durationMillis = 220),
                                            label = "settingAssistantName",
                                            modifier = Modifier.weight(1f, fill = false),
                                        ) { name ->
                                            Text(
                                                text = name,
                                                style = MaterialTheme.typography.bodyLarge,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        IconButton(
                                            onClick = {
                                                renameAssistantInput = currentAssistant.name.ifBlank {
                                                    currentAssistantDisplayName
                                                }
                                                showRenameAssistantDialog = true
                                            },
                                            modifier = Modifier.size(32.dp),
                                        ) {
                                            Icon(
                                                imageVector = HugeIcons.Edit03,
                                                contentDescription = stringResource(R.string.setting_page_assistant_rename),
                                                modifier = Modifier.size(16.dp),
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                    Crossfade(
                                        targetState = currentAssistantProfileLabel,
                                        animationSpec = tween(durationMillis = 220),
                                        label = "settingAssistantProfile",
                                    ) { profileLabel ->
                                        Text(
                                            text = profileLabel,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }

                                val arrowRotation by animateFloatAsState(
                                    targetValue = if (assistantMenuExpanded) 180f else 0f,
                                    animationSpec = tween(durationMillis = ASSISTANT_EXPAND_ANIM_MS),
                                    label = "settingAssistantDropdownArrow",
                                )
                                Icon(
                                    imageVector = HugeIcons.ArrowDown01,
                                    contentDescription = stringResource(R.string.setting_page_assistant_switch),
                                    modifier = Modifier
                                        .size(20.dp)
                                        .rotate(arrowRotation),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }

                            AnimatedVisibility(
                                visible = assistantMenuExpanded,
                                enter = expandVertically(
                                    animationSpec = tween(durationMillis = ASSISTANT_EXPAND_ANIM_MS),
                                ) + fadeIn(
                                    animationSpec = tween(durationMillis = ASSISTANT_EXPAND_ANIM_MS),
                                ),
                                exit = shrinkVertically(
                                    animationSpec = tween(durationMillis = ASSISTANT_EXPAND_ANIM_MS),
                                ) + fadeOut(
                                    animationSpec = tween(durationMillis = ASSISTANT_EXPAND_ANIM_MS),
                                ),
                            ) {
                                    AssistantInlineCandidateBox(
                                        profilesState = profilesState,
                                        settings = settings,
                                        onSelectProfile = { profile ->
                                            assistantMenuExpanded = false
                                            assistantVm.selectHermesProfile(profile)
                                        },
                                        onSelectAssistant = { assistant ->
                                            assistantMenuExpanded = false
                                            assistantVm.selectAssistant(assistant.id)
                                        },
                                        onRefresh = { assistantVm.refreshProfiles() },
                                        onOpenNetworkSettings = {
                                            assistantMenuExpanded = false
                                            navController.navigate(Screen.SettingPreferencesNetwork)
                                        },
                                        onDismiss = { assistantMenuExpanded = false },
                                    )
                            }
                        }
                    }
                    AssistantSettingDestination.entries.forEach { destination ->
                        item(
                            onClick = {
                                navController.navigate(
                                    Screen.AssistantDetail(
                                        assistantDetailRouteKey(destination, currentAssistantId),
                                    ),
                                )
                            },
                            leadingContent = {
                                CardGroupIcon(
                                    icon = destination.icon,
                                    containerColor = containerColor,
                                    contentColor = contentColor,
                                )
                            },
                            supportingContent = { Text(stringResource(destination.descRes)) },
                            headlineContent = { Text(stringResource(destination.titleRes)) },
                        )
                    }
                    item(
                        onClick = { navController.navigate(Screen.SettingModels) },
                        leadingContent = { CardGroupIcon(HugeIcons.AiMagic, containerColor = containerColor, contentColor = contentColor) },
                        supportingContent = { Text(stringResource(R.string.setting_page_default_model_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_page_default_model)) },
                    )
                    item(
                        onClick = { navController.navigate(Screen.SettingProvider) },
                        leadingContent = { CardGroupIcon(HugeIcons.Brain02, containerColor = containerColor, contentColor = contentColor) },
                        supportingContent = { Text(stringResource(R.string.setting_page_providers_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_page_providers)) },
                    )
                    item(
                        onClick = { navController.navigate(Screen.SettingSearch) },
                        leadingContent = { CardGroupIcon(HugeIcons.GlobalSearch, containerColor = containerColor, contentColor = contentColor) },
                        supportingContent = { Text(stringResource(R.string.setting_page_search_service_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_page_search_service)) },
                    )
                    item(
                        onClick = { navController.navigate(Screen.SettingSpeech) },
                        leadingContent = { CardGroupIcon(HugeIcons.Megaphone01, containerColor = containerColor, contentColor = contentColor) },
                        supportingContent = { Text(stringResource(R.string.setting_page_tts_service_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_page_tts_service)) },
                    )
                    item(
                        onClick = { navController.navigate(Screen.SettingVoice) },
                        leadingContent = { CardGroupIcon(HugeIcons.Voice, containerColor = containerColor, contentColor = contentColor) },
                        supportingContent = { Text(stringResource(R.string.setting_page_voice_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_page_voice)) },
                    )
                    item(
                        onClick = { navController.navigate(Screen.SettingMedia) },
                        leadingContent = { CardGroupIcon(HugeIcons.Image02, containerColor = containerColor, contentColor = contentColor) },
                        supportingContent = { Text(stringResource(R.string.setting_page_media_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_page_media)) },
                    )
                    item(
                        onClick = { navController.navigate(Screen.SettingWeb) },
                        leadingContent = { CardGroupIcon(HugeIcons.ServerStack01, containerColor = containerColor, contentColor = contentColor) },
                        supportingContent = { Text(stringResource(R.string.setting_page_web_server_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_page_web_server)) },
                    )
                    item(
                        onClick = { navController.navigate(Screen.AssistantDetail(ASSISTANT_CREATE_ROUTE_KEY)) },
                        leadingContent = { CardGroupIcon(HugeIcons.Add01, containerColor = containerColor, contentColor = contentColor) },
                        supportingContent = { Text(stringResource(R.string.setting_page_assistant_create_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_page_assistant_create)) },
                    )
                }
            }

            item("data") {
                val storageState by produceState<Pair<Int, Long>?>(Pair(-1, 0L)) {
                    value = runCatching { filesManager.countChatFiles() }.getOrNull()
                }
                val containerColor = MaterialTheme.colorScheme.secondaryContainer
                val contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                CardGroup(
                    title = { Text(stringResource(R.string.setting_page_data)) },
                ) {
                    item(
                        onClick = { navController.navigate(Screen.SettingDataManagement) },
                        leadingContent = { CardGroupIcon(HugeIcons.Database02, containerColor = containerColor, contentColor = contentColor) },
                        supportingContent = {
                            val state = storageState
                            if (state == null || state.first < 0) {
                                Text(stringResource(R.string.setting_page_data_management_desc))
                            } else {
                                Text(
                                    stringResource(
                                        R.string.setting_page_chat_storage_desc,
                                        state.first,
                                        state.second / 1024 / 1024.0
                                    )
                                )
                            }
                        },
                        headlineContent = { Text(stringResource(R.string.setting_page_data_management)) },
                    )
                    item(
                        onClick = { navController.navigate(Screen.Stats) },
                        leadingContent = { CardGroupIcon(HugeIcons.ChartColumn, containerColor = containerColor, contentColor = contentColor) },
                        headlineContent = { Text(stringResource(R.string.setting_page_data_analytics)) },
                    )
                    item(
                        onClick = { navController.navigate(Screen.SettingAbout) },
                        leadingContent = { CardGroupIcon(HugeIcons.Clapping01, containerColor = containerColor, contentColor = contentColor) },
                        supportingContent = { Text(stringResource(R.string.setting_page_about_desc)) },
                        headlineContent = { Text(stringResource(R.string.setting_page_about)) },
                    )
                }
            }
        }
    }
}

@Composable
private fun AssistantInlineCandidateBox(
    profilesState: HermesProfilesUiState,
    settings: Settings,
    onSelectProfile: (HermesChatbotProfile) -> Unit,
    onSelectAssistant: (Assistant) -> Unit,
    onRefresh: () -> Unit,
    onOpenNetworkSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    val blankClickInteraction = remember { MutableInteractionSource() }
    val defaultAssistantName = stringResource(R.string.assistant_page_default_assistant)
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
            .height(SETTING_ASSISTANT_CANDIDATE_BOX_HEIGHT),
        shape = MaterialTheme.shapes.medium,
        color = CustomColors.listItemColors.containerColor,
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f)),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = blankClickInteraction,
                    indication = null,
                    onClick = onDismiss,
                ),
            contentAlignment = Alignment.TopStart,
        ) {
            when (profilesState) {
                HermesProfilesUiState.Loading -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(SETTING_ASSISTANT_CANDIDATE_ROW_HEIGHT)
                            .padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        LoadingIndicator(modifier = Modifier.size(20.dp))
                        Text(
                            text = stringResource(R.string.setting_page_assistant_loading),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                HermesProfilesUiState.NotConnected -> {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(SETTING_ASSISTANT_CANDIDATE_ROW_HEIGHT)
                                .padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(
                                imageVector = HugeIcons.Internet,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = stringResource(R.string.setting_page_assistant_not_connected),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(SETTING_ASSISTANT_CANDIDATE_ROW_HEIGHT)
                                .clip(MaterialTheme.shapes.medium)
                                .clickable(onClick = onOpenNetworkSettings)
                                .padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(
                                imageVector = HugeIcons.Internet,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                text = stringResource(R.string.setting_page_assistant_goto_network),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }

                is HermesProfilesUiState.Empty -> {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(SETTING_ASSISTANT_CANDIDATE_ROW_HEIGHT)
                                .padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.setting_page_assistant_empty),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(SETTING_ASSISTANT_CANDIDATE_ROW_HEIGHT)
                                .clip(MaterialTheme.shapes.medium)
                                .clickable(onClick = onRefresh)
                                .padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(
                                imageVector = HugeIcons.Refresh03,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                text = stringResource(R.string.setting_page_assistant_refresh),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }

                is HermesProfilesUiState.Error -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState()),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(SETTING_ASSISTANT_CANDIDATE_ROW_HEIGHT)
                                .padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(
                                imageVector = HugeIcons.Alert01,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.error,
                            )
                            Text(
                                text = profilesState.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(SETTING_ASSISTANT_CANDIDATE_ROW_HEIGHT)
                                .clip(MaterialTheme.shapes.medium)
                                .clickable(onClick = onRefresh)
                                .padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(
                                imageVector = HugeIcons.Refresh03,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                text = stringResource(R.string.chat_message_retry),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        if (profilesState.isAuthError) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(SETTING_ASSISTANT_CANDIDATE_ROW_HEIGHT)
                                    .clip(MaterialTheme.shapes.medium)
                                    .clickable(onClick = onOpenNetworkSettings)
                                    .padding(horizontal = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Icon(
                                    imageVector = HugeIcons.Internet,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                                Text(
                                    text = stringResource(R.string.setting_page_assistant_goto_network),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                }

                is HermesProfilesUiState.Ready -> {
                    val activeProfileKey = remember(settings, profilesState.provider.id) {
                        HermesProfileDirectory.activeProfileKey(settings, profilesState.provider)
                    }
                    val coveredAssistantIds = remember(settings.assistants, profilesState.provider.id, profilesState.profiles) {
                        profilesState.profiles.mapNotNull { profile ->
                            HermesProfileDirectory.findAssistantForProfile(
                                settings = settings,
                                providerId = profilesState.provider.id,
                                profile = profile,
                            )?.id
                        }.toSet()
                    }
                    val extraAssistants = remember(settings, coveredAssistantIds) {
                        dedupeHermesProfileAssistants(settings).settings.assistants
                            .filter { it.id !in coveredAssistantIds }
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState()),
                    ) {
                        profilesState.profiles.forEach { profile ->
                            val selected = activeProfileKey != null && profile.profileKey == activeProfileKey
                            val mappedAssistant = remember(settings.assistants, profilesState.provider.id, profile.profileKey) {
                                HermesProfileDirectory.findAssistantForProfile(
                                    settings = settings,
                                    providerId = profilesState.provider.id,
                                    profile = profile,
                                )
                            }
                            val avatar = mappedAssistant?.avatar ?: Avatar.Dummy
                            val displayName = mappedAssistant?.name?.takeIf { it.isNotBlank() } ?: profile.chatbotName
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(SETTING_ASSISTANT_CANDIDATE_ROW_HEIGHT)
                                    .clip(MaterialTheme.shapes.medium)
                                    .clickable { onSelectProfile(profile) }
                                    .padding(horizontal = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                UIAvatar(
                                    name = displayName,
                                    value = avatar,
                                    shape = CircleShape,
                                    modifier = Modifier.size(32.dp),
                                    onClick = { onSelectProfile(profile) },
                                )
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(1.dp),
                                ) {
                                    Text(
                                        text = displayName,
                                        style = MaterialTheme.typography.titleSmallEmphasized,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = profile.profileName,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (selected) {
                                    Icon(
                                        imageVector = HugeIcons.Tick01,
                                        contentDescription = stringResource(R.string.setting_page_assistant_selected),
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                        extraAssistants.forEach { assistant ->
                            val selected = assistant.id == settings.assistantId
                            val displayName = resolveAssistantDisplayName(
                                assistant = assistant,
                                fallbackDefaultName = defaultAssistantName,
                            )
                            val subtitle = assistant.hermesProfileName?.takeIf { it.isNotBlank() }
                                ?: stringResource(R.string.assistant_create_local_label)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(SETTING_ASSISTANT_CANDIDATE_ROW_HEIGHT)
                                    .clip(MaterialTheme.shapes.medium)
                                    .clickable { onSelectAssistant(assistant) }
                                    .padding(horizontal = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                UIAvatar(
                                    name = displayName,
                                    value = assistant.avatar,
                                    shape = CircleShape,
                                    modifier = Modifier.size(32.dp),
                                    onClick = { onSelectAssistant(assistant) },
                                )
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(1.dp),
                                ) {
                                    Text(
                                        text = displayName,
                                        style = MaterialTheme.typography.titleSmallEmphasized,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = subtitle,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (selected) {
                                    Icon(
                                        imageVector = HugeIcons.Tick01,
                                        contentDescription = stringResource(R.string.setting_page_assistant_selected),
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProviderConfigWarningCard(onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .background(MaterialTheme.colorScheme.error, MaterialShapes.Cookie9Sided.toShape()),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = HugeIcons.Alert01,
                        contentDescription = null,
                        modifier = Modifier.size(28.dp),
                        tint = MaterialTheme.colorScheme.onError,
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.setting_page_config_api_title),
                        style = MaterialTheme.typography.titleMediumEmphasized,
                    )
                    Text(
                        text = stringResource(R.string.setting_page_config_api_desc),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            Button(
                onClick = onClick,
                modifier = Modifier.align(Alignment.End),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                ),
            ) {
                Text(stringResource(R.string.setting_page_config))
            }
        }
    }
}

package me.rerere.rikkahub.ui.pages.assistant

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Alert01
import me.rerere.hugeicons.stroke.Brain02
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.Code
import me.rerere.hugeicons.stroke.Internet
import me.rerere.hugeicons.stroke.LookTop
import me.rerere.hugeicons.stroke.McpServer
import me.rerere.hugeicons.stroke.Message02
import me.rerere.hugeicons.stroke.Puzzle
import me.rerere.hugeicons.stroke.Refresh03
import me.rerere.hugeicons.stroke.Settings03
import me.rerere.hugeicons.stroke.Tick01
import me.rerere.hugeicons.stroke.Wrench01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.getCurrentAssistant
import me.rerere.rikkahub.data.hermes.HermesChatbotProfile
import me.rerere.rikkahub.data.hermes.HermesProfileDirectory
import me.rerere.rikkahub.data.model.Avatar
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.UIAvatar
import me.rerere.rikkahub.ui.components.ui.cardGroupItemShape
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantBasicContent
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantDetailVM
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantExtensionsContent
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantLocalToolContent
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantMcpContent
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantMemoryContent
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantPromptContent
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantRequestContent
import me.rerere.rikkahub.ui.theme.CustomColors
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf
import kotlin.uuid.Uuid

private enum class FlattenedAssistantSection(
    @param:StringRes val labelRes: Int,
    val icon: ImageVector,
) {
    BASIC(R.string.assistant_page_tab_basic, HugeIcons.Settings03),
    PROMPT(R.string.assistant_page_tab_prompt, HugeIcons.Message02),
    EXTENSIONS(R.string.assistant_page_tab_extensions, HugeIcons.Puzzle),
    MEMORY(R.string.assistant_page_tab_memory, HugeIcons.Brain02),
    MCP(R.string.assistant_page_tab_mcp, HugeIcons.McpServer),
    LOCAL_TOOLS(R.string.assistant_page_tab_local_tools, HugeIcons.Wrench01),
    REQUEST(R.string.assistant_page_tab_request, HugeIcons.Code),
}

@Composable
fun AssistantSheet(
    onDismiss: () -> Unit,
    vm: AssistantVM = koinViewModel(),
) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val profilesState by vm.profilesState.collectAsStateWithLifecycle()
    val navController = LocalNavController.current
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )

    LaunchedEffect(Unit) {
        vm.refreshProfiles()
    }

    val currentAssistant = remember(settings) { settings.getCurrentAssistant() }
    val isRefreshing = profilesState is HermesProfilesUiState.Loading ||
        (profilesState as? HermesProfilesUiState.Ready)?.refreshing == true

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.92f),
        ) {
            // 顶部标题栏
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 8.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.setting_page_assistant),
                        style = MaterialTheme.typography.titleLargeEmphasized,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = stringResource(R.string.setting_page_assistant_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(
                    onClick = { vm.refreshProfiles() },
                    enabled = !isRefreshing,
                ) {
                    Icon(
                        imageVector = HugeIcons.Refresh03,
                        contentDescription = stringResource(R.string.assistant_sheet_refresh),
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = HugeIcons.Cancel01,
                        contentDescription = stringResource(R.string.assistant_sheet_close),
                    )
                }
            }

            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                val isWide = maxWidth >= 600.dp
                if (isWide) {
                    Row(modifier = Modifier.fillMaxSize()) {
                        HermesProfileListPane(
                            state = profilesState,
                            settings = settings,
                            onSelectProfile = { vm.selectHermesProfile(it) },
                            onRefresh = { vm.refreshProfiles() },
                            onOpenNetworkSettings = {
                                onDismiss()
                                navController.navigate(Screen.SettingPreferencesNetwork)
                            },
                            modifier = Modifier
                                .weight(0.42f)
                                .fillMaxHeight()
                                .padding(horizontal = 16.dp, vertical = 4.dp),
                            fillHeightList = true,
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .width(1.dp)
                                .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                        )
                        AssistantFlattenedSettingsPanel(
                            assistantId = currentAssistant.id,
                            onBeforeNavigate = onDismiss,
                            modifier = Modifier
                                .weight(0.58f)
                                .fillMaxHeight(),
                        )
                    }
                } else {
                    Column(modifier = Modifier.fillMaxSize()) {
                        HermesProfileListPane(
                            state = profilesState,
                            settings = settings,
                            onSelectProfile = { vm.selectHermesProfile(it) },
                            onRefresh = { vm.refreshProfiles() },
                            onOpenNetworkSettings = {
                                onDismiss()
                                navController.navigate(Screen.SettingPreferencesNetwork)
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp),
                            fillHeightList = false,
                        )

                        HorizontalDivider(
                            modifier = Modifier.padding(top = 12.dp, bottom = 8.dp),
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                        )

                        AssistantFlattenedSettingsPanel(
                            assistantId = currentAssistant.id,
                            onBeforeNavigate = onDismiss,
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HermesProfileListPane(
    state: HermesProfilesUiState,
    settings: Settings,
    onSelectProfile: (HermesChatbotProfile) -> Unit,
    onRefresh: () -> Unit,
    onOpenNetworkSettings: () -> Unit,
    fillHeightList: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.assistant_sheet_hermes_section_title),
            style = MaterialTheme.typography.titleSmallEmphasized,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 4.dp),
        )

        when (state) {
            HermesProfilesUiState.Loading -> {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.extraLarge,
                    color = CustomColors.listItemColors.containerColor,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 20.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        LoadingIndicator(modifier = Modifier.size(28.dp))
                        Text(
                            text = stringResource(R.string.assistant_sheet_loading),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            HermesProfilesUiState.NotConnected -> {
                HermesStateCard(
                    icon = HugeIcons.Internet,
                    title = stringResource(R.string.assistant_sheet_not_connected_title),
                    description = stringResource(R.string.assistant_sheet_not_connected_desc),
                    isError = false,
                    primaryLabel = stringResource(R.string.assistant_sheet_goto_network),
                    onPrimaryClick = onOpenNetworkSettings,
                )
            }

            is HermesProfilesUiState.Empty -> {
                HermesStateCard(
                    icon = HugeIcons.LookTop,
                    title = stringResource(R.string.assistant_sheet_empty_title),
                    description = stringResource(R.string.assistant_sheet_empty_desc),
                    isError = false,
                    primaryLabel = stringResource(R.string.assistant_sheet_refresh),
                    onPrimaryClick = onRefresh,
                )
            }

            is HermesProfilesUiState.Error -> {
                HermesStateCard(
                    icon = HugeIcons.Alert01,
                    title = stringResource(R.string.assistant_sheet_error_title),
                    description = state.message,
                    isError = true,
                    primaryLabel = stringResource(R.string.chat_message_retry),
                    onPrimaryClick = onRefresh,
                    secondaryLabel = if (state.isAuthError) {
                        stringResource(R.string.assistant_sheet_goto_network)
                    } else {
                        null
                    },
                    onSecondaryClick = if (state.isAuthError) onOpenNetworkSettings else null,
                )
            }

            is HermesProfilesUiState.Ready -> {
                val activeProfileKey = remember(settings, state.provider.id) {
                    HermesProfileDirectory.activeProfileKey(settings, state.provider)
                }
                val listModifier = if (fillHeightList) {
                    Modifier
                        .fillMaxWidth()
                        .weight(1f)
                } else {
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 220.dp)
                }
                LazyColumn(
                    modifier = listModifier,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    contentPadding = PaddingValues(bottom = 4.dp),
                ) {
                    itemsIndexed(
                        items = state.profiles,
                        key = { _, item -> item.profileKey },
                    ) { index, item ->
                        val selected = activeProfileKey != null && item.profileKey == activeProfileKey
                        HermesProfileRow(
                            profile = item,
                            selected = selected,
                            shape = cardGroupItemShape(index, state.profiles.size),
                            onClick = { onSelectProfile(item) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HermesProfileRow(
    profile: HermesChatbotProfile,
    selected: Boolean,
    shape: androidx.compose.ui.graphics.Shape,
    onClick: () -> Unit,
) {
    // 选中态仅保留右侧勾选标记，行底色统一中性色（勾选或高亮二选一，不同时使用）
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .clickable(onClick = onClick),
        shape = shape,
        color = CustomColors.listItemColors.containerColor,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            UIAvatar(
                name = profile.chatbotName,
                value = Avatar.Dummy,
                shape = CircleShape,
                modifier = Modifier.size(40.dp),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = profile.chatbotName,
                    style = MaterialTheme.typography.titleMediumEmphasized,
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
                    contentDescription = stringResource(R.string.assistant_sheet_selected),
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun HermesStateCard(
    icon: ImageVector,
    title: String,
    description: String,
    isError: Boolean,
    primaryLabel: String,
    onPrimaryClick: () -> Unit,
    secondaryLabel: String? = null,
    onSecondaryClick: (() -> Unit)? = null,
) {
    val containerColor = if (isError) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        CustomColors.listItemColors.containerColor
    }
    val contentColor = if (isError) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    val subColor = if (isError) {
        MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.85f)
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        color = containerColor,
        contentColor = contentColor,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp),
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmallEmphasized,
                        color = contentColor,
                    )
                    Text(
                        text = description,
                        style = MaterialTheme.typography.bodySmall,
                        color = subColor,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (secondaryLabel != null && onSecondaryClick != null) {
                    TextButton(onClick = onSecondaryClick) {
                        Text(secondaryLabel)
                    }
                }
                if (isError) {
                    Button(
                        onClick = onPrimaryClick,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError,
                        ),
                    ) {
                        Text(primaryLabel)
                    }
                } else {
                    FilledTonalButton(onClick = onPrimaryClick) {
                        Text(primaryLabel)
                    }
                }
            }
        }
    }
}

@Composable
internal fun AssistantFlattenedSettingsPanel(
    assistantId: Uuid,
    onBeforeNavigate: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val detailVm: AssistantDetailVM = koinViewModel(
        parameters = { parametersOf(assistantId.toString()) },
    )
    LaunchedEffect(assistantId) {
        detailVm.bindAssistant(assistantId)
    }

    val assistant by detailVm.assistant.collectAsStateWithLifecycle()
    val settings by detailVm.settings.collectAsStateWithLifecycle()
    val providers by detailVm.providers.collectAsStateWithLifecycle()
    val tags by detailVm.tags.collectAsStateWithLifecycle()
    val workspaces by detailVm.workspaces.collectAsStateWithLifecycle()
    val mcpServerConfigs by detailVm.mcpServerConfigs.collectAsStateWithLifecycle()
    val skills by detailVm.skills.collectAsStateWithLifecycle()
    val memories by detailVm.memories.collectAsStateWithLifecycle()
    val consolidation by detailVm.memoryConsolidation.collectAsStateWithLifecycle()

    var selectedSection by rememberSaveable { mutableStateOf(FlattenedAssistantSection.BASIC) }
    val assistantDisplayName = assistant.name.ifBlank { stringResource(R.string.assistant_page_default_assistant) }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.assistant_sheet_settings_section_title, assistantDisplayName),
            style = MaterialTheme.typography.titleSmallEmphasized,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 20.dp),
        )

        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(FlattenedAssistantSection.entries, key = { it.name }) { section ->
                val selected = section == selectedSection
                FilterChip(
                    selected = selected,
                    onClick = { selectedSection = section },
                    label = { Text(stringResource(section.labelRes)) },
                    leadingIcon = {
                        Icon(
                            imageVector = section.icon,
                            contentDescription = null,
                            modifier = Modifier.size(FilterChipDefaults.IconSize),
                        )
                    },
                    shape = CircleShape,
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        ) {
            key(assistant.id) {
                when (selectedSection) {
                    FlattenedAssistantSection.BASIC -> AssistantBasicContent(
                        innerPadding = PaddingValues(top = 4.dp),
                        assistant = assistant,
                        providers = providers,
                        tags = tags,
                        workspaces = workspaces,
                        onUpdate = { detailVm.update(it) },
                        vm = detailVm,
                    )

                    FlattenedAssistantSection.PROMPT -> AssistantPromptContent(
                        innerPadding = PaddingValues(top = 4.dp),
                        assistant = assistant,
                        settings = settings,
                        onUpdate = { detailVm.update(it) },
                    )

                    FlattenedAssistantSection.EXTENSIONS -> AssistantExtensionsContent(
                        assistant = assistant,
                        settings = settings,
                        skills = skills,
                        onUpdateAssistant = { detailVm.update(it) },
                        onBeforeNavigate = onBeforeNavigate,
                    )

                    FlattenedAssistantSection.MEMORY -> AssistantMemoryContent(
                        assistant = assistant,
                        memories = memories,
                        consolidation = consolidation,
                        memoryId = detailVm.memoryId,
                        onOrganizeMemory = { detailVm.organizeMemory() },
                        onDeleteMemory = { detailVm.deleteMemory(it) },
                        onUpdateAssistant = { detailVm.update(it) },
                        onBeforeNavigate = onBeforeNavigate,
                    )

                    FlattenedAssistantSection.MCP -> AssistantMcpContent(
                        assistant = assistant,
                        mcpServerConfigs = mcpServerConfigs,
                        onUpdateAssistant = { detailVm.update(it) },
                        onBeforeNavigate = onBeforeNavigate,
                    )

                    FlattenedAssistantSection.LOCAL_TOOLS -> AssistantLocalToolContent(
                        innerPadding = PaddingValues(top = 4.dp),
                        assistant = assistant,
                        onUpdate = { detailVm.update(it) },
                        onBeforeNavigate = onBeforeNavigate,
                    )

                    FlattenedAssistantSection.REQUEST -> AssistantRequestContent(
                        innerPadding = PaddingValues(top = 4.dp),
                        assistant = assistant,
                        onUpdate = { detailVm.update(it) },
                    )
                }
            }
        }
    }
}

/**
 * 供未修改范围内的旧入口（如 `AssistantPicker`）触发 `Screen.AssistantDetail(id)` 时使用的单层摊平页，
 * 不再经过二级菜单跳转。
 */
@Composable
fun AssistantFlattenedDetailPage(id: String) {
    val parsedId = remember(id) { runCatching { Uuid.parse(id) }.getOrNull() }
    val detailVm: AssistantDetailVM = koinViewModel(
        parameters = { parametersOf(id) },
    )
    val assistant by detailVm.assistant.collectAsStateWithLifecycle()
    val name = assistant.name.ifBlank { stringResource(R.string.assistant_page_default_assistant) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = name,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = { BackButton() },
                colors = CustomColors.topBarColors,
            )
        },
        containerColor = CustomColors.topBarColors.containerColor,
    ) { innerPadding ->
        AssistantFlattenedSettingsPanel(
            assistantId = parsedId ?: assistant.id,
            onBeforeNavigate = {},
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        )
    }
}

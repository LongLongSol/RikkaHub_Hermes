package me.rerere.rikkahub.ui.pages.assistant

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Brain02
import me.rerere.hugeicons.stroke.Code
import me.rerere.hugeicons.stroke.McpServer
import me.rerere.hugeicons.stroke.Message02
import me.rerere.hugeicons.stroke.Puzzle
import me.rerere.hugeicons.stroke.Settings03
import me.rerere.hugeicons.stroke.Wrench01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.DEFAULT_ASSISTANT_ID
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantBasicContent
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantBasicPage
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantDetailVM
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantExtensionsContent
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantExtensionsPage
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantLocalToolContent
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantMcpContent
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantMemoryContent
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantPromptContent
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantPromptPage
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantRequestContent
import me.rerere.rikkahub.ui.theme.CustomColors
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf
import kotlin.uuid.Uuid

enum class AssistantSettingDestination(val routePrefix: String) {
    BASIC("basic:"),
    PROMPT("prompt:"),
    EXTENSIONS("extensions:"),
}

fun assistantDetailRouteKey(
    destination: AssistantSettingDestination,
    assistantId: String,
): String = "${destination.routePrefix}${assistantId.ifBlank { DEFAULT_ASSISTANT_ID.toString() }}"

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

/**
 * `Screen.AssistantDetail(id)` 路由入口：
 * - 带 `basic:` / `prompt:` / `extensions:` 前缀时，进入设置页摊平后的对应独立设置页；
 * - 其余纯 UUID（如 `AssistantPicker` 旧入口）进入单层摊平详情页。
 */
@Composable
fun AssistantFlattenedDetailPage(id: String) {
    when {
        id.startsWith(AssistantSettingDestination.BASIC.routePrefix) -> {
            AssistantBasicPage(
                id = id.removePrefix(AssistantSettingDestination.BASIC.routePrefix)
                    .ifBlank { DEFAULT_ASSISTANT_ID.toString() },
            )
        }

        id.startsWith(AssistantSettingDestination.PROMPT.routePrefix) -> {
            AssistantPromptPage(
                id = id.removePrefix(AssistantSettingDestination.PROMPT.routePrefix)
                    .ifBlank { DEFAULT_ASSISTANT_ID.toString() },
            )
        }

        id.startsWith(AssistantSettingDestination.EXTENSIONS.routePrefix) -> {
            AssistantExtensionsPage(
                id = id.removePrefix(AssistantSettingDestination.EXTENSIONS.routePrefix)
                    .ifBlank { DEFAULT_ASSISTANT_ID.toString() },
            )
        }

        else -> {
            AssistantLegacyFlattenedDetailPage(id)
        }
    }
}

@Composable
private fun AssistantLegacyFlattenedDetailPage(id: String) {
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
            detailVm = detailVm,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        )
    }
}

@Composable
private fun AssistantFlattenedSettingsPanel(
    assistantId: Uuid,
    detailVm: AssistantDetailVM,
    modifier: Modifier = Modifier,
) {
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

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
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
                    )

                    FlattenedAssistantSection.MEMORY -> AssistantMemoryContent(
                        assistant = assistant,
                        memories = memories,
                        consolidation = consolidation,
                        memoryId = detailVm.memoryId,
                        onOrganizeMemory = { detailVm.organizeMemory() },
                        onDeleteMemory = { detailVm.deleteMemory(it) },
                        onUpdateAssistant = { detailVm.update(it) },
                    )

                    FlattenedAssistantSection.MCP -> AssistantMcpContent(
                        assistant = assistant,
                        mcpServerConfigs = mcpServerConfigs,
                        onUpdateAssistant = { detailVm.update(it) },
                    )

                    FlattenedAssistantSection.LOCAL_TOOLS -> AssistantLocalToolContent(
                        innerPadding = PaddingValues(top = 4.dp),
                        assistant = assistant,
                        onUpdate = { detailVm.update(it) },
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

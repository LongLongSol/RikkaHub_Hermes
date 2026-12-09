package me.rerere.rikkahub.ui.pages.assistant

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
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
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.datastore.DEFAULT_ASSISTANT_ID
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantCreatePage
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantDetailVM
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantExtensionsPage
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantGeneralPage
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantLocalToolPage
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantMcpPage
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantMemoryPage
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantPromptPage
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantRequestPage
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.utils.plus
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf

private const val LEGACY_BASIC_ROUTE_PREFIX = "basic:"
const val ASSISTANT_CREATE_ROUTE_KEY = "create:"

enum class AssistantSettingDestination(
    val routePrefix: String,
    @param:StringRes val titleRes: Int,
    @param:StringRes val descRes: Int,
    val icon: ImageVector,
) {
    GENERAL(
        routePrefix = "general:",
        titleRes = R.string.setting_page_assistant_general,
        descRes = R.string.setting_page_assistant_general_desc,
        icon = HugeIcons.Settings03,
    ),
    PROMPT(
        routePrefix = "prompt:",
        titleRes = R.string.setting_page_assistant_prompt,
        descRes = R.string.setting_page_assistant_prompt_desc,
        icon = HugeIcons.Message02,
    ),
    EXTENSIONS(
        routePrefix = "extensions:",
        titleRes = R.string.setting_page_assistant_extensions,
        descRes = R.string.setting_page_assistant_extensions_desc,
        icon = HugeIcons.Puzzle,
    ),
    MEMORY(
        routePrefix = "memory:",
        titleRes = R.string.setting_page_assistant_memory,
        descRes = R.string.setting_page_assistant_memory_desc,
        icon = HugeIcons.Brain02,
    ),
    MCP(
        routePrefix = "mcp:",
        titleRes = R.string.setting_page_assistant_mcp,
        descRes = R.string.setting_page_assistant_mcp_desc,
        icon = HugeIcons.McpServer,
    ),
    LOCAL_TOOLS(
        routePrefix = "local_tools:",
        titleRes = R.string.setting_page_assistant_local_tools,
        descRes = R.string.setting_page_assistant_local_tools_desc,
        icon = HugeIcons.Wrench01,
    ),
    REQUEST(
        routePrefix = "request:",
        titleRes = R.string.setting_page_assistant_request,
        descRes = R.string.setting_page_assistant_request_desc,
        icon = HugeIcons.Code,
    ),
}

fun assistantDetailRouteKey(
    destination: AssistantSettingDestination,
    assistantId: String,
): String = "${destination.routePrefix}${assistantId.ifBlank { DEFAULT_ASSISTANT_ID.toString() }}"

/**
 * `Screen.AssistantDetail(id)` 路由分发：
 * - 带对应分段前缀时，直接进入该分段的独立导航页面；
 * - 其余纯 UUID 进入分段导航目录页，点击后同样跳往对应独立导航页面。
 */
@Composable
fun AssistantFlattenedDetailPage(id: String) {
    when {
        id.startsWith(ASSISTANT_CREATE_ROUTE_KEY) -> {
            AssistantCreatePage()
        }

        id.startsWith(AssistantSettingDestination.GENERAL.routePrefix) -> {
            AssistantGeneralPage(
                id = id.removePrefix(AssistantSettingDestination.GENERAL.routePrefix)
                    .ifBlank { DEFAULT_ASSISTANT_ID.toString() },
            )
        }

        id.startsWith(LEGACY_BASIC_ROUTE_PREFIX) -> {
            AssistantGeneralPage(
                id = id.removePrefix(LEGACY_BASIC_ROUTE_PREFIX)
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

        id.startsWith(AssistantSettingDestination.MEMORY.routePrefix) -> {
            AssistantMemoryPage(
                id = id.removePrefix(AssistantSettingDestination.MEMORY.routePrefix)
                    .ifBlank { DEFAULT_ASSISTANT_ID.toString() },
            )
        }

        id.startsWith(AssistantSettingDestination.MCP.routePrefix) -> {
            AssistantMcpPage(
                id = id.removePrefix(AssistantSettingDestination.MCP.routePrefix)
                    .ifBlank { DEFAULT_ASSISTANT_ID.toString() },
            )
        }

        id.startsWith(AssistantSettingDestination.LOCAL_TOOLS.routePrefix) -> {
            AssistantLocalToolPage(
                id = id.removePrefix(AssistantSettingDestination.LOCAL_TOOLS.routePrefix)
                    .ifBlank { DEFAULT_ASSISTANT_ID.toString() },
            )
        }

        id.startsWith(AssistantSettingDestination.REQUEST.routePrefix) -> {
            AssistantRequestPage(
                id = id.removePrefix(AssistantSettingDestination.REQUEST.routePrefix)
                    .ifBlank { DEFAULT_ASSISTANT_ID.toString() },
            )
        }

        else -> {
            AssistantSectionHubPage(id)
        }
    }
}

@Composable
private fun AssistantSectionHubPage(id: String) {
    val navController = LocalNavController.current
    val normalizedId = id.ifBlank { DEFAULT_ASSISTANT_ID.toString() }
    val detailVm: AssistantDetailVM = koinViewModel(
        parameters = { parametersOf(normalizedId) },
    )
    val assistant by detailVm.assistant.collectAsStateWithLifecycle()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val assistantName = assistant.name.ifBlank {
        stringResource(R.string.assistant_page_default_assistant)
    }

    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = {
                    Text(
                        text = assistantName,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = CustomColors.topBarColors.containerColor,
    ) { innerPadding ->
        val containerColor = MaterialTheme.colorScheme.tertiaryContainer
        val contentColor = MaterialTheme.colorScheme.onTertiaryContainer
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = innerPadding + PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item("sections") {
                CardGroup {
                    AssistantSettingDestination.entries.forEach { destination ->
                        item(
                            onClick = {
                                navController.navigate(
                                    Screen.AssistantDetail(
                                        assistantDetailRouteKey(destination, assistant.id.toString()),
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
                            headlineContent = { Text(stringResource(destination.titleRes)) },
                            supportingContent = { Text(stringResource(destination.descRes)) },
                        )
                    }
                }
            }
        }
    }
}

package me.rerere.rikkahub.ui.pages.assistant.detail

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.McpServer
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.ai.mcp.McpServerConfig
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.ui.components.ai.ExtensionEmptyState
import me.rerere.rikkahub.ui.components.ai.McpPicker
import me.rerere.rikkahub.ui.context.LocalNavController

@Composable
internal fun AssistantMcpContent(
    assistant: Assistant,
    mcpServerConfigs: List<McpServerConfig>,
    onUpdateAssistant: (Assistant) -> Unit,
    innerPadding: PaddingValues = PaddingValues(0.dp),
    onBeforeNavigate: () -> Unit = {},
) {
    val navController = LocalNavController.current
    if (mcpServerConfigs.none { it.commonOptions.enable }) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            ExtensionEmptyState(
                message = stringResource(R.string.setting_mcp_page_no_mcp_servers_found),
                buttonText = stringResource(R.string.mcp_picker_title),
                onAction = {
                    onBeforeNavigate()
                    navController.navigate(Screen.SettingMcp)
                },
                icon = HugeIcons.McpServer,
            )
        }
        return
    }

    val layoutDirection = LocalLayoutDirection.current
    McpPicker(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = innerPadding.calculateStartPadding(layoutDirection) + 16.dp,
            top = innerPadding.calculateTopPadding() + 8.dp,
            end = innerPadding.calculateEndPadding(layoutDirection) + 16.dp,
            bottom = innerPadding.calculateBottomPadding() + 16.dp,
        ),
        colors = ListItemDefaults.segmentedColors(
            containerColor = MaterialTheme.colorScheme.surfaceBright,
        ),
        assistant = assistant,
        servers = mcpServerConfigs,
        onUpdateAssistant = onUpdateAssistant,
    )
}

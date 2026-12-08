package me.rerere.rikkahub.ui.pages.assistant.detail

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.skills.SkillMetadata
import me.rerere.rikkahub.ui.components.ai.ExtensionEmptyState
import me.rerere.rikkahub.ui.components.ai.LorebooksContent
import me.rerere.rikkahub.ui.components.ai.ModeInjectionsContent
import me.rerere.rikkahub.ui.components.ai.QuickMessagesContent
import me.rerere.rikkahub.ui.components.ai.SkillsContent
import me.rerere.rikkahub.ui.components.ui.ExtensionTab
import me.rerere.rikkahub.ui.components.ui.PagerTabs
import me.rerere.rikkahub.ui.context.LocalNavController

@Composable
internal fun AssistantExtensionsContent(
    assistant: Assistant,
    settings: Settings,
    skills: List<SkillMetadata>,
    onUpdateAssistant: (Assistant) -> Unit,
    innerPadding: PaddingValues = PaddingValues(0.dp),
    onBeforeNavigate: () -> Unit = {},
) {
    val navController = LocalNavController.current
    val pagerState = rememberPagerState { ExtensionTab.entries.size }
    val listPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
    val listColors = ListItemDefaults.segmentedColors(
        containerColor = MaterialTheme.colorScheme.surfaceBright,
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(innerPadding)
    ) {
        PagerTabs(
            pagerState = pagerState,
            tabs = ExtensionTab.entries,
            modifier = Modifier.padding(bottom = 4.dp),
            contentPadding = PaddingValues(horizontal = 16.dp),
        )

        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        ) { page ->
            when (page) {
                0 -> {
                    if (settings.quickMessages.isEmpty()) {
                        ExtensionEmptyState(
                            message = stringResource(R.string.assistant_extensions_page_empty_quick_messages),
                            buttonText = stringResource(R.string.assistant_extensions_page_goto_extensions),
                            onAction = {
                                onBeforeNavigate()
                                navController.navigate(Screen.QuickMessages)
                            },
                            icon = ExtensionTab.QUICK_MESSAGES.icon,
                        )
                    } else {
                        QuickMessagesContent(
                            contentPadding = listPadding,
                            colors = listColors,
                            quickMessages = settings.quickMessages,
                            selectedIds = assistant.quickMessageIds,
                            onToggle = { quickMessageId, checked ->
                                val newIds = if (checked) assistant.quickMessageIds + quickMessageId
                                else assistant.quickMessageIds - quickMessageId
                                onUpdateAssistant(assistant.copy(quickMessageIds = newIds))
                            },
                            onManage = {
                                onBeforeNavigate()
                                navController.navigate(Screen.QuickMessages)
                            },
                        )
                    }
                }

                1 -> {
                    if (settings.modeInjections.isEmpty()) {
                        ExtensionEmptyState(
                            message = stringResource(R.string.assistant_extensions_page_empty_mode_injections),
                            buttonText = stringResource(R.string.assistant_extensions_page_goto_prompts),
                            onAction = {
                                onBeforeNavigate()
                                navController.navigate(Screen.Prompts)
                            },
                            icon = ExtensionTab.MODE_INJECTIONS.icon,
                        )
                    } else {
                        ModeInjectionsContent(
                            contentPadding = listPadding,
                            colors = listColors,
                            modeInjections = settings.modeInjections,
                            selectedIds = assistant.modeInjectionIds,
                            onToggle = { injId, checked ->
                                val newIds = if (checked) assistant.modeInjectionIds + injId
                                else assistant.modeInjectionIds - injId
                                onUpdateAssistant(assistant.copy(modeInjectionIds = newIds))
                            },
                            onManage = {
                                onBeforeNavigate()
                                navController.navigate(Screen.Prompts)
                            },
                        )
                    }
                }

                2 -> {
                    if (settings.lorebooks.isEmpty()) {
                        ExtensionEmptyState(
                            message = stringResource(R.string.assistant_extensions_page_empty_lorebooks),
                            buttonText = stringResource(R.string.assistant_extensions_page_goto_prompts),
                            onAction = {
                                onBeforeNavigate()
                                navController.navigate(Screen.Prompts)
                            },
                            icon = ExtensionTab.LOREBOOKS.icon,
                        )
                    } else {
                        LorebooksContent(
                            contentPadding = listPadding,
                            colors = listColors,
                            lorebooks = settings.lorebooks,
                            selectedIds = assistant.lorebookIds,
                            onToggle = { injId, checked ->
                                val newIds = if (checked) assistant.lorebookIds + injId
                                else assistant.lorebookIds - injId
                                onUpdateAssistant(assistant.copy(lorebookIds = newIds))
                            },
                            onManage = {
                                onBeforeNavigate()
                                navController.navigate(Screen.Prompts)
                            },
                        )
                    }
                }

                3 -> {
                    if (skills.isEmpty()) {
                        ExtensionEmptyState(
                            message = stringResource(R.string.assistant_extensions_page_empty_skills),
                            buttonText = stringResource(R.string.assistant_extensions_page_goto_extensions),
                            onAction = {
                                onBeforeNavigate()
                                navController.navigate(Screen.Skills)
                            },
                            icon = ExtensionTab.SKILLS.icon,
                        )
                    } else {
                        SkillsContent(
                            contentPadding = listPadding,
                            colors = listColors,
                            skills = skills,
                            enabledSkills = assistant.enabledSkills,
                            onToggle = { name, checked ->
                                val newSkills = if (checked) assistant.enabledSkills + name
                                else assistant.enabledSkills - name
                                onUpdateAssistant(assistant.copy(enabledSkills = newSkills))
                            },
                            onManage = {
                                onBeforeNavigate()
                                navController.navigate(Screen.Skills)
                            },
                        )
                    }
                }
            }
        }
    }
}

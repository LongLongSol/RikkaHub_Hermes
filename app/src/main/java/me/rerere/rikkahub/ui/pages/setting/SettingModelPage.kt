package me.rerere.rikkahub.ui.pages.setting

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import me.rerere.ai.provider.ModelType
import me.rerere.ai.provider.providers.hermes.HermesGateway
import me.rerere.ai.provider.providers.hermes.HermesModelOptionsResult
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.AiBrain01
import me.rerere.hugeicons.stroke.AiEditing
import me.rerere.hugeicons.stroke.Brain02
import me.rerere.hugeicons.stroke.BubbleChat
import me.rerere.hugeicons.stroke.Refresh01
import me.rerere.hugeicons.stroke.ScanText
import me.rerere.hugeicons.stroke.ServerStack01
import me.rerere.hugeicons.stroke.Translate
import me.rerere.hugeicons.stroke.Zap
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.getCurrentAssistant
import me.rerere.rikkahub.data.hermes.resolveHermesTarget
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.hermesModelKey
import me.rerere.rikkahub.data.model.isHermesAssistant
import me.rerere.rikkahub.data.model.providersForAssistant
import me.rerere.rikkahub.ui.components.ai.HermesModelFavoritesStore
import me.rerere.rikkahub.ui.components.ai.ModelField
import me.rerere.rikkahub.ui.components.ai.ModelListSheet
import me.rerere.rikkahub.ui.components.ai.ModelListState
import me.rerere.rikkahub.ui.components.ai.ReasoningButton
import me.rerere.rikkahub.ui.components.ai.hermesModelOptionsCacheKey
import me.rerere.rikkahub.ui.components.ai.hermesReasoningEffortCacheKey
import me.rerere.rikkahub.ui.components.ai.rememberModelListState
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.CardGroupScope
import me.rerere.rikkahub.ui.components.ui.LoadingCoordinator
import me.rerere.rikkahub.ui.components.ui.PagerTab
import me.rerere.rikkahub.ui.components.ui.PagerTabs
import me.rerere.rikkahub.ui.components.ui.RegionLoading
import me.rerere.rikkahub.ui.components.ui.SkeletonCardGroupPlaceholder
import me.rerere.rikkahub.ui.components.ui.switchItem
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.theme.CustomColors
import okhttp3.OkHttpClient
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject

private enum class ModelSettingTab(
    override val icon: ImageVector,
    @param:StringRes private val labelRes: Int,
) : PagerTab {
    MODEL(HugeIcons.AiBrain01, R.string.setting_model_page_tab_model),
    PROMPT(HugeIcons.AiEditing, R.string.setting_model_page_tab_prompt);

    override val label: String
        @Composable get() = stringResource(labelRes)
}

@Composable
fun SettingModelPage(vm: SettingVM = koinViewModel()) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val pagerState = rememberPagerState { ModelSettingTab.entries.size }

    Scaffold(
        containerColor = CustomColors.topBarColors.containerColor,
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(R.string.setting_model_page_title)) },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = innerPadding.calculateTopPadding())
        ) {
            PagerTabs(
                pagerState = pagerState,
                tabs = ModelSettingTab.entries,
                modifier = Modifier.padding(bottom = 4.dp),
                contentPadding = PaddingValues(horizontal = 16.dp),
            )

            // 导航条的位置留在列表的内边距里，内容可以滚到它下面
            val contentPadding = PaddingValues(
                start = 16.dp,
                top = 8.dp,
                end = 16.dp,
                bottom = innerPadding.calculateBottomPadding() + 16.dp,
            )
            HorizontalPager(
                state = pagerState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) { page ->
                when (ModelSettingTab.entries[page]) {
                    ModelSettingTab.MODEL -> ModelSettingsPage(
                        settings = settings,
                        vm = vm,
                        contentPadding = contentPadding,
                    )

                    ModelSettingTab.PROMPT -> PromptSettingsPage(
                        settings = settings,
                        vm = vm,
                        contentPadding = contentPadding,
                    )
                }
            }
        }
    }
}

@Composable
private fun ModelSettingsPage(settings: Settings, vm: SettingVM, contentPadding: PaddingValues) {
    val currentAssistant = remember(settings) { settings.getCurrentAssistant() }
    val isHermesAssistant = remember(settings, currentAssistant) { settings.isHermesAssistant(currentAssistant) }
    if (isHermesAssistant) {
        HermesModelSettingsPage(
            settings = settings,
            assistant = currentAssistant,
            contentPadding = contentPadding,
        )
        return
    }
    val scopedProviders = remember(settings, currentAssistant) { settings.providersForAssistant(currentAssistant) }

    // CardGroup 里放不了弹窗，各项的选择状态先在这里建好，弹窗统一放在列表后面
    val chatModel = rememberModelListState(
        modelId = settings.chatModelId,
        providers = scopedProviders,
        type = ModelType.CHAT,
    )
    val fastModel = rememberModelListState(
        modelId = settings.fastModelId,
        providers = scopedProviders,
        type = ModelType.CHAT,
    )
    val memoryModel = rememberModelListState(
        modelId = settings.memoryModelId,
        providers = scopedProviders,
        type = ModelType.CHAT,
    )
    val translateModel = rememberModelListState(
        modelId = settings.translateModeId,
        providers = scopedProviders,
        type = ModelType.CHAT,
    )
    val ocrModel = rememberModelListState(
        modelId = settings.ocrModelId,
        providers = scopedProviders,
        type = ModelType.CHAT,
    )

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            val containerColor = MaterialTheme.colorScheme.primaryContainer
            val contentColor = MaterialTheme.colorScheme.onPrimaryContainer
            CardGroup {
                modelItem(
                    icon = HugeIcons.BubbleChat,
                    title = R.string.setting_model_page_chat_model,
                    description = R.string.setting_model_page_chat_model_desc,
                    state = chatModel,
                    iconContainerColor = containerColor,
                    iconContentColor = contentColor,
                )
            }
        }
        item {
            val containerColor = MaterialTheme.colorScheme.tertiaryContainer
            val contentColor = MaterialTheme.colorScheme.onTertiaryContainer
            // 标题和聊天建议都由快速模型生成，相关的选项跟它放在一组
            CardGroup {
                modelItem(
                    icon = HugeIcons.Zap,
                    title = R.string.setting_model_page_fast_model,
                    description = R.string.setting_model_page_fast_model_desc,
                    state = fastModel,
                    iconContainerColor = containerColor,
                    iconContentColor = contentColor,
                )
                item(
                    headlineContent = { Text(stringResource(R.string.assistant_page_thinking_budget)) },
                    trailingContent = {
                        ReasoningButton(
                            reasoningLevel = settings.fastModelReasoningLevel,
                            onUpdateReasoningLevel = {
                                vm.updateSettings { latest -> latest.copy(fastModelReasoningLevel = it) }
                            },
                        )
                    },
                )
                switchItem(
                    checked = settings.enableAutoTitle,
                    onCheckedChange = {
                        vm.updateSettings { latest -> latest.copy(enableAutoTitle = it) }
                    },
                    headlineContent = { Text(stringResource(R.string.setting_model_page_enable_auto_title)) },
                )
                switchItem(
                    checked = settings.enableSuggestion,
                    onCheckedChange = {
                        vm.updateSettings { latest -> latest.copy(enableSuggestion = it) }
                    },
                    headlineContent = { Text(stringResource(R.string.setting_model_page_enable_suggestion)) },
                )
            }
        }
        item {
            // 没设置时用快速模型，配色和它保持一致
            val containerColor = MaterialTheme.colorScheme.tertiaryContainer
            val contentColor = MaterialTheme.colorScheme.onTertiaryContainer
            CardGroup {
                // 不设置时跟着快速模型走，所以要能清掉
                modelItem(
                    icon = HugeIcons.Brain02,
                    title = R.string.setting_model_page_memory_model,
                    description = R.string.setting_model_page_memory_model_desc,
                    state = memoryModel,
                    iconContainerColor = containerColor,
                    iconContentColor = contentColor,
                    placeholder = R.string.setting_model_page_memory_model_follow_fast,
                    onClear = { vm.updateSettings { latest -> latest.copy(memoryModelId = null) } },
                )
                // 没设置时推理强度也跟着快速模型
                if (memoryModel.currentModel != null) {
                    item(
                        headlineContent = { Text(stringResource(R.string.assistant_page_thinking_budget)) },
                        trailingContent = {
                            ReasoningButton(
                                reasoningLevel = settings.memoryModelReasoningLevel,
                                onUpdateReasoningLevel = {
                                    vm.updateSettings { latest -> latest.copy(memoryModelReasoningLevel = it) }
                                },
                            )
                        },
                    )
                }
            }
        }
        item {
            val containerColor = MaterialTheme.colorScheme.secondaryContainer
            val contentColor = MaterialTheme.colorScheme.onSecondaryContainer
            CardGroup {
                modelItem(
                    icon = HugeIcons.Translate,
                    title = R.string.setting_model_page_translate_model,
                    description = R.string.setting_model_page_translate_model_desc,
                    state = translateModel,
                    iconContainerColor = containerColor,
                    iconContentColor = contentColor,
                )
                modelItem(
                    icon = HugeIcons.ScanText,
                    title = R.string.setting_model_page_ocr_model,
                    description = R.string.setting_model_page_ocr_model_desc,
                    state = ocrModel,
                    iconContainerColor = containerColor,
                    iconContentColor = contentColor,
                )
            }
        }
    }

    ModelListSheet(state = chatModel) {
        vm.updateSettings { latest -> latest.copy(chatModelId = it.id) }
    }
    ModelListSheet(state = fastModel) {
        vm.updateSettings { latest -> latest.copy(fastModelId = it.id) }
    }
    ModelListSheet(state = memoryModel) {
        vm.updateSettings { latest -> latest.copy(memoryModelId = it.id) }
    }
    ModelListSheet(state = translateModel) {
        vm.updateSettings { latest -> latest.copy(translateModeId = it.id) }
    }
    ModelListSheet(state = ocrModel) {
        vm.updateSettings { latest -> latest.copy(ocrModelId = it.id) }
    }
}

// 一项默认模型：图标、用途说明，下面是显示当前模型的选择按钮
private fun CardGroupScope.modelItem(
    icon: ImageVector,
    @StringRes title: Int,
    @StringRes description: Int,
    state: ModelListState,
    iconContainerColor: Color,
    iconContentColor: Color,
    @StringRes placeholder: Int = R.string.model_list_select_model,
    onClear: (() -> Unit)? = null,
) = formItem(
    headlineContent = { Text(stringResource(title)) },
    supportingContent = { Text(stringResource(description)) },
    leadingContent = {
        CardGroupIcon(icon, containerColor = iconContainerColor, contentColor = iconContentColor)
    },
) {
    ModelField(
        model = state.currentModel,
        onClick = { state.open() },
        placeholder = stringResource(placeholder),
        onClear = onClear,
    )
}

private data class HermesModelOverviewState(
    val loading: Boolean = false,
    val options: HermesModelOptionsResult? = null,
    val reasoningEffort: String? = null,
    val error: String? = null,
)

@Composable
private fun HermesModelSettingsPage(
    settings: Settings,
    assistant: Assistant,
    contentPadding: PaddingValues,
) {
    val navController = LocalNavController.current
    val context = LocalContext.current.applicationContext
    val okHttpClient: OkHttpClient = koinInject()
    val hermesTarget = remember(settings, assistant) { settings.resolveHermesTarget(assistant) }
    var refreshCount by remember { mutableIntStateOf(0) }

    val optionsCacheKey = remember(hermesTarget) {
        hermesTarget?.let(::hermesModelOptionsCacheKey)
    }
    val effortCacheKey = remember(hermesTarget) {
        hermesTarget?.let { hermesReasoningEffortCacheKey(it, "profile") }
    }
    val initialOptions = remember(optionsCacheKey) {
        optionsCacheKey?.let { HermesModelFavoritesStore.lookupCachedOptions(it) }
    }
    val initialEffort = remember(effortCacheKey) {
        effortCacheKey?.let { HermesModelFavoritesStore.lookupCachedReasoningEffort(it) }
    }

    val overview by produceState(
        HermesModelOverviewState(
            loading = hermesTarget != null && initialOptions == null,
            options = initialOptions?.value,
            reasoningEffort = initialEffort?.value,
        ),
        hermesTarget,
        optionsCacheKey,
        effortCacheKey,
        refreshCount,
    ) {
        val target = hermesTarget ?: run {
            value = HermesModelOverviewState(loading = false)
            return@produceState
        }
        val optKey = optionsCacheKey ?: return@produceState
        val effKey = effortCacheKey ?: return@produceState
        val forceRefresh = refreshCount > 0
        val cachedOptions = HermesModelFavoritesStore.lookupCachedOptions(optKey)
        val cachedEffort = HermesModelFavoritesStore.lookupCachedReasoningEffort(effKey)
        if (!forceRefresh && cachedOptions?.fresh == true && cachedEffort?.fresh == true) {
            value = HermesModelOverviewState(
                loading = false,
                options = cachedOptions.value,
                reasoningEffort = cachedEffort.value,
                error = null,
            )
            return@produceState
        }

        val hasUsableCache = cachedOptions != null || value.options != null
        value = value.copy(
            loading = !hasUsableCache || forceRefresh,
            options = cachedOptions?.value ?: value.options,
            reasoningEffort = cachedEffort?.value ?: value.reasoningEffort,
            error = null,
        )
        try {
            val (options, effort) = HermesGateway.fetchModelOptionsAndEffort(
                context = context,
                provider = target.provider,
                client = okHttpClient,
                profile = target.profileName,
                explicitOnly = true,
                includeUnconfigured = false,
                refresh = forceRefresh,
            )
            HermesModelFavoritesStore.putCachedOptions(optKey, options)
            if (effort != null) {
                HermesModelFavoritesStore.putCachedReasoningEffort(effKey, effort)
            }
            value = HermesModelOverviewState(
                loading = false,
                options = options,
                reasoningEffort = effort ?: value.reasoningEffort,
                error = null,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            value = value.copy(
                loading = false,
                error = if (value.options == null) {
                    e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                } else {
                    null
                },
            )
        }
    }

    val showOverviewSkeleton = overview.loading && (overview.options == null || refreshCount > 0)
    val containerColor = MaterialTheme.colorScheme.primaryContainer
    val contentColor = MaterialTheme.colorScheme.onPrimaryContainer

    RegionLoading(
        visible = showOverviewSkeleton,
        region = LoadingCoordinator.REGION_SETTING_MODEL,
        source = "setting_hermes_models",
        containerColor = CustomColors.topBarColors.containerColor,
        skeleton = {
            SkeletonCardGroupPlaceholder(
                rows = 3,
                modifier = Modifier.fillMaxSize(),
                contentPadding = contentPadding,
            )
        },
        modifier = Modifier.fillMaxSize(),
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = contentPadding,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
        if (hermesTarget == null) {
            item {
                CardGroup {
                    item(
                        headlineContent = { Text(stringResource(R.string.setting_provider_hermes)) },
                        supportingContent = { Text(stringResource(R.string.hermes_model_picker_provider_unavailable)) },
                        leadingContent = {
                            CardGroupIcon(
                                HugeIcons.ServerStack01,
                                containerColor = containerColor,
                                contentColor = contentColor,
                            )
                        },
                        onClick = { navController.navigate(Screen.SettingProvider) },
                    )
                }
            }
            return@LazyColumn
        }

        overview.error?.let { errorMessage ->
            item {
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.hermes_model_load_failed),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                            Text(
                                text = errorMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        TextButton(onClick = { refreshCount++ }) {
                            Text(stringResource(R.string.hermes_model_retry))
                        }
                    }
                }
            }
        }

        item {
            val activeModel = overview.options?.model?.takeIf { it.isNotBlank() }
                ?: assistant.hermesSelectedModel?.takeIf { it.isNotBlank() }
            val activeProvider = overview.options?.provider?.takeIf { it.isNotBlank() }
                ?: assistant.hermesSelectedProvider?.takeIf { it.isNotBlank() }
            val currentModelLabel = when {
                activeModel != null && activeProvider != null -> "$activeModel ($activeProvider)"
                activeModel != null -> activeModel
                else -> stringResource(R.string.hermes_model_not_loaded)
            }
            val totalCatalogModels = overview.options?.providers?.sumOf { row ->
                row.models.count { it !in row.unavailableModels }
            }
            val enabledModels = assistant.hermesEnabledModels
            val enabledModelsSummary = when {
                totalCatalogModels == null -> stringResource(R.string.hermes_model_manage_in_provider)
                enabledModels == null ->
                    stringResource(R.string.hermes_model_selected_count, totalCatalogModels, totalCatalogModels)
                else -> {
                    val checkedCount = overview.options?.providers?.sumOf { row ->
                        row.models.count { modelId ->
                            modelId !in row.unavailableModels &&
                                hermesModelKey(row.slug, modelId) in enabledModels
                        }
                    } ?: 0
                    stringResource(R.string.hermes_model_selected_count, checkedCount, totalCatalogModels)
                }
            }
            CardGroup {
                item(
                    headlineContent = { Text(stringResource(R.string.setting_model_page_chat_model)) },
                    supportingContent = { Text(currentModelLabel) },
                    leadingContent = {
                        CardGroupIcon(
                            HugeIcons.ServerStack01,
                            containerColor = containerColor,
                            contentColor = contentColor,
                        )
                    },
                    trailingContent = {
                        IconButton(
                            onClick = { refreshCount++ },
                            enabled = !overview.loading,
                        ) {
                            Icon(HugeIcons.Refresh01, contentDescription = stringResource(R.string.hermes_model_retry))
                        }
                    },
                )
                item(
                    headlineContent = { Text(stringResource(R.string.hermes_reasoning_effort_title)) },
                    supportingContent = {
                        Text(overview.reasoningEffort ?: assistant.hermesReasoningEffort ?: stringResource(R.string.hermes_model_not_loaded))
                    },
                    leadingContent = {
                        CardGroupIcon(
                            HugeIcons.Brain02,
                            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                        )
                    },
                )
                item(
                    onClick = {
                        navController.navigate(Screen.SettingProviderDetail(hermesTarget.provider.id.toString()))
                    },
                    headlineContent = { Text(hermesTarget.provider.name) },
                    supportingContent = { Text(enabledModelsSummary) },
                    leadingContent = {
                        CardGroupIcon(
                            HugeIcons.BubbleChat,
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    },
                )
            }
        }
        }
    }
}

package me.rerere.rikkahub.ui.components.ai

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastAny
import androidx.compose.ui.util.fastFilter
import androidx.compose.ui.util.fastForEach
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import me.rerere.ai.core.ReasoningLevel
import me.rerere.ai.provider.Modality
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelAbility
import me.rerere.ai.provider.ModelType
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.filterByKeywords
import me.rerere.ai.provider.providers.hermes.HERMES_REASONING_EFFORT_VALUES
import me.rerere.ai.provider.providers.hermes.HermesGateway
import me.rerere.ai.provider.providers.hermes.HermesModelOptionProvider
import me.rerere.ai.provider.providers.hermes.HermesModelOptionsResult
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.Brain02
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.DragDropHorizontal
import me.rerere.hugeicons.stroke.Favourite
import me.rerere.hugeicons.stroke.Image03
import me.rerere.hugeicons.stroke.Search01
import me.rerere.hugeicons.stroke.Text
import me.rerere.hugeicons.stroke.Tools
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.data.hermes.HermesSessionHub
import me.rerere.rikkahub.data.hermes.HermesSessionModelConfig
import me.rerere.rikkahub.data.hermes.HermesSessionModelState
import me.rerere.rikkahub.data.hermes.HermesSessionRegistry
import me.rerere.rikkahub.data.hermes.HermesTarget
import me.rerere.rikkahub.data.hermes.resolveHermesSessionDisplayModel
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.isHermesModelEnabled
import me.rerere.rikkahub.ui.components.ui.AutoAIIcon
import me.rerere.rikkahub.ui.components.ui.Tag
import me.rerere.rikkahub.ui.components.ui.TagType
import me.rerere.rikkahub.ui.components.ui.LoadingCoordinator
import me.rerere.rikkahub.ui.components.ui.RegionLoading
import me.rerere.rikkahub.ui.components.ui.RegionLoadingEffect
import me.rerere.rikkahub.ui.components.ui.SkeletonListPlaceholder
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.hooks.rememberSharedPreferenceString
import me.rerere.rikkahub.ui.theme.extendColors
import me.rerere.rikkahub.utils.toDp
import me.rerere.ui.icons.HeartIcon
import me.rerere.ui.toast.ToastType
import okhttp3.OkHttpClient
import org.koin.compose.koinInject
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import kotlin.uuid.Uuid

class ModelListState internal constructor(
    modelId: Uuid?,
    providers: List<ProviderSetting>,
    type: ModelType,
) {
    var modelId by mutableStateOf(modelId)
        private set

    var providers by mutableStateOf(providers)
        private set

    var type by mutableStateOf(type)
        private set

    var visible by mutableStateOf(false)
        private set

    val currentModel: Model?
        get() = modelId?.let { providers.findModelById(it) }

    val filteredProviders: List<ProviderSetting>
        get() {
            val currentProvider = modelId?.let { providers.findModelById(it)?.findProvider(providers, checkOverwrite = false) }
            val hasMixedTypes = providers.fastAny { it is ProviderSetting.Hermes } &&
                providers.fastAny { it !is ProviderSetting.Hermes }
            val typeScoped = if (hasMixedTypes) {
                if (currentProvider is ProviderSetting.Hermes) {
                    providers.fastFilter { it is ProviderSetting.Hermes }
                } else {
                    providers.fastFilter { it !is ProviderSetting.Hermes }
                }
            } else {
                providers
            }
            return typeScoped.fastFilter { provider ->
                provider.enabled && provider.models.fastAny { model -> model.type == type }
            }
        }

    fun open() {
        visible = true
    }

    fun close() {
        visible = false
    }

    internal fun update(
        modelId: Uuid?,
        providers: List<ProviderSetting>,
        type: ModelType,
    ) {
        this.modelId = modelId
        this.providers = providers
        this.type = type
    }
}

@Composable
fun rememberModelListState(
    modelId: Uuid?,
    providers: List<ProviderSetting>,
    type: ModelType,
): ModelListState {
    return remember {
        ModelListState(
            modelId = modelId,
            providers = providers,
            type = type,
        )
    }.also {
        it.update(
            modelId = modelId,
            providers = providers,
            type = type,
        )
    }
}

@Composable
fun ModelSelector(
    modelId: Uuid?,
    providers: List<ProviderSetting>,
    type: ModelType,
    modifier: Modifier = Modifier,
    onlyIcon: Boolean = false,
    allowClear: Boolean = false,
    onSelect: (Model) -> Unit
) {
    val state = rememberModelListState(
        modelId = modelId,
        providers = providers,
        type = type,
    )

    ModelSelectorButton(
        state = state,
        modifier = modifier,
        onlyIcon = onlyIcon,
        allowClear = allowClear,
        onClear = { onSelect(Model()) },
    )

    ModelListSheet(
        state = state,
        onSelect = onSelect,
    )
}

@Composable
internal fun ModelSelectorButton(
    state: ModelListState,
    modifier: Modifier = Modifier,
    onlyIcon: Boolean = false,
    allowClear: Boolean = false,
    onClear: () -> Unit = {},
) {
    val model = state.currentModel

    if (!onlyIcon) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(
                onClick = {
                    state.open()
                },
                modifier = modifier
            ) {
                model?.modelId?.let {
                    AutoAIIcon(
                        it, Modifier
                            .padding(end = 4.dp)
                            .size(36.dp),
                        color = Color.Transparent
                    )
                }
                Text(
                    text = model?.displayName ?: stringResource(R.string.model_list_select_model),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall
                )
            }
            if (allowClear && model != null) {
                IconButton(
                    onClick = onClear,
                ) {
                    Icon(
                        imageVector = HugeIcons.Cancel01,
                        contentDescription = "Clear"
                    )
                }
            }
        }
    } else {
        IconButton(
            onClick = {
                state.open()
            },
        ) {
            if (model != null) {
                AutoAIIcon(
                    modifier = Modifier.size(36.dp),
                    name = model.modelId,
                    color = Color.Transparent
                )
            } else {
                Icon(
                    imageVector = HugeIcons.Brain02,
                    contentDescription = stringResource(R.string.setting_model_page_chat_model),
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

// 显示当前模型的胶囊按钮，样式和 Select 保持一致，点击后由调用方打开模型列表
// 给了 onClear 时，选了模型后右侧显示清除按钮；placeholder 是没选模型时显示的文字
@Composable
internal fun ModelField(
    model: Model?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = stringResource(R.string.model_list_select_model),
    onClear: (() -> Unit)? = null,
) {
    Surface(
        onClick = onClick,
        tonalElevation = 4.dp,
        shape = CircleShape,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(vertical = 8.dp, horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (model != null) {
                AutoAIIcon(
                    name = model.modelId,
                    modifier = Modifier.size(24.dp),
                    color = Color.Transparent,
                )
            }
            Text(
                text = model?.displayName ?: placeholder,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (onClear != null && model != null) {
                Icon(
                    imageVector = HugeIcons.Cancel01,
                    contentDescription = "Clear",
                    modifier = Modifier
                        .clip(CircleShape)
                        .clickable(onClick = onClear),
                )
            } else {
                Icon(
                    imageVector = HugeIcons.ArrowDown01,
                    contentDescription = null,
                )
            }
        }
    }
}

@Composable
fun ModelListSheet(
    state: ModelListState,
    onSelect: (Model) -> Unit,
) {
    if (!state.visible) return

    val coroutineScope = rememberCoroutineScope()
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)
    )

    fun dismiss() {
        coroutineScope.launch {
            sheetState.hide()
            state.close()
        }
    }

    ModalBottomSheet(
        onDismissRequest = {
            state.close()
        },
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .padding(8.dp)
                .fillMaxHeight(0.8f)
                .imePadding(),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            ModelList(
                currentModel = state.modelId,
                providers = state.filteredProviders,
                modelType = state.type,
                onSelect = {
                    onSelect(it)
                    dismiss()
                },
                onDismiss = {
                    dismiss()
                }
            )
        }
    }
}

@Composable
private fun ColumnScope.ModelList(
    currentModel: Uuid? = null,
    providers: List<ProviderSetting>,
    modelType: ModelType,
    onSelect: (Model) -> Unit,
    onDismiss: () -> Unit
) {
    val coroutineScope = rememberCoroutineScope()
    val settingsStore = koinInject<SettingsStore>()
    val settings = settingsStore.settingsFlow
        .collectAsStateWithLifecycle()

    // 拖动排序时先改这份本地顺序，松手再写回设置。设置是异步回到界面的，拖到边缘自动滚动时拖拽库每帧都会按
    // 旧布局再算一次移动，直接改设置会让顺序被反复改回去，看起来就是来回抽搐
    var draggingFavoriteOrder by remember { mutableStateOf<List<Uuid>?>(null) }
    val favoriteModels = (draggingFavoriteOrder ?: settings.value.favoriteModels).mapNotNull { modelId ->
        val model = providers.findModelById(modelId) ?: return@mapNotNull null
        if (model.type != modelType) return@mapNotNull null
        val provider = model.findProvider(providers = providers, checkOverwrite = false) ?: return@mapNotNull null
        model to provider
    }

    var searchKeywords by remember { mutableStateOf("") }

    // 折叠的供应商（持久化），搜索时全部展开
    var collapsedProvidersPref by rememberSharedPreferenceString("model_list_collapsed_providers", "")
    val collapsedProviders = remember(collapsedProvidersPref) {
        collapsedProvidersPref.orEmpty().split(",").filter { it.isNotBlank() }.toSet()
    }
    fun isCollapsed(provider: ProviderSetting): Boolean =
        searchKeywords.isBlank() && provider.id.toString() in collapsedProviders

    fun toggleCollapsed(provider: ProviderSetting) {
        val id = provider.id.toString()
        collapsedProvidersPref = (if (id in collapsedProviders) collapsedProviders - id else collapsedProviders + id)
            .joinToString(",")
    }

    val typeFilteredModelsByProvider = remember(providers, modelType) {
        providers.associate { provider ->
            provider.id to provider.models.fastFilter { it.type == modelType }
        }
    }

    val searchFilteredModelsByProvider = remember(typeFilteredModelsByProvider, searchKeywords) {
        typeFilteredModelsByProvider.mapValues { (_, models) -> models.filterByKeywords(searchKeywords) }
    }

    val visibleModelsByProvider = remember(providers, searchFilteredModelsByProvider, collapsedProviders, searchKeywords) {
        providers.associate { provider ->
            provider.id to if (isCollapsed(provider)) emptyList() else searchFilteredModelsByProvider[provider.id].orEmpty()
        }
    }

    // 计算当前选中模型的位置
    val selectedModelPosition = remember(currentModel, favoriteModels, providers, typeFilteredModelsByProvider) {
        // 仅用于初始定位，搜索关键词此时为空
        if (currentModel == null) return@remember 0

        var position = 0

        // 跳过无providers提示
        if (providers.isEmpty()) {
            position += 1
        }

        // 检查是否在收藏列表中
        val favoriteIndex = favoriteModels.indexOfFirst { it.first.id == currentModel }
        if (favoriteIndex >= 0) {
            if (favoriteModels.isNotEmpty()) {
                position += 1 // favorite header
            }
            position += favoriteIndex
            return@remember position
        }

        // 跳过收藏列表
        if (favoriteModels.isNotEmpty()) {
            position += 1 // favorite header
            position += favoriteModels.size
        }

        // 在providers中查找
        for (provider in providers) {
            position += 1 // provider header
            val models = typeFilteredModelsByProvider[provider.id].orEmpty()
            val modelIndex = models.indexOfFirst { it.id == currentModel }
            val collapsed = isCollapsed(provider)
            if (modelIndex >= 0) {
                // 折叠时定位到供应商标题
                if (collapsed) return@remember position - 1
                position += modelIndex
                return@remember position
            }
            if (!collapsed) position += models.size
        }

        0
    }

    val lazyListState = rememberLazyListState(
        initialFirstVisibleItemIndex = selectedModelPosition
    )
    val reorderableState = rememberReorderableLazyListState(lazyListState) { from, to ->
        // 列表里只显示当前类型的收藏，下标和完整的收藏列表对不上，按 key 找到对应的模型再移动
        val ids = (draggingFavoriteOrder ?: settings.value.favoriteModels).toMutableList()
        val fromPos = ids.indexOfFirst { "favorite:$it" == from.key }
        val toPos = ids.indexOfFirst { "favorite:$it" == to.key }
        if (fromPos >= 0 && toPos >= 0) {
            ids.add(toPos, ids.removeAt(fromPos))
            draggingFavoriteOrder = ids
        }
    }
    val haptic = LocalHapticFeedback.current

    val providerPositions = remember(providers, favoriteModels, visibleModelsByProvider) {
        var currentIndex = 0
        if (providers.isEmpty()) {
            currentIndex = 1 // no providers item
        }
        if (favoriteModels.isNotEmpty()) {
            currentIndex += 1 // favorite header
            currentIndex += favoriteModels.size // favorite models
        }

        providers.map { provider ->
            val position = currentIndex
            currentIndex += 1 // provider header
            currentIndex += visibleModelsByProvider[provider.id].orEmpty().size
            provider.id to position
        }.toMap()
    }

    Surface(
        shape = RoundedCornerShape(50),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp),
    ) {
        OutlinedTextField(
            value = searchKeywords,
            onValueChange = { searchKeywords = it },
            modifier = Modifier.fillMaxWidth(),
            placeholder = {
                Text(
                    text = stringResource(R.string.model_list_search_placeholder),
                )
            },
            shape = RoundedCornerShape(50),
            colors = TextFieldDefaults.colors(
                unfocusedIndicatorColor = Color.Transparent,
                focusedIndicatorColor = Color.Transparent,
                focusedContainerColor = Color.Transparent,
                unfocusedContainerColor = Color.Transparent,
            ),
            leadingIcon = {
                Icon(HugeIcons.Search01, null)
            },
            maxLines = 1,
        )
    }

    LazyColumn(
        state = lazyListState,
        verticalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(8.dp),
        modifier = Modifier
            .weight(1f)
            .fillMaxWidth(),
    ) {
        if (providers.isEmpty()) {
            item {
                Text(
                    text = stringResource(R.string.model_list_no_providers),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.extendColors.gray6,
                    modifier = Modifier.padding(8.dp)
                )
            }
        }

        if (favoriteModels.isNotEmpty()) {
            stickyHeader {
                Text(
                    text = stringResource(R.string.model_list_favorite),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .padding(bottom = 4.dp, top = 8.dp)
                )
            }

            items(
                items = favoriteModels,
                key = { "favorite:" + it.first.id.toString() }
            ) { (model, provider) ->
                ReorderableItem(
                    state = reorderableState,
                    key = "favorite:" + model.id.toString()
                ) { isDragging ->
                    ModelItem(
                        model = model,
                        onSelect = onSelect,
                        modifier = Modifier
                            .scale(if (isDragging) 0.95f else 1f)
                            .animateItem(),
                        providerSetting = provider,
                        select = model.id == currentModel,
                        onDismiss = {
                            onDismiss()
                        },
                        tail = {
                            IconButton(
                                onClick = {
                                    coroutineScope.launch {
                                        settingsStore.update { settings ->
                                            settings.copy(
                                                favoriteModels = settings.favoriteModels.filter { it != model.id }
                                            )
                                        }
                                    }
                                }
                            ) {
                                Icon(
                                    HeartIcon,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp),
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                        },
                        dragHandle = {
                            Icon(
                                imageVector = HugeIcons.DragDropHorizontal,
                                contentDescription = null,
                                modifier = Modifier.longPressDraggableHandle(
                                    onDragStarted = {
                                        haptic.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                                    },
                                    onDragStopped = {
                                        haptic.performHapticFeedback(HapticFeedbackType.GestureEnd)
                                        val order = draggingFavoriteOrder ?: return@longPressDraggableHandle
                                        coroutineScope.launch {
                                            settingsStore.update { it.copy(favoriteModels = order) }
                                            // 写盘时界面已经收到新设置，这时再撤掉本地顺序不会闪回旧顺序。
                                            // 写盘期间可能已经开始下一次拖动，那时的本地顺序要留给下一次松手保存
                                            if (draggingFavoriteOrder === order) draggingFavoriteOrder = null
                                        }
                                    }
                                )
                            )
                        }
                    )
                }
            }
        }

        providers.fastForEach { providerSetting ->
            val collapsed = isCollapsed(providerSetting)
            stickyHeader(key = "header:${providerSetting.id}") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.small)
                        .clickable { toggleCollapsed(providerSetting) }
                        .padding(horizontal = 8.dp)
                        .padding(bottom = 4.dp, top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = if (collapsed) HugeIcons.ArrowRight01 else HugeIcons.ArrowDown01,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )

                    Text(
                        text = providerSetting.name,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )

                    Spacer(modifier = Modifier.weight(1f))

                    ProviderQuotaText(
                        providerSetting = providerSetting,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }

            items(
                items = visibleModelsByProvider[providerSetting.id].orEmpty(),
                key = { it.id }
            ) { model ->
                val favorite = settings.value.favoriteModels.contains(model.id)
                ModelItem(
                    model = model,
                    onSelect = onSelect,
                    modifier = Modifier.animateItem(),
                    providerSetting = providerSetting,
                    select = currentModel == model.id,
                    onDismiss = {
                        onDismiss()
                    },
                    tail = {
                        IconButton(
                            onClick = {
                                coroutineScope.launch {
                                    // 按最新设置判断是否已收藏，连点时界面上的 favorite 还没刷新，会重复追加
                                    settingsStore.update { settings ->
                                        if (model.id in settings.favoriteModels) {
                                            settings.copy(
                                                favoriteModels = settings.favoriteModels.filter { it != model.id }
                                            )
                                        } else {
                                            settings.copy(
                                                favoriteModels = settings.favoriteModels + model.id
                                            )
                                        }
                                    }
                                }
                            }
                        ) {
                            if (favorite) {
                                Icon(
                                    HeartIcon,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp),
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            } else {
                                Icon(
                                    imageVector = HugeIcons.Favourite,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                )
            }
        }
    }

    // 供应商Badge行
    val providerBadgeListState = rememberLazyListState()
    LaunchedEffect(lazyListState) {
        // 当LazyColumn滚动时，LazyRow也跟随滚动
        snapshotFlow { lazyListState.firstVisibleItemIndex }
            .distinctUntilChanged()
            .debounce(100) // 防抖处理
            .collect { index ->
                if (index > 0) {
                    val currentProvider = providerPositions.entries.findLast {
                        index > it.value
                    }
                    val index = providers.indexOfFirst { it.id == currentProvider?.key }
                    if (index >= 0) {
                        providerBadgeListState.animateScrollToItem(index)
                    } else {
                        providerBadgeListState.requestScrollToItem(0)
                    }
                } else {
                    providerBadgeListState.requestScrollToItem(0)
                }
            }
    }
    if (providers.isNotEmpty()) {
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 8.dp),
            state = providerBadgeListState
        ) {
            items(providers) { provider ->
                AssistChip(
                    onClick = {
                        val position = providerPositions[provider.id] ?: 0
                        coroutineScope.launch {
                            lazyListState.animateScrollToItem(position)
                        }
                    },
                    label = {
                        Text(provider.name)
                    },
                    leadingIcon = {
                        AutoAIIcon(name = provider.name, modifier = Modifier.size(16.dp))
                    },
                )
            }
        }
    }
}

@Composable
private fun ModelItem(
    model: Model,
    providerSetting: ProviderSetting,
    select: Boolean,
    onSelect: (Model) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    tail: @Composable RowScope.() -> Unit = {},
    dragHandle: @Composable (RowScope.() -> Unit)? = null
) {
    val navController = LocalNavController.current
    val interactionSource = remember { MutableInteractionSource() }
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(
            containerColor = if (select) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
            contentColor = if (select) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
        )
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 12.dp, horizontal = 16.dp)
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .combinedClickable(
                        enabled = true,
                        onLongClick = {
                            onDismiss()
                            navController.navigate(
                                Screen.SettingProviderDetail(
                                    providerSetting.id.toString()
                                )
                            )
                        },
                        onClick = { onSelect(model) },
                        interactionSource = interactionSource,
                        indication = LocalIndication.current
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = MaterialTheme.shapes.small,
                ) {
                    AutoAIIcon(
                        name = model.modelId,
                        modifier = Modifier
                            .padding(4.dp)
                            .size(32.dp)
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = model.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )

                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        ModelTypeTag(model = model)

                        ModelModalityTag(model = model)

                        ModelAbilityTag(model = model)
                    }
                }
                tail()
            }
            dragHandle?.let { it() }
        }
    }
}

@Composable
fun ModelTypeTag(model: Model) {
    Tag(
        type = TagType.INFO
    ) {
        Text(
            text = stringResource(
                when (model.type) {
                    ModelType.CHAT -> R.string.setting_provider_page_chat_model
                    ModelType.EMBEDDING -> R.string.setting_provider_page_embedding_model
                    ModelType.IMAGE -> R.string.setting_provider_page_image_model
                }
            )
        )
    }
}

@Composable
fun ModelModalityTag(model: Model) {
    Tag(
        type = TagType.SUCCESS
    ) {
        model.inputModalities.fastForEach { modality ->
            Icon(
                imageVector = when (modality) {
                    Modality.TEXT -> HugeIcons.Text
                    Modality.IMAGE -> HugeIcons.Image03
                },
                contentDescription = null,
                modifier = Modifier
                    .size(LocalTextStyle.current.lineHeight.toDp())
                    .padding(1.dp)
            )
        }
        Icon(
            imageVector = HugeIcons.ArrowRight01,
            contentDescription = null,
            modifier = Modifier.size(LocalTextStyle.current.lineHeight.toDp())
        )
        model.outputModalities.fastForEach { modality ->
            Icon(
                imageVector = when (modality) {
                    Modality.TEXT -> HugeIcons.Text
                    Modality.IMAGE -> HugeIcons.Image03
                },
                contentDescription = null,
                modifier = Modifier
                    .size(LocalTextStyle.current.lineHeight.toDp())
                    .padding(1.dp)
            )
        }
    }
}

@Composable
fun ModelAbilityTag(model: Model) {
    model.abilities.fastForEach { ability ->
        when (ability) {
            ModelAbility.TOOL -> {
                Tag(
                    type = TagType.WARNING
                ) {
                    Icon(
                        imageVector = HugeIcons.Tools,
                        contentDescription = null,
                        modifier = Modifier.size(LocalTextStyle.current.lineHeight.toDp())
                    )
                }
            }

            ModelAbility.REASONING -> {
                Tag(
                    type = TagType.INFO
                ) {
                    Icon(
                        painter = painterResource(R.drawable.deepthink),
                        contentDescription = null,
                        modifier = Modifier.size(LocalTextStyle.current.lineHeight.toDp()),
                    )
                }
            }
        }
    }
}

@Composable
private fun ModelPickerPanel(
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = Modifier
            .padding(bottom = 8.dp)
            .fillMaxSize(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            content = content,
        )
    }
}

@Composable
private fun ModelPanelSearchBar(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.surface,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp),
    ) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.fillMaxWidth(),
            placeholder = {
                Text(
                    text = stringResource(R.string.model_list_search_placeholder),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            shape = RoundedCornerShape(50),
            colors = TextFieldDefaults.colors(
                unfocusedIndicatorColor = Color.Transparent,
                focusedIndicatorColor = Color.Transparent,
                focusedContainerColor = Color.Transparent,
                unfocusedContainerColor = Color.Transparent,
            ),
            leadingIcon = { Icon(HugeIcons.Search01, contentDescription = null) },
            singleLine = true,
            maxLines = 1,
        )
    }
}

@Composable
private fun ModelFavoriteStarButton(
    favorited: Boolean,
    onClick: () -> Unit,
) {
    IconButton(onClick = onClick) {
        Icon(
            imageVector = if (favorited) StarFilledIcon else StarOutlineIcon,
            contentDescription = stringResource(
                if (favorited) R.string.chat_message_remove_favorite else R.string.chat_message_add_favorite,
            ),
            modifier = Modifier.size(20.dp),
            tint = if (favorited) {
                MaterialTheme.colorScheme.primary
            } else {
                LocalContentColor.current.copy(alpha = 0.55f)
            },
        )
    }
}

@Composable
fun ChatModelTwoTierSheet(
    visible: Boolean,
    state: ModelListState,
    title: String?,
    reasoningLevel: ReasoningLevel,
    onDismiss: () -> Unit,
    onUpdateReasoningLevel: (ReasoningLevel) -> Unit,
    onSelect: (Model) -> Unit,
) {
    if (!visible) return

    val appScope: AppScope = koinInject()
    val settingsStore: SettingsStore = koinInject()
    val settings by settingsStore.settingsFlow.collectAsStateWithLifecycle()
    var searchKeywords by remember { mutableStateOf("") }

    val providers = state.filteredProviders
    val currentModel = state.currentModel
    val favoriteIds = settings.favoriteModels
    val favoriteIdSet = remember(favoriteIds) { favoriteIds.toSet() }

    val matchedFavorites = remember(providers, state.type, favoriteIds, searchKeywords) {
        val keywords = searchKeywords.trim().split(" ").filter { it.isNotBlank() }
        favoriteIds.distinct().mapNotNull { modelId ->
            val model = providers.findModelById(modelId) ?: return@mapNotNull null
            if (model.type != state.type) return@mapNotNull null
            val provider = model.findProvider(providers = providers, checkOverwrite = false) ?: return@mapNotNull null
            if (keywords.isNotEmpty()) {
                val matched = keywords.all { kw ->
                    model.displayName.contains(kw, ignoreCase = true) ||
                        model.modelId.contains(kw, ignoreCase = true) ||
                        provider.name.contains(kw, ignoreCase = true)
                }
                if (!matched) return@mapNotNull null
            }
            model to provider
        }
    }

    val filteredProviders = remember(providers, state.type, favoriteIdSet, searchKeywords) {
        val isSearching = searchKeywords.isNotBlank()
        providers.mapNotNull { provider ->
            val typeModels = provider.models.fastFilter { it.type == state.type }
            val matched = if (isSearching) {
                typeModels.filterByKeywords(searchKeywords)
                    .sortedByDescending { it.id in favoriteIdSet }
            } else {
                typeModels
            }
            if (matched.isEmpty()) null else provider to matched
        }
    }

    fun toggleFavorite(modelId: Uuid) {
        appScope.launch {
            settingsStore.update { latest ->
                if (modelId in latest.favoriteModels) {
                    latest.copy(favoriteModels = latest.favoriteModels.filter { it != modelId })
                } else {
                    latest.copy(favoriteModels = latest.favoriteModels + modelId)
                }
            }
        }
    }

    val modelPanelContent: @Composable ColumnScope.() -> Unit = {
        ModelPanelSearchBar(
            value = searchKeywords,
            onValueChange = { searchKeywords = it },
        )
        LazyColumn(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            if (providers.isEmpty()) {
                item(key = "chat-no-providers") {
                    Text(
                        text = stringResource(R.string.model_list_no_providers),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.extendColors.gray6,
                        modifier = Modifier.padding(8.dp),
                    )
                }
            }

            if (matchedFavorites.isNotEmpty()) {
                stickyHeader(key = "chat-fav-header") {
                    Text(
                        text = stringResource(R.string.model_list_favorite),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
                items(
                    items = matchedFavorites,
                    key = { (model, _) -> "chat-fav:${model.id}" },
                ) { (model, provider) ->
                    ModelItem(
                        model = model,
                        providerSetting = provider,
                        select = model.id == state.modelId,
                        onSelect = {
                            onSelect(it)
                            onDismiss()
                        },
                        onDismiss = onDismiss,
                        tail = {
                            ModelFavoriteStarButton(
                                favorited = true,
                                onClick = { toggleFavorite(model.id) },
                            )
                        },
                    )
                }
            }

            filteredProviders.forEach { (provider, models) ->
                stickyHeader(key = "chat-provider-header:${provider.id}") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = provider.name,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        ProviderQuotaText(
                            providerSetting = provider,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                items(
                    items = models,
                    key = { model -> "chat-item:${provider.id}:${model.id}" },
                ) { model ->
                    val isFav = model.id in favoriteIdSet
                    ModelItem(
                        model = model,
                        providerSetting = provider,
                        select = model.id == state.modelId,
                        onSelect = {
                            onSelect(it)
                            onDismiss()
                        },
                        onDismiss = onDismiss,
                        tail = {
                            ModelFavoriteStarButton(
                                favorited = isFav,
                                onClick = { toggleFavorite(model.id) },
                            )
                        },
                    )
                }
            }
        }
    }

    ReasoningPicker(
        reasoningLevels = ReasoningLevel.entries,
        reasoningLevel = reasoningLevel,
        levelLabel = { it.reasoningPickerLabel() },
        heroLevel = { it },
        sliderEnabled = currentModel?.abilities?.contains(ModelAbility.REASONING) == true,
        onDismissRequest = onDismiss,
        title = title,
        onHeroClick = null,
        panelSlot = { ModelPickerPanel(modelPanelContent) },
        onUpdateReasoningLevel = onUpdateReasoningLevel,
    )
}

private data class HermesPickerLoadState(
    val loading: Boolean = false,
    val options: HermesModelOptionsResult? = null,
    val reasoningEffort: String? = null,
    val error: String? = null,
)

private data class PendingHermesModelConfirm(
    val upstreamProvider: String,
    val modelId: String,
    val message: String,
)

/**
 * Hermes 对话的推理滑块和模型面板。收藏从本地 DataStore 读取并在后台与网关同步；
 * 模型与推理档位严格按当前会话（conversationId / serverSessionId）隔离，不写回助手全局。
 */
@Composable
fun HermesModelPickerSheet(
    visible: Boolean,
    hermesTarget: HermesTarget,
    assistant: Assistant,
    conversationId: Uuid,
    title: String?,
    liveModel: String? = null,
    liveProvider: String? = null,
    sessionModelState: HermesSessionModelState? = null,
    onDismiss: () -> Unit,
) {
    if (!visible) return

    val context = LocalContext.current.applicationContext
    val okHttpClient: OkHttpClient = koinInject()
    val registry: HermesSessionRegistry = koinInject()
    val hermesSessionHub: HermesSessionHub = koinInject()
    val settingsStore: SettingsStore = koinInject()
    val appScope: AppScope = koinInject()
    val navController = LocalNavController.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    val settings by settingsStore.settingsFlow.collectAsStateWithLifecycle()

    var refreshCount by remember { mutableIntStateOf(0) }
    var searchKeywords by remember { mutableStateOf("") }
    var applyingModel by remember { mutableStateOf(false) }
    var applyingEffort by remember { mutableStateOf(false) }
    var optimisticEffort by remember(conversationId) { mutableStateOf<String?>(null) }
    var optimisticModel by remember(conversationId) { mutableStateOf<Pair<String, String>?>(null) }
    var pendingConfirm by remember { mutableStateOf<PendingHermesModelConfirm?>(null) }

    val profileCacheKey = remember(hermesTarget.provider.id, hermesTarget.profileKey) {
        hermesFavoritesProfileKey(hermesTarget)
    }
    val favoriteKeys: List<String> = settings.hermesFavoriteModels[profileCacheKey].orEmpty()

    LaunchedEffect(profileCacheKey) {
        appScope.launch {
            HermesModelFavoritesStore.syncIfNeeded(
                context = context,
                target = hermesTarget,
                client = okHttpClient,
                settingsStore = settingsStore,
            )
        }
    }

    fun storedSessionId(): String? = registry.getByConversationId(conversationId)?.takeIf {
        it.providerId == hermesTarget.provider.id.toString() && it.profileKey == hermesTarget.profileKey
    }?.serverSessionId

    val optionsCacheKey = remember(
        hermesTarget.provider.id,
        hermesTarget.provider.baseUrl,
        hermesTarget.provider.apiKey,
        hermesTarget.profileKey,
    ) {
        hermesModelOptionsCacheKey(hermesTarget)
    }
    val effortScopeKey = storedSessionId() ?: conversationId.toString()
    val effortCacheKey = remember(optionsCacheKey, effortScopeKey) {
        hermesReasoningEffortCacheKey(hermesTarget, effortScopeKey)
    }
    val initialOptionsLookup = remember(optionsCacheKey) {
        HermesModelFavoritesStore.lookupCachedOptions(optionsCacheKey)
    }
    val initialEffortLookup = remember(effortCacheKey) {
        HermesModelFavoritesStore.lookupCachedReasoningEffort(effortCacheKey)
    }

    val loadState by produceState(
        HermesPickerLoadState(
            loading = initialOptionsLookup == null,
            options = initialOptionsLookup?.value,
            reasoningEffort = initialEffortLookup?.value,
        ),
        optionsCacheKey,
        effortCacheKey,
        refreshCount,
    ) {
        val forceRefresh = refreshCount > 0
        val cachedOptions = HermesModelFavoritesStore.lookupCachedOptions(optionsCacheKey)
        val cachedEffort = HermesModelFavoritesStore.lookupCachedReasoningEffort(effortCacheKey)
        if (!forceRefresh && cachedOptions?.fresh == true && cachedEffort?.fresh == true) {
            value = HermesPickerLoadState(
                loading = false,
                options = cachedOptions.value,
                reasoningEffort = cachedEffort.value,
                error = null,
            )
            return@produceState
        }

        val hasUsableCache = cachedOptions != null || value.options != null
        // 已有缓存且非主动刷新时，直接展示缓存并在后台静默更新，不弹出遮罩
        value = value.copy(
            loading = !hasUsableCache || forceRefresh,
            options = cachedOptions?.value ?: value.options,
            reasoningEffort = cachedEffort?.value ?: value.reasoningEffort,
            error = null,
        )
        val storedId = storedSessionId()
        try {
            if (!forceRefresh && cachedOptions?.fresh == true) {
                val effort = HermesGateway.fetchReasoningEffort(
                    context = context,
                    provider = hermesTarget.provider,
                    client = okHttpClient,
                    profile = hermesTarget.profileName,
                    storedSessionId = storedId,
                )
                if (effort != null) {
                    HermesModelFavoritesStore.putCachedReasoningEffort(effortCacheKey, effort)
                }
                value = value.copy(
                    loading = false,
                    reasoningEffort = effort ?: value.reasoningEffort,
                    error = null,
                )
            } else {
                val (options, effort) = HermesGateway.fetchModelOptionsAndEffort(
                    context = context,
                    provider = hermesTarget.provider,
                    client = okHttpClient,
                    profile = hermesTarget.profileName,
                    storedSessionId = storedId,
                    explicitOnly = true,
                    includeUnconfigured = false,
                    refresh = forceRefresh,
                )
                HermesModelFavoritesStore.putCachedOptions(optionsCacheKey, options)
                if (effort != null) {
                    HermesModelFavoritesStore.putCachedReasoningEffort(effortCacheKey, effort)
                }
                value = HermesPickerLoadState(
                    loading = false,
                    options = options,
                    reasoningEffort = effort ?: value.reasoningEffort,
                    error = null,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 刷新失败一律保留旧数据且不弹遮罩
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

    val optionsLoading = loadState.loading && (loadState.options == null || refreshCount > 0)
    RegionLoadingEffect(
        region = LoadingCoordinator.REGION_MODEL_PANEL,
        source = "hermes_model_options",
        visible = optionsLoading,
        message = stringResource(R.string.loading_models),
    )
    RegionLoadingEffect(
        region = LoadingCoordinator.REGION_MODEL_PANEL,
        source = "hermes_model_apply",
        visible = applyingModel,
        message = stringResource(R.string.loading_switching_model),
    )
    RegionLoadingEffect(
        region = LoadingCoordinator.REGION_MODEL_PANEL,
        source = "hermes_effort_apply",
        visible = applyingEffort,
        message = stringResource(R.string.loading_switching_reasoning),
    )

    val resolvedDisplay = resolveHermesSessionDisplayModel(
        sessionModelOverride = sessionModelState?.serverModelOverride,
        sessionProviderOverride = sessionModelState?.serverProviderOverride,
        sessionModel = liveModel,
        sessionProvider = liveProvider,
        localSessionModel = sessionModelState?.model,
        localSessionProvider = sessionModelState?.provider,
        assistantDefaultModel = assistant.hermesSelectedModel?.takeIf { it.isNotBlank() }
            ?: loadState.options?.model,
        assistantDefaultProvider = assistant.hermesSelectedProvider?.takeIf { it.isNotBlank() }
            ?: loadState.options?.provider,
    )
    val activeProvider = optimisticModel?.first ?: resolvedDisplay.provider
    val activeModel = optimisticModel?.second ?: resolvedDisplay.model
    val activeEffort = optimisticEffort
        ?: sessionModelState?.reasoningEffort?.takeIf { it.isNotBlank() }
        ?: loadState.reasoningEffort?.takeIf { it.isNotBlank() }
        ?: assistant.hermesReasoningEffort?.takeIf { it.isNotBlank() }

    val activeCapability = remember(loadState.options, activeProvider, activeModel) {
        if (activeModel.isBlank()) {
            null
        } else {
            loadState.options?.providers
                ?.firstOrNull { it.matchesProvider(activeProvider) }
                ?.capabilities
                ?.get(activeModel)
        }
    }
    val reasoningSupported = activeCapability?.reasoning != false
    val effortChoices = remember(activeCapability) {
        if (activeCapability?.canDisableReasoning == false) {
            HERMES_REASONING_EFFORT_VALUES.filter { it != "none" }
        } else {
            HERMES_REASONING_EFFORT_VALUES
        }
    }

    val enabledProviders = remember(loadState.options, assistant.hermesEnabledModels) {
        loadState.options?.providers.orEmpty().mapNotNull { row ->
            val models = row.models.filter { modelId ->
                modelId !in row.unavailableModels && assistant.isHermesModelEnabled(row.slug, modelId)
            }
            if (models.isEmpty()) null else row to models
        }
    }

    val filteredProviders = remember(enabledProviders, searchKeywords, favoriteKeys) {
        val keywords = searchKeywords.trim().split(" ").filter { it.isNotBlank() }
        if (keywords.isEmpty()) {
            enabledProviders
        } else {
            enabledProviders.mapNotNull { (row, models) ->
                val providerMatches = keywords.all { kw ->
                    row.name.contains(kw, ignoreCase = true) || row.slug.contains(kw, ignoreCase = true)
                }
                val matched = if (providerMatches) {
                    models
                } else {
                    models.filter { modelId ->
                        keywords.all { kw ->
                            modelId.contains(kw, ignoreCase = true) ||
                                row.name.contains(kw, ignoreCase = true) ||
                                row.slug.contains(kw, ignoreCase = true)
                        }
                    }
                }
                if (matched.isEmpty()) {
                    null
                } else {
                    row to matched.sortedByDescending { modelId ->
                        isHermesModelFavorited(favoriteKeys, row, modelId)
                    }
                }
            }
        }
    }

    val favoriteEntries: List<Pair<HermesModelOptionProvider, String>> = remember(filteredProviders, favoriteKeys) {
        if (favoriteKeys.isEmpty()) {
            emptyList()
        } else {
            val seen = mutableSetOf<String>()
            val result = mutableListOf<Pair<HermesModelOptionProvider, String>>()
            favoriteKeys.forEach { favEntry ->
                for ((row, models) in filteredProviders) {
                    val matchedModel = models.firstOrNull { modelId ->
                        matchesHermesFavoriteEntry(favEntry, row, modelId)
                    }
                    if (matchedModel != null) {
                        val dedupKey = hermesModelFavoriteKey(row.slug, matchedModel)
                        if (seen.add(dedupKey)) {
                            result.add(row to matchedModel)
                        }
                        break
                    }
                }
            }
            result
        }
    }

    fun toggleFavorite(row: HermesModelOptionProvider, modelId: String) {
        val latestList = settingsStore.settingsFlow.value.hermesFavoriteModels[profileCacheKey].orEmpty()
        val updated = toggleHermesModelFavorite(latestList, row, modelId)
        appScope.launch {
            settingsStore.updateHermesFavoriteModels(
                profileCacheKey = profileCacheKey,
                favorites = updated,
                markDirty = true,
            )
            HermesModelFavoritesStore.pushToGateway(
                context = context,
                target = hermesTarget,
                client = okHttpClient,
                settingsStore = settingsStore,
                favorites = updated,
            )
        }
    }

    fun applyModel(
        upstreamProvider: String,
        modelId: String,
        confirmExpensive: Boolean = false,
    ) {
        if (applyingModel) return
        val serverSessionId = storedSessionId()
        if (serverSessionId.isNullOrBlank()) {
            // 草稿/新会话（尚无服务端 session id）：先在本地按 conversationId 暂存，会话创建成功后立刻补发 config.set。
            registry.stashDraftModel(
                conversationId = conversationId,
                provider = upstreamProvider,
                model = modelId,
            )
            onDismiss()
            return
        }
        applyingModel = true
        optimisticModel = upstreamProvider to modelId
        scope.launch {
            try {
                val outcome = HermesSessionModelConfig.setSessionModel(
                    context = context,
                    target = hermesTarget,
                    client = okHttpClient,
                    serverSessionId = serverSessionId,
                    upstreamProvider = upstreamProvider,
                    modelId = modelId,
                    confirmExpensiveModel = confirmExpensive,
                )
                if (outcome.confirmRequired) {
                    optimisticModel = null
                    pendingConfirm = PendingHermesModelConfirm(
                        upstreamProvider = outcome.provider ?: upstreamProvider,
                        modelId = outcome.model ?: modelId,
                        message = outcome.confirmMessage?.takeIf { it.isNotBlank() }
                            ?: context.getString(R.string.hermes_model_switch_confirm_fallback),
                    )
                    return@launch
                }
                val resolvedProvider = outcome.provider ?: upstreamProvider
                val resolvedModel = outcome.model ?: modelId
                registry.recordSessionModelSwitch(
                    conversationId = conversationId,
                    provider = resolvedProvider,
                    model = resolvedModel,
                )
                hermesSessionHub.recordSessionModelOverride(
                    conversationId = conversationId,
                    model = resolvedModel,
                    provider = resolvedProvider,
                )
                optimisticModel = null
                if (outcome.deferred) {
                    toaster.show(
                        context.getString(R.string.hermes_model_switch_deferred, resolvedModel),
                        type = ToastType.Info,
                    )
                }
                onDismiss()
            } catch (e: CancellationException) {
                optimisticModel = null
                throw e
            } catch (e: Exception) {
                optimisticModel = null
                toaster.show(
                    e.message?.takeIf { it.isNotBlank() }
                        ?: context.getString(R.string.hermes_model_switch_failed),
                    type = ToastType.Error,
                )
            } finally {
                applyingModel = false
            }
        }
    }

    fun applyEffort(level: String) {
        if (applyingEffort || applyingModel) return
        val serverSessionId = storedSessionId()
        if (serverSessionId.isNullOrBlank()) {
            val normalized = level.trim().lowercase()
            registry.stashDraftReasoningEffort(conversationId, normalized)
            HermesModelFavoritesStore.putCachedReasoningEffort(effortCacheKey, normalized)
            return
        }
        applyingEffort = true
        optimisticEffort = level.trim().lowercase()
        scope.launch {
            try {
                val applied = HermesSessionModelConfig.setSessionReasoningEffort(
                    context = context,
                    target = hermesTarget,
                    client = okHttpClient,
                    serverSessionId = serverSessionId,
                    effort = level,
                )
                registry.recordSessionReasoningEffort(conversationId, applied)
                HermesModelFavoritesStore.putCachedReasoningEffort(effortCacheKey, applied)
                optimisticEffort = null
            } catch (e: CancellationException) {
                optimisticEffort = null
                throw e
            } catch (e: Exception) {
                optimisticEffort = null
                toaster.show(
                    e.message?.takeIf { it.isNotBlank() }
                        ?: context.getString(R.string.hermes_reasoning_switch_failed),
                    type = ToastType.Error,
                )
            } finally {
                applyingEffort = false
            }
        }
    }

    val modelPanelContent: @Composable ColumnScope.() -> Unit = {
        ModelPanelSearchBar(
            value = searchKeywords,
            onValueChange = { searchKeywords = it },
        )

        loadState.error?.let { errorMessage ->
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.errorContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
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

        RegionLoading(
            visible = optionsLoading || applyingModel || applyingEffort,
            region = LoadingCoordinator.REGION_MODEL_PANEL,
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            skeleton = {
                SkeletonListPlaceholder(
                    items = 6,
                    itemHeight = 62.dp,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
                    verticalSpacing = 8.dp,
                    itemContainerColor = MaterialTheme.colorScheme.surface,
                )
            },
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            if (loadState.options != null && enabledProviders.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                ) {
                    Text(
                        text = stringResource(R.string.hermes_model_picker_none_selected),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(
                        onClick = {
                            onDismiss()
                            navController.navigate(
                                Screen.SettingProviderDetail(hermesTarget.provider.id.toString()),
                            )
                        },
                    ) {
                        Text(stringResource(R.string.hermes_model_go_provider_settings))
                    }
                }
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    if (favoriteEntries.isNotEmpty()) {
                        stickyHeader(key = "hermes-fav-header") {
                            Text(
                                text = stringResource(R.string.model_list_favorite),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }

                        items(
                            items = favoriteEntries,
                            key = { (row, modelId) -> "hermes-fav:${row.slug}:$modelId" },
                        ) { (row, modelId) ->
                            HermesModelOptionCard(
                                row = row,
                                modelId = modelId,
                                selected = row.matchesProvider(activeProvider) && modelId == activeModel,
                                favorited = true,
                                enabled = !applyingModel,
                                onSelect = { applyModel(row.slug, modelId) },
                                onToggleFavorite = { toggleFavorite(row, modelId) },
                            )
                        }
                    }

                    filteredProviders.forEach { (row, models) ->
                        stickyHeader(key = "hermes-header:${row.slug}") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = row.name,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                Text(
                                    text = row.slug,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        items(
                            items = models,
                            key = { modelId -> "hermes-item:${row.slug}:$modelId" },
                        ) { modelId ->
                            HermesModelOptionCard(
                                row = row,
                                modelId = modelId,
                                selected = row.matchesProvider(activeProvider) && modelId == activeModel,
                                favorited = isHermesModelFavorited(favoriteKeys, row, modelId),
                                enabled = !applyingModel,
                                onSelect = { applyModel(row.slug, modelId) },
                                onToggleFavorite = { toggleFavorite(row, modelId) },
                            )
                        }
                    }
                }
            }
        }
    }

    ReasoningPicker(
        reasoningLevels = effortChoices,
        reasoningLevel = activeEffort?.takeIf { it in effortChoices } ?: "medium",
        levelLabel = { reasoningEffortLabel(it) },
        heroLevel = ::hermesEffortHeroLevel,
        sliderEnabled = reasoningSupported && !applyingEffort && !applyingModel,
        onDismissRequest = onDismiss,
        title = activeModel.takeIf { it.isNotBlank() } ?: title,
        onHeroClick = null,
        panelSlot = { ModelPickerPanel(modelPanelContent) },
        onUpdateReasoningLevel = ::applyEffort,
    )

    pendingConfirm?.let { confirm ->
        AlertDialog(
            onDismissRequest = { pendingConfirm = null },
            title = { Text(stringResource(R.string.hermes_model_switch_confirm_title, confirm.modelId)) },
            text = { Text(confirm.message) },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingConfirm = null
                        applyModel(
                            upstreamProvider = confirm.upstreamProvider,
                            modelId = confirm.modelId,
                            confirmExpensive = true,
                        )
                    },
                ) {
                    Text(stringResource(R.string.confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingConfirm = null }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

@Composable
private fun HermesModelOptionCard(
    row: HermesModelOptionProvider,
    modelId: String,
    selected: Boolean,
    favorited: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit,
    onToggleFavorite: () -> Unit,
) {
    val cap = row.capabilities[modelId]
    val price = row.pricing[modelId]
    Card(
        onClick = onSelect,
        enabled = enabled,
        colors = CardDefaults.cardColors(
            containerColor = if (selected) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surface
            },
            contentColor = if (selected) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onSurface
            },
        ),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
        ) {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = MaterialTheme.shapes.small,
            ) {
                AutoAIIcon(
                    name = modelId,
                    modifier = Modifier
                        .padding(4.dp)
                        .size(32.dp),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = modelId,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    if (price?.free == true) {
                        Tag(type = TagType.SUCCESS) {
                            Text(stringResource(R.string.hermes_model_free_tag))
                        }
                    }
                    if (cap?.fast == true) {
                        Tag(type = TagType.WARNING) {
                            Text("Fast")
                        }
                    }
                    if (cap?.reasoning == true) {
                        Tag(type = TagType.INFO) {
                            Icon(
                                painter = painterResource(R.drawable.deepthink),
                                contentDescription = null,
                                modifier = Modifier.size(LocalTextStyle.current.lineHeight.toDp()),
                            )
                        }
                    }
                }
            }
            ModelFavoriteStarButton(
                favorited = favorited,
                onClick = onToggleFavorite,
            )
        }
    }
}

private fun hermesEffortHeroLevel(effort: String): ReasoningLevel = when (effort) {
    "minimal" -> ReasoningLevel.LOW
    "ultra" -> ReasoningLevel.MAX
    else -> ReasoningLevel.entries.first { it.effort == effort }
}

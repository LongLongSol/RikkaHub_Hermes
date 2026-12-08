package me.rerere.rikkahub.ui.pages.chat

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.surfaceColorAtElevation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.itemKey
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Clock01
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.Folder01
import me.rerere.hugeicons.stroke.MessageAdd01
import me.rerere.hugeicons.stroke.MoreVertical
import me.rerere.hugeicons.stroke.Notification01
import me.rerere.hugeicons.stroke.PencilEdit01
import me.rerere.hugeicons.stroke.Pin
import me.rerere.hugeicons.stroke.PinOff
import me.rerere.hugeicons.stroke.Refresh01
import me.rerere.hugeicons.stroke.Share04
import me.rerere.hugeicons.stroke.Tick02
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.ui.theme.extendColors

internal val DrawerTrailingButtonSize = ChatTopBarButtonSize
internal val DrawerTrailingIconSize = ChatTopBarIconSize
// MessageAdd01 是满框聊天气泡，视觉面积比同列的加号/三点/搜索更大，字形略收小以对齐视觉大小
private val DrawerNewChatIconSize = 20.dp
// 分类标题行统一高度（置顶 / 项目 / 全部对话一致），避免 48dp 按钮撑高行高留下大块顶空
private val DrawerCategoryTitleMinHeight = 40.dp
// 文字与右侧按钮共用底部留白；配合 16sp 行高使 48dp 按钮落在 [0, 48dp]，吃满下方 8dp 行间距且不侵入下一行
private val DrawerCategoryTitleBottomPadding = 8.dp
private val DrawerCategoryTitleFallbackBandHeight = 16.dp
internal val DrawerTrailingEndPadding = 8.dp
internal val DrawerContainerOuterPadding = 4.dp
internal val DrawerContainerInnerPadding = DrawerTrailingEndPadding - DrawerContainerOuterPadding

@Composable
internal fun ColumnScope.ConversationList(
    conversations: LazyPagingItems<Conversation>,
    listState: LazyListState,
    modifier: Modifier = Modifier,
    header: LazyListScope.() -> Unit,
    projects: LazyListScope.() -> Unit,
    footer: (LazyListScope.() -> Unit)? = null,
    pinned: List<Conversation>,
    onNewChat: (() -> Unit)?,
    emptyContent: (@Composable () -> Unit)?,
    row: @Composable (Conversation, Modifier) -> Unit,
) {
    LazyColumn(
        state = listState,
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        header()
        if (pinned.isNotEmpty()) {
            item(key = "pinned_header") {
                DrawerCategoryTitle(R.string.chat_page_drawer_pinned)
            }
            items(count = pinned.size, key = { "pinned:${pinned[it].id}" }) { index ->
                row(pinned[index], Modifier.animateItem())
            }
        }
        projects()
        item(key = "all_conversations_header") {
            if (onNewChat == null) {
                DrawerCategoryTitle(R.string.chat_page_drawer_all_chats)
            } else {
                DrawerCategoryTitle(R.string.chat_page_drawer_all_chats) {
                    IconButton(
                        onClick = onNewChat,
                        modifier = Modifier.size(DrawerTrailingButtonSize),
                    ) {
                        Icon(
                            imageVector = HugeIcons.MessageAdd01,
                            contentDescription = stringResource(R.string.chat_page_drawer_new_chat),
                            modifier = Modifier.size(DrawerNewChatIconSize),
                        )
                    }
                }
            }
        }
        if (conversations.itemCount == 0 && emptyContent != null) {
            item(key = "conversation_status") { emptyContent() }
        }
        items(
            count = conversations.itemCount,
            key = conversations.itemKey { it.id.toString() },
        ) { index ->
            val conversation = conversations[index]
            if (conversation != null) {
                row(conversation, Modifier.animateItem())
            }
        }
        footer?.invoke(this)
    }
}

@Composable
internal fun DrawerCategoryTitle(
    @StringRes label: Int,
    action: (@Composable () -> Unit)? = null,
) {
    val titleStyle = MaterialTheme.typography.labelSmall
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = DrawerCategoryTitleMinHeight)
            .padding(start = 16.dp, end = DrawerTrailingEndPadding),
        verticalAlignment = Alignment.Bottom,
    ) {
        Text(
            text = stringResource(label),
            style = titleStyle,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .weight(1f)
                .padding(bottom = DrawerCategoryTitleBottomPadding),
        )
        if (action != null) {
            Box(
                modifier = Modifier
                    .padding(bottom = DrawerCategoryTitleBottomPadding)
                    .layout { measurable, constraints ->
                        // 按钮仍按 48dp 完整测量保住触控区，仅向标题行上报与文字行高一致的占位高度，
                        // 使图标视觉中心与贴底文字对齐，且不把有按钮的标题行撑高到 48dp 以上。
                        val placeable = measurable.measure(
                            constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity),
                        )
                        val bandHeight = if (titleStyle.lineHeight.isSp) {
                            titleStyle.lineHeight.roundToPx()
                        } else {
                            DrawerCategoryTitleFallbackBandHeight.roundToPx()
                        }
                        layout(placeable.width, bandHeight) {
                            placeable.placeRelative(0, (bandHeight - placeable.height) / 2)
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                action()
            }
        }
    }
}

@Composable
internal fun ConversationItem(
    conversation: Conversation,
    selected: Boolean,
    loading: Boolean,
    modifier: Modifier = Modifier,
    inContainer: Boolean = false,
    unread: Boolean = false,
    archived: Boolean = false,
    onDelete: (Conversation) -> Unit = {},
    onEditTitle: (Conversation) -> Unit = {},
    onExport: (Conversation) -> Unit = {},
    onPin: ((Conversation) -> Unit)? = null,
    onArchive: ((Conversation) -> Unit)? = null,
    onToggleUnread: ((Conversation) -> Unit)? = null,
    onMove: ((Conversation) -> Unit)? = null,
    @StringRes moveLabel: Int = R.string.chat_page_move_to_folder,
    onClick: (Conversation) -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val focusManager = LocalFocusManager.current
    val backgroundColor = if (selected) {
        MaterialTheme.colorScheme.surfaceColorAtElevation(8.dp)
    } else {
        Color.Transparent
    }
    var showDropdownMenu by remember {
        mutableStateOf(false)
    }
    val openMenu = {
        // Also clear chat input focus when the drawer is permanently visible.
        focusManager.clearFocus(force = true)
        showDropdownMenu = true
    }
    val unreadLabel = stringResource(R.string.chat_page_drawer_unread)
    Box(
        modifier = modifier
            .then(if (inContainer) Modifier else Modifier.padding(horizontal = DrawerContainerOuterPadding))
            .clip(RoundedCornerShape(50f))
            .combinedClickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                onClick = { onClick(conversation) },
                onLongClick = openMenu,
            )
            .background(backgroundColor),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = DrawerTrailingButtonSize)
                .padding(
                    start = 12.dp,
                    end = if (inContainer) 0.dp else DrawerContainerInnerPadding,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            AnimatedVisibility(unread) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary)
                        .semantics {
                            contentDescription = unreadLabel
                        },
                )
            }
            Text(
                text = conversation.title.ifBlank { stringResource(id = R.string.chat_page_new_message) },
                fontWeight = if (unread) FontWeight.SemiBold else null,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )

            // 置顶图标
            AnimatedVisibility(conversation.isPinned && !archived) {
                Icon(
                    imageVector = HugeIcons.Pin,
                    contentDescription = stringResource(R.string.chat_page_drawer_pinned),
                    modifier = Modifier.size(12.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
            AnimatedVisibility(loading) {
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(MaterialTheme.extendColors.green6)
                        .size(4.dp)
                        .semantics {
                            contentDescription = "Loading"
                        },
                )
            }
            // 三点菜单入口与长按手势共用同一份 DropdownMenu 与动作列表
            Box {
                IconButton(
                    onClick = openMenu,
                    modifier = Modifier.size(DrawerTrailingButtonSize),
                    colors = IconButtonDefaults.iconButtonColors(
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    ),
                ) {
                    Icon(
                        imageVector = HugeIcons.MoreVertical,
                        contentDescription = stringResource(R.string.chat_page_drawer_conversation_menu),
                        modifier = Modifier.size(DrawerTrailingIconSize),
                    )
                }
                DropdownMenu(
                    expanded = showDropdownMenu,
                    onDismissRequest = { showDropdownMenu = false },
                ) {
                    ConversationMenuItems(
                        conversation = conversation,
                        unread = unread,
                        archived = archived,
                        onDismiss = { showDropdownMenu = false },
                        onPin = onPin,
                        onArchive = onArchive,
                        onToggleUnread = onToggleUnread,
                        onEditTitle = onEditTitle,
                        onMove = onMove,
                        moveLabel = moveLabel,
                        onExport = onExport,
                        onDelete = onDelete,
                    )
                }
            }
        }
    }
}

@Composable
private fun ConversationMenuItems(
    conversation: Conversation,
    unread: Boolean,
    archived: Boolean,
    onDismiss: () -> Unit,
    onPin: ((Conversation) -> Unit)?,
    onArchive: ((Conversation) -> Unit)?,
    onToggleUnread: ((Conversation) -> Unit)?,
    onEditTitle: (Conversation) -> Unit,
    onMove: ((Conversation) -> Unit)?,
    @StringRes moveLabel: Int,
    onExport: (Conversation) -> Unit,
    onDelete: (Conversation) -> Unit,
) {
    if (onPin != null) {
        DropdownMenuItem(
            text = {
                Text(
                    stringResource(
                        if (conversation.isPinned) {
                            R.string.chat_page_drawer_unpin_chat
                        } else {
                            R.string.chat_page_drawer_pin_chat
                        },
                    ),
                )
            },
            onClick = {
                onDismiss()
                onPin(conversation)
            },
            leadingIcon = { Icon(if (conversation.isPinned) HugeIcons.PinOff else HugeIcons.Pin, null) },
        )
    }

    if (onToggleUnread != null) {
        DropdownMenuItem(
            text = {
                Text(
                    stringResource(
                        if (unread) {
                            R.string.chat_page_drawer_mark_read
                        } else {
                            R.string.chat_page_drawer_mark_unread
                        },
                    ),
                )
            },
            onClick = {
                onDismiss()
                onToggleUnread(conversation)
            },
            leadingIcon = { Icon(if (unread) HugeIcons.Tick02 else HugeIcons.Notification01, null) },
        )
    }

    if (onArchive != null) {
        DropdownMenuItem(
            text = {
                Text(
                    stringResource(
                        if (archived) {
                            R.string.chat_page_drawer_unarchive_chat
                        } else {
                            R.string.chat_page_drawer_archive_chat
                        },
                    ),
                )
            },
            onClick = {
                onDismiss()
                onArchive(conversation)
            },
            leadingIcon = { Icon(if (archived) HugeIcons.Refresh01 else HugeIcons.Clock01, null) },
        )
    }

    DropdownMenuItem(
        text = {
            Text(stringResource(id = R.string.chat_page_edit_title))
        },
        onClick = {
            onEditTitle(conversation)
            onDismiss()
        },
        leadingIcon = {
            Icon(HugeIcons.PencilEdit01, null)
        },
    )

    if (onMove != null) {
        DropdownMenuItem(
            text = { Text(stringResource(moveLabel)) },
            onClick = {
                onDismiss()
                onMove(conversation)
            },
            leadingIcon = { Icon(HugeIcons.Folder01, null) },
        )
    }

    DropdownMenuItem(
        text = {
            Text(stringResource(id = R.string.export_title))
        },
        onClick = {
            onExport(conversation)
            onDismiss()
        },
        leadingIcon = {
            Icon(HugeIcons.Share04, null)
        },
    )

    val errorColor = MaterialTheme.colorScheme.error
    DropdownMenuItem(
        text = {
            Text(stringResource(id = R.string.chat_page_delete))
        },
        onClick = {
            onDelete(conversation)
            onDismiss()
        },
        leadingIcon = {
            Icon(HugeIcons.Delete01, null)
        },
        colors = MenuDefaults.itemColors(
            textColor = errorColor,
            leadingIconColor = errorColor,
        ),
    )
}

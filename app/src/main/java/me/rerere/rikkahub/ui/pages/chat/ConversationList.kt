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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.itemKey
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.Folder01
import me.rerere.hugeicons.stroke.MessageAdd01
import me.rerere.hugeicons.stroke.PencilEdit01
import me.rerere.hugeicons.stroke.Pin
import me.rerere.hugeicons.stroke.PinOff
import me.rerere.hugeicons.stroke.Share04
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.ui.theme.extendColors

@Composable
internal fun ColumnScope.ConversationList(
    conversations: LazyPagingItems<Conversation>,
    listState: LazyListState,
    modifier: Modifier = Modifier,
    header: LazyListScope.() -> Unit,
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
        item(key = "all_conversations_header") {
            if (onNewChat == null) {
                DrawerCategoryTitle(R.string.chat_page_drawer_all_chats)
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    DrawerCategoryTitle(
                        label = R.string.chat_page_drawer_all_chats,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onNewChat) {
                        Icon(HugeIcons.MessageAdd01, stringResource(R.string.chat_page_drawer_new_chat))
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
    }
}

@Composable
internal fun DrawerCategoryTitle(
    @StringRes label: Int,
    modifier: Modifier = Modifier,
    startPadding: Dp = 12.dp,
) {
    Text(
        text = stringResource(label),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(start = startPadding),
    )
}

@Composable
internal fun ConversationItem(
    conversation: Conversation,
    selected: Boolean,
    loading: Boolean,
    modifier: Modifier = Modifier,
    onDelete: (Conversation) -> Unit = {},
    onEditTitle: (Conversation) -> Unit = {},
    onExport: (Conversation) -> Unit = {},
    onPin: ((Conversation) -> Unit)? = null,
    onMove: ((Conversation) -> Unit)? = null,
    @StringRes moveLabel: Int = R.string.chat_page_move_to_folder,
    onClick: (Conversation) -> Unit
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
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(50f))
            .combinedClickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                onClick = { onClick(conversation) },
                onLongClick = {
                    // Also clear chat input focus when the drawer is permanently visible.
                    focusManager.clearFocus(force = true)
                    showDropdownMenu = true
                }
            )
            .background(backgroundColor),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = conversation.title.ifBlank { stringResource(id = R.string.chat_page_new_message) },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.weight(1f))

            // 置顶图标
            AnimatedVisibility(conversation.isPinned) {
                Icon(
                    imageVector = HugeIcons.Pin,
                    contentDescription = stringResource(R.string.chat_page_drawer_pinned),
                    modifier = Modifier.size(12.dp),
                    tint = MaterialTheme.colorScheme.primary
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
                        }
                )
            }
            DropdownMenu(
                expanded = showDropdownMenu,
                onDismissRequest = { showDropdownMenu = false },
            ) {
                if (onPin != null) {
                    DropdownMenuItem(
                        text = {
                            Text(stringResource(
                                if (conversation.isPinned) R.string.chat_page_drawer_unpin_chat else R.string.chat_page_drawer_pin_chat,
                            ))
                        },
                        onClick = {
                            showDropdownMenu = false
                            onPin(conversation)
                        },
                        leadingIcon = { Icon(if (conversation.isPinned) HugeIcons.PinOff else HugeIcons.Pin, null) },
                    )
                }

                DropdownMenuItem(
                    text = {
                        Text(stringResource(id = R.string.chat_page_edit_title))
                    },
                    onClick = {
                        onEditTitle(conversation)
                        showDropdownMenu = false
                    },
                    leadingIcon = {
                        Icon(HugeIcons.PencilEdit01, null)
                    }
                )

                if (onMove != null) {
                    DropdownMenuItem(
                        text = { Text(stringResource(moveLabel)) },
                        onClick = {
                            showDropdownMenu = false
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
                        showDropdownMenu = false
                    },
                    leadingIcon = {
                        Icon(HugeIcons.Share04, null)
                    }
                )

                val errorColor = MaterialTheme.colorScheme.error
                DropdownMenuItem(
                    text = {
                        Text(stringResource(id = R.string.chat_page_delete))
                    },
                    onClick = {
                        onDelete(conversation)
                        showDropdownMenu = false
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
        }
    }
}

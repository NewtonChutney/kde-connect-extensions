// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
package org.kde.kdeconnect.plugins.llm

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.kde.kdeconnect.ui.compose.KdeTopAppBar
import org.kde.kdeconnect_tp.R

@Composable
internal fun ChatScreen(deviceName: String, chat: ChatSession?, onBack: () -> Unit) {
    var confirmClear by remember { mutableStateOf(false) }
    Scaffold(
        modifier = Modifier.imePadding(),
        topBar = {
            KdeTopAppBar(
                title = stringResource(R.string.pref_plugin_llm),
                subTitle = deviceName,
                navIconDescription = stringResource(androidx.appcompat.R.string.abc_action_bar_up_description),
                navIconOnClick = onBack,
                actions = {
                    if (chat != null && (chat.conversation.turns.isNotEmpty() || chat.historyError)) {
                        IconButton(onClick = { confirmClear = true }) {
                            Icon(Icons.Default.Delete, stringResource(R.string.llm_clear))
                        }
                    }
                }
            )
        }
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (chat == null) {
                Notice(stringResource(R.string.llm_disconnected))
                return@Column
            }
            Column(Modifier.widthIn(max = 760.dp).fillMaxSize().padding(horizontal = 16.dp)) {
                ModelPicker(chat)
                if (!chat.connected) Notice(stringResource(R.string.llm_disconnected))
                if (chat.historyError) Notice(stringResource(R.string.llm_history_error))
                if (chat.connected) chat.error?.let { error ->
                    Notice(chat.remoteError ?: stringResource(error), chat::dismissError)
                }
                val list = rememberLazyListState()
                val turns = chat.conversation.turns
                if (turns.isEmpty()) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        if (chat.loaded) Welcome(deviceName) else CircularProgressIndicator()
                    }
                } else {
                    // Keep the bottom pinned as tokens arrive, unless the reader scrolls up.
                    LazyColumn(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        state = list,
                        reverseLayout = true,
                        contentPadding = PaddingValues(vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.Bottom)
                    ) {
                        items(turns.size) { index ->
                            val active = index == 0 && chat.generating
                            // Reverse the turn order, not the content within each turn.
                            Column {
                                Exchange(turns[turns.lastIndex - index], if (active) chat.partial else null)
                                if (index == 0 && !active) {
                                    TextButton(onClick = {
                                        chat.regenerate()
                                        list.requestScrollToItem(0)
                                    }, enabled = chat.canSend) {
                                        Text(stringResource(R.string.llm_regenerate))
                                    }
                                }
                            }
                        }
                    }
                }
                Composer(chat) { list.requestScrollToItem(0) }
            }
        }
    }

    if (confirmClear && chat != null) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(stringResource(R.string.llm_clear_title)) },
            text = { Text(stringResource(R.string.llm_clear_body, deviceName)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    chat.clear()
                }) { Text(stringResource(R.string.llm_clear)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text(stringResource(android.R.string.cancel)) }
            }
        )
    }
}

@Composable
private fun ModelPicker(chat: ChatSession) {
    var expanded by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            OutlinedButton(
                modifier = Modifier.fillMaxWidth(),
                enabled = chat.canSend,
                onClick = { expanded = true },
            ) {
                Text(
                    when {
                        chat.refreshing -> stringResource(R.string.llm_loading)
                        chat.models.isEmpty() -> stringResource(R.string.llm_model)
                        else -> chat.conversation.model.orEmpty()
                    },
                    modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Icon(Icons.Default.ArrowDropDown, stringResource(R.string.llm_model))
            }
            DropdownMenu(expanded = expanded && chat.canSend, onDismissRequest = { expanded = false }) {
                chat.models.forEach { model ->
                    DropdownMenuItem(
                        text = { Text(model) },
                        onClick = {
                            expanded = false
                            chat.select(model)
                        }
                    )
                }
            }
        }
        IconButton(onClick = chat::refresh, enabled = chat.connected && chat.loaded && !chat.refreshing && !chat.generating) {
            if (chat.refreshing) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            else Icon(Icons.Default.Refresh, stringResource(R.string.llm_refresh))
        }
    }
}

@Composable
private fun Notice(message: String, dismiss: (() -> Unit)? = null) {
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.errorContainer) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                message, Modifier.weight(1f).padding(12.dp), style = MaterialTheme.typography.bodyMedium,
                maxLines = 4, overflow = TextOverflow.Ellipsis,
            )
            if (dismiss != null) IconButton(onClick = dismiss) {
                Icon(Icons.Default.Close, stringResource(android.R.string.cancel))
            }
        }
    }
}

@Composable
private fun Welcome(deviceName: String) {
    Column(
        Modifier.padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(
            painterResource(R.drawable.llm_chat_24dp), null, Modifier.size(48.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        Text(stringResource(R.string.llm_intro), style = MaterialTheme.typography.titleLarge)
        Text(
            stringResource(R.string.llm_intro_detail, deviceName), textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun Exchange(turn: Turn, partial: String?) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.align(Alignment.End).padding(start = 36.dp)) {
            Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(20.dp, 20.dp, 4.dp, 20.dp)) {
                SelectionContainer { Text(turn.prompt, Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) }
            }
        }
        Text(
            turn.model, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        if (partial != null) {
            if (partial.isNotEmpty()) Text(partial)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                Text(stringResource(R.string.llm_generating), style = MaterialTheme.typography.labelMedium)
            }
        } else {
            if (turn.answer.isNotEmpty()) Markdown(turn.answer)
            if (!turn.complete) {
                Text(
                    stringResource(R.string.llm_interrupted), style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun Composer(chat: ChatSession, onSubmitted: () -> Unit) {
    val draft = chat.draft
    val tooLong = draft.length > MAX_CONTENT
    Row(
        Modifier.padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        OutlinedTextField(
            value = draft,
            onValueChange = { chat.draft = it },
            modifier = Modifier.weight(1f),
            placeholder = { Text(stringResource(R.string.llm_prompt)) },
            shape = RoundedCornerShape(24.dp),
            maxLines = 4,
            isError = tooLong,
            supportingText = if (tooLong) ({ Text(stringResource(R.string.llm_too_long)) }) else null,
        )
        if (chat.generating) {
            OutlinedButton(onClick = chat::stop) { Text(stringResource(R.string.llm_stop)) }
        } else {
            FilledIconButton(
                enabled = chat.canSend && !tooLong && draft.isNotBlank(),
                onClick = {
                    if (chat.submit(draft)) {
                        chat.draft = ""
                        onSubmitted()
                    }
                }
            ) { Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.llm_send)) }
        }
    }
}

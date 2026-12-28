package net.exyz.app.ui.post

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import net.exyz.app.R
import net.exyz.app.model.Site
import net.exyz.app.ui.components.ExpressiveLoadingIndicator
import net.exyz.app.ui.navigation.PageTitle
import net.exyz.app.ui.theme.appFullShape
import net.exyz.app.state.CommentState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CommentSheet(
    state: CommentState,
    site: Site,
    signedIn: Boolean,
    close: () -> Unit,
    login: () -> Unit,
    reload: () -> Unit,
    more: () -> Unit,
    send: (String) -> Unit,
    openProfile: (Long, String) -> Unit,
) {
    val sending by rememberUpdatedState(state.sending)
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        confirmValueChange = { target -> target != SheetValue.Hidden || !sending },
    )
    ModalBottomSheet(
        onDismissRequest = { if (!state.sending) close() },
        sheetState = sheetState,
    ) {
        CommentSheetContent(state, site, signedIn, close, login, reload, more, send, openProfile)
    }
}

@Composable
private fun CommentSheetContent(
    state: CommentState,
    site: Site,
    signedIn: Boolean,
    close: () -> Unit,
    login: () -> Unit,
    reload: () -> Unit,
    more: () -> Unit,
    send: (String) -> Unit,
    openProfile: (Long, String) -> Unit,
) {
    var draft by rememberSaveable(site, state.postId) { mutableStateOf("") }
    val listState = rememberLazyListState()
    var handledSentId by rememberSaveable(site, state.postId) { mutableLongStateOf(-1L) }
    LaunchedEffect(site, state.postId, state.sentId) {
        val id = state.sentId
        if (id != null && id != handledSentId) {
            draft = ""
            handledSentId = id
            listState.scrollToItem(0)
        }
    }
    val error = state.error
    val sendError = state.sendError
    val comments = state.comments
    val trimmed = draft.trim()
    val canSend = signedIn && trimmed.isNotEmpty() && !state.sending && !state.loading
    fun submit() {
        if (canSend) send(trimmed)
    }
    Column(Modifier.fillMaxWidth().fillMaxHeight(0.9f).imePadding()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f)) {
                PageTitle(stringResource(R.string.comments_title), R.string.hint_comments)
            }
            IconButton(onClick = reload, enabled = !state.loading && !state.sending) {
                Icon(Icons.Default.Refresh, stringResource(R.string.refresh))
            }
            IconButton(onClick = close, enabled = !state.sending) {
                Icon(Icons.Default.Close, stringResource(R.string.close))
            }
        }
        if (state.loading && comments.isNotEmpty()) {
            LinearWavyProgressIndicator(Modifier.fillMaxWidth())
        }
        Box(Modifier.fillMaxWidth().weight(1f)) {
            when {
                comments.isEmpty() && error != null -> ErrorState(error, reload, Modifier.align(Alignment.Center))
                comments.isEmpty() && state.loading -> ExpressiveLoadingIndicator(Modifier.align(Alignment.Center))
                comments.isEmpty() && state.hasMore -> OutlinedButton(more, Modifier.align(Alignment.Center), shape = appFullShape()) {
                    Text(stringResource(R.string.comment_load_more))
                }
                comments.isEmpty() -> Text(
                    stringResource(R.string.comment_empty),
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                else -> LazyColumn(
                    Modifier.fillMaxSize(),
                    state = listState,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                ) {
                    if (error != null) {
                        item(key = "error") {
                            Box(Modifier.padding(bottom = 12.dp)) {
                                InlineError(error, if (state.hasMore) more else reload)
                            }
                        }
                    }
                    items(comments, key = { it.id }) { comment -> CommentItem(comment, site, openProfile) }
                    if (state.hasMore) {
                        item(key = "more") {
                            Box(Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
                                OutlinedButton(onClick = more, enabled = !state.loading && !state.sending, shape = appFullShape()) {
                                    Text(stringResource(R.string.comment_load_more))
                                }
                            }
                        }
                    }
                }
            }
        }
        HorizontalDivider()
        if (signedIn) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        modifier = Modifier.weight(1f),
                        enabled = !state.sending,
                        placeholder = { Text(stringResource(R.string.comment_hint)) },
                        maxLines = 4,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { submit() }),
                    )
                    Button(
                        onClick = { submit() },
                        enabled = canSend,
                        modifier = Modifier.padding(bottom = 8.dp),
                        shape = appFullShape(),
                    ) {
                        if (state.sending) {
                            ExpressiveLoadingIndicator(
                                Modifier.size(18.dp),
                                color = LocalContentColor.current,
                            )
                        } else {
                            Text(stringResource(R.string.comment_send))
                        }
                    }
                }
                if (sendError != null) {
                    Text(
                        stringResource(sendError),
                        modifier = Modifier.padding(top = 6.dp),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        } else {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    stringResource(R.string.comment_sign_in_prompt),
                    modifier = Modifier.weight(1f),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(onClick = login, shape = appFullShape()) { Text(stringResource(R.string.comment_sign_in)) }
            }
        }
    }
}

@Composable
private fun ErrorState(error: Int, retry: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier.padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(error), textAlign = TextAlign.Center)
        Button(onClick = retry, shape = appFullShape()) { Text(stringResource(R.string.retry)) }
    }
}

@Composable
private fun InlineError(error: Int, retry: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(error),
                modifier = Modifier.weight(1f),
                color = MaterialTheme.colorScheme.onErrorContainer,
                style = MaterialTheme.typography.bodyMedium,
            )
            TextButton(
                onClick = retry,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onErrorContainer),
            ) {
                Text(stringResource(R.string.retry))
            }
        }
    }
}


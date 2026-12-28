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
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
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
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import net.exyz.app.R
import net.exyz.app.model.Site
import net.exyz.app.state.COMMENT_LIMIT
import net.exyz.app.state.CommentState
import net.exyz.app.state.CommentThread
import net.exyz.app.ui.components.ExpressiveLoadingIndicator
import net.exyz.app.ui.navigation.PageTitle
import net.exyz.app.ui.theme.appFullShape

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CommentSheet(
    state: CommentState,
    site: Site,
    signedIn: Boolean,
    close: () -> Unit,
    login: () -> Unit,
    thread: CommentThread,
    openProfile: (Long, String) -> Unit,
) {
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )
    ModalBottomSheet(
        onDismissRequest = close,
        sheetState = sheetState,
    ) {
        CommentSheetContent(state, site, signedIn, close, login, thread, openProfile)
    }
}

@Composable
private fun CommentSheetContent(
    state: CommentState,
    site: Site,
    signedIn: Boolean,
    close: () -> Unit,
    login: () -> Unit,
    thread: CommentThread,
    openProfile: (Long, String) -> Unit,
) {
    val reload = { thread.load(reset = true) }
    val more = { thread.load(reset = false) }
    val focus = remember { FocusRequester() }
    val bringIntoView = remember { BringIntoViewRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val scope = rememberCoroutineScope()
    var selection by remember(thread) { mutableStateOf<TextRange?>(null) }
    var composition by remember(thread) { mutableStateOf<TextRange?>(null) }
    val listState = rememberLazyListState()
    var handledSentId by remember(thread, state.postId) { mutableLongStateOf(state.sentId ?: -1L) }
    LaunchedEffect(site, state.postId, state.sentId) {
        val id = state.sentId
        if (id != null && id != handledSentId) {
            selection = null
            composition = null
            handledSentId = id
            listState.scrollToItem(0)
        }
    }
    val error = state.error
    val canReload = !state.loading && state.listWaitMs == 0L && (!state.sending || state.edit != null)
    val comments = state.comments
    val count = state.characterCount
    val overLimit = count > COMMENT_LIMIT
    val edit = state.edit
    val sendError = when {
        overLimit -> R.string.comment_too_long
        state.sendError != null -> state.sendError
        edit != null && !state.loading && comments.none { it.id == edit.id && it.canEditOrHide(state.viewerId) } ->
            R.string.comment_edit_unavailable
        else -> null
    }
    val announcement = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
    fun focusComposer() {
        selection = null
        composition = null
        focus.requestFocus()
        keyboard?.show()
        scope.launch { bringIntoView.bringIntoView() }
    }
    if (state.hideId != null) {
        AlertDialog(
            onDismissRequest = thread::cancelHide,
            title = { Text(stringResource(R.string.comment_hide_title)) },
            text = {
                Column {
                    Text(stringResource(R.string.comment_hide_warning), modifier = announcement)
                    if (state.hideError != null) {
                        Text(stringResource(state.hideError), modifier = announcement.padding(top = 12.dp),
                            color = MaterialTheme.colorScheme.error)
                    }
                    if (state.hideWaitMs > 0) {
                        Text(stringResource(R.string.vote_wait, 1 + (state.hideWaitMs - 1) / 1000),
                            modifier = announcement.padding(top = 8.dp))
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = if (state.hideSignIn) login else thread::confirmHide,
                    enabled = !state.hidePending && state.hideWaitMs == 0L,
                    modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).then(announcement)) {
                    Text(stringResource(when {
                        state.hideSignIn -> R.string.sign_in
                        state.hidePending -> R.string.comment_hide_pending
                        state.hideUncertain -> R.string.comment_hide_check
                        else -> R.string.comment_hide
                    }))
                }
            },
            dismissButton = {
                TextButton(onClick = thread::cancelHide, enabled = !state.hidePending,
                    modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
    val voteSnacks = remember { SnackbarHostState() }
    state.votes.forEach { (id, vote) ->
        androidx.compose.runtime.key(id) { VoteSnackbar(vote.problem, voteSnacks, login) }
    }
    Column(Modifier.fillMaxWidth().fillMaxHeight(0.9f).imePadding()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f)) {
                PageTitle(stringResource(R.string.comments_title), R.string.hint_comments)
            }
            IconButton(onClick = reload, enabled = canReload) {
                Icon(Icons.Default.Refresh, stringResource(R.string.refresh))
            }
            IconButton(onClick = close) {
                Icon(Icons.Default.Close, stringResource(R.string.close))
            }
        }
        if (signedIn && state.viewerProblem != null) {
            val problem = state.viewerProblem
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (problem.retryAfterMs > 0) stringResource(R.string.vote_wait, 1 + (problem.retryAfterMs - 1) / 1000)
                    else stringResource(problem.message), Modifier.weight(1f).then(announcement))
                TextButton(onClick = if (problem.signIn) login else thread::retryVerification,
                    enabled = problem.retryAfterMs == 0L, modifier = Modifier.sizeIn(minHeight = 48.dp)) {
                    Text(stringResource(if (problem.signIn) R.string.sign_in else R.string.retry))
                }
            }
        }
        if (state.loading && comments.isNotEmpty()) {
            LinearWavyProgressIndicator(Modifier.fillMaxWidth())
        }
        Box(Modifier.fillMaxWidth().weight(1f)) {
            when {
                comments.isEmpty() && error != null -> ErrorState(error, { thread.load(state.failedReset) }, state.listWaitMs, Modifier.align(Alignment.Center))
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
                                InlineError(error, { thread.load(state.failedReset) }, state.listWaitMs)
                            }
                        }
                    }
                    items(comments, key = { it.id }) { comment ->
                        val canChangeMode = !state.sending && edit == null
                        CommentItem(comment, site, openProfile,
                            quoteEnabled = canChangeMode, quote = if (signedIn) { id -> thread.quote(id); focusComposer() } else null,
                            viewerId = state.viewerId.takeIf { signedIn }, vote = state.votes[comment.id],
                            onVote = thread::vote, retryVote = thread::retryVote,
                            editEnabled = canChangeMode && comment.id !in state.pendingEdits &&
                                comment.id !in state.blockedHides && state.hideId != comment.id,
                            edit = if (signedIn) { id -> thread.edit(id); focusComposer() } else null,
                            hide = if (signedIn) thread::requestHide else null,
                            hideEnabled = state.editingId != comment.id && comment.id !in state.pendingEdits)
                    }
                    if (state.hasMore) {
                        item(key = "more") {
                            Box(Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
                                OutlinedButton(onClick = more, enabled = canReload, shape = appFullShape()) {
                                    Text(stringResource(R.string.comment_load_more))
                                }
                            }
                        }
                    }
                }
            }
            SnackbarHost(voteSnacks, Modifier.align(Alignment.BottomCenter))
        }
        HorizontalDivider()
        if (signedIn) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                if (edit != null) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(R.string.comment_editing, edit.id),
                            modifier = Modifier.weight(1f).then(announcement),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        TextButton(
                            onClick = { thread.cancelEdit(); focusComposer() }, enabled = !state.sending,
                            modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                        ) { Text(stringResource(R.string.cancel)) }
                    }
                }
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = TextFieldValue(state.draft, selection ?: TextRange(state.draft.length), composition),
                        onValueChange = {
                            selection = it.selection
                            composition = it.composition
                            if (it.text != state.draft) thread.updateDraft(it.text)
                        },
                        modifier = Modifier.weight(1f).focusRequester(focus).bringIntoViewRequester(bringIntoView),
                        enabled = !state.sending,
                        isError = overLimit,
                        label = { Text(stringResource(if (edit == null) R.string.comment_hint else R.string.comment_edit)) },
                        maxLines = 4,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { thread.send() }),
                    )
                    Button(
                        onClick = thread::send,
                        enabled = state.canSend,
                        modifier = Modifier.padding(bottom = 8.dp).sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                        shape = appFullShape(),
                    ) {
                        if (state.sending) {
                            val pending = stringResource(if (edit == null) R.string.comment_sending else R.string.comment_saving)
                            ExpressiveLoadingIndicator(
                                Modifier.size(18.dp).then(announcement).semantics { contentDescription = pending },
                                color = LocalContentColor.current,
                            )
                        } else {
                            val action = when {
                                edit == null -> R.string.comment_send
                                edit.unconfirmedBody != null -> R.string.comment_check
                                else -> R.string.comment_save
                            }
                            Text(stringResource(action))
                        }
                    }
                }
                if (count >= COMMENT_LIMIT - 1_000) {
                    Text(
                        stringResource(R.string.comment_count, count, COMMENT_LIMIT),
                        modifier = Modifier.align(Alignment.End),
                        color = if (overLimit) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (sendError != null) {
                    Text(
                        if (state.sendLimited && state.sendRetryAfterMs > 0)
                            stringResource(R.string.vote_wait, 1 + (state.sendRetryAfterMs - 1) / 1000)
                        else stringResource(sendError),
                        modifier = announcement.padding(top = 6.dp),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                } else if (state.editSaved) {
                    Text(stringResource(R.string.comment_edit_saved), modifier = announcement, style = MaterialTheme.typography.bodySmall)
                } else if (state.sentId != null && state.draft.isEmpty()) {
                    Text(stringResource(R.string.comment_sent), modifier = announcement, style = MaterialTheme.typography.bodySmall)
                }
                if (state.viewerProblem?.signIn != true && (state.sendError == R.string.auth_error || error == R.string.auth_error)) {
                    TextButton(onClick = login, modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)) {
                        Text(stringResource(R.string.comment_sign_in))
                    }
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
private fun ErrorState(error: Int, retry: () -> Unit, waitMs: Long, modifier: Modifier = Modifier) {
    Column(
        modifier.padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(if (waitMs > 0) stringResource(R.string.vote_wait, 1 + (waitMs - 1) / 1000) else stringResource(error), textAlign = TextAlign.Center,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        Button(onClick = retry, enabled = waitMs == 0L, shape = appFullShape()) { Text(stringResource(R.string.retry)) }
    }
}

@Composable
private fun InlineError(error: Int, retry: () -> Unit, waitMs: Long) {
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
                if (waitMs > 0) stringResource(R.string.vote_wait, 1 + (waitMs - 1) / 1000) else stringResource(error),
                modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                color = MaterialTheme.colorScheme.onErrorContainer,
                style = MaterialTheme.typography.bodyMedium,
            )
            TextButton(
                onClick = retry,
                enabled = waitMs == 0L,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onErrorContainer),
            ) {
                Text(stringResource(R.string.retry))
            }
        }
    }
}


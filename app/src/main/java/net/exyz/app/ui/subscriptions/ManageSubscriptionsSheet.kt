package net.exyz.app.ui.subscriptions

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import net.exyz.app.R
import net.exyz.app.model.ArtistTagError
import net.exyz.app.model.ArtistTagValidation
import net.exyz.app.model.Site
import net.exyz.app.model.isEligibleArtistTag
import net.exyz.app.model.validateArtistTag
import net.exyz.app.ui.theme.appFullShape

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ManageSubscriptionsSheet(
    site: Site,
    subscriptions: List<String>,
    suggestions: List<String>,
    suggestionsLoading: Boolean,
    onArtistPrefixChange: (String) -> Unit,
    onSubscribe: (String) -> Unit,
    onUnsubscribe: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        ManageSubscriptionsSheetContent(
            site = site,
            subscriptions = subscriptions,
            suggestions = suggestions,
            suggestionsLoading = suggestionsLoading,
            onArtistPrefixChange = onArtistPrefixChange,
            onSubscribe = onSubscribe,
            onUnsubscribe = onUnsubscribe,
        )
    }
}

@Composable
internal fun ManageSubscriptionsSheetContent(
    site: Site,
    subscriptions: List<String>,
    suggestions: List<String>,
    suggestionsLoading: Boolean,
    onArtistPrefixChange: (String) -> Unit,
    onSubscribe: (String) -> Unit,
    onUnsubscribe: (String) -> Unit,
) {
    var input by rememberSaveable(site) { mutableStateOf("") }
    var error by rememberSaveable(site) { mutableStateOf<ArtistTagError?>(null) }
    val availableSuggestions = remember(suggestions, subscriptions) {
        val subscribed = subscriptions.toSet()
        suggestions.filter { it !in subscribed && isEligibleArtistTag(it) }
    }

    fun submit(raw: String) {
        when (val validation = validateArtistTag(raw)) {
            is ArtistTagValidation.Valid -> {
                onSubscribe(validation.tag)
                input = ""
                error = null
                onArtistPrefixChange("")
            }
            is ArtistTagValidation.Invalid -> error = validation.error
        }
    }

    Column(
        Modifier.fillMaxWidth().imePadding().padding(bottom = 16.dp).testTag("manage_subscriptions"),
    ) {
        Text(
            stringResource(R.string.subscriptions_manage),
            Modifier.padding(horizontal = 20.dp, vertical = 8.dp).semantics { heading() },
            style = MaterialTheme.typography.headlineSmall,
        )
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.Top,
        ) {
            OutlinedTextField(
                value = input,
                onValueChange = { value ->
                    input = value
                    error = null
                    onArtistPrefixChange(value)
                },
                modifier = Modifier.weight(1f).testTag("manage_artist_input"),
                singleLine = true,
                label = { Text(stringResource(R.string.subscriptions_artist_input_label)) },
                isError = error != null,
                supportingText = error?.let { reason ->
                    {
                        Text(
                            stringResource(reason.messageRes()),
                            Modifier.testTag("manage_artist_error"),
                        )
                    }
                },
                keyboardOptions = KeyboardOptions(
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { submit(input) }),
            )
            Button(
                onClick = { submit(input) },
                shape = appFullShape(),
                modifier = Modifier.padding(top = 8.dp).testTag("manage_add_artist"),
            ) {
                Text(stringResource(R.string.subscriptions_add))
            }
        }
        if (suggestionsLoading) {
            Row(
                Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
                Text(
                    stringResource(R.string.subscriptions_artist_searching),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (availableSuggestions.isNotEmpty()) {
            Surface(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                tonalElevation = 1.dp,
            ) {
                Column(
                    Modifier.heightIn(max = 180.dp).verticalScroll(rememberScrollState()),
                ) {
                    availableSuggestions.forEach { tag ->
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable { submit(tag) }
                                .padding(horizontal = 16.dp, vertical = 10.dp)
                                .testTag("manage_suggestion_$tag"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                tag.replace('_', ' '),
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyLarge,
                            )
                        }
                    }
                }
            }
        }
        HorizontalDivider(Modifier.padding(top = 12.dp))
        Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
            Text(
                stringResource(R.string.subscriptions_subscribed_title),
                Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleMedium,
            )
            if (subscriptions.isEmpty()) {
                Text(
                    stringResource(R.string.subscriptions_subscribed_empty),
                    Modifier.padding(vertical = 12.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Column(Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState())) {
                    subscriptions.forEach { tag ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 2.dp).testTag("manage_subscribed_$tag"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                tag.replace('_', ' '),
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            TextButton(
                                onClick = { onUnsubscribe(tag) },
                                shape = appFullShape(),
                                modifier = Modifier.testTag("manage_unsubscribe_$tag"),
                            ) {
                                Text(stringResource(R.string.artist_unsubscribe))
                            }
                        }
                    }
                }
            }
        }
    }
}

@StringRes
private fun ArtistTagError.messageRes(): Int = when (this) {
    ArtistTagError.BLANK -> R.string.subscriptions_artist_error_blank
    ArtistTagError.PLACEHOLDER -> R.string.subscriptions_artist_error_placeholder
    ArtistTagError.INVALID -> R.string.subscriptions_artist_error_invalid
}

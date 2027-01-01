package net.exyz.app.ui.components

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import net.exyz.app.R
import net.exyz.app.ui.theme.appFullShape

private val summaries = mapOf(
    R.string.network_error to R.string.append_network,
    R.string.denied to R.string.append_denied,
    R.string.auth_error to R.string.append_auth,
    R.string.limited to R.string.append_limited,
    R.string.page_limit to R.string.append_page_limit,
    R.string.not_found to R.string.append_not_found,
    R.string.bad_request to R.string.append_bad_request,
    R.string.storage_error to R.string.append_storage,
    R.string.decode_error to R.string.append_decode,
    R.string.generic_error to R.string.append_generic,
)

/** Only for an active or failed append. Keep this item mounted across retries. */
@Composable
internal fun AppendFooter(@StringRes error: Int?, retry: () -> Unit, modifier: Modifier = Modifier) {
    val waiting = error == null
    // Delay only the visual indicator. The slot, status and interaction guard apply immediately.
    val showIndicator = rememberDelayedLoading(waiting)
    var retrying by remember { mutableStateOf(false) }
    var expanded by remember(error) { mutableStateOf(false) }
    val retryLabel = stringResource(R.string.retry)
    val loading = stringResource(R.string.append_loading)
    val summary = if (waiting) loading else stringResource(summaries[error] ?: R.string.append_generic)
    val colors = MaterialTheme.colorScheme
    val style = MaterialTheme.typography.bodyMedium
    val labelStyle = MaterialTheme.typography.labelLarge
    val measurer = rememberTextMeasurer(cacheSize = 16)
    val density = LocalDensity.current
    val buttonWidth = with(density) { measurer.measure(retryLabel, labelStyle).size.width.toDp() + 24.dp }
    Column(modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            // Keep the same focus target while busy. Disabling clickable itself drops keyboard focus.
            val action = if (waiting && !retrying) Modifier else Modifier
                .semantics {
                    if (waiting) {
                        disabled()
                        contentDescription = retryLabel
                        stateDescription = loading
                    }
                }
                .clickable(role = Role.Button) {
                    if (!waiting) {
                        retrying = true
                        expanded = false
                        retry()
                    }
                }
            Box(
                Modifier.width(buttonWidth.coerceAtLeast(48.dp)).heightIn(min = 48.dp)
                    .then(if (waiting && !retrying) Modifier else Modifier.background(
                        if (waiting) colors.surfaceContainer else colors.secondaryContainer, appFullShape(),
                    ))
                    .then(action),
                contentAlignment = Alignment.Center,
            ) {
                when {
                    showIndicator -> ExpressiveLoadingIndicator(Modifier.size(24.dp).clearAndSetSemantics {})
                    !waiting -> Text(retryLabel, style = labelStyle, color = colors.onSecondaryContainer)
                    retrying -> Text(retryLabel, Modifier.clearAndSetSemantics {}, style = labelStyle,
                        color = colors.onSurfaceVariant)
                    else -> Spacer(Modifier.size(24.dp))
                }
            }
            Spacer(Modifier.width(8.dp))
            BoxWithConstraints(Modifier.weight(1f)) {
                // Reserve only the largest localized summary at this width and font scale.
                val textWidth = (constraints.maxWidth - with(density) { 24.dp.roundToPx() }).coerceAtLeast(1)
                val labels = summaries.values.map { stringResource(it) } + loading
                val height = remember(labels, textWidth, style, measurer) {
                    labels.maxOf { measurer.measure(it, style, constraints = Constraints(maxWidth = textWidth)).size.height }
                }
                val toggle = stringResource(if (expanded) R.string.append_collapse else R.string.append_expand)
                val state = stringResource(if (expanded) R.string.append_expanded else R.string.append_collapsed)
                val details = if (waiting) Modifier else Modifier
                    .semantics { stateDescription = state }
                    .clickable(role = Role.Button, onClickLabel = toggle) { expanded = !expanded }
                Row(
                    Modifier.fillMaxWidth().heightIn(min = with(density) { height.toDp() }.coerceAtLeast(48.dp))
                        .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }.then(details),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(summary, Modifier.weight(1f), style = style,
                        color = if (waiting) colors.onSurfaceVariant else colors.error)
                    if (!waiting) Icon(
                        if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                        contentDescription = null, modifier = Modifier.size(24.dp),
                    )
                }
            }
        }
        if (expanded && error != null) {
            Text(stringResource(error), Modifier.padding(top = 8.dp), style = style, color = colors.onSurfaceVariant)
        }
    }
}

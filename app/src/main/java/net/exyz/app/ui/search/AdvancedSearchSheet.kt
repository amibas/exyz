package net.exyz.app.ui.search

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import net.exyz.app.R
import net.exyz.app.model.Site
import net.exyz.app.state.metatagValues
import net.exyz.app.ui.theme.appFullShape

private val commonOrders = listOf("hot", "score", "favcount")

private val formSaver = mapSaver<Map<String, String>>(
    save = { it },
    restore = { entries -> entries.mapValues { it.value as String } },
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AdvancedSearchSheet(
    active: Map<String, String>,
    safeOnly: Boolean,
    site: Site,
    dismiss: () -> Unit,
    apply: (Map<String, String>) -> Unit,
) {
    var fields by rememberSaveable(active, stateSaver = formSaver) {
        mutableStateOf(active + listOf("score", "favcount").mapNotNull { key ->
            active[key]?.let { key to it.removePrefix(">=") }
        })
    }
    fun set(key: String, value: String) {
        fields = if (value.isBlank()) fields - key else fields + (key to value)
    }
    val score = fields["score"].orEmpty().trim()
    val favorites = fields["favcount"].orEmpty().trim()
    val invalidScore = score.isNotEmpty() && score.toIntOrNull() == null
    val invalidFavorites = favorites.isNotEmpty() && favorites.toIntOrNull()?.let { it >= 0 } != true
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = sheetState) {
        Column(Modifier.align(Alignment.CenterHorizontally).widthIn(max = 560.dp).fillMaxWidth().imePadding()) {
            Text(stringResource(R.string.advanced_search), Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                .semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                FilterMenu(R.string.advanced_order, "order", fields["order"].orEmpty(), site, safeOnly) { set("order", it) }
                Text(stringResource(R.string.advanced_order_single), Modifier.padding(horizontal = 20.dp),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FilterMenu(R.string.advanced_date, "date", fields["date"].orEmpty(), site, safeOnly) { set("date", it) }
                FilterMenu(R.string.advanced_type, "type", fields["type"].orEmpty(), site, safeOnly) { set("type", it) }
                FilterMenu(R.string.advanced_status, "status", fields["status"].orEmpty(), site, safeOnly) { set("status", it) }
                if (safeOnly) {
                    ListItem(
                        content = { Text(stringResource(R.string.advanced_rating)) },
                        supportingContent = { Text(stringResource(R.string.advanced_safe_rating)) },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    )
                } else {
                    FilterMenu(R.string.advanced_rating, "rating", fields["rating"].orEmpty(), site, safeOnly) { set("rating", it) }
                }
                Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(fields["score"].orEmpty(), { set("score", it) }, Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text(stringResource(R.string.advanced_min_score)) }, isError = invalidScore,
                        supportingText = if (invalidScore) ({ Text(stringResource(R.string.advanced_integer_error)) }) else null)
                    OutlinedTextField(fields["favcount"].orEmpty(), { set("favcount", it) }, Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text(stringResource(R.string.advanced_min_favorites)) }, isError = invalidFavorites,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        supportingText = if (invalidFavorites) ({ Text(stringResource(R.string.advanced_nonnegative_error)) }) else null)
                    OutlinedTextField(fields["user"].orEmpty(), { set("user", it) }, Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text(stringResource(R.string.advanced_uploader)) },
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false))
                    Text(stringResource(R.string.advanced_manual_priority), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            HorizontalDivider()
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                TextButton({ fields = emptyMap() }, enabled = fields.isNotEmpty()) { Text(stringResource(R.string.advanced_reset)) }
                Button(
                    onClick = {
                        if (invalidScore || invalidFavorites) return@Button
                        val filters = fields.toMutableMap()
                        if (safeOnly) filters.remove("rating")
                        if (score.isNotEmpty()) filters["score"] = ">=${score.toInt()}"
                        if (favorites.isNotEmpty()) filters["favcount"] = ">=${favorites.toInt()}"
                        filters["user"]?.let { filters["user"] = it.trim().replace(Regex("\\s"), "_") }
                        apply(filters)
                    },
                    enabled = !invalidScore && !invalidFavorites,
                    shape = appFullShape(),
                ) { Text(stringResource(R.string.advanced_apply)) }
            }
        }
    }
}

@Composable
private fun FilterMenu(
    @StringRes title: Int,
    key: String,
    selected: String,
    site: Site,
    safeOnly: Boolean,
    select: (String) -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val values = metatagValues(key, safeOnly = safeOnly, site = site)
    val options = when (key) {
        "order" -> commonOrders.filter { it in values } + values.filterNot { it in commonOrders }
        "status" -> values.filterNot { it == "all" }
        else -> values
    }
    Box {
        ListItem(
            content = { Text(stringResource(title)) },
            supportingContent = { Text(filterLabel(key, selected)) },
            trailingContent = { Icon(Icons.Default.ArrowDropDown, null) },
            modifier = Modifier.clickable { expanded = true },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        )
        DropdownMenu(expanded, { expanded = false }, Modifier.heightIn(max = 320.dp)) {
            for (value in listOf("") + options) {
                DropdownMenuItem(text = { Text(filterLabel(key, value)) }, onClick = {
                    select(value)
                    expanded = false
                })
            }
        }
    }
}

@Composable
internal fun filterLabel(key: String, value: String): String = when (key) {
    "order" -> orderLabel(value)
    "rating" -> when (value) {
        "s" -> stringResource(R.string.advanced_rating_safe)
        "q" -> stringResource(R.string.advanced_rating_questionable)
        "e" -> stringResource(R.string.advanced_rating_explicit)
        else -> stringResource(R.string.advanced_any)
    }
    "type" -> typeLabel(value)
    "status" -> stringResource(when (value) {
        "active" -> R.string.advanced_status_active
        "pending" -> R.string.advanced_status_pending
        "deleted" -> R.string.advanced_status_deleted
        "flagged" -> R.string.advanced_status_flagged
        "modqueue" -> R.string.advanced_status_modqueue
        "any", "all" -> R.string.advanced_status_all
        else -> R.string.advanced_any
    })
    "date" -> dateLabel(value)
    else -> if (value.isEmpty()) stringResource(R.string.advanced_any) else filterValueLabel(key, value)
}
@Composable
private fun orderLabel(value: String): String {
    if (value.isEmpty()) return stringResource(R.string.newest)
    val ascending = value.endsWith("_asc")
    val base = value.removeSuffix("_asc").removeSuffix("_desc")
    val label = when (base) {
        "hot" -> stringResource(R.string.advanced_order_hot)
        "score" -> stringResource(R.string.advanced_order_score)
        "favcount" -> stringResource(R.string.advanced_order_favorites)
        "comment_count" -> stringResource(R.string.advanced_order_comment_count)
        "comment_bumped" -> stringResource(R.string.advanced_order_comment_bumped)
        "comment" -> stringResource(R.string.advanced_order_comment)
        "mpixels" -> stringResource(R.string.advanced_order_mpixels)
        "filesize" -> stringResource(R.string.advanced_order_filesize)
        "ratio" -> stringResource(R.string.advanced_order_ratio)
        "landscape" -> stringResource(R.string.advanced_order_landscape)
        "portrait" -> stringResource(R.string.advanced_order_portrait)
        "change" -> stringResource(R.string.advanced_order_change)
        "duration" -> stringResource(R.string.advanced_order_duration)
        "random" -> stringResource(R.string.advanced_order_random)
        "created" -> stringResource(R.string.advanced_order_created)
        "updated" -> stringResource(R.string.advanced_order_updated)
        "note" -> stringResource(R.string.advanced_order_note)
        "pending" -> stringResource(R.string.advanced_status_pending)
        "approved" -> stringResource(R.string.advanced_status_active)
        "deleted" -> stringResource(R.string.advanced_status_deleted)
        "flagged" -> stringResource(R.string.advanced_status_flagged)
        "tagcount" -> stringResource(R.string.advanced_order_tag_count)
        "general_tags" -> stringResource(R.string.advanced_order_general_tags)
        "artist_tags" -> stringResource(R.string.advanced_order_artist_tags)
        "contributor_tags" -> stringResource(R.string.advanced_order_contributor_tags)
        "copyright_tags" -> stringResource(R.string.advanced_order_copyright_tags)
        "character_tags" -> stringResource(R.string.advanced_order_character_tags)
        "species_tags" -> stringResource(R.string.advanced_order_species_tags)
        "invalid_tags" -> stringResource(R.string.advanced_order_invalid_tags)
        "meta_tags" -> stringResource(R.string.advanced_order_meta_tags)
        "lore_tags" -> stringResource(R.string.advanced_order_lore_tags)
        "md5" -> stringResource(R.string.advanced_order_md5)
        "id" -> stringResource(R.string.advanced_order_id)
        else -> stringResource(R.string.advanced_order_custom)
    }
    return when {
        base in setOf("hot", "landscape", "portrait", "random") -> label
        base == "favcount" -> stringResource(
            if (ascending) R.string.advanced_order_favorites_ascending else R.string.advanced_order_favorites
        )
        base == "id" && value == "id_desc" -> "$label ${stringResource(R.string.advanced_descending)}"
        base == "id" -> "$label ${stringResource(R.string.advanced_ascending)}"
        ascending -> "$label ${stringResource(R.string.advanced_ascending)}"
        else -> "$label ${stringResource(R.string.advanced_descending)}"
    }
}
@Composable
private fun dateLabel(value: String): String = when (value) {
    "" -> stringResource(R.string.advanced_any)
    "today" -> stringResource(R.string.advanced_date_today)
    "yesterday" -> stringResource(R.string.advanced_date_yesterday)
    "day" -> stringResource(R.string.advanced_date_day)
    "week" -> stringResource(R.string.advanced_date_week)
    "month" -> stringResource(R.string.advanced_date_month)
    "year" -> stringResource(R.string.advanced_date_year)
    "decade" -> stringResource(R.string.advanced_date_decade)
    "yesterweek" -> stringResource(R.string.advanced_date_previous_week)
    "yestermonth" -> stringResource(R.string.advanced_date_previous_month)
    "yesteryear" -> stringResource(R.string.advanced_date_previous_year)
    else -> stringResource(R.string.advanced_date_custom)
}
@Composable
private fun typeLabel(value: String): String = when (value) {
    "" -> stringResource(R.string.advanced_any)
    "jpg" -> stringResource(R.string.advanced_type_jpg)
    "png" -> stringResource(R.string.advanced_type_png)
    "gif" -> stringResource(R.string.advanced_type_gif)
    "webp" -> stringResource(R.string.advanced_type_webp)
    "mp4" -> stringResource(R.string.advanced_type_mp4)
    "webm" -> stringResource(R.string.advanced_type_webm)
    "swf" -> stringResource(R.string.advanced_type_swf)
    else -> stringResource(R.string.advanced_type_custom)
}
@Composable
private fun filterValueLabel(key: String, value: String): String = when (key) {
    "user" -> stringResource(R.string.advanced_user_value, value)
    else -> stringResource(R.string.advanced_filter_value, value)
}

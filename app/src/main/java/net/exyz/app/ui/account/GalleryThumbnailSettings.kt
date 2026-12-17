package net.exyz.app.ui.account

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import net.exyz.app.R
import net.exyz.app.model.CardActions
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.GalleryLayoutMode
import net.exyz.app.model.ThumbnailTitleMode
import net.exyz.app.ui.components.GallerySliderSetting
import net.exyz.app.ui.components.GalleryToggleSetting
import net.exyz.app.ui.components.ToggleButtonGroup
import net.exyz.app.ui.gallery.GalleryViewSelector
import kotlin.math.roundToInt

@Composable
internal fun GalleryThumbnailSettings(
    settings: GalleryDisplaySettings,
    update: (GalleryDisplaySettings) -> Unit,
    actions: CardActions,
    updateActions: (CardActions) -> Unit,
    done: () -> Unit,
) {
    var draft by remember(settings) { mutableStateOf(settings) }
    var draftActions by remember(actions) { mutableStateOf(actions) }
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(
            Modifier.weight(1f).widthIn(max = 440.dp).fillMaxWidth()
                .verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            GalleryViewSelector(draft.layoutMode, onSelect = { draft = draft.copy(layoutMode = it) },
                modifier = Modifier.fillMaxWidth(), alignment = Alignment.CenterHorizontally)
            if (draft.layoutMode != GalleryLayoutMode.LIST) GallerySliderSetting(
                title = stringResource(R.string.gallery_columns),
                hint = stringResource(R.string.gallery_columns_hint),
                value = draft.columns.toFloat(),
                valueLabel = if (draft.columns == GalleryDisplaySettings.AUTO_COLUMNS)
                    stringResource(R.string.gallery_auto_columns) else stringResource(R.string.gallery_columns_value, draft.columns),
                range = GalleryDisplaySettings.AUTO_COLUMNS.toFloat()..GalleryDisplaySettings.MAX_COLUMNS.toFloat(),
                steps = GalleryDisplaySettings.MAX_COLUMNS - 1,
                onChange = { draft = draft.copy(columns = it.roundToInt()) },
            )
            if (draft.layoutMode == GalleryLayoutMode.MASONRY) GalleryToggleSetting(
                title = stringResource(R.string.gallery_uniform_height),
                hint = stringResource(R.string.gallery_uniform_height_hint),
                checked = draft.uniformImageHeight,
                onChange = { draft = draft.copy(uniformImageHeight = it) },
            )
            if (draft.layoutMode == GalleryLayoutMode.GRID ||
                draft.layoutMode == GalleryLayoutMode.MASONRY && draft.uniformImageHeight) {
                GallerySliderSetting(
                    title = stringResource(R.string.gallery_image_height),
                    hint = stringResource(R.string.gallery_image_height_hint),
                    value = draft.imageHeightPercent.toFloat(),
                    valueLabel = stringResource(R.string.gallery_percent_value, draft.imageHeightPercent),
                    range = GalleryDisplaySettings.MIN_IMAGE_HEIGHT_PERCENT.toFloat()..
                        GalleryDisplaySettings.MAX_IMAGE_HEIGHT_PERCENT.toFloat(),
                    steps = (GalleryDisplaySettings.MAX_IMAGE_HEIGHT_PERCENT -
                        GalleryDisplaySettings.MIN_IMAGE_HEIGHT_PERCENT) / 5 - 1,
                    onChange = { draft = draft.copy(imageHeightPercent = it.roundToInt()) },
                )
            }
            Text(stringResource(R.string.gallery_paging), Modifier.padding(top = 8.dp),
                style = MaterialTheme.typography.titleSmall)
            ToggleButtonGroup(
                options = listOf(
                    false to stringResource(R.string.gallery_infinite_scroll),
                    true to stringResource(R.string.gallery_paged),
                ),
                selected = draft.paginated,
                onSelect = { draft = draft.copy(paginated = it) },
                alignment = Alignment.CenterHorizontally,
            )
            GalleryToggleSetting(
                title = stringResource(R.string.gallery_auto_hide_header),
                hint = stringResource(R.string.gallery_auto_hide_header_hint),
                checked = draft.autoHideHeader,
                onChange = { draft = draft.copy(autoHideHeader = it) },
            )
            GallerySliderSetting(
                title = stringResource(R.string.gallery_page_size),
                hint = stringResource(R.string.gallery_page_size_hint),
                value = draft.pageSize.toFloat(),
                valueLabel = stringResource(R.string.gallery_page_size_value, draft.pageSize),
                range = GalleryDisplaySettings.MIN_PAGE_SIZE.toFloat()..
                    GalleryDisplaySettings.MAX_PAGE_SIZE.toFloat(),
                steps = (GalleryDisplaySettings.MAX_PAGE_SIZE - GalleryDisplaySettings.MIN_PAGE_SIZE) / 5 - 1,
                onChange = { draft = draft.copy(pageSize = it.roundToInt()) },
            )
            HorizontalDivider()
            Text(stringResource(R.string.gallery_title_mode), Modifier.padding(top = 8.dp),
                style = MaterialTheme.typography.titleSmall)
            ToggleButtonGroup(
                options = listOf(
                    ThumbnailTitleMode.ARTIST to stringResource(R.string.gallery_title_artist),
                    ThumbnailTitleMode.ID to stringResource(R.string.gallery_title_id),
                    ThumbnailTitleMode.HIDDEN to stringResource(R.string.gallery_title_hidden),
                ),
                selected = draft.titleMode,
                onSelect = { draft = draft.copy(titleMode = it) },
                alignment = Alignment.CenterHorizontally,
            )
            if (draft.titleMode == ThumbnailTitleMode.ID) GalleryToggleSetting(
                title = stringResource(R.string.gallery_show_artist),
                hint = stringResource(R.string.gallery_show_artist_hint),
                checked = draft.showArtist,
                onChange = { draft = draft.copy(showArtist = it) },
            )
            GalleryToggleSetting(
                title = stringResource(R.string.gallery_show_uploader),
                checked = draft.showUploader,
                onChange = { draft = draft.copy(showUploader = it) },
            )
            GalleryToggleSetting(
                title = stringResource(R.string.gallery_show_tags),
                hint = stringResource(R.string.gallery_show_tags_hint),
                checked = draft.showTags,
                onChange = { draft = draft.copy(showTags = it) },
            )
            GalleryToggleSetting(
                title = stringResource(R.string.gallery_animate_gifs),
                hint = stringResource(R.string.gallery_animate_gifs_hint),
                checked = draft.animateGifs,
                onChange = { draft = draft.copy(animateGifs = it) },
            )
            HorizontalDivider()
            ShortcutSettings(draftActions) { draftActions = it }
        }
        if (draft != settings || draftActions != actions) {
            HorizontalDivider()
            Row(Modifier.widthIn(max = 440.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                TextButton(done) { Text(stringResource(R.string.cancel)) }
                Button(onClick = {
                    if (draft != settings) update(draft)
                    if (draftActions != actions) updateActions(draftActions)
                    done()
                }) { Text(stringResource(R.string.gallery_apply)) }
            }
        }
    }
}



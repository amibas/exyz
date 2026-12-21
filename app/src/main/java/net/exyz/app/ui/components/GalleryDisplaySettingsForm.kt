package net.exyz.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import net.exyz.app.R
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.GalleryLayoutMode
import net.exyz.app.model.GalleryPage
import net.exyz.app.model.ThumbnailTitleMode
import net.exyz.app.ui.account.ShortcutSettings
import net.exyz.app.ui.gallery.GalleryViewSelector
import kotlin.math.roundToInt

@Composable
internal fun GalleryDisplaySettingsForm(
    draft: GalleryDisplaySettings,
    page: GalleryPage?,
    onChange: (GalleryDisplaySettings) -> Unit,
    onCommit: ((GalleryDisplaySettings) -> Unit)? = null,
    contentAlignment: Alignment.Horizontal = Alignment.CenterHorizontally,
) {
    val current by rememberUpdatedState(draft)
    val showPaging = page == null || page.supportsPaging
    val showPageSize = page == null || page.supportsPageSize
    val showAutoHideHeader = page == null || page.supportsAutoHideHeader
    val select: (GalleryDisplaySettings) -> Unit = { updated ->
        onChange(updated)
        onCommit?.invoke(updated)
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        GalleryViewSelector(
            mode = current.layoutMode,
            onSelect = { select(current.copy(layoutMode = it)) },
            modifier = Modifier.fillMaxWidth(),
            alignment = contentAlignment,
        )
        if (current.layoutMode != GalleryLayoutMode.LIST) GallerySliderSetting(
            title = stringResource(R.string.gallery_columns),
            hint = stringResource(R.string.gallery_columns_hint),
            value = current.columns.toFloat(),
            valueLabel = if (current.columns == GalleryDisplaySettings.AUTO_COLUMNS)
                stringResource(R.string.gallery_auto_columns)
            else pluralStringResource(R.plurals.gallery_columns_value, current.columns, current.columns),
            range = GalleryDisplaySettings.AUTO_COLUMNS.toFloat()..GalleryDisplaySettings.MAX_COLUMNS.toFloat(),
            steps = GalleryDisplaySettings.MAX_COLUMNS - 1,
            onChange = { onChange(current.copy(columns = it.roundToInt())) },
            onValueChangeFinished = { value ->
                val updated = current.copy(columns = value.roundToInt())
                onChange(updated)
                onCommit?.invoke(updated)
            },
        )
        if (current.layoutMode == GalleryLayoutMode.MASONRY) GalleryToggleSetting(
            title = stringResource(R.string.gallery_uniform_height),
            hint = stringResource(R.string.gallery_uniform_height_hint),
            checked = current.uniformImageHeight,
            onChange = { select(current.copy(uniformImageHeight = it)) },
        )
        if (current.layoutMode == GalleryLayoutMode.GRID ||
            current.layoutMode == GalleryLayoutMode.MASONRY && current.uniformImageHeight
        ) {
            GallerySliderSetting(
                title = stringResource(R.string.gallery_image_height),
                hint = stringResource(R.string.gallery_image_height_hint),
                value = current.imageHeightPercent.toFloat(),
                valueLabel = stringResource(R.string.gallery_percent_value, current.imageHeightPercent),
                range = GalleryDisplaySettings.MIN_IMAGE_HEIGHT_PERCENT.toFloat()..
                    GalleryDisplaySettings.MAX_IMAGE_HEIGHT_PERCENT.toFloat(),
                steps = (GalleryDisplaySettings.MAX_IMAGE_HEIGHT_PERCENT -
                    GalleryDisplaySettings.MIN_IMAGE_HEIGHT_PERCENT) / 5 - 1,
                onChange = { onChange(current.copy(imageHeightPercent = it.roundToInt())) },
                onValueChangeFinished = { value ->
                    val updated = current.copy(imageHeightPercent = value.roundToInt())
                    onChange(updated)
                    onCommit?.invoke(updated)
                },
            )
        }
        if (showPaging) {
            Text(
                stringResource(R.string.gallery_paging),
                Modifier.padding(top = 8.dp),
                style = MaterialTheme.typography.titleSmall,
            )
            ToggleButtonGroup(
                options = listOf(
                    false to stringResource(R.string.gallery_infinite_scroll),
                    true to stringResource(R.string.gallery_paged),
                ),
                selected = current.paginated,
                onSelect = { select(current.copy(paginated = it)) },
                alignment = contentAlignment,
            )
        }
        if (showAutoHideHeader) GalleryToggleSetting(
            title = stringResource(R.string.gallery_auto_hide_header),
            hint = stringResource(R.string.gallery_auto_hide_header_hint),
            checked = current.autoHideHeader,
            onChange = { select(current.copy(autoHideHeader = it)) },
        )
        if (showPageSize) GallerySliderSetting(
            title = stringResource(R.string.gallery_page_size),
            hint = stringResource(R.string.gallery_page_size_hint),
            value = current.pageSize.toFloat(),
            valueLabel = pluralStringResource(R.plurals.gallery_page_size_value, current.pageSize, current.pageSize),
            range = GalleryDisplaySettings.MIN_PAGE_SIZE.toFloat()..
                GalleryDisplaySettings.MAX_PAGE_SIZE.toFloat(),
            steps = (GalleryDisplaySettings.MAX_PAGE_SIZE - GalleryDisplaySettings.MIN_PAGE_SIZE) / 5 - 1,
            onChange = {
                onChange(
                    current.copy(
                        pageSize = ((it / 5f).roundToInt() * 5).coerceIn(
                            GalleryDisplaySettings.MIN_PAGE_SIZE,
                            GalleryDisplaySettings.MAX_PAGE_SIZE,
                        ),
                    ),
                )
            },
            onValueChangeFinished = { value ->
                val updated = current.copy(
                    pageSize = ((value / 5f).roundToInt() * 5).coerceIn(
                        GalleryDisplaySettings.MIN_PAGE_SIZE,
                        GalleryDisplaySettings.MAX_PAGE_SIZE,
                    ),
                )
                onChange(updated)
                onCommit?.invoke(updated)
            },
        )
        HorizontalDivider()
        Text(
            stringResource(R.string.gallery_title_mode),
            Modifier.padding(top = 8.dp),
            style = MaterialTheme.typography.titleSmall,
        )
        ToggleButtonGroup(
            options = listOf(
                ThumbnailTitleMode.ARTIST to stringResource(R.string.gallery_title_artist),
                ThumbnailTitleMode.ID to stringResource(R.string.gallery_title_id),
                ThumbnailTitleMode.HIDDEN to stringResource(R.string.gallery_title_hidden),
            ),
            selected = current.titleMode,
            onSelect = { select(current.copy(titleMode = it)) },
            alignment = contentAlignment,
        )
        if (current.titleMode == ThumbnailTitleMode.ID) GalleryToggleSetting(
            title = stringResource(R.string.gallery_show_artist),
            hint = stringResource(R.string.gallery_show_artist_hint),
            checked = current.showArtist,
            onChange = { select(current.copy(showArtist = it)) },
        )
        GalleryToggleSetting(
            title = stringResource(R.string.gallery_show_uploader),
            checked = current.showUploader,
            onChange = { select(current.copy(showUploader = it)) },
        )
        GalleryToggleSetting(
            title = stringResource(R.string.gallery_show_tags),
            hint = stringResource(R.string.gallery_show_tags_hint),
            checked = current.showTags,
            onChange = { select(current.copy(showTags = it)) },
        )
        GalleryToggleSetting(
            title = stringResource(R.string.gallery_show_score),
            hint = stringResource(R.string.gallery_show_score_hint),
            checked = current.showScore,
            onChange = { select(current.copy(showScore = it)) },
        )
        GalleryToggleSetting(
            title = stringResource(R.string.gallery_animate_gifs),
            hint = stringResource(R.string.gallery_animate_gifs_hint),
            checked = current.animateGifs,
            onChange = { select(current.copy(animateGifs = it)) },
        )
        HorizontalDivider()
        ShortcutSettings(current.bookmarkPlacement, current.favoritePlacement) { bookmark, favorite ->
            select(current.copy(bookmarkPlacement = bookmark, favoritePlacement = favorite))
        }
    }
}

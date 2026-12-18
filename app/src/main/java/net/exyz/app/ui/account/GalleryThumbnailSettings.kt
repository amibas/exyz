package net.exyz.app.ui.account

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import net.exyz.app.R
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.GalleryDisplayState
import net.exyz.app.model.GalleryPage
import net.exyz.app.ui.components.GalleryDisplaySettingsForm
import net.exyz.app.ui.gallery.titleRes

@Composable
internal fun GalleryThumbnailSettings(
    display: GalleryDisplayState,
    updateGlobal: (GalleryDisplaySettings) -> Unit,
    openPage: (GalleryPage) -> Unit,
    done: () -> Unit,
) {
    val settings = display.global
    var draft by remember(settings) { mutableStateOf(settings) }
    val dirty = draft != settings
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(
            Modifier.weight(1f).widthIn(max = 440.dp).fillMaxWidth()
                .verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            GalleryDisplaySettingsForm(
                draft = draft,
                page = null,
                onChange = { draft = it },
            )
            HorizontalDivider()
            Text(
                stringResource(R.string.gallery_page_settings),
                Modifier.padding(top = 8.dp),
                style = MaterialTheme.typography.titleSmall,
            )
            Text(
                stringResource(
                    if (dirty) R.string.gallery_page_settings_unsaved
                    else R.string.gallery_page_settings_hint,
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
            for (page in GalleryPage.entries) {
                Row(
                    Modifier.fillMaxWidth()
                        .clickable(enabled = !dirty, role = Role.Button) { openPage(page) }
                        .padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(page.titleRes))
                        Text(
                            stringResource(
                                if (display.usesGlobal(page)) R.string.gallery_using_global
                                else R.string.gallery_using_custom,
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null)
                }
            }
        }
        if (dirty) {
            HorizontalDivider()
            Row(
                Modifier.widthIn(max = 440.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            ) {
                TextButton(done) { Text(stringResource(R.string.cancel)) }
                Button(onClick = {
                    if (draft != settings) updateGlobal(draft)
                    done()
                }) { Text(stringResource(R.string.gallery_apply)) }
            }
        }
    }
}

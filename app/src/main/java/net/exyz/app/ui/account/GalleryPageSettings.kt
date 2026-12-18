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
import net.exyz.app.model.GalleryDisplaySettings
import net.exyz.app.model.GalleryDisplayState
import net.exyz.app.model.GalleryPage
import net.exyz.app.model.GalleryPageDisplay
import net.exyz.app.ui.components.GalleryDisplaySettingsForm
import net.exyz.app.ui.components.GalleryToggleSetting

@Composable
internal fun GalleryPageSettings(
    page: GalleryPage,
    display: GalleryDisplayState,
    save: (GalleryPage, GalleryDisplaySettings, GalleryPageDisplay) -> Unit,
    done: () -> Unit,
) {
    val initial = display.entry(page)
    var draftUseGlobal by remember(page, display) { mutableStateOf(initial.useGlobal) }
    var draftCustom by remember(page, display) { mutableStateOf(initial.custom) }
    var draftGlobal by remember(page, display) { mutableStateOf(display.global) }
    val effective = if (draftUseGlobal) draftGlobal else draftCustom ?: draftGlobal
    val entry = GalleryPageDisplay(useGlobal = draftUseGlobal, custom = draftCustom)
    val dirty = draftGlobal != display.global || entry != initial
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(
            Modifier.weight(1f).widthIn(max = 440.dp).fillMaxWidth()
                .verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            GalleryToggleSetting(
                title = stringResource(R.string.gallery_use_global),
                hint = stringResource(
                    if (draftUseGlobal) R.string.gallery_use_global_hint_on
                    else R.string.gallery_use_global_hint_off,
                ),
                checked = draftUseGlobal,
                onChange = { useGlobal ->
                    if (!useGlobal && draftCustom == null) draftCustom = draftGlobal
                    if (useGlobal && initial.custom == null && draftCustom == draftGlobal) draftCustom = null
                    draftUseGlobal = useGlobal
                },
            )
            HorizontalDivider()
            GalleryDisplaySettingsForm(
                draft = effective,
                page = page,
                onChange = { updated ->
                    if (draftUseGlobal) draftGlobal = updated else draftCustom = updated
                },
            )
        }
        if (dirty) {
            HorizontalDivider()
            Row(
                Modifier.widthIn(max = 440.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            ) {
                TextButton(done) { Text(stringResource(R.string.cancel)) }
                Button(onClick = {
                    save(page, draftGlobal, GalleryPageDisplay(draftUseGlobal, draftCustom))
                    done()
                }) { Text(stringResource(R.string.gallery_apply)) }
            }
        }
    }
}

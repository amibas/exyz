package net.exyz.app.ui.about

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import net.exyz.app.R
import net.exyz.app.data.SettingsRepository
import net.exyz.app.model.Site
import net.exyz.app.ui.theme.appFullShape

internal fun Site.accepted(context: Context): Boolean =
    SettingsRepository.get(context).settings.value.siteRevisions[origin] == revision

internal fun Context.openWeb(url: String) {
    try {
        startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(this, R.string.no_browser, Toast.LENGTH_LONG).show()
    }
}

@Composable
internal fun SiteConsent(site: Site, exitOnDecline: Boolean = false, decline: () -> Unit, proceed: (() -> Unit)? = null) {
    val context = LocalContext.current
    val resources = LocalResources.current
    var adult by rememberSaveable(site) { mutableStateOf(false) }
    var agreed by rememberSaveable(site) { mutableStateOf(false) }
    BackHandler(onBack = decline)
    Surface(Modifier.fillMaxSize()) {
        Box(Modifier.safeDrawingPadding().fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(
                Modifier.widthIn(max = 520.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Image(painterResource(R.drawable.mark), null, Modifier.size(44.dp))
                    Text(resources.getString(R.string.exyz_name), style = MaterialTheme.typography.titleLarge)
                }
                Spacer(Modifier.height(6.dp))
                Text(stringResource(R.string.consent_title, site.title), style = MaterialTheme.typography.headlineMedium)
                Text(stringResource(R.string.consent_body), color = MaterialTheme.colorScheme.onSurfaceVariant)
                PolicyLinks(site)
                HorizontalDivider()
                Confirmation(stringResource(R.string.consent_age), adult) { adult = it }
                Confirmation(stringResource(R.string.consent_terms, site.title), agreed) { agreed = it }
                Button(
                    onClick = { SettingsRepository.get(context).acceptSite(site.origin, site.revision); proceed?.invoke() },
                    enabled = adult && agreed,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    shape = appFullShape(),
                ) { Text(stringResource(R.string.consent_accept)) }
                TextButton(decline, Modifier.fillMaxWidth()) {
                    Text(stringResource(if (exitOnDecline) R.string.consent_exit else R.string.consent_back))
                }
                Text(stringResource(R.string.consent_local), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
internal fun PolicyLinks(site: Site) {
    val context = LocalContext.current
    Column {
        TextButton({ context.openWeb(site.origin + "/terms_of_use") }) {
            Text(stringResource(R.string.terms_link, site.title))
        }
        TextButton({ context.openWeb(site.origin + "/static/privacy") }) {
            Text(stringResource(R.string.privacy_link, site.title))
        }
    }
}

@Composable
private fun Confirmation(label: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(checked, role = Role.Checkbox, onValueChange = change)
        .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, onCheckedChange = null)
        Text(label, Modifier.padding(start = 14.dp))
    }
}

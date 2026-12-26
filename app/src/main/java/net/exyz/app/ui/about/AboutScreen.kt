package net.exyz.app.ui.about

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import net.exyz.app.BuildConfig
import net.exyz.app.R
import net.exyz.app.data.PROJECT_URL
import net.exyz.app.model.Site
import net.exyz.app.state.AppUpdateViewModel
import net.exyz.app.state.UpdateStatus
import net.exyz.app.ui.components.ExpressiveLoadingIndicator
import net.exyz.app.ui.theme.appFullShape
import net.exyz.app.ui.navigation.PageTitle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AboutScreen(
    updates: AppUpdateViewModel,
    isSiteAccepted: (Site) -> Boolean = { false },
    onAcceptSite: (Site) -> Unit = {},
    back: () -> Unit,
) {
    val context = LocalContext.current
    val updateStatus by updates.status.collectAsStateWithLifecycle()
    var pendingSite by rememberSaveable { mutableStateOf<Site?>(null) }
    val siteToConfirm = pendingSite
    if (siteToConfirm != null) {
        SiteConsent(
            site = siteToConfirm,
            accepted = isSiteAccepted(siteToConfirm),
            onAccept = { onAcceptSite(siteToConfirm) },
            decline = { pendingSite = null },
        ) {
            pendingSite = null
            context.openWeb(siteToConfirm.origin)
        }
        return
    }
    Scaffold(
        topBar = {
            TopAppBar(title = { PageTitle(stringResource(R.string.about), R.string.about_hint) }, navigationIcon = {
                IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) }
            })
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Column(Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Image(painterResource(R.drawable.mark), null, Modifier.size(80.dp))
                Text(stringResource(R.string.exyz_name), Modifier.padding(top = 12.dp), style = MaterialTheme.typography.headlineMedium)
                Text(stringResource(R.string.app_version, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.about_summary), Modifier.padding(20.dp))
                UpdateActions(updateStatus, check = updates::checkNow, openRelease = context::openWeb)
                HorizontalDivider(Modifier.padding(top = 20.dp))
                ListItem(content = { Text(stringResource(R.string.source_code)) },
                    supportingContent = { Text(PROJECT_URL) }, modifier = Modifier.clickable { context.openWeb(PROJECT_URL) })
                for (site in Site.entries) {
                    ListItem(
                        content = { Text(stringResource(R.string.visit_site, site.title)) },
                        supportingContent = { Text(stringResource(R.string.in_browser, site.host)) },
                        modifier = Modifier.clickable {
                            if (isSiteAccepted(site)) context.openWeb(site.origin) else pendingSite = site
                        },
                    )
                }
                HorizontalDivider()
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Text(stringResource(R.string.site_policies), style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Site.entries.forEach { PolicyLinks(it) }
                }
            }
        }
    }
}

@Composable
private fun UpdateActions(status: UpdateStatus, check: () -> Unit, openRelease: (String) -> Unit) {
    val announcement = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
        .semantics { liveRegion = LiveRegionMode.Polite }
    if (status is UpdateStatus.Available) {
        Text(stringResource(R.string.update_available, status.release.tag), announcement,
            style = MaterialTheme.typography.titleMedium)
        Button({ openRelease(status.release.pageUrl) }, shape = appFullShape()) { Text(stringResource(R.string.update_download)) }
        TextButton(check) { Text(stringResource(R.string.update_check)) }
        return
    }
    val checking = status == UpdateStatus.Checking
    FilledTonalButton(check, enabled = !checking, shape = appFullShape()) {
        if (checking) ExpressiveLoadingIndicator(Modifier.size(18.dp), color = LocalContentColor.current)
        else Icon(Icons.Default.Refresh, null)
        Spacer(Modifier.width(8.dp))
        Text(stringResource(if (checking) R.string.update_checking else R.string.update_check))
    }
    val message = when (status) {
        UpdateStatus.Current -> R.string.update_current
        UpdateStatus.NoRelease -> R.string.update_no_release
        UpdateStatus.Failed -> R.string.update_failed
        else -> null
    }
    if (message != null) Text(stringResource(message), announcement,
        color = if (status == UpdateStatus.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium)
}

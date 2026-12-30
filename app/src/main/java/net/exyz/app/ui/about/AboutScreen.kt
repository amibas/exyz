package net.exyz.app.ui.about

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import net.exyz.app.BuildConfig
import net.exyz.app.R
import net.exyz.app.data.PROJECT_URL
import net.exyz.app.model.Site
import net.exyz.app.state.AppUpdateViewModel
import net.exyz.app.state.UpdateStatus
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
    val lastCheckedAtMillis by updates.lastCheckedAtMillis.collectAsStateWithLifecycle()
    val rateLimitResetAtMillis by updates.rateLimitResetAtMillis.collectAsStateWithLifecycle()
    val permissionDenied by updates.permissionDenied.collectAsStateWithLifecycle()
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
                UpdateStatusSection(
                    status = updateStatus,
                    lastCheckedAtMillis = lastCheckedAtMillis,
                    rateLimitResetAtMillis = rateLimitResetAtMillis,
                    permissionDenied = permissionDenied,
                    onCheck = updates::checkNow,
                    onDownload = updates::startDownload,
                    onCancelDownload = updates::cancelDownload,
                    onInstallReady = updates::installReady,
                    onOpenPermissionSettings = updates::openInstallPermissionSettings,
                    onRetry = updates::retry,
                    onOpenBrowser = context::openWeb,
                    onLater = {
                        updates.dismissStartupNotice()
                        back()
                    }.takeIf { updateStatus is UpdateStatus.PermissionRequired },
                )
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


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
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import net.exyz.app.BuildConfig
import net.exyz.app.R
import net.exyz.app.ui.navigation.PageTitle

private const val SOURCE = "https://github.com/amibas/exyz"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AboutScreen(back: () -> Unit) {
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var confirmBlep by rememberSaveable { mutableStateOf(false) }
    if (confirmBlep) {
        SiteConsent(Site.Blep, decline = { confirmBlep = false }) {
            confirmBlep = false
            context.openWeb(Site.Blep.origin)
        }
        return
    }
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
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
                FilledTonalButton({
                    if (snackbar.currentSnackbarData == null) scope.launch {
                        snackbar.showSnackbar(context.getString(R.string.update_unavailable))
                    }
                }) {
                    Icon(Icons.Default.Refresh, null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.update_check))
                }
                HorizontalDivider(Modifier.padding(top = 20.dp))
                ListItem(headlineContent = { Text(stringResource(R.string.source_code)) },
                    supportingContent = { Text(SOURCE) }, modifier = Modifier.clickable { context.openWeb(SOURCE) })
                ListItem(headlineContent = { Text(stringResource(R.string.visit_blep)) },
                    supportingContent = { Text(stringResource(R.string.in_browser)) }, modifier = Modifier.clickable {
                        if (Site.Blep.accepted(context)) context.openWeb(Site.Blep.origin) else confirmBlep = true
                    })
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

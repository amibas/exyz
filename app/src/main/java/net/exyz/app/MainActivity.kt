package net.exyz.app

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import net.exyz.app.ui.about.Site
import net.exyz.app.ui.about.SiteConsent
import net.exyz.app.state.AppUpdateViewModel
import net.exyz.app.state.GalleryViewModel
import net.exyz.app.ui.GalleryApp
import net.exyz.app.ui.theme.ExyzTheme

class MainActivity : AppCompatActivity() {
    private val model by viewModels<GalleryViewModel>()
    private val updates by viewModels<AppUpdateViewModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val cornerScale by model.cornerRadiusScale.collectAsStateWithLifecycle()
            ExyzTheme(cornerScale = cornerScale) {
                var accepted by remember { mutableStateOf(Site.E621.accepted(this@MainActivity)) }
                if (accepted) GalleryApp(model, updates)
                else SiteConsent(Site.E621, decline = { finish() }, proceed = { accepted = true })
            }
        }
    }
}

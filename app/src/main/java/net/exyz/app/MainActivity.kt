package net.exyz.app

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.*
import net.exyz.app.ui.about.Site
import net.exyz.app.ui.about.SiteConsent
import net.exyz.app.state.GalleryViewModel
import net.exyz.app.ui.GalleryApp
import net.exyz.app.ui.theme.ExyzTheme

class MainActivity : AppCompatActivity() {
    private val model by viewModels<GalleryViewModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ExyzTheme {
                var accepted by remember { mutableStateOf(Site.E621.accepted(this@MainActivity)) }
                // Accessing the lazy ViewModel starts feed and account requests.
                if (accepted) GalleryApp(model)
                else SiteConsent(Site.E621, decline = { finish() }, proceed = { accepted = true })
            }
        }
    }
}

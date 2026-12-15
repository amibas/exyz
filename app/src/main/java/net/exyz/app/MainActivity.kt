package net.exyz.app

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import net.exyz.app.state.GalleryViewModel
import net.exyz.app.ui.GalleryApp
import net.exyz.app.ui.theme.ExyzTheme

class MainActivity : AppCompatActivity() {
    private val model by viewModels<GalleryViewModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { ExyzTheme { GalleryApp(model) } }
    }
}

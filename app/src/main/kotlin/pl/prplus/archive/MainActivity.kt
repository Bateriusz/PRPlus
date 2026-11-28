package pl.prplus.archive

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import pl.prplus.archive.ui.ArchiveLandingScreen
import pl.prplus.archive.ui.theme.PRPlusTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            PRPlusTheme {
                ArchiveLandingScreen()
            }
        }
    }
}

package de.techkev.kept.watch

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import de.techkev.kept.watch.data.WatchRepository
import de.techkev.kept.watch.ui.Capture
import de.techkev.kept.watch.ui.WatchApp
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {
    /** Wunsch aus der Kachel, wird genau einmal ausgeführt. */
    private val captureRequest = MutableStateFlow<Capture?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) readCapture(intent)
        val repository = WatchRepository.get(this)
        setContent { WatchApp(repository, captureRequest) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        readCapture(intent)
    }

    override fun onResume() {
        super.onResume()
        WatchRepository.get(this).open()
    }

    private fun readCapture(intent: Intent?) {
        if (intent == null || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        captureRequest.value = Capture.entries.firstOrNull { it.name == intent.getStringExtra(EXTRA_CAPTURE) } ?: return
    }

    companion object {
        const val EXTRA_CAPTURE = "capture"
    }
}

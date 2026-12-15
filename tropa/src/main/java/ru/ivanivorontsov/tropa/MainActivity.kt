package ru.ivanivorontsov.tropa

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import ru.ivanivorontsov.tropa.ui.TropaTheme
import ru.ivanivorontsov.tropa.ui.Root
import ru.ivanivorontsov.tropa.ui.UiBus

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        deliver(intent)
        setContent {
            TropaTheme {
                Root()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        deliver(intent)
    }

    private fun deliver(intent: Intent?) {
        if (intent?.getStringExtra(EXTRA_OPEN) == "player") {
            UiBus.openPlayer.tryEmit(Unit)
        }
    }

    companion object {
        const val EXTRA_OPEN = "open"
    }
}

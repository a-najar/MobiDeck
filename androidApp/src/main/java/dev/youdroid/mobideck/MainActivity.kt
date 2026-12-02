package dev.youdroid.mobideck

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import dev.youdroid.mobideck.designsystem.theme.DeckTheme
import dev.youdroid.mobideck.ui.remote.RemoteDeckRoute
import dev.youdroid.mobideck.ui.remote.RemoteDeckViewModel

class MainActivity : ComponentActivity() {
    // The same instance RemoteDeckRoute would get from viewModel(): this activity is its store owner.
    private val viewModel: RemoteDeckViewModel by viewModels { RemoteDeckViewModel.Factory }

    override fun onCreate(savedInstanceState: Bundle?) {
        // The Deck UI is dark-only, so system bar icons are always light.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        // A recreation (rotation, process restore) must not show an old link again.
        if (savedInstanceState == null) handleDeepLink(intent)
        setContent {
            DeckTheme {
                RemoteDeckRoute(viewModel)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleDeepLink(intent)
    }

    /** v1.4 QR pairing link → the confirmation screen. Never pairs by itself. */
    private fun handleDeepLink(intent: Intent?) {
        val fromHistory = intent != null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        pairingLinkFromIntent(intent?.action, intent?.dataString, fromHistory)?.let(viewModel::onPairingLink)
    }
}

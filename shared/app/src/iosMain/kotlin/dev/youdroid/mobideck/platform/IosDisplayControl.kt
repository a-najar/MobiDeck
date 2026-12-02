package dev.youdroid.mobideck.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import platform.UIKit.UIApplication

/** [DisplayControl] on iOS. */
object IosDisplayControl : DisplayControl {
    /** Turns the idle timer off while composed, so the deck does not auto-lock. */
    @Composable
    override fun KeepScreenOn() {
        DisposableEffect(Unit) {
            val application = UIApplication.sharedApplication
            val before = application.idleTimerDisabled
            application.idleTimerDisabled = true
            onDispose { application.idleTimerDisabled = before }
        }
    }

    /**
     * Nothing: the SwiftUI host already draws the Compose UI under the status bar and home indicator
     * (ContentView `.ignoresSafeArea`), and the screens pad for the safe area themselves.
     * TODO(iOS): hide the status bar / auto-hide the home indicator while composed. This needs the
     *  hosting controller's `prefersStatusBarHidden` / `prefersHomeIndicatorAutoHidden`, which the
     *  Compose UIViewController does not expose; route it through a SwiftUI `.statusBarHidden` state.
     */
    @Composable
    override fun ImmersiveMode() = Unit
}

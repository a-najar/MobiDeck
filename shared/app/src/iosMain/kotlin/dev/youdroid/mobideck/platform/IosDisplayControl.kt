package dev.youdroid.mobideck.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import platform.UIKit.UIApplication

/**
 * [DisplayControl] on iOS. Immersive mode goes through [systemBars], which the SwiftUI host observes
 * (`observeSystemBars` in SystemBars.kt): the Compose `UIViewController` is a child of SwiftUI's
 * hosting controller, and only the root controller's status bar / home indicator preferences count.
 */
class IosDisplayControl(private val systemBars: SystemBarsRequests) : DisplayControl {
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
     * Hides the status bar and auto-hides the home indicator while composed (Android: system bars
     * hidden, shown briefly by an edge swipe). The home indicator comes back on touch, and the
     * screens still pad for the safe area (camera housing, rounded corners).
     */
    @Composable
    override fun ImmersiveMode() {
        DisposableEffect(systemBars) {
            val request = systemBars.requestHidden()
            onDispose { request.release() }
        }
    }
}

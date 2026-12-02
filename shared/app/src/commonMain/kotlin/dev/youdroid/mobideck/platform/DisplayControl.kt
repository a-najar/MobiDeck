package dev.youdroid.mobideck.platform

import androidx.compose.runtime.Composable

/**
 * Port for what the deck asks of the screen while it is showing. Each is an effect: active while
 * composed, undone when it leaves the composition. Android: `AndroidDisplayControl` (window flags,
 * system-bar controller); iOS: `IosDisplayControl` (idle timer).
 */
interface DisplayControl {
    /** A control surface you glance at: the screen must not sleep while this is composed. */
    @Composable
    fun KeepScreenOn()

    /** Hide the system bars so the keys get the whole screen; an edge swipe shows them briefly. */
    @Composable
    fun ImmersiveMode()

    /** Does nothing: previews, tests and the catalog. */
    object None : DisplayControl {
        @Composable
        override fun KeepScreenOn() = Unit

        @Composable
        override fun ImmersiveMode() = Unit
    }
}

package dev.youdroid.mobideck

import dev.youdroid.mobideck.platform.SystemBarsRequests

/** Process-wide: `IosDisplayControl.ImmersiveMode` writes it, the SwiftUI host reads it. */
internal val iosSystemBars = SystemBarsRequests()

/**
 * Swift entry point (`SystemBarsKt.observeSystemBars { hidden in … }` from ContentView): called now
 * and whenever the deck asks for, or stops asking for, hidden system bars. Main thread only.
 */
fun observeSystemBars(onChange: (Boolean) -> Unit): SystemBarsRequests.Observation =
    iosSystemBars.observe(onChange)

package dev.youdroid.mobideck.ui.platform

/**
 * Milliseconds since boot on the same clock as `PointerInputChange.uptimeMillis`, so gesture
 * deadlines can be compared with pointer event times. Android: `SystemClock.uptimeMillis`;
 * iOS: `NSProcessInfo.systemUptime` (the base of `UIEvent.timestamp`).
 */
internal expect fun uptimeMillis(): Long

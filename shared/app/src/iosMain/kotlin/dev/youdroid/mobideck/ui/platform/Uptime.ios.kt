package dev.youdroid.mobideck.ui.platform

import platform.Foundation.NSProcessInfo

internal actual fun uptimeMillis(): Long = (NSProcessInfo.processInfo.systemUptime * MILLIS_PER_SECOND).toLong()

private const val MILLIS_PER_SECOND = 1_000.0

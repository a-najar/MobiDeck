package dev.youdroid.mobideck.ui.platform

import android.os.SystemClock

internal actual fun uptimeMillis(): Long = SystemClock.uptimeMillis()

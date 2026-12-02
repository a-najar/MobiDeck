package dev.youdroid.mobideck.designsystem.foundation

import androidx.compose.runtime.Composable

/** Desktops have no haptic engine: every event is silent. */
@Composable
actual fun rememberDeckHapticsFactory(): DeckHapticsFactory = DeckHapticsFactory.None

package dev.youdroid.mobideck.ui.platform

import androidx.compose.runtime.Composable
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState

/**
 * System Back for the common screens: Android back button / predictive back gesture, iOS edge swipe.
 * Like Android's `BackHandler`, the most recently composed enabled handler wins.
 */
@Composable
internal fun DeckBackHandler(enabled: Boolean = true, onBack: () -> Unit) {
    val state = rememberNavigationEventState(NavigationEventInfo.None)
    NavigationBackHandler(state = state, isBackEnabled = enabled, onBackCompleted = onBack)
}

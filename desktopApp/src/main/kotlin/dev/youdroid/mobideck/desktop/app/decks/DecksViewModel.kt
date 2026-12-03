package dev.youdroid.mobideck.desktop.app.decks

import dev.youdroid.mobideck.desktop.server.profiles.ProfileOutcome
import dev.youdroid.mobideck.desktop.server.profiles.ProfilesApi
import dev.youdroid.mobideck.desktop.server.profiles.ProfilesState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class DecksUiState(val profiles: ProfilesState, val error: String? = null)

/**
 * The "Decks" section's state holder (FOUNDATION skeleton over [ProfilesApi]: list + select). The
 * PROFILES-IMAGES agent owns this file and adds create / rename / delete / import / export.
 */
class DecksViewModel(
    private val profiles: ProfilesApi,
    private val scope: CoroutineScope,
) {
    private val error = MutableStateFlow<String?>(null)

    val state: StateFlow<DecksUiState> =
        combine(profiles.profiles, error, ::DecksUiState).stateIn(scope, SharingStarted.Eagerly, DecksUiState(profiles.profiles.value))

    fun load() {
        scope.launch { profiles.refresh() }
    }

    fun select(id: String) {
        scope.launch { error.value = (profiles.select(id) as? ProfileOutcome.Failed)?.message }
    }
}

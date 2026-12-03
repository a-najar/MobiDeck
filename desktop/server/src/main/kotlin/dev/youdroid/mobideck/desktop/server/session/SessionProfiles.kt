package dev.youdroid.mobideck.desktop.server.session

import dev.youdroid.mobideck.protocol.WireProfileSummary

/**
 * v1.4 decks as the session layer sees them (server.ts `ProfileSwitcher`): the active id goes into
 * `layout.profile.id`, the list into `profiles`, and `selectProfile` switches the deck for every phone.
 */
interface SessionProfiles {
    fun activeId(): String

    fun list(): List<WireProfileSummary>

    suspend fun select(id: String): Outcome

    sealed interface Outcome {
        data object Ok : Outcome

        /** [unknown]: no such deck (UNKNOWN_PROFILE); otherwise the deck exists but can't be shown. */
        data class Failed(val unknown: Boolean, val message: String) : Outcome
    }
}

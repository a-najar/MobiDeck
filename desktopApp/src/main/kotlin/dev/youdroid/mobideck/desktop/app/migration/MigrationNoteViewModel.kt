package dev.youdroid.mobideck.desktop.app.migration

import dev.youdroid.mobideck.desktop.server.ReleaseChannel
import dev.youdroid.mobideck.desktop.server.migration.MigrationNote
import dev.youdroid.mobideck.desktop.server.migration.MigrationNotes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** The first-run note ("your setup carried over"); [message] null = nothing to show. */
data class MigrationNoteUiState(val message: String? = null) {
    val visible: Boolean get() = message != null
}

/**
 * The first-run migration note (phase 6 LOGIN-SWITCH): shown once, at the top of the window, when the
 * app's first run found the Electron app's files in the shared data folder. Intents: [load] (at
 * start), [dismiss] ("Got it": hidden at once, remembered off the UI thread inside the port).
 */
class MigrationNoteViewModel(
    private val notes: MigrationNotes,
    private val channel: ReleaseChannel,
    private val scope: CoroutineScope,
    private val userHome: String = System.getProperty("user.home"),
) {
    private val mutableState = MutableStateFlow(MigrationNoteUiState())
    val state: StateFlow<MigrationNoteUiState> = mutableState.asStateFlow()

    fun load() {
        scope.launch {
            mutableState.value = MigrationNoteUiState(notes.pending()?.let { migrationNoteText(it, channel, userHome) })
        }
    }

    fun dismiss() {
        if (!mutableState.value.visible) return
        mutableState.value = MigrationNoteUiState()
        scope.launch { notes.dismiss() }
    }
}

/** Pure: the note's text for [channel]; [userHome] is shown as `~`. */
fun migrationNoteText(note: MigrationNote, channel: ReleaseChannel, userHome: String): String {
    val folder = displayFolder(note.dataFolder, userHome)
    val kept = keptSummary(note)
    return when (channel) {
        ReleaseChannel.Beta ->
            "${channel.appName} uses the same data folder as MobiDeck ($folder): $kept carried over. " +
                "Both apps can run side by side; phones paired with MobiDeck connect to the Beta without pairing again, " +
                "and a deck changed in one app changes in the other."
        ReleaseChannel.Stable ->
            "This MobiDeck replaces the previous version and kept your setup in $folder: $kept. Nothing needs pairing again."
    }
}

/** "2 paired phones and 3 decks", "1 paired phone and 1 deck", "your settings" when both are 0. */
internal fun keptSummary(note: MigrationNote): String {
    val parts = listOfNotNull(
        note.pairedPhones.takeIf { it > 0 }?.let { plural(it, "paired phone") },
        note.decks.takeIf { it > 0 }?.let { plural(it, "deck") },
    )
    return if (parts.isEmpty()) "your settings" else parts.joinToString(" and ")
}

private fun plural(count: Int, noun: String) = if (count == 1) "1 $noun" else "$count ${noun}s"

internal fun displayFolder(folder: String, userHome: String): String =
    if (userHome.isNotEmpty() && (folder == userHome || folder.startsWith("$userHome/"))) "~" + folder.removePrefix(userHome) else folder

package dev.youdroid.mobideck.desktop.app.shell

import dev.youdroid.mobideck.desktop.server.api.ServerStatus

/**
 * The window's sections, in rail order. [icon] is a v1.3 symbol name (`deckSymbol`), as the Electron
 * window's tabs use icons.ts names (app/renderer/app-tabs-model.ts).
 */
enum class AppDestination(val label: String, val icon: String) {
    Status("Status", "qr-code"),
    Phones("Phones", "phone"),
    Deck("Deck", "grid"),
    Strip("Touch strip", "fn"),
    // Phase 4: CLIPBOARD owns Clipboard, RELAY-ENDPOINT owns Transfers.
    Clipboard("Clipboard", "clipboard"),
    Transfers("Transfers", "share"),
    Settings("Settings", "settings"),
}

/**
 * Where the window opens (app-tabs-model.ts `landingTab`): pairing while no phone is paired (the
 * first job), else the deck. Null while the server has not answered yet (device list unknown).
 */
fun landingDestination(status: ServerStatus, pairedCount: Int): AppDestination? = when (status) {
    ServerStatus.Starting, ServerStatus.Stopped -> null
    else -> if (pairedCount == 0) AppDestination.Status else AppDestination.Deck
}

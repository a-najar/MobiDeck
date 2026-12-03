package dev.youdroid.mobideck.desktop.server.relay

import dev.youdroid.mobideck.desktop.server.actions.Action
import dev.youdroid.mobideck.desktop.server.actions.ActionValidation
import dev.youdroid.mobideck.desktop.server.actions.ActionValidator
import dev.youdroid.mobideck.desktop.server.actions.Platform
import kotlinx.serialization.json.JsonObject

/**
 * v1.6: the relay action a key action runs on [platform], if it is one (server.ts `relayActionFor`).
 * `sendClipboard` / `sendFiles` never become a process: the session layer hands them to the relay
 * endpoint. A platform variant counts only on its own side ("Not available" otherwise, as usual).
 */
fun relayActionFor(action: JsonObject, platform: Platform): RelayAction? {
    val typed = (ActionValidator.validate(action) as? ActionValidation.Valid)?.action ?: return null
    return when (val chosen = if (typed is Action.PlatformVariant) typed.side(platform) else typed) {
        is Action.SendClipboard -> RelayAction.SendClipboard(RelayTarget.of(chosen.to), chosen.toName)
        is Action.SendFiles -> RelayAction.SendFiles(RelayTarget.of(chosen.to), chosen.toName)
        else -> null
    }
}

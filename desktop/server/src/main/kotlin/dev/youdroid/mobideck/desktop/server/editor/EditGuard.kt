package dev.youdroid.mobideck.desktop.server.editor

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * What an edit composed in a panel that stays open (the action picker, the multi-step editor) was
 * built against. The reference sends the `revision` the window loaded and refuses a stale one
 * (deck-service.ts); the docked Kotlin panels keep the editor usable meanwhile, so they say instead
 * which deck they were opened on and, for the steps editor, which gesture action they loaded (its
 * kept steps are indexes into that action).
 *
 * [DeckEditorApi.apply] answers [EditResult.Conflict] when the guard no longer holds.
 */
data class EditGuard(val deckId: String, val key: KeySnapshot? = null) {
    /** [keyId]'s [gesture] action as raw JSON when the panel opened ([JsonNull] = none). */
    data class KeySnapshot(val keyId: String, val gesture: KeyGesture, val action: JsonElement)

    companion object {
        /** A guard on [document]'s deck, plus [keyId]'s [gesture] action when given. Null when the deck isn't loaded. */
        fun of(document: DeckDocument, keyId: String? = null, gesture: KeyGesture = KeyGesture.Tap): EditGuard? {
            val ready = document as? DeckDocument.Ready ?: return null
            val snapshot = keyId?.let { KeySnapshot(it, gesture, gestureAction(ready.profile, it, gesture)) }
            return EditGuard(ready.deckId, snapshot)
        }
    }
}

/** Why [guard] no longer holds for [current], or null when the edit may go ahead. Pure. */
fun guardConflict(guard: EditGuard?, current: DeckDocument.Ready): String? {
    if (guard == null) return null
    if (guard.deckId != current.deckId) return DECK_SWITCHED_MESSAGE
    val key = guard.key ?: return null
    if (findRawKey(current.profile, key.keyId) == null) return KEY_GONE_MESSAGE
    if (gestureAction(current.profile, key.keyId, key.gesture) != key.action) return KEY_CHANGED_MESSAGE
    return null
}

/** The key's [gesture] action as written in the file, [JsonNull] when it has none (or the key is gone). */
fun gestureAction(profile: JsonObject, keyId: String, gesture: KeyGesture): JsonElement =
    findRawKey(profile, keyId)?.get(gesture.field) ?: JsonNull

private fun findRawKey(profile: JsonObject, keyId: String): JsonObject? =
    (profile["pages"] as? JsonArray).orEmpty().asSequence()
        .mapNotNull { (it as? JsonObject)?.get("keys") as? JsonArray }
        .flatMap { it.asSequence() }
        .mapNotNull { it as? JsonObject }
        .firstOrNull { (it["id"] as? JsonPrimitive)?.content == keyId }

const val DECK_SWITCHED_MESSAGE = "The active deck changed while this was open, so nothing was saved. Open it again on this deck."
const val KEY_GONE_MESSAGE = "That key no longer exists, so nothing was saved."
const val KEY_CHANGED_MESSAGE = "That key's action changed while this was open, so nothing was saved. Open it again to edit the current steps."

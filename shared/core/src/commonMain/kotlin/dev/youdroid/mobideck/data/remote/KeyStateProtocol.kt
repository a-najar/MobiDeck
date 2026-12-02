package dev.youdroid.mobideck.data.remote

import dev.youdroid.mobideck.domain.remote.DeckProfileSummary
import dev.youdroid.mobideck.domain.remote.DeckProfiles
import dev.youdroid.mobideck.domain.remote.KeyStateOverride
import dev.youdroid.mobideck.domain.remote.KeyStateUpdate
import dev.youdroid.mobideck.domain.remote.ShowPageHint
import dev.youdroid.mobideck.protocol.ServerMessage
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull

// PROTOCOL.md v1.4 server → client messages, mapped defensively: malformed entries are skipped one
// by one, texts are truncated and numbers clamped, so a bad value never drops the whole message.

private const val MAX_TEXT = 24
private const val MAX_BADGE = 99_999
private const val MAX_KEY_STATES = 128
private const val MAX_PROFILES = 50
private const val MAX_PROFILE_NAME = 64
private const val MAX_APP_NAME = 64
private const val MAX_FEATURES = 32
private val ID = Regex("^[A-Za-z0-9_-]{1,64}$")
private val KEY_ID = Regex("^[A-Za-z0-9_-]{1,64}$")
private val FEATURE = Regex("^[a-zA-Z]{1,32}$")

/** Advertised feature names; malformed entries are ignored (unknown names are kept, unused). */
internal fun List<JsonElement>.featureNames(): Set<String> =
    take(MAX_FEATURES).mapNotNull { it.stringOrNull()?.takeIf(FEATURE::matches) }.toSet()

internal fun ServerMessage.KeyState.toDomain() = KeyStateUpdate(
    replace = replace,
    overrides = keys.take(MAX_KEY_STATES).mapNotNull { it.toOverride() },
)

private fun JsonElement.toOverride(): KeyStateOverride? {
    val obj = this as? JsonObject ?: return null
    fun string(name: String) = obj[name].stringOrNull()
    val number = { name: String -> (obj[name] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull?.takeIf { it.isFinite() } }
    val id = string("id")?.takeIf(KEY_ID::matches) ?: return null
    return KeyStateOverride(
        id = id,
        on = (obj["on"] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull,
        label = string("label")?.take(MAX_TEXT),
        caption = string("caption")?.take(MAX_TEXT),
        iconName = string("icon").validIconName(),
        imageHash = string("image").validImageHash(),
        value = number("value")?.coerceIn(0.0, 1.0)?.toFloat(),
        badge = number("badge")?.coerceIn(0.0, MAX_BADGE.toDouble())?.toInt(),
    )
}

internal fun ServerMessage.ShowPage.toDomain(): ShowPageHint? =
    pageId.takeIf(ID::matches)?.let { ShowPageHint(it, app?.take(MAX_APP_NAME)?.takeIf(String::isNotBlank)) }

internal fun ServerMessage.Profiles.toDomain(): DeckProfiles? {
    val list = profiles.take(MAX_PROFILES).mapNotNull { element ->
        val obj = element as? JsonObject ?: return@mapNotNull null
        val id = obj["id"].stringOrNull()?.takeIf(ID::matches) ?: return@mapNotNull null
        val name = obj["name"].stringOrNull()?.take(MAX_PROFILE_NAME)?.takeIf(String::isNotBlank) ?: id
        DeckProfileSummary(id, name)
    }.distinctBy { it.id }
    return active.takeIf(ID::matches)?.let { DeckProfiles(it, list) }
}

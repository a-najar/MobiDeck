package dev.youdroid.mobideck.data.remote

import dev.youdroid.mobideck.data.storage.KeyValueStore
import dev.youdroid.mobideck.domain.remote.DeckPreferences
import dev.youdroid.mobideck.domain.remote.HapticStrength
import dev.youdroid.mobideck.domain.remote.StripPosition
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Display preferences over a platform [KeyValueStore], kept apart from the pairing secrets.
 * The key names are persisted on existing Android installs: never rename them.
 */
class KeyValueDeckPreferences(private val store: KeyValueStore) : DeckPreferences {

    private val position = MutableStateFlow(
        // Unknown/removed values fall back to the default rather than crashing.
        enumOrDefault(store.getString(KEY_STRIP_POSITION), StripPosition.Bottom),
    )
    override val stripPosition: StateFlow<StripPosition> = position.asStateFlow()

    override fun setStripPosition(position: StripPosition) {
        this.position.value = position
        store.edit { putString(KEY_STRIP_POSITION, position.name) }
    }

    private val strength = MutableStateFlow(enumOrDefault(store.getString(KEY_HAPTICS), HapticStrength.Medium))
    override val hapticStrength: StateFlow<HapticStrength> = strength.asStateFlow()

    override fun setHapticStrength(strength: HapticStrength) {
        this.strength.value = strength
        store.edit { putString(KEY_HAPTICS, strength.name) }
    }

    private val release = MutableStateFlow(store.getBoolean(KEY_RELEASE_CLICK) ?: true)
    override val releaseClick: StateFlow<Boolean> = release.asStateFlow()

    override fun setReleaseClick(enabled: Boolean) {
        release.value = enabled
        store.edit { putBoolean(KEY_RELEASE_CLICK, enabled) }
    }

    private val follow = MutableStateFlow(store.getBoolean(KEY_FOLLOW_APP) ?: true)
    override val followFrontmostApp: StateFlow<Boolean> = follow.asStateFlow()

    override fun setFollowFrontmostApp(enabled: Boolean) {
        follow.value = enabled
        store.edit { putBoolean(KEY_FOLLOW_APP, enabled) }
    }

    private companion object {
        const val KEY_FOLLOW_APP = "follow_frontmost_app"
        const val KEY_HAPTICS = "haptic_strength"
        const val KEY_RELEASE_CLICK = "haptic_release_click"
        const val KEY_STRIP_POSITION = "strip_position"
    }
}

private inline fun <reified E : Enum<E>> enumOrDefault(name: String?, default: E): E =
    enumValues<E>().firstOrNull { it.name == name } ?: default

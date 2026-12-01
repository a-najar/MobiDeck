package dev.youdroid.mobideck.data.remote

import dev.youdroid.mobideck.domain.remote.HapticStrength
import android.content.Context
import androidx.core.content.edit
import dev.youdroid.mobideck.domain.remote.DeckPreferences
import dev.youdroid.mobideck.domain.remote.StripPosition
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Display preferences in their own prefs file (separate from pairing secrets). */
class SharedPrefsDeckPreferences(context: Context) : DeckPreferences {

    private val prefs = context.applicationContext.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)

    private val position = MutableStateFlow(
        // Unknown/removed values fall back to the default rather than crashing.
        StripPosition.entries.firstOrNull { it.name == prefs.getString(KEY_STRIP_POSITION, null) } ?: StripPosition.Bottom,
    )
    override val stripPosition: StateFlow<StripPosition> = position.asStateFlow()

    override fun setStripPosition(position: StripPosition) {
        this.position.value = position
        prefs.edit { putString(KEY_STRIP_POSITION, position.name) }
    }

    private val strength = MutableStateFlow(
        HapticStrength.entries.firstOrNull { it.name == prefs.getString(KEY_HAPTICS, null) } ?: HapticStrength.Medium,
    )
    override val hapticStrength: StateFlow<HapticStrength> = strength.asStateFlow()

    override fun setHapticStrength(strength: HapticStrength) {
        this.strength.value = strength
        prefs.edit { putString(KEY_HAPTICS, strength.name) }
    }

    private val release = MutableStateFlow(prefs.getBoolean(KEY_RELEASE_CLICK, true))
    override val releaseClick: StateFlow<Boolean> = release.asStateFlow()

    override fun setReleaseClick(enabled: Boolean) {
        release.value = enabled
        prefs.edit { putBoolean(KEY_RELEASE_CLICK, enabled) }
    }

    private val follow = MutableStateFlow(prefs.getBoolean(KEY_FOLLOW_APP, true))
    override val followFrontmostApp: StateFlow<Boolean> = follow.asStateFlow()

    override fun setFollowFrontmostApp(enabled: Boolean) {
        follow.value = enabled
        prefs.edit { putBoolean(KEY_FOLLOW_APP, enabled) }
    }

    private companion object {
        const val KEY_FOLLOW_APP = "follow_frontmost_app"
        const val KEY_HAPTICS = "haptic_strength"
        const val KEY_RELEASE_CLICK = "haptic_release_click"
        const val FILE_NAME = "deck_preferences"
        const val KEY_STRIP_POSITION = "strip_position"
    }
}

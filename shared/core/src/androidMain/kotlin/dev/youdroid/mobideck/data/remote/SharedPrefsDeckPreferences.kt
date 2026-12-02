package dev.youdroid.mobideck.data.remote

import android.content.Context
import dev.youdroid.mobideck.data.storage.SharedPreferencesKeyValueStore
import dev.youdroid.mobideck.domain.remote.DeckPreferences

/** Android display preferences: [KeyValueDeckPreferences] in their own prefs file (separate from pairing secrets). */
class SharedPrefsDeckPreferences(context: Context) : DeckPreferences by KeyValueDeckPreferences(
    SharedPreferencesKeyValueStore(context.applicationContext.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)),
) {
    private companion object {
        const val FILE_NAME = "deck_preferences"
    }
}

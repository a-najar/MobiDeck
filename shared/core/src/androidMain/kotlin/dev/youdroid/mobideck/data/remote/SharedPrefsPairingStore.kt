package dev.youdroid.mobideck.data.remote

import android.content.Context
import android.content.SharedPreferences
import dev.youdroid.mobideck.data.storage.SharedPreferencesKeyValueStore
import dev.youdroid.mobideck.domain.remote.PairingStore

/**
 * Android pairing store: [KeyValuePairingStore] over the private `mobideck_pairing` prefs file.
 * The file is excluded from backup and device transfer (see backup_rules.xml and
 * data_extraction_rules.xml), so a token never follows the user to another phone.
 */
class SharedPrefsPairingStore internal constructor(prefs: SharedPreferences) :
    PairingStore by KeyValuePairingStore(SharedPreferencesKeyValueStore(prefs)) {

    constructor(context: Context) : this(context.applicationContext.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE))

    companion object {
        /** Must match the exclusions in res/xml/backup_rules.xml and data_extraction_rules.xml. */
        const val FILE_NAME = "mobideck_pairing"
    }
}

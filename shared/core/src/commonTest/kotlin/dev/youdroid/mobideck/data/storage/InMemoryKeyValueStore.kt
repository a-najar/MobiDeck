package dev.youdroid.mobideck.data.storage

/** A plain map behind [KeyValueStore]; an edit's changes land together when the block returns. */
class InMemoryKeyValueStore(initial: Map<String, Any> = emptyMap()) : KeyValueStore {
    val values = HashMap<String, Any>(initial)

    override fun getString(key: String): String? = values[key] as? String
    override fun getInt(key: String): Int? = values[key] as? Int
    override fun getBoolean(key: String): Boolean? = values[key] as? Boolean
    override fun contains(key: String): Boolean = key in values

    override fun edit(block: KeyValueEditor.() -> Unit) {
        val puts = HashMap<String, Any>()
        val removes = HashSet<String>()
        object : KeyValueEditor {
            override fun putString(key: String, value: String) {
                puts[key] = value
            }

            override fun putBoolean(key: String, value: Boolean) {
                puts[key] = value
            }

            override fun remove(key: String) {
                removes += key
            }
        }.block()
        removes.forEach(values::remove)
        values.putAll(puts)
    }
}

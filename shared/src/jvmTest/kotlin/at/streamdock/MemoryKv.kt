package at.streamdock

import at.streamdock.app.data.KeyValueStore

/** Einstellungen im Speicher. */
internal class MemoryKv : KeyValueStore {
    val m = java.util.concurrent.ConcurrentHashMap<String, Any>()
    override fun getString(key: String, def: String?) = m[key] as String? ?: def
    override fun putString(key: String, value: String?) { if (value == null) m.remove(key) else m[key] = value }
    @Suppress("UNCHECKED_CAST") override fun getStringSet(key: String) = m[key] as Set<String>?
    override fun putStringSet(key: String, value: Set<String>) { m[key] = value }
    override fun getInt(key: String, def: Int) = m[key] as Int? ?: def
    override fun putInt(key: String, value: Int) { m[key] = value }
    override fun getLong(key: String, def: Long) = m[key] as Long? ?: def
    override fun putLong(key: String, value: Long) { m[key] = value }
    override fun getBoolean(key: String, def: Boolean) = m[key] as Boolean? ?: def
    override fun putBoolean(key: String, value: Boolean) { m[key] = value }
    override fun clear() = m.clear()
}

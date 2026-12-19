package at.streamdock.ios

import at.streamdock.app.data.KeyValueStore
import platform.Foundation.NSUserDefaults

/** Einstellungen in NSUserDefaults (Schlüssel mit Präfix, damit „Zurücksetzen“ nur unsere löscht). */
internal class UserDefaultsKv : KeyValueStore {
    private val d = NSUserDefaults.standardUserDefaults
    private fun k(key: String) = "sd.$key"

    override fun getString(key: String, def: String?): String? = d.stringForKey(k(key)) ?: def
    override fun putString(key: String, value: String?) {
        if (value == null) d.removeObjectForKey(k(key)) else d.setObject(value, forKey = k(key))
    }
    override fun getStringSet(key: String): Set<String>? =
        d.arrayForKey(k(key))?.mapNotNull { it as? String }?.toSet()
    override fun putStringSet(key: String, value: Set<String>) { d.setObject(value.toList(), forKey = k(key)) }
    override fun getInt(key: String, def: Int): Int = if (d.objectForKey(k(key)) == null) def else d.integerForKey(k(key)).toInt()
    override fun putInt(key: String, value: Int) { d.setInteger(value.toLong(), forKey = k(key)) }
    override fun getLong(key: String, def: Long): Long = if (d.objectForKey(k(key)) == null) def else d.integerForKey(k(key))
    override fun putLong(key: String, value: Long) { d.setInteger(value, forKey = k(key)) }
    override fun getBoolean(key: String, def: Boolean): Boolean = if (d.objectForKey(k(key)) == null) def else d.boolForKey(k(key))
    override fun putBoolean(key: String, value: Boolean) { d.setBool(value, forKey = k(key)) }
    override fun clear() {
        d.dictionaryRepresentation().keys.mapNotNull { it as? String }.filter { it.startsWith("sd.") }.forEach { d.removeObjectForKey(it) }
    }
}

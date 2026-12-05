package com.monet.chat.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import javax.inject.Inject
import javax.inject.Singleton

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "monet_settings")

/** App settings persisted with Jetpack DataStore. A synchronous snapshot is read once at construction. */
@Singleton
class SettingsStore @Inject constructor(@dagger.hilt.android.qualifiers.ApplicationContext context: Context) {
    private val store = context.settingsDataStore
    private var snapshot: Preferences = runBlocking { runCatching { store.data.first() }.getOrDefault(androidx.datastore.preferences.core.emptyPreferences()) }

    init {
        // 2.0.0 kept settings in SharedPreferences("monet_settings"); carry them over once.
        val legacy = context.getSharedPreferences("monet_settings", Context.MODE_PRIVATE)
        if (snapshot[stringPreferencesKey(Key.SERVER_URL.name)] == null && legacy.contains("serverUrl")) {
            runBlocking {
                store.edit { prefs ->
                    legacy.getString("serverUrl", "")?.takeIf { it.isNotBlank() }?.let { prefs[stringPreferencesKey(Key.SERVER_URL.name)] = it }
                    legacy.getString("turnUrl", "")?.takeIf { it.isNotBlank() }?.let { prefs[stringPreferencesKey(Key.TURN_URL.name)] = it }
                    legacy.getString("turnUser", "")?.takeIf { it.isNotBlank() }?.let { prefs[stringPreferencesKey(Key.TURN_USER.name)] = it }
                    legacy.getString("turnPass", "")?.takeIf { it.isNotBlank() }?.let { prefs[stringPreferencesKey(Key.TURN_PASS.name)] = it }
                    prefs[booleanPreferencesKey(Key.KEEP_ALIVE.name)] = legacy.getBoolean("keepAlive", true)
                }
                snapshot = runCatching { store.data.first() }.getOrDefault(androidx.datastore.preferences.core.emptyPreferences())
            }
        }
    }

    fun string(key: Key): String = snapshot[stringPreferencesKey(key.name)] ?: key.default
    fun bool(key: Key): Boolean = snapshot[booleanPreferencesKey(key.name)] ?: (key.default == "true")
    suspend fun set(key: Key, value: String) { store.edit { it[stringPreferencesKey(key.name)] = value } }
    suspend fun set(key: Key, value: Boolean) { store.edit { it[booleanPreferencesKey(key.name)] = value } }

    /** Typed settings keys. Defaults mirror Web 1.4.3 where applicable. */
    enum class Key(val default: String) {
        SERVER_URL("https://monet-chat.tailb40225.ts.net"),
        TURN_URL(""), TURN_USER(""), TURN_PASS(""),
        KEEP_ALIVE("true"),
        // appearance (A-8)
        THEME_STYLE("auto"), // auto | warm | cool | mono | custom
        DARK_MODE("system"), // system | light | dark
        WALLPAPER("none"), // none | warm-stone | monet-soft
        MINIMAL("false"),
        FONT_SCALE("1.0"),
        HAPTICS("true"),
        // notifications (A-9)
        NOTIFY_MESSAGES("true"),
        NOTIFY_CALLS("true"),
        // misc
        SEEN_ONBOARDING("false")
    }
}

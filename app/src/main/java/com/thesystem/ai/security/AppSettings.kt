package com.thesystem.ai.security

import android.content.Context
import android.content.res.Configuration
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

private val Context.dataStore by preferencesDataStore("settings")

object Pref {
    val THEME = stringPreferencesKey("theme")            // dark | light | system
    val LANG = stringPreferencesKey("lang")              // ar | en
    val NOTIF = booleanPreferencesKey("notif")
    val QUIET_START = intPreferencesKey("quiet_start")
    val QUIET_END = intPreferencesKey("quiet_end")
    val PROACTIVE = booleanPreferencesKey("proactive")
    val MODEL = stringPreferencesKey("model")
    val CONSENT = booleanPreferencesKey("consent")
    val DAILY_HOUR = intPreferencesKey("daily_hour")
    val MEMORY_ON = booleanPreferencesKey("memory_on")
    val LAST_DAILY = stringPreferencesKey("last_daily")
    val LAST_WEEKLY = stringPreferencesKey("last_weekly")
    val SENT = stringPreferencesKey("sent_today")        // "yyyy-MM-dd|key1,key2"
}

data class SettingsValues(
    val theme: String = "dark",
    val language: String = "ar",
    val notifications: Boolean = true,
    val quietStart: Int = 22,
    val quietEnd: Int = 7,
    val proactive: Boolean = true,
    val model: String = "",
    val aiConsent: Boolean = false,
    val dailyHour: Int = 8,
    val memoryEnabled: Boolean = true,
    val lastDaily: String = "",
    val lastWeekly: String = "",
    val sent: String = ""
)

@Singleton
class AppSettings @Inject constructor(@ApplicationContext private val ctx: Context) {
    val flow: Flow<SettingsValues> = ctx.dataStore.data.map { p ->
        val d = SettingsValues()
        SettingsValues(
            theme = p[Pref.THEME] ?: d.theme,
            language = p[Pref.LANG] ?: d.language,
            notifications = p[Pref.NOTIF] ?: d.notifications,
            quietStart = p[Pref.QUIET_START] ?: d.quietStart,
            quietEnd = p[Pref.QUIET_END] ?: d.quietEnd,
            proactive = p[Pref.PROACTIVE] ?: d.proactive,
            model = p[Pref.MODEL] ?: d.model,
            aiConsent = p[Pref.CONSENT] ?: d.aiConsent,
            dailyHour = p[Pref.DAILY_HOUR] ?: d.dailyHour,
            memoryEnabled = p[Pref.MEMORY_ON] ?: d.memoryEnabled,
            lastDaily = p[Pref.LAST_DAILY] ?: "",
            lastWeekly = p[Pref.LAST_WEEKLY] ?: "",
            sent = p[Pref.SENT] ?: ""
        )
    }

    suspend fun now(): SettingsValues = flow.first()
    suspend fun <T> set(key: Preferences.Key<T>, value: T) { ctx.dataStore.edit { it[key] = value } }

    /** A context whose resources use the user-chosen language (needed in background workers). */
    suspend fun localizedContext(): Context {
        val cfg = Configuration(ctx.resources.configuration)
        cfg.setLocale(Locale.forLanguageTag(now().language))
        return ctx.createConfigurationContext(cfg)
    }
}

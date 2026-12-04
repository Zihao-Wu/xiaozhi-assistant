package com.lumi.assistant.repository

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.lumi.assistant.config.AppSettings
import com.lumi.assistant.config.VadSettings
import com.lumi.assistant.config.WakeupSettings
import com.lumi.assistant.config.WeatherSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * 设置数据仓库
 * 使用 DataStore 持久化应用配置
 */
class SettingsRepository(private val context: Context) {

    companion object {
        // DataStore 实例
        private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "app_settings")

        // PreferencesKeys 定义
        private val VAD_SILENCE_THRESHOLD = longPreferencesKey("vad_silence_threshold")
        private val VAD_VOLUME_THRESHOLD = intPreferencesKey("vad_volume_threshold")
        private val WAKEUP_KEYWORD = stringPreferencesKey("wakeup_keyword")
        private val WEATHER_ENABLED = booleanPreferencesKey("weather_enabled")
        private val WEATHER_CREDENTIALS_ID = stringPreferencesKey("weather_credentials_id")
        private val WEATHER_API_KEY = stringPreferencesKey("weather_api_key")
        private val WEATHER_REFRESH_INTERVAL = intPreferencesKey("weather_refresh_interval")
    }

    /**
     * 配置流 - 监听配置变化
     */
    val settingsFlow: Flow<AppSettings> = context.dataStore.data.map { preferences ->
        AppSettings(
            vad = VadSettings(
                silenceThreshold = preferences[VAD_SILENCE_THRESHOLD] ?: 2000L,
                // 900 是旧版本的默认值，在这台设备上过高（说话音量仅 400~1100），
                // 会把整段话判成静音。读到旧默认值时直接迁移到 300，
                // 避免用户必须清数据或手动改设置才能用。
                volumeThreshold = normalizeVolumeThreshold(preferences[VAD_VOLUME_THRESHOLD])
            ),
            wakeup = WakeupSettings(
                keyword = normalizeWakeupKeyword(preferences[WAKEUP_KEYWORD])
            ),
            weather = WeatherSettings(
                enabled = preferences[WEATHER_ENABLED] ?: true,
                credentialsId = preferences[WEATHER_CREDENTIALS_ID] ?: "T7PT8KRCB4",
                apiKey = preferences[WEATHER_API_KEY] ?: "eb6cdd44048d446e9a94b29793caaefc",
                refreshIntervalMinutes = preferences[WEATHER_REFRESH_INTERVAL] ?: 30
            )
        )
    }

    /**
     * 更新 VAD 配置
     */
    suspend fun updateVadSettings(silenceThreshold: Long, volumeThreshold: Int) {
        context.dataStore.edit { preferences ->
            preferences[VAD_SILENCE_THRESHOLD] = silenceThreshold
            preferences[VAD_VOLUME_THRESHOLD] = volumeThreshold
        }
    }

    /**
     * 把历史遗留的过高阈值迁移到当前默认值。
     *
     * 旧默认 900 在这台设备上会导致"说话被判成静音"（正常说话平均幅度仅 400~1100），
     * 用户没有理由手动选到 900 以上，因此读到该区间时按新默认处理，其余自定义值原样保留。
     */
    private fun normalizeVolumeThreshold(stored: Int?): Int {
        val default = VadSettings().volumeThreshold
        return when {
            stored == null -> default
            stored >= 900 -> default
            else -> stored
        }
    }

    /**
     * 唤醒词迁移。
     *
     * 旧版本内置的是 openWakeWord 英文模型，设置里存的是 "Hey Jarvis" / "Alexa"；
     * 换成中文 KWS 后这些值没有对应关键词，读到就归位到中文默认词，
     * 否则设置页会显示一个永远唤不醒的词。
     */
    private fun normalizeWakeupKeyword(stored: String?): String {
        val default = WakeupSettings().keyword
        return when {
            stored.isNullOrBlank() -> default
            stored.equals("Hey Jarvis", ignoreCase = true) -> default
            stored.equals("Alexa", ignoreCase = true) -> default
            else -> stored
        }
    }

    /**
     * 更新唤醒词
     */
    suspend fun updateWakeupKeyword(keyword: String) {
        context.dataStore.edit { preferences ->
            preferences[WAKEUP_KEYWORD] = keyword
        }
    }

    /**
     * 更新天气启用状态
     */
    suspend fun updateWeatherEnabled(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[WEATHER_ENABLED] = enabled
        }
    }

    /**
     * 更新天气凭据ID
     */
    suspend fun updateWeatherCredentialsId(credentialsId: String) {
        context.dataStore.edit { preferences ->
            preferences[WEATHER_CREDENTIALS_ID] = credentialsId
        }
    }

    /**
     * 更新天气 API Key
     */
    suspend fun updateWeatherApiKey(apiKey: String) {
        context.dataStore.edit { preferences ->
            preferences[WEATHER_API_KEY] = apiKey
        }
    }

    /**
     * 更新天气刷新间隔
     */
    suspend fun updateWeatherRefreshInterval(intervalMinutes: Int) {
        context.dataStore.edit { preferences ->
            preferences[WEATHER_REFRESH_INTERVAL] = intervalMinutes
        }
    }
}

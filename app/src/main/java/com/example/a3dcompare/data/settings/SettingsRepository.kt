package com.example.a3dcompare.data.settings

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 应用设置。
 *
 * 关于 API Key：
 *  · 约束要求「不允许硬编码在 APK 中」，因此这里只保存用户在设置页填写的值，
 *    代码里没有任何默认密钥；
 *  · 首选形态是由你自己的后端代理持有第三方密钥（本 App 只填代理地址 + 代理访问令牌），
 *    这也正是 [aiBaseUrl] 的设计意图；
 *  · 当前实现使用普通 SharedPreferences。生产环境应替换为
 *    EncryptedSharedPreferences / Android Keystore，见 AI_PROXY.md「安全说明」。
 */
data class AppSettings(
    val aiBaseUrl: String = "",
    val aiApiKey: String = "",
    val aiModelHint: String = "",
    val showcaseBaseUrl: String = DEFAULT_SHOWCASE_BASE_URL,
    val defaultViewMode: String = "texture",
    val syncByDefault: Boolean = true,
    val seededOnFirstLaunch: Boolean = false
) {
    val isAiConfigured: Boolean
        get() = aiBaseUrl.isNotBlank() && aiApiKey.isNotBlank()

    val maskedApiKey: String
        get() = when {
            aiApiKey.isBlank() -> "未设置"
            aiApiKey.length <= 6 -> "••••"
            else -> aiApiKey.take(3) + "••••" + aiApiKey.takeLast(3)
        }

    companion object {
        /** 工程 README 中给出的公开 3D 对比站点，作为在线示例的默认来源，可在设置中改写。 */
        const val DEFAULT_SHOWCASE_BASE_URL =
            "https://ultmitelin.github.io/3Dmodel--comparison/models/"
    }
}

class SettingsRepository(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val state = MutableStateFlow(read())

    val settings: StateFlow<AppSettings> = state.asStateFlow()

    fun current(): AppSettings = state.value

    /** 统一写入入口：先落盘，再更新内存态，保证 UI 与持久化一致。 */
    fun update(transform: (AppSettings) -> AppSettings) {
        val updated = transform(state.value)
        prefs.edit()
            .putString(KEY_AI_BASE_URL, updated.aiBaseUrl)
            .putString(KEY_AI_API_KEY, updated.aiApiKey)
            .putString(KEY_AI_MODEL_HINT, updated.aiModelHint)
            .putString(KEY_SHOWCASE_BASE, updated.showcaseBaseUrl)
            .putString(KEY_DEFAULT_VIEW_MODE, updated.defaultViewMode)
            .putBoolean(KEY_SYNC_DEFAULT, updated.syncByDefault)
            .putBoolean(KEY_SEEDED, updated.seededOnFirstLaunch)
            .apply()
        state.value = updated
    }

    fun clearAiCredentials() {
        update { it.copy(aiBaseUrl = "", aiApiKey = "", aiModelHint = "") }
    }

    private fun read(): AppSettings {
        val defaults = AppSettings()
        return AppSettings(
            aiBaseUrl = prefs.getString(KEY_AI_BASE_URL, defaults.aiBaseUrl).orEmpty(),
            aiApiKey = prefs.getString(KEY_AI_API_KEY, defaults.aiApiKey).orEmpty(),
            aiModelHint = prefs.getString(KEY_AI_MODEL_HINT, defaults.aiModelHint).orEmpty(),
            showcaseBaseUrl = prefs.getString(KEY_SHOWCASE_BASE, defaults.showcaseBaseUrl)
                .orEmpty()
                .ifBlank { AppSettings.DEFAULT_SHOWCASE_BASE_URL },
            defaultViewMode = prefs.getString(KEY_DEFAULT_VIEW_MODE, defaults.defaultViewMode)
                .orEmpty()
                .ifBlank { "texture" },
            syncByDefault = prefs.getBoolean(KEY_SYNC_DEFAULT, defaults.syncByDefault),
            seededOnFirstLaunch = prefs.getBoolean(KEY_SEEDED, defaults.seededOnFirstLaunch)
        )
    }

    companion object {
        private const val PREFS_NAME = "3dcompare_settings"
        private const val KEY_AI_BASE_URL = "ai_base_url"
        private const val KEY_AI_API_KEY = "ai_api_key"
        private const val KEY_AI_MODEL_HINT = "ai_model_hint"
        private const val KEY_SHOWCASE_BASE = "showcase_base_url"
        private const val KEY_DEFAULT_VIEW_MODE = "default_view_mode"
        private const val KEY_SYNC_DEFAULT = "sync_default"
        private const val KEY_SEEDED = "seeded_on_first_launch"
    }
}

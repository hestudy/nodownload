package com.nodownload.app.remote

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

class RemoteSettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("nodownload_remote_settings", Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<RemoteWorkerSettings> = _settings.asStateFlow()

    fun save(
        enabled: Boolean,
        baseUrl: String,
        token: String,
        defaultTargetRemote: Boolean
    ) {
        val next = RemoteWorkerSettings(
            enabled = enabled,
            baseUrl = baseUrl.trim(),
            token = token.trim(),
            defaultTargetRemote = defaultTargetRemote
        )
        _settings.value = next
        prefs.edit()
            .putBoolean(KEY_ENABLED, next.enabled)
            .putString(KEY_BASE_URL, next.baseUrl)
            .putString(KEY_TOKEN, next.token)
            .putBoolean(KEY_DEFAULT_REMOTE, next.defaultTargetRemote)
            .apply()
    }

    fun setDefaultTargetRemote(enabled: Boolean) {
        _settings.update { cur ->
            val next = cur.copy(defaultTargetRemote = enabled)
            prefs.edit().putBoolean(KEY_DEFAULT_REMOTE, next.defaultTargetRemote).apply()
            next
        }
    }

    private fun load(): RemoteWorkerSettings = RemoteWorkerSettings(
        enabled = prefs.getBoolean(KEY_ENABLED, false),
        baseUrl = prefs.getString(KEY_BASE_URL, "").orEmpty(),
        token = prefs.getString(KEY_TOKEN, "").orEmpty(),
        defaultTargetRemote = prefs.getBoolean(KEY_DEFAULT_REMOTE, false)
    )

    companion object {
        private const val KEY_ENABLED = "remote_enabled"
        private const val KEY_BASE_URL = "remote_base_url"
        private const val KEY_TOKEN = "remote_token"
        private const val KEY_DEFAULT_REMOTE = "remote_default_target"
    }
}

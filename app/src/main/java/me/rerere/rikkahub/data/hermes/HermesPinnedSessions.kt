package me.rerere.rikkahub.data.hermes

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class HermesPinnedSessions(context: Context) {
    private val preferences = context.getSharedPreferences("hermes_pinned_sessions", Context.MODE_PRIVATE)
    private val _ids = MutableStateFlow(preferences.getStringSet(KEY, emptySet()).orEmpty().toSet())
    val ids = _ids.asStateFlow()

    fun toggle(id: String) {
        val current = _ids.value
        val updated = if (id in current) current - id else current + id
        preferences.edit().putStringSet(KEY, updated).apply()
        _ids.value = updated
    }

    private companion object {
        const val KEY = "session_ids"
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

package app.concat.editor.ui.settings

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class AutoSaveConfig(
    val enabled: Boolean = true,
    val intervalSec: Int = 2,
)

/**
 * Persisted Auto-Save preferences shared between Settings and every open Editor.
 * Default: enabled, saving 2 seconds after edits settle plus a periodic safety flush.
 */
object AutoSavePrefs {
    private const val PREFS = "concat_autosave"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_INTERVAL = "interval_sec"

    val INTERVALS = listOf(2, 15, 30, 60)

    @Volatile private var loaded = false
    private val _state = MutableStateFlow(AutoSaveConfig())

    fun observe(context: Context): StateFlow<AutoSaveConfig> {
        ensureLoaded(context)
        return _state
    }

    fun current(context: Context): AutoSaveConfig {
        ensureLoaded(context)
        return _state.value
    }

    fun update(context: Context, enabled: Boolean, intervalSec: Int) {
        val clean = if (intervalSec in INTERVALS) intervalSec else 2
        val next = AutoSaveConfig(enabled = enabled, intervalSec = clean)
        loaded = true
        _state.value = next
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, enabled)
            .putInt(KEY_INTERVAL, clean)
            .apply()
    }

    private fun ensureLoaded(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val enabled = prefs.getBoolean(KEY_ENABLED, true)
            val raw = prefs.getInt(KEY_INTERVAL, 2)
            val clean = if (raw in INTERVALS) raw else 2
            _state.value = AutoSaveConfig(enabled = enabled, intervalSec = clean)
            loaded = true
        }
    }
}

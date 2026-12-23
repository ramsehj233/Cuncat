// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

package app.concat.editor.ui.settings

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import java.util.Locale

/**
 * The app's language: the phone's own unless one is picked in Settings.
 *
 * On Android 13 and later the pick is the system's per-app language, the same
 * one the phone's Settings › Apps › Concat › Language shows, and the system
 * keeps it. Before 13 the app keeps it and lays it over each context it is
 * given, so the screens and the strings read off the app's context agree.
 */
object AppLanguage {
    private const val PREFS = "app.concat.editor.language"
    private const val KEY = "tag"

    /** Normalizes legacy Android/Java tags (`in`, `in-ID`, `id-ID` -> `id`; `iw` -> `he`). */
    fun normalizeTag(tag: String?): String? {
        val clean = tag?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val lower = clean.lowercase(Locale.ROOT)
        return when {
            lower == "in" || lower == "in-id" || lower == "id-id" -> "id"
            lower == "iw" || lower == "iw-il" || lower == "he-il" -> "he"
            else -> clean
        }
    }

    /** The picked language's tag (`id`, `en`, `de`, `pt-BR`), or null for the phone's language. */
    fun picked(context: Context): String? =
        normalizeTag(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.getSystemService(LocaleManager::class.java).applicationLocales
                    .takeUnless { it.isEmpty }?.get(0)?.toLanguageTag()
            } else {
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
            },
        )

    /** Picks [tag], or the phone's language for null, and redraws [activity] in it. */
    fun pick(activity: Activity, tag: String?) {
        val normalized = normalizeTag(tag)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // The system applies it to the running app as a configuration change.
            activity.getSystemService(LocaleManager::class.java).applicationLocales =
                if (normalized == null) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(normalized)
            return
        }
        activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, normalized).apply()
        apply(activity.applicationContext)
        activity.recreate()
    }

    /** [base] in the picked language, for attachBaseContext before Android 13. */
    fun wrap(base: Context): Context {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return base
        val locales = chosenLocales(base) ?: return base
        Locale.setDefault(locales[0])
        val config = Configuration(base.resources.configuration).apply { setLocales(locales) }
        return base.createConfigurationContext(config)
    }

    /** Lays the pick over the app's own context, whose resources were made before it. */
    @Suppress("DEPRECATION")
    private fun apply(app: Context) {
        // No pick: the phone's own languages, as the system has them.
        val locales = chosenLocales(app) ?: android.content.res.Resources.getSystem().configuration.locales
        Locale.setDefault(locales[0])
        val config = Configuration(app.resources.configuration).apply { setLocales(locales) }
        app.resources.updateConfiguration(config, app.resources.displayMetrics)
    }

    private fun chosenLocales(context: Context): LocaleList? =
        normalizeTag(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null))
            ?.let { LocaleList.forLanguageTags(it) }
}

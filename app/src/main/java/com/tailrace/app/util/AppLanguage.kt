package com.tailrace.app.util

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import androidx.core.content.edit
import com.tailrace.app.TailraceApp
import java.util.Locale

/**
 * The language the app is shown in, apart from the phone's. Android 13 and later keep it themselves
 * (it is the same choice as in the system's own settings for the app) and hand every context the
 * right texts. Before that the app keeps it, and its contexts are given it as they are made ([wrap]).
 */
object AppLanguage {
    /** What the app is translated into, as language tags. In step with the `values-…` folders and `localeFilters`. */
    val tags = listOf("en", "ar", "de", "es", "fr", "pt-BR")

    private const val PREFS = "language"
    private const val TAG = "tag"

    /** The one chosen for the app, or null for the phone's own. */
    fun chosen(context: Context): String? {
        val tag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.getSystemService(LocaleManager::class.java).applicationLocales.takeIf { !it.isEmpty }?.get(0)?.toLanguageTag()
        } else {
            stored(context)
        }
        return tag?.let(::supported)
    }

    /** The one of [tags] that [tag] is shown in: itself, or its language ("es-MX": "es"). Null when there is none. */
    internal fun supported(tag: String): String? {
        if (tag in tags) return tag
        val language = Locale.forLanguageTag(tag).language
        return tags.firstOrNull { Locale.forLanguageTag(it).language == language }
    }

    /** How a language calls itself: "Español", "Português (Brasil)". */
    fun nameOf(tag: String): String {
        val locale = Locale.forLanguageTag(tag)
        return locale.getDisplayName(locale).replaceFirstChar { it.titlecase(locale) }
    }

    /** Shows the app in [tag], or in the phone's language again (null). [activity] starts over with it. */
    fun choose(activity: Activity, tag: String?) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            activity.getSystemService(LocaleManager::class.java).applicationLocales =
                if (tag == null) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(tag)
            return
        }
        prefs(activity).edit(commit = true) { if (tag == null) remove(TAG) else putString(TAG, tag) }
        // The app's own context lives on: notifications, shortcuts and the widget take their texts from it.
        (activity.applicationContext as? TailraceApp)?.showIn(Resources.getSystem().configuration.locales)
        activity.recreate()
    }

    /**
     * Puts the chosen language back into [app]'s own resources, or [phone]'s when none is chosen, and
     * returns what they are in now. Before Android 13 the system writes its own language over it
     * whenever anything about the screen changes (it is turned, dark mode comes on).
     */
    fun apply(app: Context, phone: LocaleList): LocaleList {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return phone
        val locales = stored(app)?.let(LocaleList::forLanguageTags) ?: phone
        LocaleList.setDefault(locales)
        val resources = app.resources
        if (resources.configuration.locales != locales) {
            @Suppress("DEPRECATION")
            resources.updateConfiguration(Configuration(resources.configuration).apply { setLocales(locales) }, resources.displayMetrics)
        }
        return locales
    }

    /** The phone was updated to Android 13 (or the app's data came from an older phone): the choice moves to where it is kept now. */
    fun handOver(app: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val tag = stored(app) ?: return
        val system = app.getSystemService(LocaleManager::class.java)
        if (system.applicationLocales.isEmpty) system.applicationLocales = LocaleList.forLanguageTags(tag)
        prefs(app).edit { remove(TAG) }
    }

    /** [base] with the chosen language, for a context that is being made. */
    fun wrap(base: Context): Context {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return base
        val locales = LocaleList.forLanguageTags(stored(base) ?: return base)
        LocaleList.setDefault(locales)
        // Only the language: everything else keeps following the phone.
        return base.createConfigurationContext(Configuration().apply { fontScale = 0f; setLocales(locales) })
    }

    private fun stored(context: Context): String? = prefs(context).getString(TAG, null)

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

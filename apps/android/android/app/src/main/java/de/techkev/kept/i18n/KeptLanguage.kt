package de.techkev.kept.i18n

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.view.View
import androidx.annotation.StringRes
import java.util.Locale

/**
 * Sprache der nativen Oberflächen (Einrichtung, Widgets, Benachrichtigungen).
 * Sie folgt der Spracheinstellung des Frontends, die das Plugin KeptLanguage meldet.
 */
object KeptLanguage {
    const val SYSTEM = "system"

    private const val PREFS = "kept_language"
    private const val KEY_PREFERENCE = "preference"
    private const val KEY_LANGUAGE = "language"
    private const val KEY_DIRECTION = "direction"
    private val TAG_PATTERN = Regex("^[A-Za-z]{2,8}(-[A-Za-z0-9]{1,8})*$")

    data class Selection(val preference: String, val language: String, val direction: String)

    @Volatile
    private var cache: Pair<Locale, Context>? = null

    fun isValidTag(value: String): Boolean = TAG_PATTERN.matches(value)

    fun save(context: Context, preference: String, language: String, direction: String) {
        prefs(context).edit()
            .putString(KEY_PREFERENCE, preference)
            .putString(KEY_LANGUAGE, language)
            .putString(KEY_DIRECTION, if (direction == "rtl") "rtl" else "ltr")
            .apply()
        cache = null
    }

    fun selection(context: Context): Selection? {
        val prefs = prefs(context)
        val language = prefs.getString(KEY_LANGUAGE, null) ?: return null
        return Selection(
            prefs.getString(KEY_PREFERENCE, SYSTEM) ?: SYSTEM,
            language,
            prefs.getString(KEY_DIRECTION, "ltr") ?: "ltr"
        )
    }

    /** Gewählte Sprache; ohne Auswahl oder bei „System“ die Gerätesprache. */
    fun locale(context: Context): Locale {
        val selection = selection(context)
        if (selection == null || selection.preference == SYSTEM) return Locale.getDefault()
        return Locale.forLanguageTag(selection.language)
    }

    /** Kontext, dessen Ressourcen in der gewählten Sprache aufgelöst werden. */
    fun localized(context: Context): Context {
        val locale = locale(context)
        cache?.let { (cachedLocale, cachedContext) -> if (cachedLocale == locale) return cachedContext }
        val config = Configuration(context.applicationContext.resources.configuration)
        config.setLocale(locale)
        config.setLayoutDirection(locale)
        val localizedContext = context.applicationContext.createConfigurationContext(config)
        cache = locale to localizedContext
        return localizedContext
    }

    /** Für attachBaseContext nativer Activities. */
    fun wrap(base: Context): Context {
        val locale = locale(base)
        val config = Configuration(base.resources.configuration)
        config.setLocale(locale)
        config.setLayoutDirection(locale)
        return base.createConfigurationContext(config)
    }

    fun isRtl(context: Context): Boolean {
        val selection = selection(context)
        if (selection != null && selection.preference != SYSTEM) return selection.direction == "rtl"
        return context.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
    }

    fun applyDirection(activity: Activity) {
        activity.window.decorView.layoutDirection =
            if (isRtl(activity)) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

/** String in der Sprache des Frontends, auch außerhalb von Activities. */
fun Context.keptString(@StringRes id: Int, vararg args: Any): String =
    KeptLanguage.localized(this).getString(id, *args)

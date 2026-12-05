package de.techkev.kept.plugins

import com.getcapacitor.Plugin
import com.getcapacitor.PluginCall
import com.getcapacitor.PluginMethod
import com.getcapacitor.annotation.CapacitorPlugin
import de.techkev.kept.i18n.KeptLanguage

/** Übernimmt die Spracheinstellung des Frontends für native Oberflächen. */
@CapacitorPlugin(name = "KeptLanguage")
class KeptLanguagePlugin : Plugin() {

    @PluginMethod
    fun setLanguage(call: PluginCall) {
        val preference = call.getString("preference") ?: KeptLanguage.SYSTEM
        val language = call.getString("language")
        val direction = call.getString("direction") ?: "ltr"
        if (language == null || !KeptLanguage.isValidTag(language) ||
            (preference != KeptLanguage.SYSTEM && !KeptLanguage.isValidTag(preference))
        ) {
            call.reject("Invalid language")
            return
        }
        KeptLanguage.save(context, preference, language, direction)
        LanguageListeners.notifyChanged(context)
        call.resolve()
    }
}

/** Native Teile, die bei einem Sprachwechsel neu zeichnen müssen (z. B. Widgets). */
object LanguageListeners {
    private val listeners = mutableListOf<(android.content.Context) -> Unit>()

    @Synchronized
    fun add(listener: (android.content.Context) -> Unit) {
        listeners += listener
    }

    @Synchronized
    fun notifyChanged(context: android.content.Context) {
        listeners.forEach { it(context.applicationContext) }
    }
}

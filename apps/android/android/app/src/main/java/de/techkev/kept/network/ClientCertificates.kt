package de.techkev.kept.network

import android.app.Activity
import android.content.Context
import android.security.KeyChain
import java.net.HttpURLConnection
import java.net.Socket
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509KeyManager

/**
 * Client-Zertifikate (mTLS) für Server hinter einem Proxy, der eines verlangt.
 * Das Zertifikat liegt im Android-Schlüsselspeicher (Einstellungen → Sicherheit →
 * Zertifikat installieren); die App merkt sich nur den Alias je Server-Origin.
 */
object ClientCertificates {
    private const val PREFS = "kept_client_certificates"

    fun alias(context: Context, origin: String?): String? =
        origin?.let { prefs(context).getString(it, null) }

    fun save(context: Context, origin: String, alias: String?) {
        prefs(context).edit().apply { if (alias == null) remove(origin) else putString(origin, alias) }.apply()
        socketFactories.clear()
    }

    /** Systemdialog zur Auswahl eines installierten Zertifikats. */
    fun choose(activity: Activity, host: String?, port: Int, preselected: String?, onResult: (String?) -> Unit) {
        KeyChain.choosePrivateKeyAlias(activity, { alias -> onResult(alias) }, null, null, host, port, preselected)
    }

    /** Hängt das Zertifikat für den Server von [connection] an, falls eines gewählt ist. */
    fun apply(context: Context, connection: HttpURLConnection, aliasOverride: String? = null) {
        if (connection !is HttpsURLConnection) return
        val alias = aliasOverride ?: alias(context, ConnectionHeaders.origin(connection.url.toString())) ?: return
        socketFactory(context, alias)?.let { connection.sslSocketFactory = it }
    }

    fun privateKey(context: Context, alias: String): PrivateKey? = runCatching { KeyChain.getPrivateKey(context, alias) }.getOrNull()

    fun chain(context: Context, alias: String): Array<X509Certificate>? =
        runCatching { KeyChain.getCertificateChain(context, alias) }.getOrNull()

    private val socketFactories = java.util.concurrent.ConcurrentHashMap<String, SSLSocketFactory>()

    private fun socketFactory(context: Context, alias: String): SSLSocketFactory? {
        socketFactories[alias]?.let { return it }
        val key = privateKey(context.applicationContext, alias) ?: return null
        val chain = chain(context.applicationContext, alias) ?: return null
        val manager = object : X509KeyManager {
            override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?) = arrayOf(alias)
            override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) = alias
            override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?) = null
            override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?) = null
            override fun getCertificateChain(requested: String?) = chain
            override fun getPrivateKey(requested: String?) = key
        }
        val sslContext = SSLContext.getInstance("TLS").apply { init(arrayOf(manager), null, null) }
        return sslContext.socketFactory.also { socketFactories[alias] = it }
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

package de.techkev.kept.network

import android.webkit.ClientCertRequest
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import com.getcapacitor.Bridge
import com.getcapacitor.BridgeWebViewClient
import de.techkev.kept.notifications.DebugLog
import de.techkev.kept.server.SsoBrowser
import java.io.ByteArrayInputStream

/**
 * Ergänzt Capacitors WebViewClient um die Serververbindung:
 *  - Client-Zertifikat, wenn der Server danach fragt,
 *  - Bilder und Dateien vom Server nativ laden, wenn ein Gateway Header verlangt
 *    (die WebView kann <img>-Anfragen keine eigenen Header mitgeben).
 */
class KeptWebViewClient(bridge: Bridge) : BridgeWebViewClient(bridge) {

    override fun onReceivedClientCertRequest(view: WebView, request: ClientCertRequest) {
        val context = view.context.applicationContext
        val alias = ClientCertificates.alias(context, "${request.host}".let { host ->
            ConnectionHeaders.origin("https://$host:${request.port}")
        })
        if (alias == null) {
            request.ignore()
            return
        }
        Thread {
            val key = ClientCertificates.privateKey(context, alias)
            val chain = ClientCertificates.chain(context, alias)
            if (key != null && chain != null) request.proceed(key, chain) else request.ignore()
        }.start()
    }

    // SOF-29: SSO-Anmeldung und -Verknüpfung aus dem Frontend im Custom Tab öffnen
    // (Capacitor würde sie sonst an den Standardbrowser weiterreichen).
    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        if (request.isForMainFrame && SsoBrowser.isSsoUrl(request.url)) {
            SsoBrowser.open(view.context, request.url)
            return true
        }
        return super.shouldOverrideUrlLoading(view, request)
    }

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
        val url = request.url.toString()
        val context = view.context.applicationContext
        if (request.method.equals("GET", true) && NativeHttp.needsBridge(context, url)) {
            try {
                val response = NativeHttp.perform(context, url, "GET", request.requestHeaders.orEmpty(), null)
                val type = response.headers["content-type"]?.substringBefore(';')?.trim() ?: "application/octet-stream"
                val charset = response.headers["content-type"]?.substringAfter("charset=", "")?.trim()?.ifEmpty { null }
                return WebResourceResponse(
                    type, charset, response.status,
                    response.statusText.ifBlank { if (response.status in 200..299) "OK" else "Error" },
                    response.headers.filterKeys { it != "content-encoding" && it != "transfer-encoding" }
                        .plus("access-control-allow-origin" to "*"),
                    ByteArrayInputStream(response.body)
                )
            } catch (error: Exception) {
                DebugLog.add(context, "bridged resource failed: ${error.message}")
            }
        }
        return super.shouldInterceptRequest(view, request)
    }
}

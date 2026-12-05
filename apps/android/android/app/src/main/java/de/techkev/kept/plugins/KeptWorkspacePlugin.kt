package de.techkev.kept.plugins

import android.Manifest
import android.app.Activity
import android.os.Build
import android.webkit.WebView
import androidx.activity.result.ActivityResult
import androidx.core.app.NotificationManagerCompat
import com.getcapacitor.JSObject
import com.getcapacitor.PermissionState
import com.getcapacitor.Plugin
import com.getcapacitor.PluginCall
import com.getcapacitor.PluginMethod
import com.getcapacitor.annotation.ActivityCallback
import com.getcapacitor.annotation.CapacitorPlugin
import com.getcapacitor.annotation.Permission
import com.getcapacitor.annotation.PermissionCallback
import de.techkev.kept.R
import de.techkev.kept.i18n.keptString
import de.techkev.kept.network.ConnectionHeaders
import de.techkev.kept.reminders.WorkspaceReminders
import de.techkev.kept.server.PendingSession
import de.techkev.kept.server.PreparedConnection
import de.techkev.kept.server.ServerSettings
import de.techkev.kept.server.ServerSetupActivity
import de.techkev.kept.server.ServerSignInActivity
import de.techkev.kept.server.WebBootstrap
import de.techkev.kept.share.ShareIntake
import de.techkev.kept.util.PluginRejection
import de.techkev.kept.util.jsObjectOf
import de.techkev.kept.util.requireString
import de.techkev.kept.util.respond
import de.techkev.kept.workspace.FileTransfer
import de.techkev.kept.workspace.WorkspaceEvents
import de.techkev.kept.workspace.WorkspaceStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Schnittstelle zwischen dem Frontend-Arbeitsbereich (NativeWorkspaceService)
 * und der nativen Seite: Aktionen, Momentaufnahmen, Erinnerungen, Dateien, Server.
 */
@CapacitorPlugin(
    name = "KeptWorkspace",
    permissions = [Permission(alias = "notifications", strings = [Manifest.permission.POST_NOTIFICATIONS])]
)
class KeptWorkspacePlugin : Plugin() {

    private val store by lazy { WorkspaceStore.get(context) }
    private val transfer by lazy { FileTransfer(context, store) }

    /** Dateioperationen streng nacheinander, damit Blöcke in Reihenfolge bleiben. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val fileScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    override fun load() {
        fileScope.launch { runCatching { transfer.cleanUpAbandoned() } }
    }

    @PluginMethod
    fun getCapabilities(call: PluginCall) {
        call.resolve(jsObjectOf(
            "version" to 1,
            "durableActions" to true,
            "workspaceSnapshots" to true,
            "streamingFiles" to true,
            "androidRecurringReminders" to true,
            "appleReminderChanges" to false,
            "offlineCaptureActions" to JSONArray(OFFLINE_CAPTURE_ACTIONS)
        ))
    }

    @PluginMethod
    fun activateWorkspace(call: PluginCall) = respond(call, TAG) {
        val workspace = call.getObject("workspace") ?: throw PluginRejection("workspace is required.")
        val id = workspace.optString("id").ifBlank { throw PluginRejection("Invalid workspace activation.") }
        val generation = workspace.optString("generation").ifBlank { throw PluginRejection("Invalid workspace activation.") }
        val activation = call.getLong("activation") ?: throw PluginRejection("activation is required")
        val mode = workspace.optString("mode", "local")
        val result = store.activate(id, generation, mode, activation)
        if (result.accepted) {
            val previous = result.previous
            if (previous != null && (previous.id != id || previous.generation != generation)) {
                WorkspaceReminders.suppressWorkspace(context, previous.id, previous.generation)
            }
            WorkspaceEvents.workspaceSwitched(context, previous, store.active()!!)
            // Freigaben, die vor dem ersten Start eintrafen, jetzt übergeben.
            ShareIntake.drain(context)
        }
        null
    }

    @PluginMethod
    fun listActions(call: PluginCall) = respond(call, TAG) {
        val workspaceId = call.requireString("workspaceId")
        val limit = (call.getInt("limit") ?: 100).coerceIn(1, 500)
        jsObjectOf("actions" to JSONArray(store.listActions(workspaceId, limit).map(::actionJson)))
    }

    @PluginMethod
    fun acknowledgeActions(call: PluginCall) = respond(call, TAG) {
        store.acknowledge(stringList(call, "actionIds"))
        null
    }

    @PluginMethod
    fun quarantineActions(call: PluginCall) = respond(call, TAG) {
        store.quarantine(stringList(call, "actionIds"), call.getString("reason") ?: "Retained for recovery.")
        null
    }

    @PluginMethod
    fun publishSnapshot(call: PluginCall) = respond(call, TAG) {
        val workspace = call.getObject("workspace") ?: throw PluginRejection("workspace is required.")
        val id = workspace.optString("id")
        val generation = workspace.optString("generation")
        val active = store.active()
        if (active == null || active.id != id || active.generation != generation) {
            throw PluginRejection("This workspace is no longer active.", "INACTIVE_WORKSPACE")
        }
        val revision = call.getInt("revision") ?: throw PluginRejection("revision is required")
        val page = call.getInt("page") ?: throw PluginRejection("page is required")
        val notes = call.getArray("notes") ?: JSONArray()
        when (store.bufferSnapshotPage(id, generation, revision, page, call.getBoolean("complete", false) == true, notes)) {
            WorkspaceStore.SnapshotResult.STALE ->
                throw PluginRejection("A newer snapshot was already published.", "STALE_SNAPSHOT")
            WorkspaceStore.SnapshotResult.INCOMPLETE ->
                throw PluginRejection("The snapshot series was incomplete and was not published.")
            WorkspaceStore.SnapshotResult.COMPLETE -> WorkspaceEvents.snapshotPublished(context, active)
            WorkspaceStore.SnapshotResult.BUFFERED -> Unit
        }
        null
    }

    @PluginMethod
    fun syncReminders(call: PluginCall) = respond(call, TAG) {
        val workspace = call.getObject("workspace") ?: throw PluginRejection("Invalid reminder projection.")
        val id = workspace.optString("id").ifBlank { throw PluginRejection("Invalid reminder projection.") }
        val generation = workspace.optString("generation").ifBlank { throw PluginRejection("Invalid reminder projection.") }
        val result = WorkspaceReminders.sync(context, id, generation, call.getArray("reminders") ?: JSONArray())
        jsObjectOf(
            "exact" to result.exact,
            "skipped" to JSONArray(result.skipped.map { JSONObject().put("id", it.id).put("reason", it.reason) })
        )
    }

    @PluginMethod
    fun cancelReminders(call: PluginCall) = respond(call, TAG) {
        val ids = if (call.data.has("reminderSyncIds") && !call.data.isNull("reminderSyncIds")) {
            stringList(call, "reminderSyncIds")
        } else null
        WorkspaceReminders.cancel(
            context,
            call.requireString("workspaceId"),
            call.requireString("generation"),
            ids,
            call.getBoolean("dismissOnly", false) == true
        )
        null
    }

    @PluginMethod
    fun requestRemindersPermission(call: PluginCall) {
        if (Build.VERSION.SDK_INT < 33 || getPermissionState("notifications") == PermissionState.GRANTED) {
            call.resolve(jsObjectOf("granted" to notificationsEnabled()))
        } else {
            requestPermissionForAlias("notifications", call, "remindersPermissionResult")
        }
    }

    @PermissionCallback
    private fun remindersPermissionResult(call: PluginCall) {
        call.resolve(jsObjectOf("granted" to notificationsEnabled()))
    }

    private fun notificationsEnabled() = NotificationManagerCompat.from(context).areNotificationsEnabled()

    // ---------------------------------------------------------------------
    // Server
    // ---------------------------------------------------------------------

    @PluginMethod
    fun chooseServer(call: PluginCall) {
        startActivityForResult(call, ServerSetupActivity.intent(context), "serverSetupResult")
    }

    @ActivityCallback
    private fun serverSetupResult(call: PluginCall?, result: ActivityResult) {
        call?.resolve()
        if (result.resultCode == Activity.RESULT_OK) reloadApp()
    }

    @PluginMethod
    fun forgetServer(call: PluginCall) {
        PendingSession.clear(context)
        if (ServerSettings.forget(context)) call.resolve()
        else call.reject(context.keptString(R.string.server_forget_failed))
    }

    @PluginMethod
    fun prepareServerConnection(call: PluginCall) {
        startActivityForResult(call, ServerSignInActivity.intent(context), "signInResult")
    }

    @ActivityCallback
    private fun signInResult(call: PluginCall?, result: ActivityResult) {
        if (call == null) return
        val connection = result.data?.getStringExtra(ServerSignInActivity.EXTRA_CONNECTION_ID)?.let(PreparedConnection::get)
        if (result.resultCode != Activity.RESULT_OK || connection == null) {
            call.reject(context.keptString(R.string.signin_cancelled))
            return
        }
        val response = jsObjectOf(
            "connectionId" to connection.connectionId,
            "url" to connection.url,
            "accountId" to connection.accountId,
            "token" to connection.token
        )
        if (connection.headers.isNotEmpty()) response.put("headers", JSObject().apply {
            connection.headers.forEach { (name, value) -> put(name, value) }
        })
        call.resolve(response)
    }

    /**
     * Schließt den Umzug ab: neue Serveradresse, Gateway-Header und Sitzung
     * übernehmen. Danach lädt das Frontend selbst neu.
     */
    @PluginMethod
    fun activateServer(call: PluginCall) = respond(call, TAG) {
        val connectionId = call.requireString("connectionId")
        val connection = PreparedConnection.get(connectionId)
            ?: throw PluginRejection(context.keptString(R.string.signin_connection_expired))
        val sourceWorkspaceId = call.requireString("sourceWorkspaceId")
        val sourceGeneration = call.requireString("sourceGeneration")

        val headers = connection.headers.map { (name, value) -> ConnectionHeaders.Entry(name, value, true) }
        if (ConnectionHeaders.validate(headers).isNotEmpty()) {
            throw PluginRejection(context.keptString(R.string.signin_invalid_gateway_header))
        }
        WorkspaceReminders.cancel(context, sourceWorkspaceId, sourceGeneration, null, false)
        PendingSession.stage(context, connection.url, connection.sessionJson)
        ConnectionHeaders.saveAll(context, headers)
        ServerSettings.save(context, connection.url)
        bridge?.webView?.let { stageSession(it, connection.sessionJson) }
        PreparedConnection.remove(connectionId)
        null
    }

    private fun stageSession(webView: WebView, sessionJson: String) {
        val script = "localStorage.setItem('gk_session', ${JSONObject.quote(sessionJson)});"
        webView.post { webView.evaluateJavascript(script, null) }
    }

    private fun reloadApp() {
        bridge?.webView?.let { webView ->
            webView.postDelayed({ webView.evaluateJavascript("window.location.replace('/');", null) }, 100)
        }
    }

    // ---------------------------------------------------------------------
    // Dateien
    // ---------------------------------------------------------------------

    @PluginMethod
    fun beginExport(call: PluginCall) {
        val name = call.getString("name")?.takeIf { it.isNotBlank() } ?: "kept-backup.zip"
        val mimeType = call.getString("mimeType")?.takeIf { it.isNotBlank() } ?: "application/zip"
        startActivityForResult(call, transfer.createDocumentIntent(name, mimeType), "exportTargetResult")
    }

    @ActivityCallback
    private fun exportTargetResult(call: PluginCall?, result: ActivityResult) {
        if (call == null) return
        val uri = result.data?.data
        if (result.resultCode != Activity.RESULT_OK || uri == null) {
            call.reject(context.keptString(R.string.file_export_cancelled), "CANCELLED")
            return
        }
        runFile(call) { jsObjectOf("reference" to transfer.beginExport(uri)) }
    }

    @PluginMethod
    fun writeExportChunk(call: PluginCall) = runFile(call) {
        val offset = call.getLong("offset") ?: throw PluginRejection("offset is required")
        transfer.writeExportChunk(call.requireString("reference"), offset, call.getString("base64") ?: "")
        null
    }

    @PluginMethod
    fun finishExport(call: PluginCall) = runFile(call) {
        transfer.finishExport(call.requireString("reference"))
        null
    }

    @PluginMethod
    fun abortExport(call: PluginCall) = runFile(call) {
        transfer.abortExport(call.requireString("reference"))
        null
    }

    @PluginMethod
    fun chooseImport(call: PluginCall) {
        startActivityForResult(call, transfer.openDocumentIntent(), "importSourceResult")
    }

    @ActivityCallback
    private fun importSourceResult(call: PluginCall?, result: ActivityResult) {
        if (call == null) return
        val uri = result.data?.data
        if (result.resultCode != Activity.RESULT_OK || uri == null) {
            call.reject(context.keptString(R.string.file_import_cancelled), "CANCELLED")
            return
        }
        runFile(call) {
            val (reference, size) = transfer.beginImport(uri)
            jsObjectOf("reference" to reference, "size" to size)
        }
    }

    @PluginMethod
    fun readFileChunk(call: PluginCall) = runFile(call) {
        val offset = call.getLong("offset") ?: throw PluginRejection("offset is required")
        val length = call.getInt("length") ?: throw PluginRejection("length is required")
        jsObjectOf("base64" to transfer.readChunk(call.requireString("reference"), offset, length))
    }

    @PluginMethod
    fun releaseImport(call: PluginCall) = runFile(call) {
        transfer.releaseImport(call.requireString("reference"))
        null
    }

    private fun runFile(call: PluginCall, body: () -> JSObject?) {
        fileScope.launch {
            try {
                val result = body()
                if (result == null) call.resolve() else call.resolve(result)
            } catch (rejection: PluginRejection) {
                call.reject(rejection.message, rejection.code)
            } catch (error: Exception) {
                call.reject(context.keptString(R.string.file_transfer_failed, error.message ?: ""), error)
            }
        }
    }

    // ---------------------------------------------------------------------

    private fun actionJson(action: WorkspaceStore.Action) = JSONObject().apply {
        put("actionId", action.actionId)
        put("workspaceId", action.workspaceId)
        put("generation", action.generation)
        put("sequence", action.sequence)
        put("kind", action.kind)
        put("targetSyncId", action.targetSyncId)
        action.baseRevision?.let { put("baseRevision", it) }
        put("payload", action.payload)
        if (action.files.isNotEmpty()) put("files", JSONArray(action.files.map {
            JSONObject().put("reference", it.reference).put("name", it.name).put("size", it.size).put("mimeType", it.mimeType)
        }))
    }

    private fun stringList(call: PluginCall, key: String): List<String> {
        val array = call.getArray(key) ?: throw PluginRejection("$key is required")
        return (0 until array.length()).map { array.getString(it) }
    }

    companion object {
        private const val TAG = "KeptWorkspace"

        /** Smart-Capture-Aktionen, die offline als native Aktion entstehen können. */
        val OFFLINE_CAPTURE_ACTIONS = listOf(
            "create_text_note", "create_todo_note", "append_to_note", "add_checklist_items",
            "add_labels", "archive_note", "trash_note", "set_reminder"
        )
    }
}

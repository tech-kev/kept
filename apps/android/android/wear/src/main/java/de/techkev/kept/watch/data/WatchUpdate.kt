package de.techkev.kept.watch.data

import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.IntentCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.io.InputStream

/**
 * Aktualisiert die Uhr-App mit der APK, die die Handy-App mitbringt. Android nimmt
 * nur APKs mit derselben Signatur an und beendet die App beim Installieren.
 */
object WatchUpdate {
    enum class State { IDLE, LOADING, INSTALLING, FAILED }

    private const val TAG = "KeptWatch"
    private const val POLL_MS = 2_000L
    /** Über Bluetooth dauern die gut 3 MB schon einmal eine Minute. */
    private const val LOAD_MS = 5 * 60_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val current = MutableStateFlow(State.IDLE)
    private var job: Job? = null
    @Volatile
    private var sessionId = PackageInstaller.SessionInfo.INVALID_ID
    val state: StateFlow<State> = current

    fun isNewer(context: Context, version: Long): Boolean =
        version > context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode

    fun start(context: Context, version: Long) {
        if (job?.isActive == true) return
        if (!context.packageManager.canRequestPackageInstalls()) return askForPermission(context)
        val app = context.applicationContext
        job = scope.launch {
            current.value = State.LOADING
            current.value = try {
                val apk = load(DataLayerPhoneLink(app), version)
                if (apk == null) State.FAILED else {
                    current.value = State.INSTALLING
                    apk.use { install(app, it) }
                    State.INSTALLING
                }
            } catch (error: IOException) {
                Log.w(TAG, "update failed", error)
                State.FAILED
            }
        }
    }

    private suspend fun load(link: DataLayerPhoneLink, version: Long): InputStream? {
        link.updateApk(version)?.let { return it }
        if (link.requestUpdate() != PhoneLink.Reach.OK) return null
        return withTimeoutOrNull(LOAD_MS) {
            var apk: InputStream? = null
            while (apk == null) {
                delay(POLL_MS)
                // Solange die Übertragung läuft, ist das Asset noch nicht lesbar.
                apk = try { link.updateApk(version) } catch (_: IOException) { null }
            }
            apk
        }
    }

    internal fun install(context: Context, apk: InputStream) {
        val installer = context.packageManager.packageInstaller
        installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } }
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            // Ab Android 12 darf sich eine App ohne Rückfrage selbst aktualisieren.
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        sessionId = installer.createSession(params)
        installer.openSession(sessionId).use { session ->
            session.openWrite("kept-wear.apk", 0, -1).use { out ->
                apk.copyTo(out)
                session.fsync(out)
            }
            val result = PendingIntent.getBroadcast(
                context, 0, Intent(context, WatchUpdateReceiver::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            )
            session.commit(result.intentSender)
        }
    }

    /** [session]: Der Abbruch eines älteren Versuchs zählt nicht. */
    internal fun failed(message: String?, session: Int = sessionId) {
        Log.w(TAG, "install failed: $message")
        if (session != sessionId) return
        current.value = State.FAILED
    }

    private fun askForPermission(context: Context) = try {
        context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")))
    } catch (_: ActivityNotFoundException) {
        failed("no settings screen for unknown sources")
    }
}

/** Ergebnis der Installation. Bei Erfolg ist die alte App schon beendet. */
class WatchUpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_SUCCESS -> Unit
            PackageInstaller.STATUS_PENDING_USER_ACTION ->
                IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                    ?.let { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            else -> WatchUpdate.failed(
                intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE),
                intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, PackageInstaller.SessionInfo.INVALID_ID)
            )
        }
    }
}

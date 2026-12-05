package de.techkev.kept.location

import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import de.techkev.kept.MainActivity
import de.techkev.kept.R
import de.techkev.kept.i18n.KeptLanguage
import de.techkev.kept.i18n.keptString
import de.techkev.kept.notifications.DebugLog
import de.techkev.kept.notifications.KeptNotifications
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Vordergrunddienst, der während aktiver Ortserinnerungen alle paar Minuten den
 * Standort prüft. Android verlangt dafür eine dauerhafte, leise Benachrichtigung.
 */
class LocationReminderService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var updatesRunning = false

    private val callback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            val location = result.lastLocation ?: return
            scope.launch { LocationReminders.evaluate(applicationContext, location) }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val count = LocationReminders.activeSchedules(this).size
        if (count == 0 || !LocationPermissions.canMonitor(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, notification(count),
                if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0
            )
        } catch (error: Exception) {
            // Android 12+ verbietet den Start aus dem Hintergrund in manchen Lagen; Geofences laufen weiter.
            DebugLog.add(this, "monitoring service not started: ${error.message}")
            stopSelf()
            return START_NOT_STICKY
        }
        startUpdates()
        return START_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun startUpdates() {
        if (updatesRunning) return
        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, UPDATE_INTERVAL_MS)
            .setMinUpdateIntervalMillis(UPDATE_INTERVAL_MS)
            .setMaxUpdateDelayMillis(UPDATE_INTERVAL_MS * 2)
            .setWaitForAccurateLocation(false)
            .build()
        LocationServices.getFusedLocationProviderClient(this)
            .requestLocationUpdates(request, callback, Looper.getMainLooper())
            .addOnSuccessListener { updatesRunning = true }
            .addOnFailureListener { DebugLog.add(this, "location updates failed: ${it.message}") }
    }

    override fun onDestroy() {
        LocationServices.getFusedLocationProviderClient(this).removeLocationUpdates(callback)
        scope.cancel()
        super.onDestroy()
    }

    private fun notification(count: Int): Notification {
        KeptNotifications.ensureChannels(this)
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, KeptNotifications.CHANNEL_MONITORING)
            .setSmallIcon(R.drawable.ic_stat_kept)
            .setContentTitle(keptString(R.string.monitoring_title))
            .setContentText(KeptLanguage.localized(this).resources.getQuantityString(R.plurals.monitoring_text, count, count))
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(open)
            .build()
    }

    companion object {
        private const val NOTIFICATION_ID = 4210
        private const val UPDATE_INTERVAL_MS = 3 * 60 * 1000L

        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, LocationReminderService::class.java))
            } catch (error: Exception) {
                DebugLog.add(context, "monitoring service start refused: ${error.message}")
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, LocationReminderService::class.java))
        }
    }
}

package de.techkev.kept.location

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingEvent
import com.google.android.gms.location.GeofencingRequest
import com.google.android.gms.location.LocationServices
import de.techkev.kept.notifications.DebugLog
import de.techkev.kept.reminders.ReminderSchedule
import de.techkev.kept.reminders.ReminderStore
import de.techkev.kept.reminders.WorkspaceReminders
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** Berechtigungen für Ortserinnerungen. */
object LocationPermissions {
    data class Status(val foreground: Boolean, val background: Boolean) {
        val label: String
            get() = when {
                foreground && background -> "granted"
                foreground -> "foregroundOnly"
                else -> "denied"
            }
    }

    fun status(context: Context): Status {
        val fine = granted(context, Manifest.permission.ACCESS_FINE_LOCATION)
        val coarse = granted(context, Manifest.permission.ACCESS_COARSE_LOCATION)
        val foreground = fine || coarse
        val background = if (Build.VERSION.SDK_INT >= 29) {
            foreground && granted(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        } else foreground
        return Status(foreground, background)
    }

    /** Geofences brauchen genauen Standort und Zugriff im Hintergrund. */
    fun canMonitor(context: Context): Boolean =
        granted(context, Manifest.permission.ACCESS_FINE_LOCATION) && status(context).background

    private fun granted(context: Context, permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}

/**
 * Überwacht Orte doppelt, weil Android Geofences auf manchen Geräten verzögert
 * oder gar nicht meldet: Geofences des Systems plus ein Vordergrunddienst, der
 * alle paar Minuten den Standort selbst prüft ([LocationReminderService]).
 */
object LocationReminders {
    private const val GEOFENCE_PREFIX = "kept:"
    private const val WATCHDOG_WORK = "kept-location-watchdog"

    fun activeSchedules(context: Context): List<ReminderSchedule> =
        ReminderStore.all(context).filter { it.location != null }

    /**
     * Stellt die Überwachung auf den aktuellen Bestand ein.
     * Liefert die syncIds, die mangels Berechtigung nicht überwacht werden.
     */
    @SuppressLint("MissingPermission")
    fun sync(context: Context): List<String> {
        val schedules = activeSchedules(context)
        val client = LocationServices.getGeofencingClient(context)
        client.removeGeofences(geofencePendingIntent(context))
        if (schedules.isEmpty()) {
            LocationReminderService.stop(context)
            WorkManager.getInstance(context).cancelUniqueWork(WATCHDOG_WORK)
            ProximityState.clear(context)
            return emptyList()
        }
        if (!LocationPermissions.canMonitor(context)) {
            LocationReminderService.stop(context)
            DebugLog.add(context, "location reminders need permission: ${schedules.size}")
            return schedules.map { it.syncId }
        }
        val geofences = schedules.take(MAX_GEOFENCES).map { schedule ->
            val location = schedule.location!!
            Geofence.Builder()
                .setRequestId(geofenceId(schedule.key))
                .setCircularRegion(location.latitude, location.longitude, location.radiusMeters.toFloat().coerceAtLeast(100f))
                .setExpirationDuration(Geofence.NEVER_EXPIRE)
                .setTransitionTypes(
                    if (location.trigger == "leave") Geofence.GEOFENCE_TRANSITION_EXIT else Geofence.GEOFENCE_TRANSITION_ENTER
                )
                .setNotificationResponsiveness(60_000)
                .build()
        }
        val request = GeofencingRequest.Builder().setInitialTrigger(0).addGeofences(geofences).build()
        client.addGeofences(request, geofencePendingIntent(context))
            .addOnFailureListener { DebugLog.add(context, "geofences failed: ${it.message}") }
        ProximityState.retain(context, schedules.map { it.key }.toSet())
        LocationReminderService.start(context)
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            WATCHDOG_WORK,
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<LocationWatchdogWorker>(15, TimeUnit.MINUTES).build()
        )
        return emptyList()
    }

    /**
     * Prüft einen Standort gegen alle Ortserinnerungen. Eine Erinnerung löst nur
     * bei einem Wechsel aus (draußen → drinnen bzw. drinnen → draußen), nicht
     * schon beim ersten Messwert.
     */
    fun evaluate(context: Context, location: Location) {
        // Ungenaue Messungen würden Wechsel vortäuschen.
        if (location.hasAccuracy() && location.accuracy > MAX_ACCURACY_METERS) return
        for (schedule in activeSchedules(context)) {
            val target = schedule.location ?: continue
            val distance = FloatArray(1)
            Location.distanceBetween(location.latitude, location.longitude, target.latitude, target.longitude, distance)
            val inside = when {
                distance[0] <= target.radiusMeters -> true
                distance[0] > target.radiusMeters * 1.2 + 25 -> false
                else -> continue // Randbereich: Zustand behalten
            }
            val before = ProximityState.get(context, schedule.key)
            ProximityState.set(context, schedule.key, inside)
            val fires = when (target.trigger) {
                "leave" -> before == true && !inside
                else -> before == false && inside
            }
            if (fires) {
                DebugLog.add(context, "location trigger (${target.trigger}) via monitoring: ${schedule.syncId}")
                WorkspaceReminders.onLocationTriggered(context, schedule.key)
            }
        }
    }

    /** Geofence-Ereignis des Systems. */
    fun onGeofenceEvent(context: Context, event: GeofencingEvent) {
        if (event.hasError()) {
            DebugLog.add(context, "geofence error ${event.errorCode}")
            return
        }
        val transition = event.geofenceTransition
        val ids = event.triggeringGeofences?.map { it.requestId }?.toSet() ?: return
        for (schedule in activeSchedules(context)) {
            if (geofenceId(schedule.key) !in ids) continue
            val wanted = if (schedule.location?.trigger == "leave") Geofence.GEOFENCE_TRANSITION_EXIT else Geofence.GEOFENCE_TRANSITION_ENTER
            if (transition != wanted) continue
            ProximityState.set(context, schedule.key, transition == Geofence.GEOFENCE_TRANSITION_ENTER)
            DebugLog.add(context, "location trigger via geofence: ${schedule.syncId}")
            WorkspaceReminders.onLocationTriggered(context, schedule.key)
        }
    }

    fun geofenceId(key: String): String =
        GEOFENCE_PREFIX + MessageDigest.getInstance("SHA-1").digest(key.toByteArray())
            .joinToString("") { "%02x".format(it) }.take(32)

    private fun geofencePendingIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, 0, Intent(context, GeofenceReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
    )

    /** Android erlaubt höchstens 100 Geofences je App. */
    private const val MAX_GEOFENCES = 100
    const val MAX_ACCURACY_METERS = 250f
}

/** Zuletzt bekannter Zustand „drinnen/draußen“ je Ortserinnerung. */
object ProximityState {
    private const val PREFS = "kept_location_proximity"

    fun get(context: Context, key: String): Boolean? {
        val prefs = prefs(context)
        return if (prefs.contains(key)) prefs.getBoolean(key, false) else null
    }

    fun set(context: Context, key: String, inside: Boolean) = prefs(context).edit().putBoolean(key, inside).apply()

    fun retain(context: Context, keys: Set<String>) {
        val prefs = prefs(context)
        val editor = prefs.edit()
        prefs.all.keys.filterNot(keys::contains).forEach(editor::remove)
        editor.apply()
    }

    fun clear(context: Context) = prefs(context).edit().clear().apply()

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

class GeofenceReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val event = GeofencingEvent.fromIntent(intent) ?: return
        LocationReminders.onGeofenceEvent(context.applicationContext, event)
    }
}

/** Startet die Überwachung neu, falls Android den Dienst beendet hat. */
class LocationWatchdogWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        if (LocationReminders.activeSchedules(applicationContext).isNotEmpty()) LocationReminders.sync(applicationContext)
        return Result.success()
    }
}

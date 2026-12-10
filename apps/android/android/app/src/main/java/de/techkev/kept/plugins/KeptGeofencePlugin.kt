package de.techkev.kept.plugins

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.getcapacitor.JSObject
import com.getcapacitor.PermissionState
import com.getcapacitor.Plugin
import com.getcapacitor.PluginCall
import com.getcapacitor.PluginMethod
import com.getcapacitor.annotation.CapacitorPlugin
import com.getcapacitor.annotation.Permission
import com.getcapacitor.annotation.PermissionCallback
import de.techkev.kept.R
import de.techkev.kept.i18n.keptString
import de.techkev.kept.location.LocationPermissions
import de.techkev.kept.location.LocationReminders
import de.techkev.kept.location.LocationResolver
import de.techkev.kept.location.MapPreview
import de.techkev.kept.notifications.DebugLog
import de.techkev.kept.notifications.KeptNotifications
import de.techkev.kept.reminders.LegacyReminders
import de.techkev.kept.reminders.ReminderAlarms
import de.techkev.kept.reminders.ReminderStore
import de.techkev.kept.reminders.WorkspaceReminders
import de.techkev.kept.util.PluginRejection
import de.techkev.kept.util.jsObjectOf
import de.techkev.kept.util.requireString
import de.techkev.kept.util.respond
import org.json.JSONArray
import org.json.JSONObject

/**
 * Standort, Ortserinnerungen und Benachrichtigungen für das Frontend.
 * Der Name stammt aus der Original-App; das Frontend spricht das Plugin so an.
 */
@CapacitorPlugin(
    name = "KeptGeofence",
    permissions = [
        Permission(alias = "location", strings = [Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION]),
        Permission(alias = "backgroundLocation", strings = [Manifest.permission.ACCESS_BACKGROUND_LOCATION]),
        Permission(alias = "notifications", strings = [Manifest.permission.POST_NOTIFICATIONS])
    ]
)
class KeptGeofencePlugin : Plugin() {

    // ---------------------------------------------------------------------
    // Berechtigungen
    // ---------------------------------------------------------------------

    @PluginMethod
    fun getPermissionStatus(call: PluginCall) = call.resolve(locationStatus())

    @PluginMethod
    fun requestForegroundLocationPermission(call: PluginCall) {
        if (LocationPermissions.status(context).foreground) return call.resolve(locationStatus())
        markAsked()
        requestPermissionForAlias("location", call, "foregroundLocationResult")
    }

    @PermissionCallback
    private fun foregroundLocationResult(call: PluginCall) {
        call.resolve(locationStatus())
        // Neue Berechtigung: Ortserinnerungen sofort überwachen.
        LocationReminders.sync(context)
    }

    @PluginMethod
    fun openBackgroundLocationSettings(call: PluginCall) {
        val status = LocationPermissions.status(context)
        when {
            status.background -> call.resolve()
            !status.foreground -> {
                markAsked()
                requestPermissionForAlias("location", call, "foregroundBeforeBackgroundResult")
            }
            Build.VERSION.SDK_INT >= 29 && getPermissionState("backgroundLocation") != PermissionState.DENIED ->
                requestPermissionForAlias("backgroundLocation", call, "backgroundLocationResult")
            else -> {
                openAppSettings()
                call.resolve()
            }
        }
    }

    @PermissionCallback
    private fun foregroundBeforeBackgroundResult(call: PluginCall) {
        if (LocationPermissions.status(context).foreground && Build.VERSION.SDK_INT >= 29) {
            requestPermissionForAlias("backgroundLocation", call, "backgroundLocationResult")
        } else call.resolve()
    }

    @PermissionCallback
    private fun backgroundLocationResult(call: PluginCall) {
        // Android 11+ zeigt die Hintergrund-Freigabe nur in den Einstellungen.
        if (!LocationPermissions.status(context).background) openAppSettings()
        LocationReminders.sync(context)
        call.resolve()
    }

    @PluginMethod
    fun getNotificationPermissionStatus(call: PluginCall) = call.resolve(notificationStatus())

    @PluginMethod
    fun requestNotificationPermission(call: PluginCall) {
        KeptNotifications.ensureChannels(context)
        if (Build.VERSION.SDK_INT < 33 || KeptNotifications.hasPermission(context)) {
            call.resolve(notificationStatus())
        } else {
            markNotificationsAsked()
            requestPermissionForAlias("notifications", call, "notificationPermissionResult")
        }
    }

    @PermissionCallback
    private fun notificationPermissionResult(call: PluginCall) = call.resolve(notificationStatus())

    private fun locationStatus(): JSObject {
        val status = LocationPermissions.status(context)
        val label = if (!status.foreground && !prefs().getBoolean(KEY_LOCATION_ASKED, false)) "notDetermined" else status.label
        return jsObjectOf("foregroundGranted" to status.foreground, "backgroundGranted" to status.background, "status" to label)
    }

    private fun notificationStatus(): JSObject {
        val granted = KeptNotifications.hasPermission(context) && KeptNotifications.areEnabled(context)
        val label = when {
            granted -> "granted"
            Build.VERSION.SDK_INT >= 33 && !prefs().getBoolean(KEY_NOTIFICATIONS_ASKED, false) -> "notDetermined"
            else -> "denied"
        }
        return jsObjectOf("granted" to granted, "status" to label)
    }

    private fun openAppSettings() {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    private fun prefs() = context.getSharedPreferences("kept_permission_requests", 0)
    private fun markAsked() = prefs().edit().putBoolean(KEY_LOCATION_ASKED, true).apply()
    private fun markNotificationsAsked() = prefs().edit().putBoolean(KEY_NOTIFICATIONS_ASKED, true).apply()

    // ---------------------------------------------------------------------
    // Standort und Ortssuche
    // ---------------------------------------------------------------------

    @PluginMethod
    fun getCurrentLocation(call: PluginCall) = respond(call, TAG) {
        if (!LocationPermissions.status(context).foreground) throw PluginRejection("Location permission was denied.", "PERMISSION_DENIED")
        val location = LocationResolver.currentLocation(context) ?: throw PluginRejection("Location is unavailable.", "UNAVAILABLE")
        jsObjectOf(
            "latitude" to location.latitude,
            "longitude" to location.longitude,
            "accuracy" to (if (location.hasAccuracy()) location.accuracy.toDouble() else 0.0),
            "time" to location.time
        )
    }

    @PluginMethod
    fun resolveLocation(call: PluginCall) = respond(call, TAG) {
        val phrase = call.getString("phrase") ?: ""
        val saved = call.getArray("savedLocations")?.let { array ->
            (0 until array.length()).mapNotNull { index ->
                val place = array.optJSONObject(index) ?: return@mapNotNull null
                val latitude = place.optDouble("latitude")
                val longitude = place.optDouble("longitude")
                if (latitude.isNaN() || longitude.isNaN()) return@mapNotNull null
                LocationResolver.Resolved(
                    displayName = place.optString("displayName").ifBlank { place.optString("name") },
                    latitude = latitude,
                    longitude = longitude,
                    radiusMeters = place.optDouble("radiusMeters", 120.0),
                    confidence = "high",
                    source = "savedLocation"
                )
            }
        } ?: emptyList()
        val anchor = call.getObject("currentLocation")?.let { current ->
            val latitude = current.optDouble("latitude")
            val longitude = current.optDouble("longitude")
            if (latitude.isNaN() || longitude.isNaN()) null
            else android.location.Location("frontend").apply { this.latitude = latitude; this.longitude = longitude }
        }
        when (val result = LocationResolver.resolve(context, phrase, saved, LocationPermissions.status(context).foreground, anchor)) {
            is LocationResolver.Result.Found -> jsObjectOf("status" to "resolved", "location" to result.location.toJson())
            is LocationResolver.Result.Ambiguous ->
                jsObjectOf("status" to "ambiguous", "candidates" to JSONArray(result.candidates.map { it.toJson() }))
            LocationResolver.Result.NotFound -> jsObjectOf("status" to "notFound")
            is LocationResolver.Result.NeedsPermission -> jsObjectOf("status" to "needsLocationPermission", "reason" to result.reason)
        }
    }

    @PluginMethod
    fun locationMapPreview(call: PluginCall) = respond(call, TAG) {
        val latitude = call.getDouble("latitude") ?: throw PluginRejection("latitude is required")
        val longitude = call.getDouble("longitude") ?: throw PluginRejection("longitude is required")
        val radius = call.getDouble("radiusMeters") ?: 120.0
        val image = MapPreview.render(latitude, longitude, radius) ?: throw PluginRejection("The map preview is unavailable.")
        jsObjectOf("imageDataUrl" to image)
    }

    // ---------------------------------------------------------------------
    // Geofences der älteren Schnittstelle
    // ---------------------------------------------------------------------

    @PluginMethod
    fun registerGeofence(call: PluginCall) = respond(call, TAG) {
        val schedule = LegacyReminders.geofenceSchedule(call.data) ?: throw PluginRejection("Invalid geofence reminder.")
        val current = ReminderStore.all(context).filter {
            LegacyReminders.isLegacy(it) && it.generation == LegacyReminders.GEOFENCE_GENERATION && it.key != schedule.key
        }
        LegacyReminders.replace(context, LegacyReminders.GEOFENCE_GENERATION, current + schedule)
        val skipped = LocationReminders.sync(context)
        if (schedule.syncId in skipped) throw PluginRejection("Location permission is required.", "PERMISSION_REQUIRED")
        null
    }

    @PluginMethod
    fun unregisterGeofence(call: PluginCall) = respond(call, TAG) {
        LegacyReminders.remove(context, LegacyReminders.GEOFENCE_GENERATION, call.requireString("reminderId"))
        LocationReminders.sync(context)
        null
    }

    @PluginMethod
    fun syncGeofences(call: PluginCall) = respond(call, TAG) {
        val items = call.getArray("reminders") ?: JSONArray()
        val schedules = (0 until items.length()).mapNotNull { items.optJSONObject(it)?.let(LegacyReminders::geofenceSchedule) }
        LegacyReminders.replace(context, LegacyReminders.GEOFENCE_GENERATION, schedules)
        val skipped = LocationReminders.sync(context).toSet()
        jsObjectOf(
            "registered" to JSONArray(schedules.map { it.syncId }.filterNot(skipped::contains)),
            "failed" to JSONArray(schedules.filter { it.syncId in skipped }.map {
                JSONObject().put("reminderId", it.syncId).put("reason", "permission")
            })
        )
    }

    @PluginMethod
    fun getPendingTriggeredEvents(call: PluginCall) = respond(call, TAG) {
        jsObjectOf("events" to LegacyReminders.events(context))
    }

    @PluginMethod
    fun acknowledgeTriggeredEvents(call: PluginCall) = respond(call, TAG) {
        val ids = call.getArray("eventIds") ?: JSONArray()
        LegacyReminders.acknowledge(context, (0 until ids.length()).map { ids.getString(it) }.toSet())
        null
    }

    // ---------------------------------------------------------------------
    // Benachrichtigungen
    // ---------------------------------------------------------------------

    /** Wird u. a. von der Notification-Nachbildung in kept-android-bootstrap.js genutzt. */
    @PluginMethod
    fun postNotification(call: PluginCall) = respond(call, TAG) {
        // Fork tech-kev: kein Ersatztitel, KeptNotifications zeigt dann nur den Text.
        val title = call.getString("title")?.takeIf { it.isNotBlank() }.orEmpty()
        val key = call.getString("reminderId")?.takeIf { it.isNotBlank() }?.let { "web|reminder|$it" }
            ?: call.getString("tag")?.takeIf { it.isNotBlank() }?.let { "web|tag|$it" }
            ?: "web|${System.currentTimeMillis()}"
        val deepLink = call.getString("deepLink")?.takeIf { it.startsWith("kept://") }
        val posted = KeptNotifications.post(context, key, title, call.getString("body")?.ifBlank { null }, deepLink)
        jsObjectOf("posted" to posted, "notificationKey" to key)
    }

    @PluginMethod
    fun testNotification(call: PluginCall) = respond(call, TAG) {
        val posted = KeptNotifications.post(
            context, "test|${System.currentTimeMillis()}",
            context.keptString(R.string.test_notification_title), context.keptString(R.string.test_notification_body), null
        )
        jsObjectOf("posted" to posted)
    }

    @PluginMethod
    fun getNotificationDebugStatus(call: PluginCall) = respond(call, TAG) {
        jsObjectOf(
            "enabled" to KeptNotifications.areEnabled(context),
            "permissionGranted" to KeptNotifications.hasPermission(context),
            "reminderChannelImportance" to KeptNotifications.reminderChannelImportance(context),
            "canScheduleExactAlarms" to ReminderAlarms.canScheduleExact(context),
            "scheduledReminders" to ReminderStore.all(context).count { it.dueMs != null },
            "shownNotifications" to KeptNotifications.records(context).size
        )
    }

    @PluginMethod
    fun getNotificationDebugLog(call: PluginCall) = respond(call, TAG) {
        jsObjectOf("entries" to DebugLog.entries(context))
    }

    @PluginMethod
    fun clearNotificationDebugLog(call: PluginCall) = respond(call, TAG) {
        DebugLog.clear(context)
        null
    }

    @PluginMethod
    fun getGeofenceDebugStatus(call: PluginCall) = respond(call, TAG) {
        val status = LocationPermissions.status(context)
        val schedules = LocationReminders.activeSchedules(context)
        jsObjectOf(
            "foregroundGranted" to status.foreground,
            "backgroundGranted" to status.background,
            "activeLocationReminders" to schedules.size,
            "reminders" to JSONArray(schedules.map {
                JSONObject().put("syncId", it.syncId).put("name", it.location?.name).put("trigger", it.location?.trigger)
            })
        )
    }

    @PluginMethod
    fun debugFireGeofence(call: PluginCall) = respond(call, TAG) {
        val id = call.requireString("reminderId")
        val schedule = LocationReminders.activeSchedules(context).firstOrNull { it.syncId == id || it.reminderId.toString() == id }
            ?: throw PluginRejection("No active location reminder with this id.")
        WorkspaceReminders.onLocationTriggered(context, schedule.key)
        null
    }

    companion object {
        private const val TAG = "KeptGeofence"
        private const val KEY_LOCATION_ASKED = "location_asked"
        private const val KEY_NOTIFICATIONS_ASKED = "notifications_asked"
    }
}

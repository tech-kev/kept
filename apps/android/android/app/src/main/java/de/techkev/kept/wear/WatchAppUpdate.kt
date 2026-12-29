package de.techkev.kept.wear

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.Asset
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.PutDataRequest
import com.google.android.gms.wearable.Wearable
import de.techkev.kept.BuildConfig
import de.techkev.kept.notifications.DebugLog
import java.io.File
import java.io.IOException
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Update der Uhr-App über das Handy. Release-Builds enthalten die Uhr-APK desselben
 * Builds als Asset (siehe app/build.gradle), beide haben also dieselbe Version.
 */
object WatchAppUpdate {
    private const val ASSET = "wear/kept-wear.apk"
    private const val TIMEOUT_SECONDS = 30L

    /** 0, wenn dieser Build keine Uhr-App enthält (Debug). */
    fun version(context: Context): Long =
        if (context.assets.list("wear").orEmpty().contains("kept-wear.apk")) BuildConfig.VERSION_CODE.toLong() else 0

    /** Stellt die APK bereit. Die Data Layer überträgt sie auch nach einer Unterbrechung weiter. */
    fun offer(context: Context) = logged(context) {
        if (version(context) == 0L) return@logged
        val file = File(context.cacheDir, "kept-wear.apk")
        context.assets.open(ASSET).use { input -> file.outputStream().use(input::copyTo) }
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
            val request = PutDataMapRequest.create(WearProtocol.PATH_UPDATE).apply {
                dataMap.putLong(WearProtocol.KEY_VERSION, version(context))
                dataMap.putAsset(WearProtocol.KEY_APK, Asset.createFromFd(descriptor))
            }.asPutDataRequest().setUrgent()
            Tasks.await(Wearable.getDataClient(context).putDataItem(request), TIMEOUT_SECONDS, TimeUnit.SECONDS)
        }
        file.delete()
    }

    /** Räumt die APK weg, sobald die Uhr sie nicht mehr braucht. */
    fun withdraw(context: Context, installed: Long?) = logged(context) {
        if (installed == null || installed < version(context)) return@logged
        val uri = Uri.Builder().scheme(PutDataRequest.WEAR_URI_SCHEME).path(WearProtocol.PATH_UPDATE).build()
        Tasks.await(Wearable.getDataClient(context).deleteDataItems(uri), TIMEOUT_SECONDS, TimeUnit.SECONDS)
    }

    private fun logged(context: Context, body: () -> Unit) = try {
        body()
    } catch (error: IOException) {
        DebugLog.add(context, "watch update: ${error.message}")
    } catch (error: ExecutionException) {
        DebugLog.add(context, "watch update: ${error.cause?.message}")
    } catch (error: TimeoutException) {
        DebugLog.add(context, "watch update: timeout")
    }
}

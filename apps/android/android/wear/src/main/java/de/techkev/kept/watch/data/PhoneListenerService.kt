package de.techkev.kept.watch.data

import android.util.Log
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.runBlocking
import java.io.IOException

/** Neuer Stand vom Handy, auch wenn die Uhr-App geschlossen ist. */
class PhoneListenerService : WearableListenerService() {
    override fun onDataChanged(events: DataEventBuffer) = runBlocking {
        try {
            WatchRepository.get(this@PhoneListenerService).receive()
        } catch (error: IOException) {
            // Beim nächsten Öffnen holt die App den Stand nach.
            Log.w("KeptWatch", "receive failed", error)
        }
        Unit
    }
}

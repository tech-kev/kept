package de.techkev.kept.wear

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Gegen die echten Play Services. Die Data Layer gibt es nur auf Geräten mit
 * Wear-Unterstützung, ohne gekoppeltes Handy also auf einem Uhr-Emulator.
 */
@RunWith(AndroidJUnit4::class)
class DataLayerWatchLinkTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val client = Wearable.getDataClient(context)
    private val link = DataLayerWatchLink(context)

    @After
    fun cleanUp() {
        for (path in listOf(WearProtocol.PATH_STATE, WearProtocol.outboxPath("t1"), WearProtocol.outboxPath("t2"))) {
            Tasks.await(client.deleteDataItems(Uri.parse("wear:$path")))
        }
    }

    private fun put(action: WearAction) {
        val request = PutDataMapRequest.create(WearProtocol.outboxPath(action.id))
        request.dataMap.putString(WearProtocol.KEY_JSON, action.toJson().toString())
        Tasks.await(client.putDataItem(request.asPutDataRequest().setUrgent()))
    }

    private fun publishedState(): WearState? {
        val buffer = Tasks.await(client.getDataItems(Uri.parse("wear:${WearProtocol.PATH_STATE}")))
        try {
            return buffer.firstOrNull()?.let {
                WearState.fromJson(JSONObject(DataMapItem.fromDataItem(it).dataMap.getString(WearProtocol.KEY_JSON)!!))
            }
        } finally {
            buffer.release()
        }
    }

    @Test
    fun readsOutboxOfTheWatch() = runBlocking {
        val action = WearAction.CreateNote("t1", 5, "Hallo\nWelt")
        put(action)
        assertEquals(action, WearAction.fromJson(link.outbox().getValue("t1")))
    }

    @Test
    fun publishesStateWithNotes() = runBlocking {
        val state = WearState(PhoneStatus.OK, 99, listOf("t1"), emptyMap())
        link.publish(state, WearProtocol.encodeNotes(emptyList()))
        assertEquals(state, publishedState())
    }

    /** Der Dienst aus dem Manifest reagiert auf die Uhr, ohne dass die App offen ist. */
    @Test
    fun serviceAnswersOutboxItem() {
        assertTrue(publishedState() == null)
        put(WearAction.CreateNote("t2", System.currentTimeMillis(), "Dienst"))
        val deadline = System.currentTimeMillis() + 20_000
        while (publishedState() == null && System.currentTimeMillis() < deadline) Thread.sleep(250)
        assertNotNull(publishedState())
        // In der frischen Test-App ist niemand angemeldet: Die Notiz wartet weiter.
        assertEquals(PhoneStatus.SIGNED_OUT, publishedState()!!.status)
        assertTrue(publishedState()!!.done.isEmpty())
    }
}

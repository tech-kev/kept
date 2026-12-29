package de.techkev.kept.watch

import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.Asset
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import de.techkev.kept.watch.data.DataLayerPhoneLink
import de.techkev.kept.watch.data.WatchRepository
import de.techkev.kept.wear.PhoneStatus
import de.techkev.kept.wear.WearAction
import de.techkev.kept.wear.WearNote
import de.techkev.kept.wear.WearProtocol
import de.techkev.kept.wear.WearState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Gegen die echten Play Services auf einem Uhr-Emulator. Ohne gekoppeltes Handy
 * schreibt der Test dessen Seite selbst; für die Uhr-App sieht das gleich aus.
 */
@RunWith(AndroidJUnit4::class)
class DataLayerPhoneLinkTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val client = Wearable.getDataClient(context)
    private val link = DataLayerPhoneLink(context)

    private val note = WearNote(
        7, "note-7", "Titel ä 🎉", "x".repeat(150_000), listOf(WearNote.Item(1, "Milch", true, 1)),
        pinned = true, locked = false, readOnly = false, color = "#ffd84d", hasImages = false, truncated = false, updatedAt = "u"
    )

    @Before
    fun requireRealDataLayer() =
        assertFalse("files/relay.txt entfernen: Das Test-Relay umgeht die Play Services", File(context.filesDir, "relay.txt").exists())

    @After
    fun cleanUp() {
        for (path in listOf(WearProtocol.PATH_STATE, WearProtocol.PATH_UPDATE, WearProtocol.outboxPath("a"), WearProtocol.outboxPath("b"))) {
            Tasks.await(client.deleteDataItems(Uri.parse("wear:$path")))
        }
    }

    private fun publish(at: Long) {
        val request = PutDataMapRequest.create(WearProtocol.PATH_STATE)
        request.dataMap.putString(WearProtocol.KEY_JSON, WearState(PhoneStatus.OK, at, listOf("a"), mapOf("b" to "nein")).toJson().toString())
        request.dataMap.putAsset(WearProtocol.KEY_NOTES, Asset.createFromBytes(WearProtocol.encodeNotes(listOf(note))))
        Tasks.await(client.putDataItem(request.asPutDataRequest().setUrgent()))
    }

    @Test
    fun readsStateAndNotesAsset() = runBlocking {
        publish(1234)
        val snapshot = link.snapshot(0)!!
        assertEquals(listOf("a"), snapshot.state.done)
        assertEquals(mapOf("b" to "nein"), snapshot.state.rejected)
        assertEquals(listOf(note), snapshot.notes)
        assertNull("Bekannter Stand wird nicht noch einmal gelesen", link.snapshot(1234)!!.notes)
    }

    @Test
    fun outboxItemsStayUntilRemoved() = runBlocking {
        link.send(WearAction.CreateNote("a", 1, "eins"))
        link.send(WearAction.SetChecked("b", 2, 7, "note-7", 1, true))
        assertTrue(link.sentIds().containsAll(setOf("a", "b")))
        link.remove(listOf("a"))
        assertTrue("a" !in link.sentIds() && "b" in link.sentIds())
    }

    @Test
    fun listenerServiceDeliversNewState() = runBlocking {
        val at = System.currentTimeMillis()
        publish(at)
        val view = withTimeout(20_000) { WatchRepository.get(context).view.first { it.data.publishedAtMs == at } }
        assertEquals(listOf(note), view.data.notes)
    }

    /** Eine Datei in der Größe der Uhr-App, bereitgelegt wie vom Handy. */
    @Test
    fun loadsUpdateFromThePhone() {
        val apk = ByteArray(3_500_000) { (it * 31).toByte() }
        val file = File(context.cacheDir, "update.bin").apply { writeBytes(apk) }
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use {
            val request = PutDataMapRequest.create(WearProtocol.PATH_UPDATE)
            request.dataMap.putLong(WearProtocol.KEY_VERSION, 99)
            request.dataMap.putAsset(WearProtocol.KEY_APK, Asset.createFromFd(it))
            Tasks.await(client.putDataItem(request.asPutDataRequest().setUrgent()))
        }
        assertArrayEquals(apk, link.updateApk(99)!!.use { it.readBytes() })
        assertNull(link.updateApk(98))
    }

    /**
     * Die Play Services lesen das Array über seinen Namen. Fehlt es (z. B. durch
     * shrinkResources), findet das Handy die Uhr nicht. Sich selbst listet die
     * Capability-API nicht auf, deshalb hier nur die Ressource.
     */
    @Test
    fun announcesItsCapability() {
        val id = context.resources.getIdentifier("android_wear_capabilities", "array", context.packageName)
            .takeIf { it != 0 } ?: context.resources.getIdentifier("android_wear_capabilities", "array", "de.techkev.kept.watch")
        assertEquals(listOf(WearProtocol.CAPABILITY_WATCH), context.resources.getStringArray(id).toList())
    }
}

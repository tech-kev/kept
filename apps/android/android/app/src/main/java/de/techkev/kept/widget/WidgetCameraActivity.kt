package de.techkev.kept.widget

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import de.techkev.kept.MainActivity
import de.techkev.kept.share.ShareIntake
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Foto-Notiz aus dem Widget: öffnet die Kamera-App, übernimmt das Foto wie eine
 * geteilte Datei und öffnet danach Kept, wo die neue Notiz erscheint.
 */
class WidgetCameraActivity : ComponentActivity() {

    private var photo: File? = null

    private val takePicture = registerForActivityResult(ActivityResultContracts.TakePicture()) { saved ->
        val file = photo
        if (!saved || file == null || !file.isFile || file.length() == 0L) {
            file?.delete()
            finish()
            return@registerForActivityResult
        }
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                val name = "Photo ${SimpleDateFormat("yyyy-MM-dd HH.mm", Locale.getDefault()).format(Date())}.jpg"
                ShareIntake.captureFile(applicationContext, file, name, "image/jpeg")
                ShareIntake.drain(applicationContext)
            }
            startActivity(Intent(this@WidgetCameraActivity, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedInstanceState?.getString(STATE_PHOTO)?.let { photo = File(it) }
        if (savedInstanceState != null) return
        val folder = File(cacheDir, "camera-captures").apply { mkdirs() }
        val file = File(folder, "capture-${System.currentTimeMillis()}.jpg")
        photo = file
        val uri: Uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        try {
            takePicture.launch(uri)
        } catch (error: Exception) {
            finish()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        photo?.let { outState.putString(STATE_PHOTO, it.absolutePath) }
    }

    companion object {
        private const val STATE_PHOTO = "photo"

        fun pendingIntent(context: Context, requestCode: Int): PendingIntent = PendingIntent.getActivity(
            context, 400_000 + requestCode,
            Intent(context, WidgetCameraActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}

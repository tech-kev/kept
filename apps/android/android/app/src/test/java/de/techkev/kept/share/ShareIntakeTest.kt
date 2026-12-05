package de.techkev.kept.share

import org.junit.Assert.assertEquals
import org.junit.Test

class ShareIntakeTest {

    private fun record(content: String? = null, url: String? = null, files: List<ShareIntake.SharedFile> = emptyList(),
                       type: String = "plainText", skipped: List<String> = emptyList()) =
        ShareIntake.Record("id", 0, type, content, url, files, skipped)

    @Test fun textBecomesEscapedBody() {
        val payload = ShareIntake.notePayload(record(content = "Einkauf <Milch>\nBrot"))
        assertEquals("", payload.getString("noteTitle"))
        assertEquals("Einkauf &lt;Milch&gt;<br>Brot", payload.getString("noteBody"))
    }

    @Test fun linkWithPageTitle() {
        val payload = ShareIntake.notePayload(record(content = "Kept", url = "https://example.com", type = "url"))
        assertEquals("Kept<br><br>https://example.com", payload.getString("noteBody"))
    }

    @Test fun imageWithoutTextUsesFilenameAsTitle() {
        val file = ShareIntake.SharedFile("item_0", "Urlaub.jpg", "/tmp/x", "image/jpeg", 10)
        val payload = ShareIntake.notePayload(record(files = listOf(file), type = "image"))
        assertEquals("Urlaub.jpg", payload.getString("noteTitle"))
        assertEquals("", payload.getString("noteBody"))
    }

    @Test fun tooLargeFilesAreMentioned() {
        val payload = ShareIntake.notePayload(record(content = "Video", skipped = listOf("film.mp4")))
        assertEquals("Video<br><br>Too large to add: film.mp4", payload.getString("noteBody"))
    }
}

package de.techkev.kept.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ListWidgetConfigTest {

    private fun note(id: Long, updated: Long, pinned: Boolean = false, labels: List<String> = emptyList(),
                     binder: String? = null, archived: Boolean = false, trashed: Boolean = false) = WidgetNote(
        id, "note-$id", "Notiz $id", "", false, emptyList(), pinned, archived, trashed, false,
        labels, binder, null, null, updated, null
    )

    private val notes = listOf(
        note(1, 100, pinned = true, labels = listOf("Arbeit")),
        note(2, 300, labels = listOf("arbeit", "Privat")),
        note(3, 200, binder = "Rezepte"),
        note(4, 400, archived = true),
        note(5, 500, trashed = true)
    )

    private fun ids(config: ListWidgetConfig) = config.select(notes).map { it.id }

    @Test fun recentSkipsArchiveAndTrash() = assertEquals(listOf(2L, 3L, 1L), ids(ListWidgetConfig()))

    @Test fun pinnedOnly() = assertEquals(listOf(1L), ids(ListWidgetConfig(ListWidgetConfig.Mode.PINNED)))

    @Test fun pinnedFirst() = assertEquals(listOf(1L, 2L, 3L), ids(ListWidgetConfig(pinnedFirst = true)))

    @Test fun labelsIgnoreCase() =
        assertEquals(listOf(2L, 1L), ids(ListWidgetConfig(ListWidgetConfig.Mode.LABEL, setOf("ARBEIT"))))

    @Test fun binder() = assertEquals(listOf(3L), ids(ListWidgetConfig(ListWidgetConfig.Mode.BINDER, setOf("rezepte"))))

    @Test fun filterModeWithoutSelectionIsEmpty() =
        assertEquals(emptyList<Long>(), ids(ListWidgetConfig(ListWidgetConfig.Mode.LABEL)))

    // SOF-140: Abhaken abschaltbar, „+“ in der Kopfzeile statt Seitenleiste.

    @Test fun tickingIsOnByDefault() =
        assertEquals(ListWidgetConfig.ItemTap.TOGGLE, ListWidgetConfig().itemTap(canToggle = true))

    @Test fun tickingOffOpensNote() =
        assertEquals(ListWidgetConfig.ItemTap.OPEN, ListWidgetConfig(checkItems = false).itemTap(canToggle = true))

    @Test fun unsyncedNoteAlwaysOpens() =
        assertEquals(ListWidgetConfig.ItemTap.OPEN, ListWidgetConfig().itemTap(canToggle = false))

    @Test fun headerPlusOnlyWithoutSidebar() {
        assertFalse(ListWidgetConfig().showHeaderCreate)
        assertTrue(ListWidgetConfig(showCreateButtons = false).showHeaderCreate)
    }
}

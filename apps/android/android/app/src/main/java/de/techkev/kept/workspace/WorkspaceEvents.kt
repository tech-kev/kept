package de.techkev.kept.workspace

import android.content.Context
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Benachrichtigt native Teile über Änderungen am Arbeitsbereich, ohne dass der
 * Workspace die Widgets oder die Erinnerungsplanung direkt kennen muss.
 */
object WorkspaceEvents {

    interface Listener {
        /** Ein anderer Arbeitsbereich (oder eine neue Generation) wurde aktiv. */
        fun onWorkspaceSwitched(context: Context, previous: WorkspaceStore.Active?, current: WorkspaceStore.Active) {}

        /** Eine vollständige Momentaufnahme liegt vor. */
        fun onSnapshotPublished(context: Context, active: WorkspaceStore.Active) {}

        /** Neue Aktionen warten auf das Frontend. */
        fun onActionsQueued(context: Context) {}
    }

    private val listeners = CopyOnWriteArrayList<Listener>()

    fun register(listener: Listener) {
        if (listeners.none { it === listener }) listeners += listener
    }

    fun unregister(listener: Listener) {
        listeners.removeAll { it === listener }
    }

    fun workspaceSwitched(context: Context, previous: WorkspaceStore.Active?, current: WorkspaceStore.Active) =
        listeners.forEach { it.onWorkspaceSwitched(context.applicationContext, previous, current) }

    fun snapshotPublished(context: Context, active: WorkspaceStore.Active) =
        listeners.forEach { it.onSnapshotPublished(context.applicationContext, active) }

    fun actionsQueued(context: Context) =
        listeners.forEach { it.onActionsQueued(context.applicationContext) }
}

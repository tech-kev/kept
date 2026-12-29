package de.techkev.kept.wear

import android.content.Context

object WatchLinks {
    /** Debug-Builds können hier eine Testverbindung einsetzen (siehe src/debug). */
    @Volatile
    var override: ((Context) -> WatchLink)? = null

    fun create(context: Context): WatchLink = override?.invoke(context) ?: DataLayerWatchLink(context)
}

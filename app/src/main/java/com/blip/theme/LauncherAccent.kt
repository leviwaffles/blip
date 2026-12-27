package com.blip.theme

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * The accent Themed Launcher (com.themedlauncher) publishes through its read-only provider, the
 * same mechanism Selah uses. The launcher notifies this address whenever its accent changes.
 */
object LauncherAccent {
    private val uri: Uri = Uri.parse("content://com.themedlauncher.accent")
    private val state = MutableStateFlow<Int?>(null)
    private var observing = false

    /** Last accent read as ARGB, or null when the launcher is missing or doesn't answer. */
    val current: StateFlow<Int?> = state

    fun refresh(context: Context) {
        state.value = read(context)
    }

    fun refreshAsync(context: Context, scope: CoroutineScope) {
        val app = context.applicationContext
        scope.launch(Dispatchers.IO) { refresh(app) }
    }

    fun observe(context: Context, scope: CoroutineScope) {
        if (observing) return
        val app = context.applicationContext
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) = refreshAsync(app, scope)
        }
        try {
            app.contentResolver.registerContentObserver(uri, true, observer)
            observing = true
        } catch (_: Exception) {
            // Not observable. The re-read on every resume still applies.
        }
    }

    private fun read(context: Context): Int? = try {
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val column = cursor.getColumnIndex("accent")
            if (column >= 0 && cursor.moveToFirst()) cursor.getInt(column) else null
        }
    } catch (_: Exception) {
        null
    }
}

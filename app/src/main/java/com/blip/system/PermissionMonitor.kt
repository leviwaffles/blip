package com.blip.system

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** The permissions currently granted. Refreshed on resume, since Settings can change them. */
class PermissionMonitor(context: Context) {
    private val app = context.applicationContext
    private val state = MutableStateFlow(BlipPermission.granted(app))

    val granted: StateFlow<Set<BlipPermission>> = state

    fun refresh() {
        state.value = BlipPermission.granted(app)
    }
}

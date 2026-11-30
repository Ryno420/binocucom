package com.parzival.binocucom.data.prefs

import android.content.Context

/** Remembers the project last picked, so the next drop starts there. Not secret. */
class LastProjectStore(context: Context) {
    private val prefs = context.getSharedPreferences("ui", Context.MODE_PRIVATE)

    var projectId: String?
        get() = prefs.getString(KEY, null)
        set(value) = prefs.edit().putString(KEY, value).apply()

    private companion object {
        const val KEY = "last_project"
    }
}

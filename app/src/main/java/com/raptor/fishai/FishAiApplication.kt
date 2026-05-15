package com.raptor.fishai

import android.app.Application
import android.content.Context
import androidx.appcompat.app.AppCompatDelegate

class FishAiApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        val prefs = getSharedPreferences(AppPrefs.PREFS_FILE, Context.MODE_PRIVATE)
        AppCompatDelegate.setDefaultNightMode(
            prefs.getInt(AppPrefs.KEY_THEME_MODE, AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
        )
    }
}

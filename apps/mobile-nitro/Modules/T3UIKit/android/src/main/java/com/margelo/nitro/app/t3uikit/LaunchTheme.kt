package com.margelo.nitro.app.t3uikit

import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import androidx.appcompat.app.AppCompatDelegate
import org.json.JSONObject

/** The last theme the app sent for light and for dark, so the next launch starts in it. */
internal object LaunchTheme {
  private const val PREFERENCES = "t3-launch-theme"

  fun save(context: Context, style: String) {
    val json = runCatching { JSONObject(style) }.getOrNull() ?: return
    // Whether a computer is connected belongs to the running app, not to the theme.
    json.remove("hasConnections")
    preferences(context).edit().putString(key(json.optBoolean("dark")), json.toString()).apply()
    saveNightMode(context)
  }

  fun load(context: Context): String? {
    val night = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
    return preferences(context).getString(key(night == Configuration.UI_MODE_NIGHT_YES), null)
  }

  /** Android draws the launch screen itself, so it has to know when the app is set to light or dark. */
  private fun saveNightMode(context: Context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
    val mode = when (AppCompatDelegate.getDefaultNightMode()) {
      AppCompatDelegate.MODE_NIGHT_YES -> UiModeManager.MODE_NIGHT_YES
      AppCompatDelegate.MODE_NIGHT_NO -> UiModeManager.MODE_NIGHT_NO
      else -> UiModeManager.MODE_NIGHT_AUTO
    }
    context.getSystemService(UiModeManager::class.java)?.setApplicationNightMode(mode)
  }

  private fun key(dark: Boolean) = if (dark) "dark" else "light"

  private fun preferences(context: Context) =
    context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
}

package com.margelo.nitro.app.t3uikit

import android.app.Activity
import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import androidx.appcompat.app.AppCompatDelegate
import org.json.JSONObject

/** The last theme the app sent for light and for dark, so the next launch starts in it. */
internal object LaunchTheme {
  private const val PREFERENCES = "t3-launch-theme"

  fun save(activity: Activity, style: String) {
    val json = runCatching { JSONObject(style) }.getOrNull() ?: return
    // Whether a computer is connected belongs to the running app, not to the theme.
    json.remove("hasConnections")
    preferences(activity).edit().putString(key(json.optBoolean("dark")), json.toString()).apply()
    saveNightMode(activity)
  }

  fun load(context: Context): String? {
    val night = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
    return preferences(context).getString(key(night == Configuration.UI_MODE_NIGHT_YES), null)
  }

  /**
   * Starts the next launch in the app's own light or dark setting. Android draws the launch screen
   * before the app runs and follows the phone there, so that one needs its theme set separately.
   */
  private fun saveNightMode(activity: Activity) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
    val (mode, launchTheme) = when (AppCompatDelegate.getDefaultNightMode()) {
      AppCompatDelegate.MODE_NIGHT_YES -> UiModeManager.MODE_NIGHT_YES to "NitroUILaunchDark"
      AppCompatDelegate.MODE_NIGHT_NO -> UiModeManager.MODE_NIGHT_NO to "NitroUILaunchLight"
      else -> UiModeManager.MODE_NIGHT_AUTO to null
    }
    activity.getSystemService(UiModeManager::class.java)?.setApplicationNightMode(mode)
    val id = launchTheme?.let { activity.resources.getIdentifier(it, "style", activity.packageName) } ?: 0
    activity.splashScreen.setSplashScreenTheme(id)
  }

  private fun key(dark: Boolean) = if (dark) "dark" else "light"

  private fun preferences(context: Context) =
    context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
}

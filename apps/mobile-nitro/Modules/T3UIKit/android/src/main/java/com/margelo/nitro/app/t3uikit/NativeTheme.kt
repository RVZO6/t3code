package com.margelo.nitro.app.t3uikit

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.os.Bundle
import com.google.android.material.color.ColorResourcesOverride
import org.json.JSONObject

/**
 * Gives the Activity's Material theme the chosen theme's colors, so stock widgets that read theme
 * attributes (pickers, snackbars, sheet handles) follow it without being recolored one by one.
 * Android 11 and later; before that they keep NitroUITheme's default palette.
 *
 * Android 14's text selection bar reads two system colors, which this Activity sees replaced too.
 * Read the wallpaper's palette from the application context, which keeps the real ones.
 */
internal object NativeTheme {
  private val SYSTEM_COLORS = mapOf(
    "system_surface_container_highest" to "color_surface_container_high",
    "system_on_surface" to "color_on_surface",
  )
  private var colors: Map<String, Int> = emptyMap()
  private var applied: Pair<Activity, Map<String, Int>>? = null
  private var observing = false

  fun update(activity: Activity?, roles: JSONObject) {
    val next = HashMap<String, Int>()
    for (role in roles.keys()) {
      next[role] = HybridComposerEditorView.parseColor(roles.optString(role)) ?: continue
    }
    colors = next
    if (activity == null) return
    observe(activity.application)
    apply(activity)
  }

  // Material marks the override as library-only, but it is DynamicColors' own content-based path: it
  // replaces the material_personalized_* colors and applies the overlay that points the theme at them.
  @SuppressLint("RestrictedApi")
  private fun apply(activity: Activity) {
    if (colors.isEmpty() || applied == activity to colors) return
    val override = ColorResourcesOverride.getInstance() ?: return
    val values = HashMap<Int, Int>()
    for ((role, color) in colors) {
      val id = activity.resources.getIdentifier("material_personalized_$role", "color", activity.packageName)
      if (id != 0) values[id] = color
    }
    for ((name, role) in SYSTEM_COLORS) {
      for (mode in arrayOf("light", "dark")) {
        val id = activity.resources.getIdentifier("${name}_$mode", "color", "android")
        if (id != 0) values[id] = colors[role] ?: continue
      }
    }
    if (values.isNotEmpty() && override.applyIfPossible(activity, values)) applied = activity to colors
  }

  /** A recreated Activity starts from the XML palette, and the app does not send its theme again. */
  private fun observe(application: Application) {
    if (observing) return
    observing = true
    application.registerActivityLifecycleCallbacks(
      object : Application.ActivityLifecycleCallbacks {
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = apply(activity)

        override fun onActivityDestroyed(activity: Activity) {
          if (applied?.first === activity) applied = null
        }

        override fun onActivityStarted(activity: Activity) = Unit

        override fun onActivityResumed(activity: Activity) = Unit

        override fun onActivityPaused(activity: Activity) = Unit

        override fun onActivityStopped(activity: Activity) = Unit

        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
      },
    )
  }
}

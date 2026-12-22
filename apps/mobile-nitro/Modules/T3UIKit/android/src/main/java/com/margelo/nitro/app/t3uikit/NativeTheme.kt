package com.margelo.nitro.app.t3uikit

import android.annotation.SuppressLint
import android.app.Activity
import com.google.android.material.color.ColorResourcesOverride
import java.lang.ref.WeakReference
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
  private var applied: Pair<WeakReference<Activity>, Map<String, Int>>? = null

  fun update(activity: Activity?, roles: JSONObject) {
    val next = HashMap<String, Int>()
    for (role in roles.keys()) {
      next[role] = HybridComposerEditorView.parseColor(roles.optString(role)) ?: continue
    }
    colors = next
    if (activity == null) return
    apply(activity)
  }

  // Material marks the override as library-only, but it is DynamicColors' own content-based path: it
  // replaces the material_personalized_* colors and applies the overlay that points the theme at them.
  @SuppressLint("RestrictedApi")
  private fun apply(activity: Activity) {
    if (colors.isEmpty() || (applied?.first?.get() === activity && applied?.second == colors)) return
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
    if (values.isNotEmpty() && override.applyIfPossible(activity, values)) applied = WeakReference(activity) to colors
  }
}

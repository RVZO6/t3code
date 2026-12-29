package com.margelo.nitro.app.t3platform

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import org.json.JSONArray
import org.json.JSONObject

/**
 * Personal, temporary workaround: T3's relay cannot push to this app's own id, so this replaces the
 * official app's alerts with copies that open here. The service is disabled in the manifest and only
 * the switch in Settings enables it. Delete it once this app can receive its own notifications.
 */
class OfficialNotificationRelay : NotificationListenerService() {
  // Alerts that arrived while Android had this service stopped already made their sound.
  override fun onListenerConnected() {
    runCatching { activeNotifications }.getOrNull()?.forEach { relay(it, silent = true) }
  }

  override fun onNotificationPosted(sbn: StatusBarNotification) = relay(sbn, silent = false)

  private fun relay(sbn: StatusBarNotification, silent: Boolean) {
    if (sbn.packageName !in OFFICIAL_PACKAGES) return
    // The official alert stays unless a copy of it is showing.
    runCatching { if (replace(sbn, silent)) cancelNotification(sbn.key) }
      .onFailure { Log.w(LOG_TAG, "Left the official alert in place", it) }
  }

  private fun replace(sbn: StatusBarNotification, silent: Boolean): Boolean {
    val tag = sbn.tag ?: return false
    val body = when {
      tag.startsWith(THREAD_TAG) -> threadBody(tag.removePrefix(THREAD_TAG)) ?: return false
      // One alert about several threads names none of them, so it only opens the app.
      tag == ALERT_TAG -> null
      else -> return false
    }
    if (HybridT3Platform.isDeepLinkForegroundSuppressed(body?.getString("deepLink"))) return true

    val extras = sbn.notification.extras
    val title = extras.getCharSequence(NotificationCompat.EXTRA_TITLE) ?: return false
    val text = extras.getCharSequence(NotificationCompat.EXTRA_BIG_TEXT)
      ?: extras.getCharSequence(NotificationCompat.EXTRA_TEXT)
    val manager = getSystemService(NotificationManager::class.java)
    manager.createNotificationChannel(
      NotificationChannel(
        CHANNEL,
        "Alerts from the official app (temporary)",
        NotificationManager.IMPORTANCE_HIGH,
      ),
    )
    val shows = manager.areNotificationsEnabled() &&
      manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
    if (!shows) return false

    val launch = packageManager.getLaunchIntentForPackage(packageName) ?: return false
    launch.flags = Intent.FLAG_ACTIVITY_NEW_TASK or
      Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
    if (body != null) launch.putExtra(HybridT3Platform.EXTRA_NOTIFICATION_BODY, body.toString())
    // Intents that differ only in extras share one PendingIntent, and request codes can collide.
    launch.identifierCompat(tag)
    val open = PendingIntent.getActivity(
      this,
      tag.hashCode(),
      launch,
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
    val mark = resources.getIdentifier("agent_activity_mark", "drawable", packageName)
    val copy = NotificationCompat.Builder(this, CHANNEL)
      .setSmallIcon(if (mark != 0) mark else applicationInfo.icon)
      .setContentTitle(title)
      .setContentText(text)
      .setStyle(NotificationCompat.BigTextStyle().bigText(text))
      .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
      .setGroup(tag)
      .setSilent(silent)
      .setAutoCancel(true)
      .setContentIntent(open)
      .build()
    manager.notify("$COPY_TAG$tag", sbn.id, copy)
    return true
  }

  private fun Intent.identifierCompat(value: String) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) identifier = value
  }

  /** The relay's `alert_group`: a JSON array of the environment and thread ids. */
  private fun threadBody(group: String): JSONObject? {
    val ids = runCatching { JSONArray(group) }.getOrNull()?.takeIf { it.length() == 2 } ?: return null
    val environmentId = (ids.opt(0) as? String)?.takeIf { it.isNotEmpty() } ?: return null
    val threadId = (ids.opt(1) as? String)?.takeIf { it.isNotEmpty() } ?: return null
    return JSONObject()
      .put("environmentId", environmentId)
      .put("threadId", threadId)
      .put("deepLink", "/threads/${Uri.encode(environmentId)}/${Uri.encode(threadId)}")
  }

  companion object {
    private const val LOG_TAG = "OfficialNotifRelay"
    private val OFFICIAL_PACKAGES = setOf("com.t3tools.t3code", "com.t3tools.nitrotrial")
    private const val ALERT_TAG = "t3-agent-alert"
    private const val THREAD_TAG = "$ALERT_TAG-thread:"
    private const val COPY_TAG = "official-relay:"
    private const val CHANNEL = "official-app-alerts"

    private fun component(context: Context) =
      ComponentName(context, OfficialNotificationRelay::class.java)

    /** `off`, `needsAccess` (on, but Android has not granted notification access) or `on`. */
    fun state(context: Context): String = when {
      context.packageManager.getComponentEnabledSetting(component(context)) !=
        PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> "off"
      context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context) -> "on"
      else -> "needsAccess"
    }

    fun setEnabled(context: Context, enabled: Boolean) {
      context.packageManager.setComponentEnabledSetting(
        component(context),
        if (enabled) {
          PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        } else {
          PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        },
        PackageManager.DONT_KILL_APP,
      )
    }

    fun openAccessSettings(context: Context): Boolean {
      val list = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
      val detail = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(
          Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
          component(context).flattenToString(),
        )
      } else {
        null
      }
      return listOfNotNull(detail, list).any {
        runCatching { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
      }
    }
  }
}

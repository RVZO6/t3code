package com.margelo.nitro.app.t3platform

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.margelo.nitro.renderer.AndroidHost
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.zip.InflaterInputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * Personal build only: updates this app from its own GitHub release. A patch turns the installed APK
 * into the new one, so most of it is never downloaded. Android itself checks that the result has the
 * same signature. The patches are made by make-update.py, next to the build scripts.
 */
internal object NitroPlusUpdater {
  private const val ACTION = "com.margelo.nitro.app.t3platform.NITRO_PLUS_UPDATE"
  private const val MAGIC = 0x4e504431 // "NPD1"
  private const val ATTEMPTS = 5
  private const val CHUNK = 1 shl 16

  /** Returns `installed`, `cancelled`, or `otherBase` when the patch is not for this exact APK. */
  suspend fun install(context: Context, plan: JSONObject, onProgress: (Double) -> Unit): String {
    val installed = File(context.applicationInfo.sourceDir)
    val base = plan.optString("fromSha256")
    if (base.isNotEmpty() && sha256(installed) != base) return "otherBase"

    val directory = File(context.cacheDir, "nitro-plus-update").apply { mkdirs() }
    val download = File(directory, plan.getString("sha256"))
    directory.listFiles()?.forEach { if (it != download) it.delete() }
    fetch(plan.getString("url"), download, plan.getLong("size"), onProgress)
    if (sha256(download) != plan.getString("sha256")) {
      download.delete()
      throw IOException("The download was damaged.")
    }

    onProgress(1.0)
    return commit(context, plan) { output ->
      if (base.isEmpty()) download.inputStream().use { it.copyTo(output, CHUNK) }
      else applyPatch(installed, download, output)
    }
  }

  /** Picks up where an earlier download stopped, also after the app was closed. */
  private fun fetch(url: String, file: File, size: Long, onProgress: (Double) -> Unit) {
    var failures = 0
    while (file.length() < size) {
      val start = file.length()
      try {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
          connection.connectTimeout = 20_000
          connection.readTimeout = 30_000
          connection.setRequestProperty("Accept-Encoding", "identity")
          if (start > 0) connection.setRequestProperty("Range", "bytes=$start-")
          val status = connection.responseCode
          if (status != 200 && status != 206) throw IOException("The server answered $status.")
          var done = if (status == 206) start else 0L
          FileOutputStream(file, status == 206).use { output ->
            val buffer = ByteArray(CHUNK)
            while (true) {
              val read = connection.inputStream.read(buffer)
              if (read < 0) break
              output.write(buffer, 0, read)
              done += read
              if (done > size) throw IOException("The download is larger than expected.")
              onProgress(done.toDouble() / size)
            }
          }
        } finally {
          connection.disconnect()
        }
        if (file.length() < size) throw IOException("The connection was lost.")
      } catch (error: IOException) {
        if (file.length() > size) file.delete()
        failures = if (file.length() > start) 1 else failures + 1
        if (failures >= ATTEMPTS) throw error
        Thread.sleep(1_000L * failures)
      }
    }
  }

  /**
   * bsdiff's algorithm with zlib streams, all big-endian: magic, the three streams' lengths, then
   * control triples (add, insert, seek), the bytes to add to the old file, and the new bytes.
   */
  private fun applyPatch(old: File, patch: File, output: OutputStream) {
    FileInputStream(old).channel.use { channel ->
      val source = channel.map(FileChannel.MapMode.READ_ONLY, 0, channel.size())
      val header = DataInputStream(FileInputStream(patch))
      val lengths = header.use {
        if (it.readInt() != MAGIC) throw IOException("The patch has an unknown format.")
        LongArray(3) { _ -> it.readLong() }
      }
      val first = 4L + 3 * 8
      val control = DataInputStream(section(patch, first))
      val difference = section(patch, first + lengths[0])
      val extra = section(patch, first + lengths[0] + lengths[1])
      control.use { difference.use { extra.use { copy(source, control, difference, extra, output) } } }
    }
  }

  private fun section(file: File, offset: Long): InputStream {
    val input = FileInputStream(file)
    input.channel.position(offset)
    return BufferedInputStream(InflaterInputStream(input), CHUNK)
  }

  private fun copy(
    source: ByteBuffer,
    control: DataInputStream,
    difference: InputStream,
    extra: InputStream,
    output: OutputStream,
  ) {
    val added = DataInputStream(difference)
    val inserted = DataInputStream(extra)
    val buffer = ByteArray(CHUNK)
    val previous = ByteArray(CHUNK)
    var position = 0L
    repeat(control.readInt()) {
      var add = control.readLong()
      var insert = control.readLong()
      val seek = control.readLong()
      while (add > 0) {
        val count = minOf(add, CHUNK.toLong()).toInt()
        added.readFully(buffer, 0, count)
        source.position(position.toInt())
        source.get(previous, 0, count)
        for (index in 0 until count) buffer[index] = (buffer[index] + previous[index]).toByte()
        output.write(buffer, 0, count)
        position += count
        add -= count
      }
      while (insert > 0) {
        val count = minOf(insert, CHUNK.toLong()).toInt()
        inserted.readFully(buffer, 0, count)
        output.write(buffer, 0, count)
        insert -= count
      }
      position += seek
    }
  }

  private suspend fun commit(
    context: Context,
    plan: JSONObject,
    write: (OutputStream) -> Unit,
  ): String {
    val installer = context.packageManager.packageInstaller
    installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } }
    val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
    params.setAppPackageName(context.packageName)
    params.setSize(plan.getLong("apkSize"))
    // Android lets an app update itself without asking again.
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
    }
    val id = installer.createSession(params)
    try {
      installer.openSession(id).use { session ->
        val digest = MessageDigest.getInstance("SHA-256")
        session.openWrite("base.apk", 0, plan.getLong("apkSize")).use { output ->
          val hashed = DigestOutputStream(output, digest)
          write(hashed)
          hashed.flush()
          session.fsync(output)
        }
        if (digest.digest().hex() != plan.getString("apkSha256")) {
          throw IOException("The rebuilt app does not match the release.")
        }
        return awaitResult(context, id, session)
      }
    } catch (error: Throwable) {
      runCatching { installer.abandonSession(id) }
      throw error
    }
  }

  private suspend fun awaitResult(
    context: Context,
    id: Int,
    session: PackageInstaller.Session,
  ): String {
    val result = CompletableDeferred<String>()
    val receiver = object : BroadcastReceiver() {
      override fun onReceive(receiverContext: Context, intent: Intent) {
        if (intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1) != id) return
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
          PackageInstaller.STATUS_PENDING_USER_ACTION -> {
            val question = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
            runCatching { AndroidHost.activity.startActivity(question!!) }
              .onFailure { result.completeExceptionally(it) }
          }
          PackageInstaller.STATUS_SUCCESS -> result.complete("installed")
          PackageInstaller.STATUS_FAILURE_ABORTED -> result.complete("cancelled")
          else ->
            result.completeExceptionally(
              IOException(intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "Android refused it."),
            )
        }
      }
    }
    ContextCompat.registerReceiver(
      context,
      receiver,
      IntentFilter(ACTION),
      ContextCompat.RECEIVER_NOT_EXPORTED,
    )
    try {
      // Android fills in the result, so the intent has to be mutable.
      val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
      val callback = PendingIntent.getBroadcast(
        context,
        id,
        Intent(ACTION).setPackage(context.packageName),
        PendingIntent.FLAG_UPDATE_CURRENT or mutable,
      )
      session.commit(callback.intentSender)
      // An unanswered question would otherwise keep the update busy until the app restarts.
      return withTimeoutOrNull(600_000L) { result.await() } ?: "cancelled"
    } finally {
      context.unregisterReceiver(receiver)
    }
  }

  private fun sha256(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
      val buffer = ByteArray(CHUNK)
      while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        digest.update(buffer, 0, read)
      }
    }
    return digest.digest().hex()
  }

  private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
}

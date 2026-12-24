package com.margelo.nitro.app.t3voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.LocaleList
import android.os.Looper
import android.util.Log
import android.view.WindowManager
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.margelo.nitro.core.ArrayBuffer
import com.margelo.nitro.core.Promise
import com.margelo.nitro.renderer.AndroidHost
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlin.math.log10
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine

class HybridT3Voice : HybridT3VoiceSpec() {
  private val mainHandler = Handler(Looper.getMainLooper())
  private val speechScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val speechModes = ConcurrentHashMap<String, Int>()
  private val recording = AtomicBoolean(false)
  private val bytesWritten = AtomicLong(0L)
  @Volatile private var latestMeteringDb: Double = -160.0
  @Volatile private var preparedFile: File? = null
  @Volatile private var preferredInputUid: String = ""
  @Volatile private var allowBluetooth: Boolean = true
  @Volatile private var audioRecord: AudioRecord? = null
  @Volatile private var captureThread: Thread? = null
  @Volatile private var askedPermission = false
  @Volatile private var speechJob: Job? = null
  /** Where the next recording also sends its audio, for a transcript as the user speaks. */
  @Volatile private var liveAudio: Channel<ByteArray>? = null

  private fun currentActivity() = runCatching { AndroidHost.activity }.getOrNull()

  override fun microphonePermission(): String {
    val activity = currentActivity() ?: return "undetermined"
    val granted = ContextCompat.checkSelfPermission(
      activity,
      Manifest.permission.RECORD_AUDIO,
    ) == PackageManager.PERMISSION_GRANTED
    if (granted) return "granted"
    if (askedPermission && !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.RECORD_AUDIO)) {
      return "denied"
    }
    return "undetermined"
  }

  override fun requestMicrophonePermission(): Promise<Boolean> = Promise.async {
    suspendCancellableCoroutine { cont ->
      mainHandler.post {
        val activity = currentActivity()
        if (activity == null) {
          if (cont.isActive) cont.resume(false)
          return@post
        }
        val alreadyGranted = ContextCompat.checkSelfPermission(
          activity,
          Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        if (alreadyGranted) {
          if (cont.isActive) cont.resume(true)
          return@post
        }
        askedPermission = true
        val key = "t3-voice-mic-${permissionSeq.incrementAndGet()}"
        var launcher: ActivityResultLauncher<String>? = null
        launcher = activity.activityResultRegistry.register(
          key,
          ActivityResultContracts.RequestPermission(),
        ) { granted ->
          launcher?.unregister()
          if (cont.isActive) cont.resume(granted)
        }
        cont.invokeOnCancellation { mainHandler.post { launcher?.unregister() } }
        launcher.launch(Manifest.permission.RECORD_AUDIO)
      }
    }
  }

  override fun configureRecordingSession(allowBluetooth: Boolean): Promise<Unit> {
    this.allowBluetooth = allowBluetooth
    return Promise.resolved(Unit)
  }

  override fun availableInputs(): Array<VoiceAudioInput> {
    val activity = currentActivity() ?: return emptyArray()
    val manager = activity.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
      ?: return emptyArray()
    val devices = manager.getDevices(AudioManager.GET_DEVICES_INPUTS)
    val result = ArrayList<VoiceAudioInput>(devices.size)
    for (device in devices) {
      val type = portTypeFor(device.type) ?: continue
      val name = device.productName?.toString()?.trim().takeUnless { it.isNullOrEmpty() }
        ?: defaultNameFor(type)
      result.add(VoiceAudioInput(uid = device.id.toString(), name = name, type = type))
    }
    return result.toTypedArray()
  }

  override fun setPreferredInput(uid: String): Promise<Unit> {
    preferredInputUid = uid
    val activity = currentActivity() ?: return Promise.resolved(Unit)
    val manager = activity.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
      ?: return Promise.resolved(Unit)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      if (uid.isEmpty()) {
        runCatching { manager.clearCommunicationDevice() }
      } else {
        val targetId = uid.toIntOrNull()
        val commDevice = manager.availableCommunicationDevices.firstOrNull { it.id == targetId }
        if (commDevice != null && allowBluetooth) {
          runCatching { manager.setCommunicationDevice(commDevice) }
        }
      }
    }
    return Promise.resolved(Unit)
  }

  override fun setKeepAwake(enabled: Boolean) {
    mainHandler.post {
      val window = currentActivity()?.window ?: return@post
      if (enabled) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
      else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
  }

  override fun prepareRecording(): Promise<String> = Promise.async {
    val activity = currentActivity() ?: throw IllegalStateException("No active Android activity")
    val file = File(activity.cacheDir, "dictation-${UUID.randomUUID()}.pcm")
    preparedFile = file
    bytesWritten.set(0L)
    latestMeteringDb = -160.0
    file.absolutePath
  }

  @SuppressLint("MissingPermission")
  override fun startRecording() {
    val activity = currentActivity() ?: throw IllegalStateException("No active Android activity")
    val file = preparedFile ?: throw IllegalStateException("No recording is prepared")
    val minBuffer = AudioRecord.getMinBufferSize(
      SAMPLE_RATE,
      AudioFormat.CHANNEL_IN_MONO,
      AudioFormat.ENCODING_PCM_16BIT,
    )
    val bufferSize = maxOf(minBuffer, SAMPLE_RATE * 2 / 4)
    val recorder = AudioRecord(
      MediaRecorder.AudioSource.VOICE_RECOGNITION,
      SAMPLE_RATE,
      AudioFormat.CHANNEL_IN_MONO,
      AudioFormat.ENCODING_PCM_16BIT,
      bufferSize,
    )
    if (recorder.state != AudioRecord.STATE_INITIALIZED) {
      recorder.release()
      throw IllegalStateException("Could not initialize the microphone")
    }
    val preferredId = preferredInputUid.toIntOrNull()
    if (preferredId != null) {
      val manager = activity.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
      val device = manager?.getDevices(AudioManager.GET_DEVICES_INPUTS)
        ?.firstOrNull { it.id == preferredId }
      if (device != null) {
        recorder.preferredDevice = device
      }
    }
    audioRecord = recorder
    recording.set(true)
    bytesWritten.set(0L)
    latestMeteringDb = -160.0
    recorder.startRecording()
    val live = liveAudio
    liveAudio = null

    val thread = Thread({
      val buffer = ByteArray(PCM_CHUNK_BYTES)
      var failure: Throwable? = null
      try {
        FileOutputStream(file).use { output ->
          while (recording.get()) {
            val read = recorder.read(buffer, 0, buffer.size)
            if (read <= 0) {
              if (read < 0) {
                if (recording.get()) {
                  failure = SpeechFailure("incomplete-audio", "The microphone stopped (code $read)")
                }
                break
              }
              continue
            }
            output.write(buffer, 0, read)
            bytesWritten.addAndGet(read.toLong())
            latestMeteringDb = computeDecibels(buffer, read)
            if (live?.trySend(buffer.copyOf(read))?.isFailure == true) {
              live.close(SpeechFailure("audio-overflow", "Speech recognition fell behind capture"))
            }
          }
        }
      } catch (error: Throwable) {
        failure = error
        recording.set(false)
      } finally {
        live?.close(failure)
        runCatching { recorder.stop() }
        runCatching { recorder.release() }
        if (audioRecord === recorder) audioRecord = null
      }
    }, "t3-voice-capture")
    captureThread = thread
    thread.start()
  }

  override fun stopRecording(): Promise<Unit> = Promise.async {
    recording.set(false)
    runCatching { audioRecord?.stop() }
    val thread = captureThread
    captureThread = null
    if (thread != null && thread !== Thread.currentThread()) {
      runCatching { thread.join(2_000) }
    }
  }

  override fun sampleRecording(): VoiceRecordingSample? {
    if (!recording.get()) return null
    val durationMillis = (bytesWritten.get().toDouble() / BYTES_PER_SECOND) * 1_000.0
    return VoiceRecordingSample(durationMillis = durationMillis, metering = latestMeteringDb)
  }

  override fun releaseRecording(): Promise<Unit> = Promise.async {
    recording.set(false)
    val activity = currentActivity()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && activity != null) {
      val manager = activity.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
      runCatching { manager?.clearCommunicationDevice() }
    }
  }

  override fun deleteRecording(path: String) {
    runCatching { File(path).delete() }
  }

  override fun decodeRecording(path: String): Promise<ArrayBuffer> = readRecording(path)

  override fun readRecording(path: String): Promise<ArrayBuffer> = Promise.async {
    val file = File(path)
    if (!file.exists()) throw IllegalArgumentException("Recording file does not exist")
    val bytes = file.readBytes()
    if (bytes.isEmpty()) throw IllegalStateException("Recording is empty")
    ArrayBuffer.copy(ByteBuffer.wrap(bytes))
  }

  // Android's on-device speech is Google's; the Apple methods exist for iOS.
  override fun isAppleSpeechAvailable(): Boolean = false

  override fun prepareAppleSpeech(locale: String): Promise<String?> = Promise.resolved(null)

  override fun transcribeWithAppleSpeech(path: String, locale: String): Promise<String> =
    Promise.rejected(UnsupportedOperationException("Apple speech needs iOS"))

  override fun hasOnDeviceSpeech(): Promise<Boolean> = Promise.async(speechScope) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return@async false
    preferredLocales().any { GoogleSpeechClient.isSupported(speechLocale(Locale.forLanguageTag(it))) }
  }

  override fun preferredLocales(): Array<String> {
    val locales = LocaleList.getDefault()
    return Array(locales.size()) { index -> locales[index].toLanguageTag() }
  }

  override fun prepareGoogleSpeech(locale: String): Promise<GoogleSpeechResult> =
    runSpeech("preparation-failed") {
      if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return@runSpeech null
      val language = speechLocale(Locale.forLanguageTag(locale))
      val mode = GoogleSpeechClient.prepare(language) ?: return@runSpeech null
      language.toLanguageTag().also { speechModes[it] = mode }
    }

  override fun transcribeWithGoogleSpeech(
    path: String,
    locale: String,
    live: Boolean,
  ): Promise<GoogleSpeechResult> {
    // Set before returning: JavaScript starts the recorder right after this call.
    val microphone = if (live) Channel<ByteArray>(LIVE_BACKLOG_CHUNKS) else null
    liveAudio = microphone
    return runSpeech("transcription-failed") {
      try {
        val mode = speechModes[locale]
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || mode == null) {
          throw SpeechFailure("preparation-failed", "On-device speech is not prepared")
        }
        GoogleSpeechClient(Locale.forLanguageTag(locale), mode).use { client ->
          coroutineScope { client.transcribe(microphone ?: readPcm(File(path))) }
        }
      } finally {
        microphone?.cancel()
      }
    }
  }

  override fun cancelGoogleSpeech() {
    speechJob?.cancel()
  }

  /** Settles only once the work has stopped, so a retry never meets a busy recognizer. */
  private fun runSpeech(
    fallbackCode: String,
    work: suspend () -> String?,
  ): Promise<GoogleSpeechResult> {
    val job = speechScope.async {
      try {
        GoogleSpeechResult(value = work(), failure = null)
      } catch (error: CancellationException) {
        throw error
      } catch (error: Throwable) {
        Log.w("T3Voice", "On-device speech failed", error)
        GoogleSpeechResult(value = null, failure = speechFailureCode(error, fallbackCode))
      }
    }
    speechJob = job
    return Promise.async { job.await() }
  }

  private fun computeDecibels(pcm: ByteArray, length: Int): Double {
    val sampleCount = length / 2
    if (sampleCount == 0) return -160.0
    var sumSquares = 0.0
    var offset = 0
    while (offset + 1 < length) {
      val lo = pcm[offset].toInt() and 0xff
      val hi = pcm[offset + 1].toInt()
      val sample = ((hi shl 8) or lo).toShort().toDouble()
      sumSquares += sample * sample
      offset += 2
    }
    val rms = sqrt(sumSquares / sampleCount) / 32768.0
    return if (rms <= 1e-8) -160.0 else (20.0 * log10(rms)).coerceIn(-160.0, 0.0)
  }

  private fun portTypeFor(deviceType: Int): String? = when (deviceType) {
    AudioDeviceInfo.TYPE_WIRED_HEADSET -> "MicrophoneWired"
    AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE -> "USBAudio"
    AudioDeviceInfo.TYPE_LINE_ANALOG, AudioDeviceInfo.TYPE_LINE_DIGITAL -> "LineIn"
    AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "BluetoothSCO"
    AudioDeviceInfo.TYPE_BLE_HEADSET -> "BluetoothLE"
    AudioDeviceInfo.TYPE_BUILTIN_MIC -> "MicrophoneBuiltIn"
    else -> null
  }

  private fun defaultNameFor(type: String): String = when (type) {
    "MicrophoneWired" -> "Wired microphone"
    "USBAudio" -> "USB microphone"
    "LineIn" -> "Line in"
    "BluetoothSCO", "BluetoothLE" -> "Bluetooth microphone"
    "MicrophoneBuiltIn" -> "Built-in microphone"
    else -> "Microphone"
  }

  companion object : HybridT3VoiceSpec.Companion {
    private const val SAMPLE_RATE = 16_000
    private const val LIVE_BACKLOG_CHUNKS = 100
    private const val BYTES_PER_SECOND = SAMPLE_RATE * 2
    private val permissionSeq = AtomicInteger(0)

    override fun constructor() = HybridT3Voice()
  }
}

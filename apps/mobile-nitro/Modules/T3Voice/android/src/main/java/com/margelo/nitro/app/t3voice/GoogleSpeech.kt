package com.margelo.nitro.app.t3voice

import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.GenAiException
import com.google.mlkit.genai.speechrecognition.SpeechRecognition
import com.google.mlkit.genai.speechrecognition.SpeechRecognizerOptions
import com.google.mlkit.genai.speechrecognition.SpeechRecognizerResponse
import com.google.mlkit.genai.speechrecognition.speechRecognizerOptions
import com.google.mlkit.genai.speechrecognition.speechRecognizerRequest
import java.io.Closeable
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** A failure `voiceSession.ts` has words for, by its code. */
internal class SpeechFailure(
  val code: String,
  message: String,
  cause: Throwable? = null,
) : Exception(message, cause)

// ML Kit reports every mode UNAVAILABLE for tags with Unicode extensions, which Android adds
// for regional preferences such as the temperature unit (en-US-u-mu-celsius).
internal fun speechLocale(systemLocale: Locale): Locale {
  val locale = systemLocale.stripExtensions()
  // ML Kit accepts cmn-Hans-CN for Simplified Chinese, not zh-CN or zh-Hans-CN.
  val simplifiedChinese = locale.language == "zh" &&
    (locale.script == "Hans" || (locale.script.isEmpty() && locale.country == "CN"))
  return if (simplifiedChinese) Locale.forLanguageTag("cmn-Hans-CN") else locale
}

private val recognitionModes = listOf(
  SpeechRecognizerOptions.Mode.MODE_ADVANCED,
  SpeechRecognizerOptions.Mode.MODE_BASIC,
)

/** ML Kit's on-device speech for one language and mode, as `apps/mobile` runs it. */
@RequiresApi(Build.VERSION_CODES.S)
internal class GoogleSpeechClient(locale: Locale, mode: Int) : Closeable {
  private val recognizer = SpeechRecognition.getClient(
    speechRecognizerOptions {
      this.locale = locale
      preferredMode = mode
    },
  )

  /** Installs the model if needed; false when this mode cannot run here. */
  private suspend fun install(): Boolean {
    try {
      when (recognizer.checkStatus()) {
        FeatureStatus.UNAVAILABLE -> return false
        FeatureStatus.AVAILABLE -> return true
      }
      val result = recognizer.download().first {
        it is DownloadStatus.DownloadCompleted || it is DownloadStatus.DownloadFailed
      }
      if (result is DownloadStatus.DownloadFailed) throw result.e
      return when (recognizer.checkStatus()) {
        FeatureStatus.UNAVAILABLE -> false
        FeatureStatus.AVAILABLE -> true
        else -> throw SpeechFailure("preparation-failed", "The speech model did not install.")
      }
    } catch (error: GenAiException) {
      if (!isModelUnavailable(error)) throw error
      return false
    }
  }

  suspend fun transcribe(audio: ReceiveChannel<ByteArray>): String = PcmPipe.open().use { pipe ->
    val request = speechRecognizerRequest { audioSource = pipe.source }
    try {
      collectTranscript(pacedResponses(audio, pipe) { recognizer.startRecognition(request) })
    } finally {
      // Stop inference before closing the SDK-owned descriptor, including on cancellation.
      withContext(NonCancellable) { runCatching { recognizer.stopRecognition() } }
    }
  }

  override fun close() = recognizer.close()

  companion object {
    // Any probe failure for one mode means "try the next mode"; prepare surfaces the real error.
    suspend fun isSupported(locale: Locale): Boolean = recognitionModes.any { mode ->
      try {
        val status = GoogleSpeechClient(locale, mode).use { it.recognizer.checkStatus() }
        Log.i("T3Voice", "ML Kit speech for $locale, mode $mode: status $status")
        status != FeatureStatus.UNAVAILABLE
      } catch (error: CancellationException) {
        throw error
      } catch (error: Exception) {
        Log.w("T3Voice", "ML Kit speech for $locale, mode $mode failed its check", error)
        false
      }
    }

    /** The best mode that is ready to run, or null when none offers this language. */
    suspend fun prepare(locale: Locale): Int? = recognitionModes.firstOrNull { mode ->
      GoogleSpeechClient(locale, mode).use { it.install() }
    }
  }
}

private fun isModelUnavailable(error: GenAiException): Boolean = when (error.errorCode) {
  GenAiException.ErrorCode.NOT_AVAILABLE,
  GenAiException.ErrorCode.NOT_SUPPORTED,
  GenAiException.ErrorCode.AICORE_INCOMPATIBLE,
  GenAiException.ErrorCode.NEEDS_SYSTEM_UPDATE,
  -> true
  else -> false
}

internal suspend fun collectTranscript(responses: Flow<SpeechRecognizerResponse>): String {
  val text = StringBuilder()
  var partial = ""
  var completed = false
  responses.collect { response ->
    when (response) {
      // Separators between final utterances are supplied by the SDK.
      is SpeechRecognizerResponse.FinalTextResponse -> {
        text.append(response.text)
        partial = ""
      }
      is SpeechRecognizerResponse.PartialTextResponse -> partial = response.text
      is SpeechRecognizerResponse.ErrorResponse -> throw response.e
      is SpeechRecognizerResponse.CompletedResponse -> completed = true
      else -> Unit
    }
  }
  requireCompleteAudio(completed) { "Speech recognition did not complete the recording." }
  // Some sessions complete with a trailing partial instead of another final event.
  return text.append(partial).toString().trim()
}

internal fun speechFailureCode(error: Throwable, fallback: String): String = when (error) {
  is SpeechFailure -> error.code
  is GenAiException -> when {
    error.message.orEmpty().contains("NO_SPEECH_DETECTED") -> "no-speech"
    error.errorCode == GenAiException.ErrorCode.NOT_ENOUGH_DISK_SPACE -> "storage"
    error.errorCode == GenAiException.ErrorCode.PER_APP_BATTERY_USE_QUOTA_EXCEEDED -> "quota"
    error.errorCode == GenAiException.ErrorCode.BUSY -> "busy"
    error.errorCode == GenAiException.ErrorCode.AUDIO_BUFFER_OVERFLOW -> "audio-overflow"
    error.errorCode == GenAiException.ErrorCode.NEEDS_SYSTEM_UPDATE ||
      error.errorCode == GenAiException.ErrorCode.AICORE_INCOMPATIBLE -> "needs-update"
    error.message.orEmpty().contains("DOWNLOAD_ERROR") -> "download-failed"
    else -> fallback
  }
  else -> fallback
}

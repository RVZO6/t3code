package com.margelo.nitro.app.t3voice

import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.annotation.RequiresApi
import com.google.mlkit.genai.common.audio.AudioSource
import com.google.mlkit.genai.speechrecognition.SpeechRecognizerResponse
import java.io.Closeable
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.produce
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

/** 100 ms of 16 kHz mono 16-bit PCM. */
internal const val PCM_CHUNK_BYTES = 3_200
private const val PCM_BYTES_PER_MILLI = 32
private const val PIPE_STALL_MS = 5_000L
private const val FINISH_TIMEOUT_MS = 30_000L

internal interface PcmOutput : Closeable {
  suspend fun write(chunk: ByteArray)

  fun finish()

  fun verifyConsumed()
}

/** Feeds `audio` to the recognizer and fails unless the recognizer read every byte of it. */
internal fun pacedResponses(
  audio: ReceiveChannel<ByteArray>,
  output: PcmOutput,
  responses: () -> Flow<SpeechRecognizerResponse>,
): Flow<SpeechRecognizerResponse> = flow {
  coroutineScope {
    val exhausted = AtomicBoolean()
    val sender = launch {
      val started = TimeSource.Monotonic.markNow()
      var sentAt = 0L
      for (chunk in audio) {
        // ML Kit's streaming source requires real-time delivery, also while catching up.
        delay(sentAt + chunk.size / PCM_BYTES_PER_MILLI - started.elapsedNow().inWholeMilliseconds)
        output.write(chunk)
        sentAt = started.elapsedNow().inWholeMilliseconds
      }
      exhausted.set(true)
      output.finish()
      // Recordings have no length limit, so only the time after their last sample is bounded.
      delay(FINISH_TIMEOUT_MS)
      throw SpeechFailure("incomplete-audio", "Speech recognition did not finish the recording.")
    }
    responses().collect { emit(it) }
    requireCompleteAudio(exhausted.get()) { "Speech recognition ended before the recording did." }
    output.verifyConsumed()
    sender.cancel()
  }
}

@OptIn(ExperimentalCoroutinesApi::class)
internal fun CoroutineScope.readPcm(file: File): ReceiveChannel<ByteArray> = produce {
  file.inputStream().use { input ->
    val buffer = ByteArray(PCM_CHUNK_BYTES)
    while (true) {
      val count = input.read(buffer)
      if (count == -1) break
      send(buffer.copyOf(count))
    }
  }
}

internal inline fun requireCompleteAudio(condition: Boolean, message: () -> String) {
  if (!condition) throw SpeechFailure("incomplete-audio", message())
}

@RequiresApi(Build.VERSION_CODES.S)
internal class PcmPipe private constructor(
  val source: AudioSource,
  private val writer: ParcelFileDescriptor,
  verificationReader: ParcelFileDescriptor,
) : PcmOutput {
  private val reader = ParcelFileDescriptor.AutoCloseInputStream(verificationReader)

  override suspend fun write(chunk: ByteArray) {
    try {
      withTimeout(PIPE_STALL_MS) {
        var offset = 0
        while (offset < chunk.size) {
          try {
            offset += Os.write(writer.fileDescriptor, chunk, offset, chunk.size - offset)
          } catch (error: ErrnoException) {
            if (error.errno != OsConstants.EAGAIN) throw error
            delay(10)
          }
        }
      }
    } catch (error: ErrnoException) {
      throw SpeechFailure("incomplete-audio", "On-device speech stopped reading.", error)
    } catch (error: TimeoutCancellationException) {
      throw SpeechFailure("incomplete-audio", "On-device speech stalled.", error)
    }
  }

  override fun finish() = writer.close()

  override fun verifyConsumed() {
    requireCompleteAudio(reader.available() == 0) { "Speech recognition left audio unread." }
  }

  override fun close() {
    writer.use { reader.use { source.close() } }
  }

  companion object {
    fun open(): PcmPipe {
      val (reader, writer) = ParcelFileDescriptor.createPipe()
      try {
        Os.fcntlInt(writer.fileDescriptor, OsConstants.F_SETFL, OsConstants.O_NONBLOCK)
        // The SDK closes its descriptor, so checking what it left unread needs a second one.
        val source = AudioSource.fromPfd(reader.dup(), AudioSource.Mode.STREAMING)
        return PcmPipe(source, writer, reader)
      } catch (error: Throwable) {
        writer.use { reader.close() }
        throw error
      }
    }
  }
}

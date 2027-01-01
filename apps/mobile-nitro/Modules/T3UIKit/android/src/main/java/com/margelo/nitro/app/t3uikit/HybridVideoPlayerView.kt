package com.margelo.nitro.app.t3uikit

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.view.LayoutInflater
import android.view.TextureView
import android.view.View
import android.webkit.WebChromeClient
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.core.content.FileProvider
import androidx.core.view.ancestors
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.RecyclerView
import com.margelo.nitro.core.Callback
import com.margelo.nitro.core.Promise
import com.margelo.nitro.core.callAndForget
import com.margelo.nitro.renderer.AndroidHost
import com.margelo.nitro.renderer.NativeView
import com.margelo.nitro.renderer.ViewOperations
import com.margelo.nitro.renderer.ViewState
import com.margelo.nitroui.runtime.R
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class HybridVideoPlayerView
private constructor(
  private val host: VideoPlayerHostView,
  override val nativeState: ViewState,
) : HybridVideoPlayerViewSpec(), NativeView, ViewOperations by nativeState {
  override var url: String = ""
  override var autoplay: Boolean = false
  override var muted: Boolean by host::muted
  override var loop: Boolean by host::loop
  override var showsControls: Boolean by host::showsControls

  private var loadedUrl = ""

  override fun afterUpdate() {
    nativeState.afterUpdate()
    if (url != loadedUrl) {
      loadedUrl = url
      host.load(url, autoplay)
    }
  }

  override fun play() {
    host.post { host.setPlaying(true) }
  }

  override fun pause() {
    host.post { host.setPlaying(false) }
  }

  private val frameCopyGeneration = AtomicInteger()

  override fun cancelVideoFrameCopy() {
    frameCopyGeneration.incrementAndGet()
  }

  override fun copyVideoFrame(): Promise<Unit> {
    val generation = frameCopyGeneration.get()
    return Promise.async {
      val context = host.context
      val frame = withContext(Dispatchers.Main) { host.videoFrame() }
      val file = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "t3code/video-frames").apply { mkdirs() }
        val cutoff = System.currentTimeMillis() - 86_400_000L
        dir.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.delete() }
        val png = File.createTempFile("frame-", ".png", dir)
        try {
          png.outputStream().use { check(frame.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
          frame.recycle()
        }
        png
      }
      val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
      val clipboard = checkNotNull(context.getSystemService(ClipboardManager::class.java))
      withContext(Dispatchers.Main) {
        if (frameCopyGeneration.get() == generation) {
          clipboard.setPrimaryClip(ClipData.newUri(context.contentResolver, file.name, uri))
        }
      }
    }
  }

  override fun setOnReady(
    listener: Callback<(width: Double, height: Double, durationSec: Double) -> Unit>?,
  ) {
    host.onReady = listener
  }

  override fun setOnError(listener: Callback<(message: String) -> Unit>?) {
    host.onError = listener
  }

  init {
    nativeState.bind(this)
  }

  companion object : HybridVideoPlayerViewSpec.Companion {
    override fun constructor(): HybridVideoPlayerView {
      val host = VideoPlayerHostView(AndroidHost.context)
      return HybridVideoPlayerView(host, ViewState(host))
    }
  }
}

/** Holds a decoder only while attached: a row that scrolls away comes back paused where it was. */
@OptIn(UnstableApi::class)
private class VideoPlayerHostView(context: Context) : FrameLayout(context), Player.Listener {
  private val playerView =
    (LayoutInflater.from(context).inflate(R.layout.t3_video_player, this, false) as PlayerView)
      .apply {
        setShowPreviousButton(false)
        setShowNextButton(false)
        controllerShowTimeoutMs = CONTROLS_TIMEOUT_MS
        // Media3 shows its full-screen button only with a listener.
        setFullscreenButtonClickListener { entering ->
          if (entering) enterFullscreen() else fullscreen.exit()
        }
      }
  private var player: ExoPlayer? = null
  private var url = ""
  private var playWhenReady = false
  private var positionMs = 0L
  // New messages can scroll this row away behind the video, so only losing the whole list closes it.
  private val fullscreen by lazy {
    FullscreenVideoChromeClient(
      ancestors.firstNotNullOfOrNull { it as? RecyclerView } ?: this,
      onAppHidden = { player?.pause() },
    )
  }
  private var isFullscreen = false

  var onReady: Callback<(width: Double, height: Double, durationSec: Double) -> Unit>? = null
  var onError: Callback<(message: String) -> Unit>? = null
  var muted = false
    set(value) {
      field = value
      player?.let(::applyAudio)
    }
  var loop = false
    set(value) {
      field = value
      player?.let(::applyLoop)
    }
  var showsControls = true
    set(value) {
      field = value
      playerView.useController = value
    }

  init {
    setBackgroundColor(Color.BLACK)
    addView(playerView)
  }

  fun videoFrame(): Bitmap = checkNotNull((playerView.videoSurfaceView as? TextureView)?.bitmap)

  fun load(url: String, autoplay: Boolean) {
    release()
    this.url = url
    playWhenReady = autoplay
    positionMs = 0L
    if (isAttachedToWindow) open()
  }

  fun setPlaying(playing: Boolean) {
    playWhenReady = playing
    player?.playWhenReady = playing
  }

  override fun onAttachedToWindow() {
    super.onAttachedToWindow()
    open()
  }

  override fun onDetachedFromWindow() {
    // Leaving full screen releases it, if this view did not come back by then.
    if (!isFullscreen) release()
    super.onDetachedFromWindow()
  }

  override fun onWindowVisibilityChanged(visibility: Int) {
    super.onWindowVisibilityChanged(visibility)
    // In full screen this only says that the row scrolled away or the phone rotated.
    if (visibility != View.VISIBLE && !isFullscreen) player?.pause()
  }

  private fun enterFullscreen() {
    isFullscreen = true
    removeView(playerView)
    fullscreen.onShowCustomView(
      playerView,
      WebChromeClient.CustomViewCallback {
        isFullscreen = false
        addView(playerView)
        playerView.setFullscreenButtonState(false)
        if (!isAttachedToWindow) release()
      },
    )
  }

  private fun open() {
    if (player != null || url.isBlank()) return
    val next =
      ExoPlayer.Builder(context)
        .setSeekBackIncrementMs(SEEK_STEP_MS)
        .setSeekForwardIncrementMs(SEEK_STEP_MS)
        .setHandleAudioBecomingNoisy(true)
        .setLoadControl(
          DefaultLoadControl.Builder()
            .setBufferDurationsMsForStreaming(
              DefaultLoadControl.DEFAULT_MIN_BUFFER_MS,
              DefaultLoadControl.DEFAULT_MAX_BUFFER_MS,
              DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_MS,
              BUFFER_AFTER_STALL_MS,
            )
            .build()
        )
        .build()
    player = next
    applyAudio(next)
    applyLoop(next)
    next.addListener(this)
    next.setMediaItem(MediaItem.fromUri(url), positionMs)
    next.playWhenReady = playWhenReady
    next.prepare()
    // Attached last: the view pins its controls over a player that is not set to play yet.
    playerView.player = next
  }

  private fun release() {
    val current = player ?: return
    player = null
    playWhenReady = false
    positionMs = if (current.playbackState == Player.STATE_ENDED) 0L else current.currentPosition
    current.removeListener(this)
    playerView.player = null
    playerView.keepScreenOn = false
    current.release()
  }

  private fun applyAudio(player: ExoPlayer) {
    player.volume = if (muted) 0f else 1f
    // Audio focus also stops one video when another starts.
    player.setAudioAttributes(MOVIE_AUDIO, !muted)
  }

  private fun applyLoop(player: ExoPlayer) {
    player.repeatMode = if (loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
  }

  override fun onPlaybackStateChanged(playbackState: Int) = reportReady()

  // The size can arrive after the player is ready.
  override fun onVideoSizeChanged(videoSize: VideoSize) = reportReady()

  override fun onIsPlayingChanged(isPlaying: Boolean) {
    playerView.keepScreenOn = isPlaying
  }

  override fun onPlayerError(error: PlaybackException) {
    if (isFullscreen) fullscreen.exit()
    onError?.callAndForget("Could not play video (${error.errorCodeName}).")
  }

  private fun reportReady() {
    val current = player ?: return
    if (current.playbackState != Player.STATE_READY) return
    val size = current.videoSize
    val duration = current.duration
    onReady?.callAndForget(
      size.width * size.pixelWidthHeightRatio.toDouble(),
      size.height.toDouble(),
      if (duration == C.TIME_UNSET) 0.0 else duration / 1000.0,
    )
  }

  private companion object {
    // Agents' clips are often shorter than the default 15 second skip.
    const val SEEK_STEP_MS = 5_000L
    const val CONTROLS_TIMEOUT_MS = 3_000
    // Media3 waits for 2 seconds, so a slow connection stalls again at once.
    const val BUFFER_AFTER_STALL_MS = 10_000
    val MOVIE_AUDIO: AudioAttributes =
      AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
        .build()
  }
}

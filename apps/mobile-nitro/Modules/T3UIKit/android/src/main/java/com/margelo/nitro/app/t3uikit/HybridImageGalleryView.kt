package com.margelo.nitro.app.t3uikit

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.LruCache
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import com.margelo.nitro.core.Callback
import com.margelo.nitro.core.callAndForget
import com.margelo.nitro.renderer.AndroidHost
import com.margelo.nitro.renderer.NativeView
import com.margelo.nitro.renderer.ViewOperations
import com.margelo.nitro.renderer.ViewState
import java.io.File
import java.net.URL
import java.util.concurrent.Executors
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class HybridImageGalleryView
private constructor(
  private val pager: PagingGalleryScrollView,
  override val nativeState: ViewState,
) : HybridImageGalleryViewSpec(), NativeView, ViewOperations by nativeState {
  private var appliedUrls: List<String> = emptyList()
  private var appliedInitialIndex = -1

  override var urls: Array<String> = emptyArray()
  override var initialIndex: Double = 0.0

  override fun afterUpdate() {
    nativeState.afterUpdate()
    val nextUrls = urls.toList()
    val targetIndex = max(0, initialIndex.toInt())
    if (nextUrls != appliedUrls || targetIndex != appliedInitialIndex) {
      appliedUrls = nextUrls
      appliedInitialIndex = targetIndex
      pager.configure(nextUrls, targetIndex)
    }
  }

  override fun setOnPageChange(listener: Callback<(index: Double) -> Unit>?) {
    pager.onPageChange = listener
  }

  init {
    nativeState.bind(this)
  }

  companion object : HybridImageGalleryViewSpec.Companion {
    override fun constructor(): HybridImageGalleryView {
      val pager = PagingGalleryScrollView(AndroidHost.context)
      return HybridImageGalleryView(pager, ViewState(pager))
    }
  }
}

private class PagingGalleryScrollView(context: Context) : HorizontalScrollView(context) {
  private val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
  private val pages = ArrayList<ZoomableImageView>()
  private var currentPage = 0
  private var pendingPage: Int? = null
  var onPageChange: Callback<(index: Double) -> Unit>? = null

  init {
    isHorizontalScrollBarEnabled = false
    isFillViewport = true
    addView(
      row,
      ViewGroup.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.MATCH_PARENT,
      ),
    )
  }

  fun configure(urls: List<String>, initialIndex: Int) {
    if (urls.size == pages.size && pages.isNotEmpty()) {
      for (index in urls.indices) {
        pages[index].loadIfChanged(urls[index])
      }
      return
    }
    row.removeAllViews()
    pages.clear()
    val pageWidth = max(width, resources.displayMetrics.widthPixels)
    for (url in urls) {
      val page = ZoomableImageView(context)
      page.loadIfChanged(url)
      row.addView(page, LinearLayout.LayoutParams(pageWidth, ViewGroup.LayoutParams.MATCH_PARENT))
      pages.add(page)
    }
    val clamped = if (urls.isEmpty()) 0 else max(0, min(urls.size - 1, initialIndex))
    currentPage = clamped
    pendingPage = clamped
    requestLayout()
  }

  override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
    super.onSizeChanged(w, h, oldw, oldh)
    if (w <= 0) return
    for (page in pages) {
      val lp = page.layoutParams
      if (lp.width != w) {
        lp.width = w
        page.layoutParams = lp
      }
    }
    val target = pendingPage ?: currentPage
    pendingPage = null
    post { scrollTo(target * w, 0) }
  }

  override fun onTouchEvent(ev: MotionEvent): Boolean {
    val active = pages.getOrNull(currentPage)
    if (active != null && active.isZoomed) return false
    val handled = super.onTouchEvent(ev)
    if (ev.action == MotionEvent.ACTION_UP || ev.action == MotionEvent.ACTION_CANCEL) {
      snapToNearestPage()
    }
    return handled
  }

  private fun snapToNearestPage() {
    val w = width
    if (w <= 0 || pages.isEmpty()) return
    val next = max(0, min(pages.size - 1, (scrollX.toFloat() / w).roundToInt()))
    smoothScrollTo(next * w, 0)
    if (next != currentPage) {
      pages.getOrNull(currentPage)?.resetZoom()
      currentPage = next
      onPageChange?.callAndForget(next.toDouble())
    }
  }
}

private class ZoomableImageView(context: Context) : ImageView(context) {
  private var zoomScale = 1f
  private var panX = 0f
  private var panY = 0f
  private var lastX = 0f
  private var lastY = 0f
  private var lastSpan = 0f
  private var loadGeneration = 0L
  private var currentUrl: String? = null

  val isZoomed: Boolean get() = zoomScale > 1.02f

  // Only for double-tap drags: it ignores a pinch until the fingers are 27 mm apart.
  private val scaleDetector = ScaleGestureDetector(
    context,
    object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
      override fun onScale(detector: ScaleGestureDetector): Boolean {
        if (lastSpan == 0f) zoomBy(detector.scaleFactor, detector.focusX, detector.focusY)
        return true
      }
    },
  )

  private val gestureDetector = GestureDetector(
    context,
    object : GestureDetector.SimpleOnGestureListener() {
      override fun onDoubleTap(e: MotionEvent): Boolean {
        if (isZoomed) {
          resetZoom()
        } else {
          zoomScale = 2.5f
          // The view scales about its center, so this pan keeps the tapped point under the finger.
          panX = (e.x - width * 0.5f) * (1f - zoomScale)
          panY = (e.y - height * 0.5f) * (1f - zoomScale)
          applyTransform()
        }
        return true
      }
    },
  )

  init {
    scaleType = ScaleType.FIT_CENTER
  }

  fun resetZoom() {
    zoomScale = 1f
    panX = 0f
    panY = 0f
    applyTransform()
  }

  /** Zooms about a point; the view scales about its center, so the pan keeps that point in place. */
  private fun zoomBy(factor: Float, x: Float, y: Float) {
    val previousScale = zoomScale
    zoomScale = (zoomScale * factor).coerceIn(1f, 5f)
    val focusX = x - width * 0.5f
    val focusY = y - height * 0.5f
    panX = focusX + (panX - focusX) * zoomScale / previousScale
    panY = focusY + (panY - focusY) * zoomScale / previousScale
    applyTransform()
  }

  private fun applyTransform() {
    scaleX = zoomScale
    scaleY = zoomScale
    // FIT_CENTER letterboxes the image, so pan only as far as the image itself overflows the view.
    var imageWidth = width.toFloat()
    var imageHeight = height.toFloat()
    val intrinsicWidth = drawable?.intrinsicWidth ?: 0
    val intrinsicHeight = drawable?.intrinsicHeight ?: 0
    if (intrinsicWidth > 0 && intrinsicHeight > 0) {
      val fit = min(imageWidth / intrinsicWidth, imageHeight / intrinsicHeight)
      imageWidth = intrinsicWidth * fit
      imageHeight = intrinsicHeight * fit
    }
    val maxX = max(0f, (imageWidth * zoomScale - width) * 0.5f)
    val maxY = max(0f, (imageHeight * zoomScale - height) * 0.5f)
    panX = panX.coerceIn(-maxX, maxX)
    panY = panY.coerceIn(-maxY, maxY)
    translationX = panX
    translationY = panY
  }

  override fun onTouchEvent(event: MotionEvent): Boolean {
    // Local coordinates shrink and shift with this view's own zoom and pan, so a drag read from
    // them lags the finger. Parent coordinates follow the finger one to one.
    val stableEvent = MotionEvent.obtain(event)
    stableEvent.transform(matrix)
    trackFingers(stableEvent)
    scaleDetector.onTouchEvent(stableEvent)
    gestureDetector.onTouchEvent(stableEvent)
    stableEvent.recycle()
    if (isZoomed || event.pointerCount > 1) {
      parent?.requestDisallowInterceptTouchEvent(true)
    }
    val ended =
      event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL
    if (ended && !isZoomed) resetZoom()
    return true
  }

  /** Keeps the image under the fingers. Tracking restarts whenever one lands or lifts. */
  private fun trackFingers(event: MotionEvent) {
    val lifted = if (event.actionMasked == MotionEvent.ACTION_POINTER_UP) event.actionIndex else -1
    val fingers = (0 until event.pointerCount).filter { it != lifted }
    val x = fingers.map(event::getX).average().toFloat()
    val y = fingers.map(event::getY).average().toFloat()
    val span = fingers.map { hypot(event.getX(it) - x, event.getY(it) - y) }.average().toFloat()
    // A one-finger scale is a double-tap drag, which zooms without panning.
    val doubleTapDrag = fingers.size == 1 && scaleDetector.isInProgress
    if (event.actionMasked == MotionEvent.ACTION_MOVE && !doubleTapDrag) {
      panX += x - lastX
      panY += y - lastY
      zoomBy(if (span > 0f && lastSpan > 0f) span / lastSpan else 1f, x, y)
    }
    lastX = x
    lastY = y
    lastSpan = span
  }

  fun loadIfChanged(urlString: String) {
    if (currentUrl == urlString && (drawable != null || urlString.isBlank())) return
    load(urlString)
  }

  private fun decodeBytes(bytes: ByteArray, urlString: String): Bitmap? {
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { return it }
    val isSvg =
      urlString.startsWith("data:image/svg+xml", ignoreCase = true) ||
        urlString.contains(".svg", ignoreCase = true) ||
        String(bytes, 0, min(bytes.size, 256), Charsets.UTF_8).contains("<svg")
    if (isSvg) {
      val png = runCatching { SvgRasterizer.rasterizeToPng(String(bytes, Charsets.UTF_8), 1600) }.getOrNull()
      if (png != null) return BitmapFactory.decodeByteArray(png, 0, png.size)
    }
    return null
  }

  fun load(urlString: String) {
    val gen = ++loadGeneration
    currentUrl = urlString
    setImageBitmap(null)
    resetZoom()
    if (urlString.isBlank()) return
    bitmapCache.get(urlString)?.let {
      setImageBitmap(it)
      return
    }
    ioExecutor.execute {
      val bitmap = runCatching {
        val bytes = when {
          urlString.startsWith("data:", ignoreCase = true) -> {
            val comma = urlString.indexOf(',')
            if (comma > 0) {
              val meta = urlString.substring(5, comma)
              val payload = urlString.substring(comma + 1).substringBefore('#')
              if (meta.contains(";base64", ignoreCase = true)) {
                Base64.decode(Uri.decode(payload), Base64.DEFAULT)
              } else {
                Uri.decode(payload).toByteArray(Charsets.UTF_8)
              }
            } else {
              null
            }
          }
          urlString.startsWith("file://") -> {
            File(Uri.parse(urlString).path ?: "").takeIf { it.isFile }?.readBytes()
          }
          else -> {
            URL(urlString).openStream().use { it.readBytes() }
          }
        }
        bytes?.let { decodeBytes(it, urlString) }
      }.getOrNull()
      if (bitmap != null) {
        bitmapCache.put(urlString, bitmap)
        mainHandler.post {
          if (loadGeneration == gen) {
            setImageBitmap(bitmap)
            // A zoom made while loading was clamped to the view; clamp it to the image now.
            applyTransform()
          }
        }
      }
    }
  }

  companion object {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newFixedThreadPool(2)
    private val bitmapCache = LruCache<String, Bitmap>(16)
  }
}

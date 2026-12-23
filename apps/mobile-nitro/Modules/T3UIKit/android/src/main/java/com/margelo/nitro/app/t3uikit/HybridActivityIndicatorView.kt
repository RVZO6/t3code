package com.margelo.nitro.app.t3uikit

import android.content.res.ColorStateList
import android.widget.ProgressBar
import com.margelo.nitro.renderer.AndroidHost
import com.margelo.nitro.renderer.NativeView
import com.margelo.nitro.renderer.ViewOperations
import com.margelo.nitro.renderer.ViewState

// The platform's indeterminate circular ProgressBar.
class HybridActivityIndicatorView
private constructor(
  override val nativeState: ViewState,
  private val spinner: ProgressBar,
) : HybridActivityIndicatorViewSpec(), NativeView, ViewOperations by nativeState {
  override var color: String = ""
    set(value) {
      if (field == value) return
      field = value
      applyColor()
    }

  init {
    nativeState.bind(this)
    applyColor()
  }

  private fun applyColor() {
    val tint = HybridComposerEditorView.parseColor(color) ?: T3MenuStyle.resolve(spinner.context).muted
    spinner.indeterminateTintList = ColorStateList.valueOf(tint)
  }

  companion object : HybridActivityIndicatorViewSpec.Companion {
    override fun constructor(): HybridActivityIndicatorView {
      val spinner = ProgressBar(AndroidHost.context).apply { isIndeterminate = true }
      return HybridActivityIndicatorView(ViewState(spinner), spinner)
    }
  }
}

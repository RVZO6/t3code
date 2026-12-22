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
) : HybridActivityIndicatorViewSpec(), NativeView, ViewOperations by nativeState {
  init {
    nativeState.bind(this)
  }

  companion object : HybridActivityIndicatorViewSpec.Companion {
    override fun constructor(): HybridActivityIndicatorView {
      val context = AndroidHost.context
      // apps/mobile's spinners are muted, not Material's primary.
      val muted = T3MenuStyle.resolve(context).muted
      val view =
        ProgressBar(context).apply {
          isIndeterminate = true
          indeterminateTintList = ColorStateList.valueOf(muted)
        }
      return HybridActivityIndicatorView(ViewState(view))
    }
  }
}

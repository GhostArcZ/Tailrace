package com.tailrace.app.ui.browser

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/** A video of the page that takes the whole screen. */
@Stable
internal class WholeScreen {
    /** Its view, and how to tell the page when it's over. */
    class Video(val view: View, val callback: WebChromeClient.CustomViewCallback)

    var video by mutableStateOf<Video?>(null)
        private set

    fun show(view: View, callback: WebChromeClient.CustomViewCallback) {
        video?.callback?.onCustomViewHidden()
        video = Video(view, callback)
    }

    /** The user leaves it: the page is told, and takes it away. */
    fun leave() {
        video?.callback?.onCustomViewHidden()
    }

    /** The page took it away, or is gone itself. */
    fun gone() {
        video = null
    }
}

/** Shows [WholeScreen.video] above the app's own views, with the system bars away; Back leaves it. */
@Composable
internal fun WholeScreenVideo(state: WholeScreen, activity: Activity?) {
    val video = state.video
    BackHandler(enabled = video != null) { state.leave() }
    DisposableEffect(video) {
        val window = activity?.window
        val decor = window?.decorView as? ViewGroup
        if (video != null && window != null && decor != null) {
            decor.addView(video.view, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            WindowCompat.getInsetsController(window, decor).apply {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.systemBars())
            }
        }
        onDispose {
            if (video != null && window != null && decor != null) {
                decor.removeView(video.view)
                WindowCompat.getInsetsController(window, decor).show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }
}

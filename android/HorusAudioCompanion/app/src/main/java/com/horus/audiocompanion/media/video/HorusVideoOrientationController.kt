package com.horus.audiocompanion.media.video

import android.app.Activity
import android.content.pm.ActivityInfo
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * Pure JVM-testable state holder for video player landscape orientation & immersive bars.
 * Guarantees prior orientation is saved before switching to [ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE]
 * and cleanly restored on exit or disposal.
 */
data class VideoOrientationState(
    val isLandscapeFullscreen: Boolean = false,
    val previousOrientation: Int = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
) {
    fun enterLandscape(currentOrientation: Int): VideoOrientationState =
        if (isLandscapeFullscreen) this
        else VideoOrientationState(isLandscapeFullscreen = true, previousOrientation = currentOrientation)

    fun exitLandscape(): VideoOrientationState =
        VideoOrientationState(isLandscapeFullscreen = false, previousOrientation = previousOrientation)

    fun requestedActivityOrientation(): Int =
        if (isLandscapeFullscreen) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else previousOrientation
}

@Composable
internal fun VideoImmersiveOrientationEffect(isLandscapeFullscreen: Boolean) {
    val context = LocalContext.current
    val activity = context as? Activity ?: return
    val savedOrientation = remember(activity) { activity.requestedOrientation }

    DisposableEffect(activity, isLandscapeFullscreen) {
        val window = activity.window
        val insetsController = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        if (isLandscapeFullscreen) {
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            insetsController?.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            insetsController?.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            activity.requestedOrientation = savedOrientation
            insetsController?.show(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            activity.requestedOrientation = savedOrientation
            insetsController?.show(WindowInsetsCompat.Type.systemBars())
        }
    }
}

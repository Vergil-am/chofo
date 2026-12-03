package dev.dogetime

import android.Manifest
import android.animation.ValueAnimator
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.Choreographer
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.window.SplashScreenView
import androidx.annotation.RequiresApi
import androidx.core.animation.doOnEnd
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts

class MainActivity : ComponentActivity() {
    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ -> }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            splashScreen.setOnExitAnimationListener(::zoomThroughKeyhole)
        }
        AndroidApp.init(this)
        requestNotificationPermission()
        enableEdgeToEdge()
        setContent {
            App()
        }
    }

    /**
     * The end of the startup animation (`splash_icon.xml`): once the logo's animation has played,
     * the view zooms in through the keyhole, whose dark fills the screen, then fades into the app.
     *
     * Two things keep it smooth. The system's animated icon is drawn on a surface of its own, which
     * stutters when scaled, so a still copy of its last frame (`splash_icon_still.xml`) takes its
     * place for the zoom. And the system hands the splash over as soon as the app's first frame is
     * drawn, while Home is still busy building, so the zoom waits for the frames to come steadily.
     */
    @RequiresApi(Build.VERSION_CODES.S)
    private fun zoomThroughKeyhole(splash: SplashScreenView) {
        val icon = splash.iconView
        if (icon == null || icon.width == 0) {
            splash.remove()
            return
        }
        // The rest of the logo's animation, if the app was quicker than it.
        val start = splash.iconAnimationStart
        val length = splash.iconAnimationDuration
        val remaining = if (start != null && length != null) {
            (start.toEpochMilli() + length.toMillis() - System.currentTimeMillis()).coerceIn(0, length.toMillis())
        } else {
            0L
        }
        splash.postDelayed({
            val still = ImageView(this).apply {
                setImageResource(R.drawable.splash_icon_still)
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            // The system draws the icon at its full 288dp but shows it through a smaller circle (the
            // icon view), so the copy gets the icon's own size, centred where the icon view is.
            val side = still.drawable.intrinsicWidth
            val iconAt = IntArray(2).also(icon::getLocationInWindow)
            val splashAt = IntArray(2).also(splash::getLocationInWindow)
            splash.addView(still, FrameLayout.LayoutParams(side, side))
            still.translationX = iconAt[0] - splashAt[0] + (icon.width - side) / 2f
            still.translationY = iconAt[1] - splashAt[1] + (icon.height - side) / 2f
            // The keyhole's dark lower half, in splash_icon.xml's 288 space.
            still.pivotX = side * 0.5f
            still.pivotY = side * (168.6f / 288f)
            icon.visibility = View.INVISIBLE
            whenFramesAreSteady(maxWaitMs = 800) { zoom(splash, still) }
        }, remaining)
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun zoom(splash: SplashScreenView, still: View) {
        still.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 480
            interpolator = LinearInterpolator()
            addUpdateListener {
                val p = it.animatedValue as Float
                // Speeds up, and only fades once the dark fills most of the screen (as in StartupSplash.kt).
                val zoom = 1f + 30f * p * p * p
                still.scaleX = zoom
                still.scaleY = zoom
                splash.alpha = 1f - ((p - 0.45f) / 0.55f).coerceIn(0f, 1f)
            }
            doOnEnd { splash.remove() }
            start()
        }
    }

    /** Runs [action] once a few frames in a row come on time (the app is done with its heavy start), or after [maxWaitMs]. */
    private fun whenFramesAreSteady(maxWaitMs: Long, action: () -> Unit) {
        val choreographer = Choreographer.getInstance()
        val since = System.nanoTime()
        choreographer.postFrameCallback(object : Choreographer.FrameCallback {
            var last = 0L
            var steady = 0

            override fun doFrame(frameTimeNanos: Long) {
                steady = if (last != 0L && frameTimeNanos - last < 20_000_000L) steady + 1 else 0
                last = frameTimeNanos
                if (steady >= 4 || frameTimeNanos - since >= maxWaitMs * 1_000_000L) action()
                else choreographer.postFrameCallback(this)
            }
        })
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
}

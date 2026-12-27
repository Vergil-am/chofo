package dev.dogetime.ui.player

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.ViewGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import dev.dogetime.core.CrashReports
import dev.dogetime.core.streamKind
import dev.dogetime.core.CapturedStream
import dev.dogetime.ui.watch.isHlsPlaylist
import `is`.xyz.mpv.MPV
import `is`.xyz.mpv.MPVNode
import java.io.File

actual val playerUsesMouse: Boolean = false

private const val TAG = "DogetimePlayer"

private val mainHandler = Handler(Looper.getMainLooper())
private fun onUi(block: () -> Unit) {
    if (Looper.myLooper() == Looper.getMainLooper()) {
        block()
    } else {
        mainHandler.post(block)
    }
}

/**
 * Plays streams with libmpv on Android, matching the desktop player's format support.
 */
internal class MpvAndroidPlayerController(
    private val context: Context,
    private val stream: CapturedStream,
    title: String,
) : VideoPlayerController(), MPV.EventObserver, MPV.LogObserver {

    val mpv = MPV()
    var surfaceAttached = false
        private set
    private var fileLoaded = false

    private var started = false
    private var pausedForCache = false
    private var seeking = false
    private var destroyed = false

    init {
        try {
            Log.d(TAG, "Initializing player for URL: ${stream.url}")
            if (!stream.url.startsWith("http://") && !stream.url.startsWith("https://")) {
                val f = File(stream.url)
                Log.d(TAG, "Local file exists: ${f.exists()}, canRead: ${f.canRead()}, length: ${f.length()}")
            }

            `is`.xyz.mpv.Utils.copyAssets(context.applicationContext)

            val fontsConf = File(context.filesDir, "fonts.conf")
            if (!fontsConf.exists()) {
                fontsConf.writeText(
                    """
                    <?xml version="1.0"?>
                    <!DOCTYPE fontconfig SYSTEM "fonts.dtd">
                    <fontconfig>
                        <dir>/system/fonts</dir>
                        <dir>/system/font</dir>
                        <dir>/data/fonts</dir>
                        <dir>${context.filesDir.path}</dir>
                    </fontconfig>
                    """.trimIndent()
                )
            }

            mpv.create(context.applicationContext)
            mpv.setOptionString("config", "yes")
            mpv.setOptionString("config-dir", context.filesDir.path)
            mpv.setOptionString("gpu-shader-cache-dir", context.cacheDir.path)
            mpv.setOptionString("icc-cache-dir", context.cacheDir.path)

            mpv.setOptionString("vo", "gpu")
            mpv.setOptionString("gpu-context", "android")
            mpv.setOptionString("hwdec", "auto")
            mpv.setOptionString("keep-open", "yes")
            mpv.setOptionString("ytdl", "no")
            mpv.setOptionString("force-media-title", title)

            // Subtitle font & rendering configuration
            mpv.setOptionString("sub-fonts-dir", context.filesDir.path)
            mpv.setOptionString("sub-font", "Droid Sans Fallback")
            mpv.setOptionString("sub-visibility", "yes")
            mpv.setOptionString("sub-ass", "yes")
            mpv.setOptionString("sub-auto", "fuzzy")

            stream.headers["User-Agent"]?.let { mpv.setOptionString("user-agent", it) }
            stream.headers["Referer"]?.let { mpv.setOptionString("referrer", it) }
            val extraHeaders = stream.headers
                .filterKeys { k -> k != "User-Agent" && k != "Referer" }
                .entries.joinToString(",") { (k, v) -> "$k: $v" }
            if (extraHeaders.isNotEmpty()) {
                mpv.setOptionString("http-header-fields", extraHeaders)
            }

            mpv.init()
            mpv.setOptionString("force-window", "no")
            mpv.setOptionString("idle", "once")

            mpv.addObserver(this)
            mpv.addLogObserver(this)
            mpv.command("request_log_messages", "info")

            mpv.observeProperty("pause", MPV.mpvFormat.MPV_FORMAT_FLAG)
            mpv.observeProperty("time-pos", MPV.mpvFormat.MPV_FORMAT_DOUBLE)
            mpv.observeProperty("duration", MPV.mpvFormat.MPV_FORMAT_DOUBLE)
            mpv.observeProperty("paused-for-cache", MPV.mpvFormat.MPV_FORMAT_FLAG)
            mpv.observeProperty("seeking", MPV.mpvFormat.MPV_FORMAT_FLAG)
            mpv.observeProperty("demuxer-cache-time", MPV.mpvFormat.MPV_FORMAT_DOUBLE)
            mpv.observeProperty("speed", MPV.mpvFormat.MPV_FORMAT_DOUBLE)
            mpv.observeProperty("mute", MPV.mpvFormat.MPV_FORMAT_FLAG)
            mpv.observeProperty("eof-reached", MPV.mpvFormat.MPV_FORMAT_FLAG)
            mpv.observeProperty("height", MPV.mpvFormat.MPV_FORMAT_INT64)
            mpv.observeProperty("sid", MPV.mpvFormat.MPV_FORMAT_STRING)
            mpv.observeProperty("track-list", MPV.mpvFormat.MPV_FORMAT_NONE)

            if (stream.url.isNotEmpty()) {
                Log.d(TAG, "Loading initial stream: ${stream.url}")
                mpv.command("loadfile", stream.url)
                fileLoaded = true
            }

            isPlaying = true
            Log.d(TAG, "MPV initialized successfully")
        } catch (e: Exception) {
            Log.e(TAG, "Error initializing MPV", e)
            CrashReports.recordError(e, "player", streamKind(stream.url))
            error = e.message ?: "mpv failed to start."
            isBuffering = false
        }
    }

    override fun logMessage(prefix: String, level: Int, text: String) {
        Log.d("DogetimeMpv", "[$prefix] ($level) $text")
    }

    fun attachSurface(surface: Surface) {
        Log.d(TAG, "attachSurface: isValid=${surface.isValid}, surfaceAttached=$surfaceAttached, destroyed=$destroyed")
        if (destroyed || !surface.isValid) return
        try {
            mpv.attachSurface(surface)
            mpv.setOptionString("force-window", "yes")
            mpv.setPropertyString("vo", "gpu")
            surfaceAttached = true
            if (!fileLoaded && stream.url.isNotEmpty()) {
                Log.d(TAG, "Loading file in attachSurface: ${stream.url}")
                mpv.command("loadfile", stream.url)
                fileLoaded = true
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to attach surface", e)
            CrashReports.recordError(e, "player", streamKind(stream.url))
            error = e.message ?: "Failed to attach surface."
        }
    }

    fun detachSurface() {
        Log.d(TAG, "detachSurface: surfaceAttached=$surfaceAttached, destroyed=$destroyed")
        if (destroyed || !surfaceAttached) return
        surfaceAttached = false
        try {
            mpv.setPropertyString("vo", "null")
            mpv.setPropertyString("force-window", "no")
            mpv.detachSurface()
        } catch (e: Exception) {
            Log.w(TAG, "Error detaching surface", e)
        }
    }

    fun setFit(fit: VideoFit) {
        try {
            when (fit) {
                VideoFit.Fit -> {
                    mpv.setPropertyDouble("panscan", 0.0)
                    mpv.setPropertyString("video-aspect-override", "-1")
                }
                VideoFit.Fill -> {
                    mpv.setPropertyDouble("panscan", 1.0)
                    mpv.setPropertyString("video-aspect-override", "-1")
                }
                VideoFit.Stretch -> {
                    mpv.setPropertyDouble("panscan", 0.0)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Setting the video fit failed", e)
        }
    }

    fun release() {
        Log.d(TAG, "release: destroyed=$destroyed")
        if (destroyed) return
        try {
            mpv.command("stop")
            detachSurface()
            destroyed = true
            mpv.removeObserver(this)
            mpv.removeLogObserver(this)

            // Destroy asynchronously to avoid libmpv mutex races with network threads
            val instance = mpv
            Thread {
                try {
                    Thread.sleep(300)
                    instance.destroy()
                } catch (e: Exception) {
                    Log.w(TAG, "Destroying mpv failed", e)
                }
            }.start()
        } catch (e: Exception) {
            Log.w(TAG, "Releasing mpv failed", e)
        }
    }

    // ── VideoPlayerController ─────────────────────────────────────────────

    override fun play() {
        if (isEnded) mpv.command("seek", "0", "absolute")
        mpv.setPropertyBoolean("pause", false)
    }

    override fun pause() {
        mpv.setPropertyBoolean("pause", true)
    }

    override fun seekTo(positionMs: Long) {
        mpv.command("seek", (positionMs / 1000.0).toString(), "absolute")
        this.positionMs = positionMs
    }

    override fun setPlaybackSpeed(speed: Float) {
        mpv.setPropertyDouble("speed", speed.toDouble())
    }

    override fun setVolumeMuted(muted: Boolean) {
        mpv.setPropertyBoolean("mute", muted)
        isMuted = muted
    }

    override fun selectQuality(quality: VideoQuality?) {
        val target = quality?.key ?: return
        mpv.command("loadfile", target, "replace", "0", "start=${positionMs / 1000.0}")
        selectedQuality = quality
    }

    override fun selectSubtitleTrack(track: SubtitleTrack?) {
        try {
            if (track == null) {
                mpv.command("set", "sid", "no")
                mpv.command("set", "sub-visibility", "no")
            } else {
                mpv.command("set", "sid", track.id.toString())
                mpv.command("set", "sub-visibility", "yes")
            }
            selectedSubtitleTrack = track
        } catch (e: Exception) {
            Log.w(TAG, "Selecting the subtitle track failed", e)
        }
    }

    override fun selectAudioTrack(track: AudioTrack) {
        try {
            mpv.command("set", "aid", track.id.toString())
            selectedAudioTrack = track
        } catch (e: Exception) {
            Log.w(TAG, "Selecting the audio track failed", e)
        }
    }

    override fun addExternalSubtitle(path: String, title: String, language: String?) {
        try {
            // sub-add <url> [<flags> [<title> [<lang>]]]
            val args = mutableListOf("sub-add", path, "select", title)
            language?.let { args += it }
            mpv.command(*args.toTypedArray())
            mpv.command("set", "sub-visibility", "yes")
            updateTracks()
        } catch (e: Exception) {
            Log.w(TAG, "Adding the subtitle file failed", e)
        }
    }

    private fun updateTracks() {
        try {
            val count = mpv.getPropertyInt("track-list/count") ?: 0
            val subs = mutableListOf<SubtitleTrack>()
            val audio = mutableListOf<AudioTrack>()
            // "sid" and "aid" in mpv are strings ("no", "auto", "1", etc.), not format 4 (INT64).
            var currentSid: Int? = mpv.getPropertyString("sid")?.toIntOrNull()
            var currentAid: Int? = mpv.getPropertyString("aid")?.toIntOrNull()
            for (i in 0 until count) {
                val type = mpv.getPropertyString("track-list/$i/type")
                if (type != "sub" && type != "audio") continue
                val id = mpv.getPropertyInt("track-list/$i/id") ?: (i + 1)
                val title = mpv.getPropertyString("track-list/$i/title").orEmpty()
                val lang = mpv.getPropertyString("track-list/$i/lang")
                val selected = mpv.getPropertyBoolean("track-list/$i/selected") ?: false
                if (type == "sub") {
                    if (selected) currentSid = id
                    subs += SubtitleTrack(id = id, title = title, language = lang)
                } else {
                    if (selected) currentAid = id
                    audio += AudioTrack(
                        id = id,
                        title = title,
                        language = lang,
                        codec = mpv.getPropertyString("track-list/$i/codec"),
                        channels = mpv.getPropertyInt("track-list/$i/demux-channel-count"),
                    )
                }
            }
            subtitleTracks = subs
            selectedSubtitleTrack = subs.find { it.id == currentSid }
            audioTracks = audio
            selectedAudioTrack = audio.find { it.id == currentAid }
        } catch (e: Exception) {
            Log.w(TAG, "Reading the tracks failed", e)
        }
    }

    // ── MPV.EventObserver ─────────────────────────────────────────────────

    override fun eventProperty(property: String) {
        if (property == "track-list") {
            onUi { updateTracks() }
        }
    }

    override fun eventProperty(property: String, value: Boolean) {
        onUi {
            Log.d(TAG, "eventProperty boolean: $property = $value")
            when (property) {
                "pause" -> isPlaying = !value
                "paused-for-cache" -> { pausedForCache = value; updateBuffering() }
                "seeking" -> { seeking = value; updateBuffering() }
                "mute" -> isMuted = value
                "eof-reached" -> isEnded = value
            }
        }
    }

    override fun eventProperty(property: String, value: Long) {
        onUi {
            Log.d(TAG, "eventProperty long: $property = $value")
            when (property) {
                "height" -> videoHeight = value.toInt()
            }
        }
    }

    override fun eventProperty(property: String, value: Double) {
        onUi {
            when (property) {
                "time-pos" -> {
                    positionMs = (value * 1000).toLong()
                    if (!started) {
                        Log.d(TAG, "First time-pos: $value -> setting started = true")
                        started = true
                        updateBuffering()
                    }
                }
                "duration" -> durationMs = (value * 1000).toLong()
                "demuxer-cache-time" -> bufferedMs = (value * 1000).toLong()
                "speed" -> speed = value.toFloat()
            }
        }
    }

    override fun eventProperty(property: String, value: String) {
        onUi {
            Log.d(TAG, "eventProperty string: $property = $value")
            if (property == "sid") {
                val currentSid = value.toIntOrNull()
                selectedSubtitleTrack = subtitleTracks.find { it.id == currentSid }
            }
        }
    }

    override fun eventProperty(property: String, value: MPVNode) {}

    override fun event(eventId: Int, data: MPVNode) {
        onUi {
            Log.d(TAG, "event: $eventId")
            when (eventId) {
                MPV.mpvEvent.MPV_EVENT_FILE_LOADED -> {
                    Log.d(TAG, "MPV_EVENT_FILE_LOADED")
                    started = true
                    updateTracks()
                    updateBuffering()
                }
                MPV.mpvEvent.MPV_EVENT_PLAYBACK_RESTART -> {
                    Log.d(TAG, "MPV_EVENT_PLAYBACK_RESTART")
                    started = true
                    updateTracks()
                    updateBuffering()
                }
                MPV.mpvEvent.MPV_EVENT_END_FILE -> {
                    Log.d(TAG, "MPV_EVENT_END_FILE")
                    isEnded = true
                    isBuffering = false
                }
            }
        }
    }

    private fun updateBuffering() {
        if (error == null) isBuffering = !started || pausedForCache || seeking
    }
}

@Composable
actual fun rememberVideoPlayerController(stream: CapturedStream, title: String): VideoPlayerController {
    val context = LocalContext.current
    val controller = remember(stream) {
        MpvAndroidPlayerController(context.applicationContext, stream, title)
    }
    DisposableEffect(controller) {
        onDispose { controller.release() }
    }
    LaunchedEffect(controller) {
        if (isHlsPlaylist(stream.url)) {
            val list = fetchHlsQualities(stream)
            controller.setAvailableQualities(list)
        }
    }
    return controller
}

internal class CallbackSurfaceView(context: Context) : SurfaceView(context), SurfaceHolder.Callback {
    var boundController: MpvAndroidPlayerController? = null
        set(value) {
            if (field != value) {
                field?.detachSurface()
                field = value
                if (value != null && holder.surface.isValid) {
                    value.attachSurface(holder.surface)
                }
            }
        }

    init {
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )
        holder.addCallback(this)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        Log.d(TAG, "surfaceCreated: surface=${holder.surface}")
        if (holder.surface.isValid) {
            boundController?.attachSurface(holder.surface)
        }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        Log.d(TAG, "surfaceChanged: ${width}x${height}, format=$format")
        boundController?.mpv?.setPropertyString("android-surface-size", "${width}x$height")
        if (holder.surface.isValid && boundController?.surfaceAttached != true) {
            boundController?.attachSurface(holder.surface)
        }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        Log.d(TAG, "surfaceDestroyed")
        boundController?.detachSurface()
    }
}

@Composable
actual fun VideoSurface(controller: VideoPlayerController, fit: VideoFit, modifier: Modifier) {
    val mpvController = controller as MpvAndroidPlayerController
    LaunchedEffect(fit) {
        mpvController.setFit(fit)
    }
    AndroidView(
        factory = { context ->
            CallbackSurfaceView(context).apply {
                boundController = mpvController
            }
        },
        update = { view ->
            view.boundController = mpvController
        },
        onReset = { view ->
            view.boundController = null
        },
        modifier = modifier,
    )
}

/** The player always fills the screen on phones. */
@Composable
actual fun rememberFullscreenController(): FullscreenController? = null

@Composable
actual fun PlayerSystemUiEffect() {
    val view = LocalView.current
    val activity = LocalContext.current.findActivity() ?: return
    DisposableEffect(activity) {
        val insets = WindowCompat.getInsetsController(activity.window, view)
        val previousOrientation = activity.requestedOrientation
        insets.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        insets.hide(WindowInsetsCompat.Type.systemBars())
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        view.keepScreenOn = true
        onDispose {
            insets.show(WindowInsetsCompat.Type.systemBars())
            activity.requestedOrientation = previousOrientation
            view.keepScreenOn = false
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

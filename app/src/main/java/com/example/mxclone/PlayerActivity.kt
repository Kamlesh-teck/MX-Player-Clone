package com.example.mxclone

import android.annotation.SuppressLint
import android.app.PictureInPictureParams
import android.content.Context
import android.content.pm.ActivityInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Rational
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import java.util.Locale
import kotlin.math.abs

@OptIn(UnstableApi::class)
class PlayerActivity : AppCompatActivity() {

    private var player: ExoPlayer? = null
    private lateinit var prefs: AppPrefs
    private lateinit var playerView: PlayerView
    private lateinit var nightModeOverlay: View
    private lateinit var tvGestureInfo: TextView
    private lateinit var topButtonsLayout: HorizontalScrollView
    private lateinit var btnUnlock: Button
    private lateinit var btnAspect: Button
    private lateinit var btnSpeed: Button
    private lateinit var btnMute: Button
    private lateinit var audioManager: AudioManager

    private var videoUris: ArrayList<String> = arrayListOf()
    private var videoTitles: ArrayList<String> = arrayListOf()
    private var currentIndex = 0
    private var resizeModeIndex = 0

    // New Feature States
    private var isLocked = false
    private var isMuted = false
    private var isLandscape = true
    private var isNightMode = false
    private var isMirrored = false
    private var isLooping = false
    private var isBackgroundPlay = false
    private var speedIndex = 2 // 1.0x
    private val speeds = floatArrayOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

    // AB Repeat & Sleep Timer
    private var pointA = -1L
    private var pointB = -1L
    private val handler = Handler(Looper.getMainLooper())
    private var sleepRunnable: Runnable? = null
    private val abRepeatRunnable = object : Runnable {
        override fun run() {
            player?.let { exo ->
                if (pointA >= 0 && pointB > pointA && exo.currentPosition >= pointB) {
                    exo.seekTo(pointA)
                }
            }
            handler.postDelayed(this, 400)
        }
    }

    private val pickSubtitleLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { subUri ->
        subUri?.let { attachExternalSubtitle(it) }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_player)

        prefs = AppPrefs(this)
        playerView = findViewById(R.id.playerView)
        nightModeOverlay = findViewById(R.id.nightModeOverlay)
        tvGestureInfo = findViewById(R.id.tvGestureInfo)
        topButtonsLayout = findViewById(R.id.topButtonsLayout)
        btnUnlock = findViewById(R.id.btnUnlock)
        btnAspect = findViewById(R.id.btnAspect)
        btnSpeed = findViewById(R.id.btnSpeed)
        btnMute = findViewById(R.id.btnMute)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager

        hideSystemUI()

        if (prefs.rememberBrightness && prefs.savedBrightness > 0f) {
            val lp = window.attributes
            lp.screenBrightness = prefs.savedBrightness
            window.attributes = lp
        }

        if (prefs.rememberAspectRatio) {
            resizeModeIndex = prefs.savedAspectRatio
            applyAspectRatio(resizeModeIndex)
        }

        playerView.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { visibility ->
            if (!isLocked) {
                topButtonsLayout.visibility = visibility
            }
        })

        videoUris = intent.getStringArrayListExtra("VIDEO_URIS") ?: arrayListOf()
        videoTitles = intent.getStringArrayListExtra("VIDEO_TITLES") ?: arrayListOf()
        currentIndex = intent.getIntExtra("VIDEO_INDEX", 0)

        if (videoUris.isEmpty()) {
            val singleUri = intent.getStringExtra("VIDEO_URI") ?: return
            videoUris.add(singleUri)
            videoTitles.add(intent.getStringExtra("VIDEO_TITLE") ?: "Video")
            currentIndex = 0
        }

        player = ExoPlayer.Builder(this).build().also {
            playerView.player = it
        }
        playVideoAt(currentIndex)
        handler.post(abRepeatRunnable)

        setupControlButtons()
        setupGestures()
    }

    private fun setupControlButtons() {
        findViewById<Button>(R.id.btnLock).setOnClickListener { setScreenLock(true) }
        btnUnlock.setOnClickListener { setScreenLock(false) }

        findViewById<Button>(R.id.btnPrevVideo).setOnClickListener {
            if (videoUris.size > 1) {
                currentIndex = if (currentIndex - 1 < 0) videoUris.size - 1 else currentIndex - 1
                playVideoAt(currentIndex)
            } else {
                Toast.makeText(this, "Koi pichhla video nahi hai", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<Button>(R.id.btnNextVideo).setOnClickListener {
            if (videoUris.size > 1) {
                currentIndex = (currentIndex + 1) % videoUris.size
                playVideoAt(currentIndex)
            } else {
                Toast.makeText(this, "Koi agla video nahi hai", Toast.LENGTH_SHORT).show()
            }
        }

        btnSpeed.setOnClickListener {
            speedIndex = (speedIndex + 1) % speeds.size
            val spd = speeds[speedIndex]
            player?.playbackParameters = PlaybackParameters(spd)
            btnSpeed.text = "${spd}x"
            showIndicator("Speed: ${spd}x")
        }

        findViewById<Button>(R.id.btnAudioTrack).setOnClickListener { showAudioTrackDialog() }
        findViewById<Button>(R.id.btnSubtitle).setOnClickListener { showSubtitleDialog() }

        btnMute.setOnClickListener {
            isMuted = !isMuted
            player?.volume = if (isMuted) 0f else 1f
            btnMute.text = if (isMuted) "🔇" else "🔊"
            showIndicator(if (isMuted) "Muted" else "Unmuted")
        }

        findViewById<Button>(R.id.btnRotate).setOnClickListener {
            isLandscape = !isLandscape
            requestedOrientation = if (isLandscape) {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            } else {
                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
        }

        btnAspect.setOnClickListener {
            resizeModeIndex = (resizeModeIndex + 1) % 3
            applyAspectRatio(resizeModeIndex)
            if (prefs.rememberAspectRatio) prefs.savedAspectRatio = resizeModeIndex
        }

        findViewById<Button>(R.id.btnPip).setOnClickListener { enterPipMode() }
        findViewById<Button>(R.id.btnMore).setOnClickListener { showMoreMenuDialog() }
    }

    private fun setScreenLock(lock: Boolean) {
        isLocked = lock
        if (lock) {
            playerView.useController = false
            topButtonsLayout.visibility = View.GONE
            btnUnlock.visibility = View.VISIBLE
            showIndicator("Screen Locked")
        } else {
            playerView.useController = true
            playerView.showController()
            topButtonsLayout.visibility = View.VISIBLE
            btnUnlock.visibility = View.GONE
            showIndicator("Screen Unlocked")
        }
    }

    private fun showMoreMenuDialog() {
        val abStatus = when {
            pointA < 0 -> "Set Point A"
            pointB < 0 -> "Set Point B"
            else -> "Clear AB Repeat"
        }
        val items = arrayOf(
            "Night Mode: ${if (isNightMode) "ON" else "OFF"}",
            "Sleep Timer",
            "AB Repeat ($abStatus)",
            "Mirror (Flip Video): ${if (isMirrored) "ON" else "OFF"}",
            "Loop Video: ${if (isLooping) "ON" else "OFF"}",
            "Background Play: ${if (isBackgroundPlay) "ON" else "OFF"}"
        )

        AlertDialog.Builder(this)
            .setTitle("Player Options")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> {
                        isNightMode = !isNightMode
                        nightModeOverlay.visibility = if (isNightMode) View.VISIBLE else View.GONE
                    }
                    1 -> showSleepTimerDialog()
                    2 -> handleAbRepeat()
                    3 -> {
                        isMirrored = !isMirrored
                        playerView.videoSurfaceView?.scaleX = if (isMirrored) -1f else 1f
                        Toast.makeText(this, if (isMirrored) "Mirror ON" else "Mirror OFF", Toast.LENGTH_SHORT).show()
                    }
                    4 -> {
                        isLooping = !isLooping
                        player?.repeatMode = if (isLooping) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
                        Toast.makeText(this, if (isLooping) "Loop ON" else "Loop OFF", Toast.LENGTH_SHORT).show()
                    }
                    5 -> {
                        isBackgroundPlay = !isBackgroundPlay
                        Toast.makeText(this, if (isBackgroundPlay) "Background Play ON" else "Background Play OFF", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .show()
    }

    private fun handleAbRepeat() {
        val pos = player?.currentPosition ?: return
        when {
            pointA < 0 -> {
                pointA = pos
                Toast.makeText(this, "Point A set at ${formatTime(pos)}", Toast.LENGTH_SHORT).show()
            }
            pointB < 0 -> {
                if (pos > pointA) {
                    pointB = pos
                    Toast.makeText(this, "AB Repeat ON (${formatTime(pointA)} - ${formatTime(pointB)})", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "Point B, Point A ke baad hona chahiye", Toast.LENGTH_SHORT).show()
                }
            }
            else -> {
                pointA = -1L
                pointB = -1L
                Toast.makeText(this, "AB Repeat Cleared", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showSleepTimerDialog() {
        val options = arrayOf("Off", "15 Minutes", "30 Minutes", "60 Minutes")
        val mins = intArrayOf(0, 15, 30, 60)
        AlertDialog.Builder(this)
            .setTitle("Sleep Timer")
            .setItems(options) { _, which ->
                sleepRunnable?.let { handler.removeCallbacks(it) }
                val m = mins[which]
                if (m > 0) {
                    sleepRunnable = Runnable {
                        player?.pause()
                        Toast.makeText(this, "Sleep Timer: Video paused", Toast.LENGTH_LONG).show()
                    }
                    handler.postDelayed(sleepRunnable!!, m * 60 * 1000L)
                    Toast.makeText(this, "Timer set: $m min", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "Sleep Timer Off", Toast.LENGTH_SHORT).show()
                }
            }
            .show()
    }

    private fun showAudioTrackDialog() {
        val exo = player ?: return
        val audioOptions = ArrayList<String>()
        val trackOverrides = ArrayList<TrackSelectionOverride>()
        var selectedIndex = 0

        for (group in exo.currentTracks.groups) {
            if (group.type == C.TRACK_TYPE_AUDIO) {
                for (i in 0 until group.length) {
                    if (group.isTrackSupported(i)) {
                        val format = group.getTrackFormat(i)
                        val lang = format.language?.let { Locale.forLanguageTag(it).displayLanguage } ?: ""
                        val label = format.label ?: ""
                        val title = when {
                            label.isNotEmpty() && lang.isNotEmpty() -> "$label ($lang)"
                            label.isNotEmpty() -> label
                            lang.isNotEmpty() -> lang
                            else -> "Audio Track ${audioOptions.size + 1}"
                        }
                        if (group.isTrackSelected(i)) selectedIndex = audioOptions.size
                        audioOptions.add(title)
                        trackOverrides.add(TrackSelectionOverride(group.mediaTrackGroup, listOf(i)))
                    }
                }
            }
        }

        if (audioOptions.isEmpty()) {
            Toast.makeText(this, "Koi extra audio track nahi hai", Toast.LENGTH_SHORT).show()
            return
        }

        AlertDialog.Builder(this)
            .setTitle("Select Audio Track")
            .setSingleChoiceItems(audioOptions.toTypedArray(), selectedIndex) { dialog, which ->
                exo.trackSelectionParameters = exo.trackSelectionParameters
                    .buildUpon()
                    .setOverrideForType(trackOverrides[which])
                    .build()
                Toast.makeText(this, "Audio: ${audioOptions[which]}", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
            .show()
    }

    private fun playVideoAt(index: Int) {
        if (index !in videoUris.indices) return
        pointA = -1L
        pointB = -1L
        val uriStr = videoUris[index]
        val title = videoTitles.getOrElse(index) { "Video" }
        prefs.lastVideoUri = uriStr
        prefs.lastVideoTitle = title

        player?.let { exo ->
            exo.setMediaItem(MediaItem.fromUri(Uri.parse(uriStr)))
            exo.prepare()
            exo.playWhenReady = true
        }
        showIndicator(title)
        tvGestureInfo.postDelayed({ tvGestureInfo.visibility = View.GONE }, 1500)
    }

    private fun showSubtitleDialog() {
        val exo = player ?: return
        val options = ArrayList<String>()
        val overrides = ArrayList<TrackSelectionOverride?>()

        options.add("Off (Subtitle Band Karein)")
        overrides.add(null)
        options.add("📁 Load External Subtitle (.srt / .vtt)")
        overrides.add(null)

        for (group in exo.currentTracks.groups) {
            if (group.type == C.TRACK_TYPE_TEXT) {
                for (i in 0 until group.length) {
                    if (group.isTrackSupported(i)) {
                        val format = group.getTrackFormat(i)
                        val lang = format.language?.let { Locale.forLanguageTag(it).displayLanguage } ?: ""
                        val label = format.label ?: ""
                        val title = label.ifEmpty { lang.ifEmpty { "Subtitle ${options.size - 1}" } }
                        options.add(title)
                        overrides.add(TrackSelectionOverride(group.mediaTrackGroup, listOf(i)))
                    }
                }
            }
        }

        AlertDialog.Builder(this)
            .setTitle("Subtitles")
            .setItems(options.toTypedArray()) { dialog, which ->
                when (which) {
                    0 -> {
                        exo.trackSelectionParameters = exo.trackSelectionParameters
                            .buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
                        Toast.makeText(this, "Subtitles Off", Toast.LENGTH_SHORT).show()
                    }
                    1 -> pickSubtitleLauncher.launch(arrayOf("*/*"))
                    else -> {
                        val override = overrides[which] ?: return@setItems
                        exo.trackSelectionParameters = exo.trackSelectionParameters
                            .buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                            .setOverrideForType(override).build()
                        Toast.makeText(this, "Subtitle: ${options[which]}", Toast.LENGTH_SHORT).show()
                    }
                }
                dialog.dismiss()
            }
            .show()
    }

    private fun attachExternalSubtitle(subUri: Uri) {
        val exo = player ?: return
        val currentUri = videoUris.getOrNull(currentIndex) ?: return
        val currentPos = exo.currentPosition
        val mimeType = if (subUri.toString().endsWith(".vtt", true)) MimeTypes.TEXT_VTT else MimeTypes.APPLICATION_SUBRIP

        val subtitleConfig = MediaItem.SubtitleConfiguration.Builder(subUri)
            .setMimeType(mimeType).setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build()
        val mediaItem = MediaItem.Builder()
            .setUri(Uri.parse(currentUri)).setSubtitleConfigurations(listOf(subtitleConfig)).build()

        exo.trackSelectionParameters = exo.trackSelectionParameters
            .buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).build()
        exo.setMediaItem(mediaItem)
        exo.prepare()
        exo.seekTo(currentPos)
        exo.playWhenReady = true
        Toast.makeText(this, "External subtitle load ho gaya!", Toast.LENGTH_SHORT).show()
    }

    private fun applyAspectRatio(mode: Int) {
        when (mode) {
            0 -> {
                playerView.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                btnAspect.text = "Fit"
            }
            1 -> {
                playerView.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                btnAspect.text = "Zoom"
            }
            2 -> {
                playerView.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FILL
                btnAspect.text = "Fill"
            }
        }
    }

    private fun enterPipMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            playerView.post {
                try {
                    val params = PictureInPictureParams.Builder()
                        .setAspectRatio(Rational(16, 9)).build()
                    enterPictureInPictureMode(params)
                } catch (_: Exception) {}
            }
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (prefs.autoPip && player?.isPlaying == true) enterPipMode()
    }

    private fun hideSystemUI() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, playerView).let { controller ->
            controller.hide(WindowInsetsCompat.Type.systemBars())
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemUI()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupGestures() {
        val gestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (isLocked || !prefs.gestureControl) return false
                val seekMs = prefs.seekSeconds * 1000L
                val screenWidth = playerView.width
                player?.let {
                    if (e.x < screenWidth / 2) {
                        it.seekTo((it.currentPosition - seekMs).coerceAtLeast(0))
                        showIndicator("-${prefs.seekSeconds}s")
                    } else {
                        it.seekTo(it.currentPosition + seekMs)
                        showIndicator("+${prefs.seekSeconds}s")
                    }
                }
                return true
            }

            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
                if (isLocked || !prefs.gestureControl || e1 == null) return false
                if (abs(distanceY) > abs(distanceX)) {
                    val screenWidth = playerView.width
                    val deltaPercent = distanceY / playerView.height
                    if (e1.x < screenWidth / 2) adjustBrightness(deltaPercent) else adjustVolume(deltaPercent)
                    return true
                } else {
                    player?.let { exo ->
                        val duration = exo.duration
                        if (duration > 0) {
                            val seekDelta = (-distanceX * 150).toLong()
                            val newPos = (exo.currentPosition + seekDelta).coerceIn(0, duration)
                            exo.seekTo(newPos)
                            showIndicator("${formatTime(newPos)} / ${formatTime(duration)}")
                        }
                    }
                    return true
                }
            }
        })

        playerView.setOnTouchListener { _, event ->
            if (isLocked) return@setOnTouchListener true
            gestureDetector.onTouchEvent(event)
            if (event.action == MotionEvent.ACTION_UP) {
                tvGestureInfo.postDelayed({ tvGestureInfo.visibility = View.GONE }, 600)
            }
            false
        }
    }

    private fun adjustBrightness(delta: Float) {
        val lp = window.attributes
        var brightness = if (lp.screenBrightness < 0) 0.5f else lp.screenBrightness
        brightness = (brightness + delta).coerceIn(0.01f, 1.0f)
        lp.screenBrightness = brightness
        window.attributes = lp
        if (prefs.rememberBrightness) prefs.savedBrightness = brightness
        showIndicator("Brightness: ${(brightness * 100).toInt()}%")
    }

    private fun adjustVolume(delta: Float) {
        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val curVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        val change = if (delta > 0) 1 else -1
        val newVol = (curVol + change).coerceIn(0, maxVol)
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, newVol, 0)
        val percent = ((newVol.toFloat() / maxVol) * 100).toInt()
        showIndicator("Volume: $percent%")
    }

    private fun formatTime(ms: Long): String {
        val totalSeconds = ms / 1000
        val seconds = totalSeconds % 60
        val minutes = (totalSeconds / 60) % 60
        val hours = totalSeconds / 3600
        return if (hours > 0) String.format(Locale.getDefault(), "%02d:%02d:%02d", hours, minutes, seconds)
        else String.format(Locale.getDefault(), "%02d:%02d", minutes, seconds)
    }

    private fun showIndicator(text: String) {
        tvGestureInfo.text = text
        tvGestureInfo.visibility = View.VISIBLE
    }

    override fun onStop() {
        super.onStop()
        if (!isInPictureInPictureMode && !isBackgroundPlay) {
            player?.pause()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacks(abRepeatRunnable)
        sleepRunnable?.let { handler.removeCallbacks(it) }
        player?.release()
        player = null
    }
}

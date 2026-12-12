package com.example.mxclone

import android.annotation.SuppressLint
import android.app.PictureInPictureParams
import android.content.Context
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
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
    private lateinit var tvGestureInfo: TextView
    private lateinit var topButtonsLayout: LinearLayout
    private lateinit var btnAspect: Button
    private lateinit var audioManager: AudioManager

    private var videoUris: ArrayList<String> = arrayListOf()
    private var videoTitles: ArrayList<String> = arrayListOf()
    private var currentIndex = 0
    private var resizeModeIndex = 0

    // External .srt / .vtt subtitle file picker
    private val pickSubtitleLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { subUri ->
        subUri?.let { attachExternalSubtitle(it) }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_player)

        prefs = AppPrefs(this)
        playerView = findViewById(R.id.playerView)
        tvGestureInfo = findViewById(R.id.tvGestureInfo)
        topButtonsLayout = findViewById(R.id.topButtonsLayout)
        btnAspect = findViewById(R.id.btnAspect)
        val btnPip = findViewById<Button>(R.id.btnPip)
        val btnPrev = findViewById<Button>(R.id.btnPrevVideo)
        val btnNext = findViewById<Button>(R.id.btnNextVideo)
        val btnSub = findViewById<Button>(R.id.btnSubtitle)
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
            topButtonsLayout.visibility = visibility
        })

        // Video list aur index receive karein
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

        btnPrev.setOnClickListener {
            if (videoUris.size > 1) {
                currentIndex = if (currentIndex - 1 < 0) videoUris.size - 1 else currentIndex - 1
                playVideoAt(currentIndex)
            } else {
                Toast.makeText(this, "Koi pichhla video nahi hai", Toast.LENGTH_SHORT).show()
            }
        }

        btnNext.setOnClickListener {
            if (videoUris.size > 1) {
                currentIndex = (currentIndex + 1) % videoUris.size
                playVideoAt(currentIndex)
            } else {
                Toast.makeText(this, "Koi agla video nahi hai", Toast.LENGTH_SHORT).show()
            }
        }

        btnSub.setOnClickListener { showSubtitleDialog() }

        btnAspect.setOnClickListener {
            resizeModeIndex = (resizeModeIndex + 1) % 3
            applyAspectRatio(resizeModeIndex)
            if (prefs.rememberAspectRatio) {
                prefs.savedAspectRatio = resizeModeIndex
            }
        }

        btnPip.setOnClickListener { enterPipMode() }

        setupGestures()
    }

    private fun playVideoAt(index: Int) {
        if (index !in videoUris.indices) return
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
                        val title = when {
                            label.isNotEmpty() -> label
                            lang.isNotEmpty() -> lang
                            else -> "Subtitle ${options.size - 1}"
                        }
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
                            .buildUpon()
                            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                            .build()
                        Toast.makeText(this, "Subtitles Off", Toast.LENGTH_SHORT).show()
                    }
                    1 -> {
                        pickSubtitleLauncher.launch(arrayOf("*/*"))
                    }
                    else -> {
                        val override = overrides[which] ?: return@setItems
                        exo.trackSelectionParameters = exo.trackSelectionParameters
                            .buildUpon()
                            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                            .setOverrideForType(override)
                            .build()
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
        val mimeType = if (subUri.toString().endsWith(".vtt", true)) {
            MimeTypes.TEXT_VTT
        } else {
            MimeTypes.APPLICATION_SUBRIP
        }

        val subtitleConfig = MediaItem.SubtitleConfiguration.Builder(subUri)
            .setMimeType(mimeType)
            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
            .build()

        val mediaItem = MediaItem.Builder()
            .setUri(Uri.parse(currentUri))
            .setSubtitleConfigurations(listOf(subtitleConfig))
            .build()

        exo.trackSelectionParameters = exo.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .build()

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
                btnAspect.text = "Stretch"
            }
        }
    }

    private fun enterPipMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val params = PictureInPictureParams.Builder()
                .setAspectRatio(Rational(16, 9))
                .build()
            enterPictureInPictureMode(params)
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (prefs.autoPip && player?.isPlaying == true) {
            enterPipMode()
        }
    }

    private fun hideSystemUI() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, playerView).let { controller ->
            controller.hide(WindowInsetsCompat.Type.systemBars())
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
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
                if (!prefs.gestureControl) return false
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

            override fun onScroll(
                e1: MotionEvent?,
                e2: MotionEvent,
                distanceX: Float,
                distanceY: Float
            ): Boolean {
                if (!prefs.gestureControl || e1 == null) return false

                if (abs(distanceY) > abs(distanceX)) {
                    val screenWidth = playerView.width
                    val deltaPercent = distanceY / playerView.height
                    if (e1.x < screenWidth / 2) {
                        adjustBrightness(deltaPercent)
                    } else {
                        adjustVolume(deltaPercent)
                    }
                    return true
                } else {
                    player?.let { exoPlayer ->
                        val duration = exoPlayer.duration
                        if (duration > 0) {
                            val seekDelta = (-distanceX * 150).toLong()
                            val newPosition = (exoPlayer.currentPosition + seekDelta).coerceIn(0, duration)
                            exoPlayer.seekTo(newPosition)
                            showIndicator("${formatTime(newPosition)} / ${formatTime(duration)}")
                        }
                    }
                    return true
                }
            }
        })

        playerView.setOnTouchListener { _, event ->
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
        if (prefs.rememberBrightness) {
            prefs.savedBrightness = brightness
        }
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
        return if (hours > 0) {
            String.format(Locale.getDefault(), "%02d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.getDefault(), "%02d:%02d", minutes, seconds)
        }
    }

    private fun showIndicator(text: String) {
        tvGestureInfo.text = text
        tvGestureInfo.visibility = View.VISIBLE
    }

    override fun onStop() {
        super.onStop()
        if (!isInPictureInPictureMode) {
            player?.pause()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        player?.release()
        player = null
    }
}

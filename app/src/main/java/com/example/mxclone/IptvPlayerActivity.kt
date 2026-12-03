package com.example.mxclone

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.media.AudioManager
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.view.GestureDetector
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil.load
import kotlinx.coroutines.*
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.abs

class IptvPlayerActivity : AppCompatActivity() {

    private var player: ExoPlayer? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private lateinit var storage: IptvStorage
    private lateinit var prefs: AppPrefs
    private lateinit var audioManager: AudioManager

    private lateinit var playerView: PlayerView
    private lateinit var playerContainer: FrameLayout
    private lateinit var controlsPanel: LinearLayout
    private lateinit var nextListContainer: LinearLayout
    private lateinit var tvErrorMsg: TextView
    private lateinit var tvIptvGestureInfo: TextView
    private lateinit var tvPlayingTitle: TextView
    private lateinit var tvListHeader: TextView
    private lateinit var btnPlayPause: Button
    private lateinit var btnRecord: Button
    private lateinit var btnBoost: Button
    private lateinit var btnFav: Button
    private lateinit var lvNext10: ListView

    private var currentIndex = 0
    private var boostLevel = 0 // 0=100%, 1=150%, 2=200%
    private var isFullscreen = false
    private var isRecording = false
    private var recordingJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_iptv_player)

        storage = IptvStorage(this)
        prefs = AppPrefs(this)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        currentIndex = intent.getIntExtra("CHANNEL_INDEX", 0)

        playerView = findViewById(R.id.iptvPlayerView)
        playerContainer = findViewById(R.id.playerContainer)
        controlsPanel = findViewById(R.id.controlsPanel)
        nextListContainer = findViewById(R.id.nextListContainer)
        tvErrorMsg = findViewById(R.id.tvErrorMsg)
        tvIptvGestureInfo = findViewById(R.id.tvIptvGestureInfo)
        tvPlayingTitle = findViewById(R.id.tvPlayingTitle)
        tvListHeader = findViewById(R.id.tvListHeader)
        btnPlayPause = findViewById(R.id.btnPlayPause)
        btnRecord = findViewById(R.id.btnRecord)
        btnBoost = findViewById(R.id.btnBoost)
        btnFav = findViewById(R.id.btnFav)
        lvNext10 = findViewById(R.id.lvNext10)

        setupPlayer()
        setupButtons()
        setupFullscreenGestures()
        playChannelAt(currentIndex)
    }

    @OptIn(UnstableApi::class)
    private fun setupPlayer() {
        player = ExoPlayer.Builder(this).build().also { exo ->
            playerView.player = exo
            exo.addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    tvErrorMsg.text = "Channel nahi chal raha hai!\n(${error.errorCodeName})"
                    tvErrorMsg.visibility = View.VISIBLE
                }

                override fun onPlaybackStateChanged(state: Int) {
                    if (state == Player.STATE_READY) {
                        tvErrorMsg.visibility = View.GONE
                        attachLoudnessEnhancer(exo.audioSessionId)
                    }
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    btnPlayPause.text = if (isPlaying) "⏸ Pause" else "▶ Play"
                }
            })
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupFullscreenGestures() {
        val gestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onScroll(
                e1: MotionEvent?,
                e2: MotionEvent,
                distanceX: Float,
                distanceY: Float
            ): Boolean {
                // Fullscreen par Brightness (Left) aur Volume (Right) gestures
                if (!isFullscreen || !prefs.gestureControl || e1 == null) return false

                if (abs(distanceY) > abs(distanceX)) {
                    val screenWidth = playerView.width
                    val deltaPercent = distanceY / playerView.height
                    if (e1.x < screenWidth / 2) {
                        adjustBrightness(deltaPercent)
                    } else {
                        adjustVolume(deltaPercent)
                    }
                    return true
                }
                return false
            }
        })

        playerView.setOnTouchListener { _, event ->
            gestureDetector.onTouchEvent(event)
            if (event.action == MotionEvent.ACTION_UP) {
                tvIptvGestureInfo.postDelayed({ tvIptvGestureInfo.visibility = View.GONE }, 600)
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
        showGestureIndicator("Brightness: ${(brightness * 100).toInt()}%")
    }

    private fun adjustVolume(delta: Float) {
        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val curVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        val change = if (delta > 0) 1 else -1
        val newVol = (curVol + change).coerceIn(0, maxVol)
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, newVol, 0)
        val percent = ((newVol.toFloat() / maxVol) * 100).toInt()
        showGestureIndicator("Volume: $percent%")
    }

    private fun showGestureIndicator(text: String) {
        tvIptvGestureInfo.text = text
        tvIptvGestureInfo.visibility = View.VISIBLE
    }

    private fun toggleSystemUI(hide: Boolean) {
        WindowCompat.setDecorFitsSystemWindows(window, !hide)
        val controller = WindowInsetsControllerCompat(window, playerView)
        if (hide) {
            controller.hide(WindowInsetsCompat.Type.systemBars())
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun attachLoudnessEnhancer(sessionId: Int) {
        if (sessionId == 0) return
        try {
            loudnessEnhancer?.release()
            loudnessEnhancer = LoudnessEnhancer(sessionId).apply {
                applyBoostGain(this)
                enabled = boostLevel > 0
            }
        } catch (_: Exception) {}
    }

    private fun applyBoostGain(enhancer: LoudnessEnhancer?) {
        val gainMb = when (boostLevel) {
            1 -> 750   // ~150%
            2 -> 1500  // ~200%
            else -> 0  // 100%
        }
        try {
            enhancer?.setTargetGain(gainMb)
            enhancer?.enabled = boostLevel > 0
        } catch (_: Exception) {}
    }

    private fun setupButtons() {
        findViewById<Button>(R.id.btnPrevCh).setOnClickListener {
            val total = IptvManager.activeChannels.size
            if (total > 0) {
                currentIndex = if (currentIndex - 1 < 0) total - 1 else currentIndex - 1
                playChannelAt(currentIndex)
            }
        }

        findViewById<Button>(R.id.btnNextCh).setOnClickListener {
            val total = IptvManager.activeChannels.size
            if (total > 0) {
                currentIndex = (currentIndex + 1) % total
                playChannelAt(currentIndex)
            }
        }

        btnPlayPause.setOnClickListener {
            player?.let { if (it.isPlaying) it.pause() else it.play() }
        }

        btnBoost.setOnClickListener {
            boostLevel = (boostLevel + 1) % 3
            btnBoost.text = when (boostLevel) {
                1 -> "Vol: 150%"
                2 -> "Vol: 200%"
                else -> "Vol: 100%"
            }
            applyBoostGain(loudnessEnhancer)
        }

        btnRecord.setOnClickListener {
            if (isRecording) stopRecording() else startRecording()
        }

        btnFav.setOnClickListener {
            val ch = IptvManager.activeChannels.getOrNull(currentIndex) ?: return@setOnClickListener
            val added = storage.toggleFavorite(ch)
            btnFav.text = if (added) "★ Fav" else "☆ Fav"
            Toast.makeText(this, if (added) "Favorite mein save hua" else "Favorite se hataya", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btnFull).setOnClickListener {
            isFullscreen = !isFullscreen
            if (isFullscreen) {
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                nextListContainer.visibility = View.GONE
                toggleSystemUI(true)
                playerContainer.layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
                )
            } else {
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                nextListContainer.visibility = View.VISIBLE
                toggleSystemUI(false)
                val heightPx = (240 * resources.displayMetrics.density).toInt()
                playerContainer.layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, heightPx
                )
            }
        }
    }

    private fun playChannelAt(index: Int) {
        val channels = IptvManager.activeChannels
        if (channels.isEmpty() || index !in channels.indices) return
        stopRecording()

        val ch = channels[index]
        tvPlayingTitle.text = ch.name
        tvErrorMsg.visibility = View.GONE
        btnFav.text = if (storage.isFavorite(ch.url)) "★ Fav" else "☆ Fav"

        player?.let {
            it.setMediaItem(MediaItem.fromUri(Uri.parse(ch.url)))
            it.prepare()
            it.playWhenReady = true
        }
        updateAllChannelsList()
    }

    // 10 channel ki limit hata di gayi hai - ab saare channels scroll honge
    private fun updateAllChannelsList() {
        val channels = IptvManager.activeChannels
        if (channels.size <= 1) return

        val nextItems = ArrayList<Pair<Int, IptvChannel>>()
        for (i in 1 until channels.size) {
            val idx = (currentIndex + i) % channels.size
            nextItems.add(idx to channels[idx])
        }

        tvListHeader.text = "Next Channels (${nextItems.size})"

        lvNext10.adapter = object : BaseAdapter() {
            override fun getCount() = nextItems.size
            override fun getItem(pos: Int) = nextItems[pos]
            override fun getItemId(pos: Int) = pos.toLong()
            override fun getView(pos: Int, convertView: View?, parent: ViewGroup): View {
                val view = convertView ?: LayoutInflater.from(this@IptvPlayerActivity).inflate(R.layout.item_channel, parent, false)
                val ch = nextItems[pos].second
                val ivLogo = view.findViewById<ImageView>(R.id.ivLogo)
                val tvName = view.findViewById<TextView>(R.id.tvChannelName)
                val tvCat = view.findViewById<TextView>(R.id.tvChannelCat)
                view.findViewById<TextView>(R.id.tvFavStar).visibility = View.GONE

                tvName.setTextColor(Color.WHITE)
                tvCat.setTextColor(Color.LTGRAY)
                tvName.text = ch.name
                tvCat.text = ch.category
                if (ch.logo.isNotEmpty()) {
                    ivLogo.load(ch.logo) { error(R.drawable.ic_app_logo) }
                } else {
                    ivLogo.setImageResource(R.drawable.ic_app_logo)
                }
                return view
            }
        }

        lvNext10.setOnItemClickListener { _, _, pos, _ ->
            currentIndex = nextItems[pos].first
            playChannelAt(currentIndex)
        }
    }

    private fun startRecording() {
        val ch = IptvManager.activeChannels.getOrNull(currentIndex) ?: return
        isRecording = true
        btnRecord.text = "⏹ Stop"
        val dir = getExternalFilesDir(Environment.DIRECTORY_MOVIES)
        val safeName = ch.name.replace(Regex("[^a-zA-Z0-9]"), "_")
        val outFile = File(dir, "REC_${safeName}_${System.currentTimeMillis()}.ts")

        Toast.makeText(this, "Recording shuru...", Toast.LENGTH_SHORT).show()
        recordingJob = CoroutineScope(Dispatchers.IO).launch {
            try {
                val conn = URL(ch.url).openConnection() as HttpURLConnection
                conn.connectTimeout = 8000
                conn.inputStream.use { input ->
                    FileOutputStream(outFile).use { output ->
                        val buffer = ByteArray(8192)
                        while (isActive && isRecording) {
                            val bytes = input.read(buffer)
                            if (bytes == -1) break
                            output.write(buffer, 0, bytes)
                        }
                    }
                }
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@IptvPlayerActivity, "Saved: ${outFile.name}", Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@IptvPlayerActivity, "Recording band/error: ${e.message}", Toast.LENGTH_SHORT).show()
                    stopRecording()
                }
            }
        }
    }

    private fun stopRecording() {
        if (!isRecording) return
        isRecording = false
        recordingJob?.cancel()
        btnRecord.text = "⏺ Rec"
    }

    override fun onDestroy() {
        super.onDestroy()
        stopRecording()
        loudnessEnhancer?.release()
        player?.release()
    }
}

package com.example.mxclone

import android.Manifest
import android.app.Activity
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.View
import android.widget.*
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.floatingactionbutton.FloatingActionButton
import java.util.Locale

data class VideoItem(
    val id: Long,
    val title: String,
    val uri: String,
    val folderName: String,
    val size: Long,
    val duration: Long,
    val dateAdded: Long,
    val path: String
)

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: AppPrefs
    private lateinit var tvCurrentSection: TextView
    private lateinit var btnBackFolder: Button
    private lateinit var btnSort: Button
    private lateinit var fabLastVideo: FloatingActionButton
    private lateinit var adapter: ArrayAdapter<String>

    private val displayList = ArrayList<String>()
    private val folderMap = LinkedHashMap<String, ArrayList<VideoItem>>()
    private val folderNames = ArrayList<String>()
    private var currentFolder: String? = null
    private var currentVideos: List<VideoItem> = emptyList()
    private var sortMode = 0 // 0=Date, 1=Name, 2=Size, 3=Duration

    // Pending actions for Android 11+ MediaStore permission dialogs
    private var pendingWriteAction: (() -> Unit)? = null

    private val deleteLauncher = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            Toast.makeText(this, "Video delete ho gaya", Toast.LENGTH_SHORT).show()
            loadDeviceVideos()
        }
    }

    private val writeLauncher = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            pendingWriteAction?.invoke()
            pendingWriteAction = null
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) loadDeviceVideos()
        else Toast.makeText(this, "Storage permission zaroori hai", Toast.LENGTH_SHORT).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        prefs = AppPrefs(this)
        prefs.applyTheme()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val etVideoUrl = findViewById<EditText>(R.id.etVideoUrl)
        val btnPlayUrl = findViewById<Button>(R.id.btnPlayUrl)
        val btnIptv = findViewById<Button>(R.id.btnIptv)
        val btnSettings = findViewById<Button>(R.id.btnSettings)
        val listView = findViewById<ListView>(R.id.listViewVideos)
        tvCurrentSection = findViewById(R.id.tvCurrentSection)
        btnBackFolder = findViewById(R.id.btnBackFolder)
        btnSort = findViewById(R.id.btnSort)
        fabLastVideo = findViewById(R.id.fabLastVideo)

        adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, displayList)
        listView.adapter = adapter

        btnIptv.setOnClickListener { startActivity(Intent(this, IptvActivity::class.java)) }
        btnSettings.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }

        btnPlayUrl.setOnClickListener {
            val url = etVideoUrl.text.toString().trim()
            if (url.isNotEmpty()) {
                openPlayer(arrayListOf(url), arrayListOf("Network Stream"), 0)
            } else {
                Toast.makeText(this, "Video link paste karein", Toast.LENGTH_SHORT).show()
            }
        }

        btnBackFolder.setOnClickListener { showFolders() }

        btnSort.setOnClickListener { showSortDialog() }

        fabLastVideo.setOnClickListener {
            val lastUri = prefs.lastVideoUri
            val lastTitle = prefs.lastVideoTitle ?: "Last Video"
            if (!lastUri.isNullOrEmpty()) {
                openPlayer(arrayListOf(lastUri), arrayListOf(lastTitle), 0)
            }
        }

        listView.setOnItemClickListener { _, _, position, _ ->
            if (currentFolder == null) {
                showVideosInFolder(folderNames[position])
            } else {
                val uris = ArrayList(currentVideos.map { it.uri })
                val titles = ArrayList(currentVideos.map { it.title })
                openPlayer(uris, titles, position)
            }
        }

        // Long Press on Video -> Delete, Rename, Move, Share, Properties
        listView.setOnItemLongClickListener { _, _, position, _ ->
            if (currentFolder != null && position in currentVideos.indices) {
                showVideoOptionsDialog(currentVideos[position])
                true
            } else {
                false
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (currentFolder != null) showFolders() else finish()
            }
        })

        checkPermissionAndLoad()
    }

    override fun onResume() {
        super.onResume()
        updateFloatingPlayButton()
    }

    private fun updateFloatingPlayButton() {
        val hasLast = !prefs.lastVideoUri.isNullOrEmpty()
        fabLastVideo.visibility = if (prefs.showFloatingPlay && hasLast) View.VISIBLE else View.GONE
    }

    private fun showSortDialog() {
        val options = arrayOf("Date (Newest First)", "Name (A to Z)", "Size (Largest First)", "Duration (Longest First)")
        AlertDialog.Builder(this)
            .setTitle("Sort Videos By")
            .setSingleChoiceItems(options, sortMode) { dialog, which ->
                sortMode = which
                currentFolder?.let { showVideosInFolder(it) }
                dialog.dismiss()
            }
            .show()
    }

    private fun showVideoOptionsDialog(video: VideoItem) {
        val options = arrayOf("Share", "Rename", "Move to Folder", "Delete", "Properties")
        AlertDialog.Builder(this)
            .setTitle(video.title)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> shareVideo(video)
                    1 -> promptRenameVideo(video)
                    2 -> promptMoveVideo(video)
                    3 -> deleteVideo(video)
                    4 -> showPropertiesDialog(video)
                }
            }
            .show()
    }

    private fun shareVideo(video: VideoItem) {
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "video/*"
            putExtra(Intent.EXTRA_STREAM, Uri.parse(video.uri))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(shareIntent, "Share Video"))
    }

    private fun showPropertiesDialog(video: VideoItem) {
        val sizeMb = String.format(Locale.getDefault(), "%.2f MB", video.size / (1024.0 * 1024.0))
        val durStr = formatDuration(video.duration)
        val info = """
            Name: ${video.title}
            Folder: ${video.folderName}
            Size: $sizeMb
            Duration: $durStr
            Path: ${video.path}
        """.trimIndent()

        AlertDialog.Builder(this)
            .setTitle("Video Properties")
            .setMessage(info)
            .setPositiveButton("OK", null)
            .show()
    }

    private fun deleteVideo(video: VideoItem) {
        val uri = Uri.parse(video.uri)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val pendingIntent = MediaStore.createDeleteRequest(contentResolver, listOf(uri))
                deleteLauncher.launch(IntentSenderRequest.Builder(pendingIntent.intentSender).build())
            } catch (e: Exception) {
                Toast.makeText(this, "Delete error: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        } else {
            AlertDialog.Builder(this)
                .setTitle("Delete Video?")
                .setMessage("Kya aap '${video.title}' delete karna chahte hain?")
                .setPositiveButton("Delete") { _, _ ->
                    try {
                        contentResolver.delete(uri, null, null)
                        Toast.makeText(this, "Video delete ho gaya", Toast.LENGTH_SHORT).show()
                        loadDeviceVideos()
                    } catch (e: Exception) {
                        Toast.makeText(this, "Delete failed: ${e.message}", Toast.LENGTH_SHORT).show()
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun promptRenameVideo(video: VideoItem) {
        val etName = EditText(this).apply { setText(video.title) }
        AlertDialog.Builder(this)
            .setTitle("Rename Video")
            .setView(etName)
            .setPositiveButton("Rename") { _, _ ->
                val newName = etName.text.toString().trim()
                if (newName.isNotEmpty() && newName != video.title) {
                    val uri = Uri.parse(video.uri)
                    val action = {
                        try {
                            val values = ContentValues().apply {
                                put(MediaStore.Video.Media.DISPLAY_NAME, newName)
                            }
                            contentResolver.update(uri, values, null, null)
                            Toast.makeText(this, "Rename ho gaya!", Toast.LENGTH_SHORT).show()
                            loadDeviceVideos()
                        } catch (e: Exception) {
                            Toast.makeText(this, "Rename error: ${e.message}", Toast.LENGTH_SHORT).show()
                        }
                    }
                    executeWithWritePermission(uri, action)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun promptMoveVideo(video: VideoItem) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            Toast.makeText(this, "Move feature Android 10+ par supported hai", Toast.LENGTH_SHORT).show()
            return
        }
        val etFolder = EditText(this).apply {
            hint = "Folder name (e.g. Movies/MyVideos)"
            setText("Movies/")
        }
        AlertDialog.Builder(this)
            .setTitle("Move Video To Folder")
            .setView(etFolder)
            .setPositiveButton("Move") { _, _ ->
                val targetPath = etFolder.text.toString().trim().let {
                    if (it.endsWith("/")) it else "$it/"
                }
                val uri = Uri.parse(video.uri)
                val action = {
                    try {
                        val values = ContentValues().apply {
                            put(MediaStore.Video.Media.RELATIVE_PATH, targetPath)
                        }
                        contentResolver.update(uri, values, null, null)
                        Toast.makeText(this, "Video move ho gaya!", Toast.LENGTH_SHORT).show()
                        loadDeviceVideos()
                    } catch (e: Exception) {
                        Toast.makeText(this, "Move error: ${e.message}", Toast.LENGTH_SHORT).show()
                    }
                }
                executeWithWritePermission(uri, action)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun executeWithWritePermission(uri: Uri, action: () -> Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                pendingWriteAction = action
                val pendingIntent = MediaStore.createWriteRequest(contentResolver, listOf(uri))
                writeLauncher.launch(IntentSenderRequest.Builder(pendingIntent.intentSender).build())
            } catch (e: Exception) {
                action()
            }
        } else {
            action()
        }
    }

    private fun formatDuration(ms: Long): String {
        val totalSec = ms / 1000
        val sec = totalSec % 60
        val min = (totalSec / 60) % 60
        val hr = totalSec / 3600
        return if (hr > 0) String.format(Locale.getDefault(), "%02d:%02d:%02d", hr, min, sec)
        else String.format(Locale.getDefault(), "%02d:%02d", min, sec)
    }

    private fun checkPermissionAndLoad() {
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_VIDEO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }

        if (ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED) {
            loadDeviceVideos()
        } else {
            permissionLauncher.launch(permission)
        }
    }

    private fun loadDeviceVideos() {
        folderMap.clear()

        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.DATE_ADDED,
            MediaStore.Video.Media.DATA
        )

        contentResolver.query(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            projection,
            null,
            null,
            "${MediaStore.Video.Media.DATE_ADDED} DESC"
        )?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
            val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
            val bucketCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.BUCKET_DISPLAY_NAME)
            val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
            val durCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
            val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)
            val dataCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATA)

            while (cursor.moveToNext()) {
                val id = cursor.getLong(idCol)
                val name = cursor.getString(nameCol) ?: "Unknown"
                val folder = cursor.getString(bucketCol) ?: "Internal Storage"
                val size = cursor.getLong(sizeCol)
                val dur = cursor.getLong(durCol)
                val date = cursor.getLong(dateCol)
                val path = cursor.getString(dataCol) ?: ""
                val uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id).toString()

                val list = folderMap.getOrPut(folder) { ArrayList() }
                list.add(VideoItem(id, name, uri, folder, size, dur, date, path))
            }
        }

        if (currentFolder != null && folderMap.containsKey(currentFolder)) {
            showVideosInFolder(currentFolder!!)
        } else {
            showFolders()
        }
    }

    private fun showFolders() {
        currentFolder = null
        tvCurrentSection.text = "Video Folders (${folderMap.size})"
        btnBackFolder.visibility = View.GONE
        btnSort.visibility = View.GONE

        folderNames.clear()
        displayList.clear()
        for ((folder, videos) in folderMap) {
            folderNames.add(folder)
            displayList.add("📁  $folder  (${videos.size})")
        }
        adapter.notifyDataSetChanged()
    }

    private fun showVideosInFolder(folderName: String) {
        currentFolder = folderName
        val rawVideos = folderMap[folderName] ?: return
        currentVideos = when (sortMode) {
            1 -> rawVideos.sortedBy { it.title.lowercase(Locale.getDefault()) }
            2 -> rawVideos.sortedByDescending { it.size }
            3 -> rawVideos.sortedByDescending { it.duration }
            else -> rawVideos.sortedByDescending { it.dateAdded }
        }

        tvCurrentSection.text = "$folderName (${currentVideos.size})"
        btnBackFolder.visibility = View.VISIBLE
        btnSort.visibility = View.VISIBLE

        displayList.clear()
        for ((idx, video) in currentVideos.withIndex()) {
            displayList.add("${idx + 1}. 🎬 ${video.title}")
        }
        adapter.notifyDataSetChanged()
    }

    private fun openPlayer(uris: ArrayList<String>, titles: ArrayList<String>, index: Int) {
        prefs.lastVideoUri = uris[index]
        prefs.lastVideoTitle = titles[index]
        val intent = Intent(this, PlayerActivity::class.java).apply {
            putStringArrayListExtra("VIDEO_URIS", uris)
            putStringArrayListExtra("VIDEO_TITLES", titles)
            putExtra("VIDEO_INDEX", index)
        }
        startActivity(intent)
    }
}

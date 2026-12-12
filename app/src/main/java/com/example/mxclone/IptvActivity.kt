package com.example.mxclone

import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import coil.load
import kotlinx.coroutines.*
import java.net.URL

class IptvActivity : AppCompatActivity() {

    private lateinit var storage: IptvStorage
    private lateinit var spinnerCategory: Spinner
    private lateinit var lvChannels: ListView
    private lateinit var etSearchChannel: EditText
    private lateinit var channelAdapter: BaseAdapter

    private var allLoadedChannels: List<IptvChannel> = emptyList()
    private var displayedChannels: List<IptvChannel> = emptyList()
    private val rawCategories = ArrayList<String>()
    private val displayCategories = ArrayList<String>()
    private var pendingExportContent: String = ""

    private val pickM3uLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let {
            try {
                val content = contentResolver.openInputStream(it)?.bufferedReader()?.use { r -> r.readText() } ?: ""
                if (content.isNotBlank()) {
                    promptSaveAndLoad("File Playlist", content)
                }
            } catch (e: Exception) {
                Toast.makeText(this, "File read error: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private val exportM3uLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("audio/x-mpegurl")) { uri ->
        uri?.let {
            try {
                contentResolver.openOutputStream(it)?.use { out ->
                    out.write(pendingExportContent.toByteArray())
                }
                Toast.makeText(this, "M3U file save ho gayi!", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(this, "Export error: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        AppPrefs(this).applyTheme()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_iptv)

        storage = IptvStorage(this)
        spinnerCategory = findViewById(R.id.spinnerCategory)
        lvChannels = findViewById(R.id.lvChannels)
        etSearchChannel = findViewById(R.id.etSearchChannel)

        channelAdapter = object : BaseAdapter() {
            override fun getCount() = displayedChannels.size
            override fun getItem(pos: Int) = displayedChannels[pos]
            override fun getItemId(pos: Int) = pos.toLong()
            override fun getView(pos: Int, convertView: View?, parent: ViewGroup): View {
                val view = convertView ?: LayoutInflater.from(this@IptvActivity).inflate(R.layout.item_channel, parent, false)
                val ch = displayedChannels[pos]
                val ivLogo = view.findViewById<ImageView>(R.id.ivLogo)
                val tvName = view.findViewById<TextView>(R.id.tvChannelName)
                val tvCat = view.findViewById<TextView>(R.id.tvChannelCat)
                val tvFav = view.findViewById<TextView>(R.id.tvFavStar)

                // Channel number add kiya gaya hai (1., 2., 3...)
                tvName.text = "${pos + 1}. ${ch.name}"
                tvCat.text = ch.category
                if (ch.logo.isNotEmpty()) {
                    ivLogo.load(ch.logo) {
                        placeholder(R.drawable.ic_app_logo)
                        error(R.drawable.ic_app_logo)
                    }
                } else {
                    ivLogo.setImageResource(R.drawable.ic_app_logo)
                }

                tvFav.text = if (storage.isFavorite(ch.url)) "★" else "☆"
                tvFav.setOnClickListener {
                    storage.toggleFavorite(ch)
                    val curCat = getSelectedRawCategory()
                    if (curCat == "★ Favorites") {
                        updateDisplayedChannels(preserveScroll = true)
                    } else {
                        notifyDataSetChanged()
                    }
                }
                return view
            }
        }
        lvChannels.adapter = channelAdapter

        lvChannels.setOnItemClickListener { _, _, position, _ ->
            IptvManager.activeChannels = displayedChannels
            val intent = Intent(this, IptvPlayerActivity::class.java)
            intent.putExtra("CHANNEL_INDEX", position)
            startActivity(intent)
        }

        etSearchChannel.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                updateDisplayedChannels(preserveScroll = false)
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        findViewById<Button>(R.id.btnAddM3uFile).setOnClickListener {
            pickM3uLauncher.launch(arrayOf("*/*"))
        }

        findViewById<Button>(R.id.btnAddM3uUrl).setOnClickListener { showAddUrlDialog() }
        findViewById<Button>(R.id.btnSavedPlaylists).setOnClickListener { showSavedPlaylistsDialog() }

        findViewById<Button>(R.id.btnExportM3u).setOnClickListener {
            if (displayedChannels.isEmpty()) {
                Toast.makeText(this, "Export ke liye koi channel nahi hai", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val selectedCat = getSelectedRawCategory()
            pendingExportContent = IptvManager.exportToM3u(displayedChannels)
            exportM3uLauncher.launch("${selectedCat.replace(" ", "_")}.m3u")
        }

        val saved = storage.getPlaylists()
        if (saved.isNotEmpty()) {
            loadPlaylistContent(saved[0].content)
        } else {
            refreshCategoriesAndList()
        }
    }

    override fun onResume() {
        super.onResume()
        if (getSelectedRawCategory() == "★ Favorites") {
            updateDisplayedChannels(preserveScroll = true)
        } else {
            channelAdapter.notifyDataSetChanged()
        }
    }

    private fun getSelectedRawCategory(): String {
        val pos = spinnerCategory.selectedItemPosition
        return rawCategories.getOrElse(pos) { "All Channels" }
    }

    private fun showAddUrlDialog() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 20, 40, 10)
        }
        val etName = EditText(this).apply { hint = "Playlist Name (e.g. Sports)" }
        val etUrl = EditText(this).apply { hint = "M3U URL (http://...)" }
        layout.addView(etName)
        layout.addView(etUrl)

        AlertDialog.Builder(this)
            .setTitle("Add M3U URL")
            .setView(layout)
            .setPositiveButton("Load & Save") { _, _ ->
                val name = etName.text.toString().trim().ifEmpty { "My IPTV List" }
                val url = etUrl.text.toString().trim()
                if (url.isNotEmpty()) fetchM3uFromUrl(name, url)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun fetchM3uFromUrl(name: String, urlString: String) {
        Toast.makeText(this, "Playlist load ho rahi hai...", Toast.LENGTH_SHORT).show()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val content = URL(urlString).readText()
                withContext(Dispatchers.Main) {
                    storage.savePlaylist(name, content)
                    loadPlaylistContent(content)
                    Toast.makeText(this@IptvActivity, "Playlist save aur load ho gayi!", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@IptvActivity, "URL load fail: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun promptSaveAndLoad(defaultName: String, content: String) {
        val etName = EditText(this).apply { setText(defaultName) }
        AlertDialog.Builder(this)
            .setTitle("Save Playlist Name")
            .setView(etName)
            .setPositiveButton("Save & Load") { _, _ ->
                val name = etName.text.toString().trim().ifEmpty { defaultName }
                storage.savePlaylist(name, content)
                loadPlaylistContent(content)
            }
            .show()
    }

    private fun showSavedPlaylistsDialog() {
        val saved = storage.getPlaylists()
        if (saved.isEmpty()) {
            Toast.makeText(this, "Koi saved playlist nahi hai", Toast.LENGTH_SHORT).show()
            return
        }
        val names = saved.map { it.name }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Saved Playlists (Click to Load/Delete)")
            .setItems(names) { _, which ->
                val selected = saved[which]
                AlertDialog.Builder(this)
                    .setTitle(selected.name)
                    .setPositiveButton("Load") { _, _ ->
                        loadPlaylistContent(selected.content)
                        Toast.makeText(this, "${selected.name} loaded", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton("Delete") { _, _ ->
                        storage.deletePlaylist(selected.name)
                        Toast.makeText(this, "${selected.name} deleted", Toast.LENGTH_SHORT).show()
                    }
                    .setNeutralButton("Cancel", null)
                    .show()
            }
            .show()
    }

    private fun loadPlaylistContent(content: String) {
        allLoadedChannels = IptvManager.parseM3u(content)
        etSearchChannel.setText("")
        refreshCategoriesAndList()
    }

    private fun refreshCategoriesAndList() {
        rawCategories.clear()
        displayCategories.clear()

        rawCategories.add("All Channels")
        displayCategories.add("All Channels (${allLoadedChannels.size})")

        val favCount = storage.getFavorites().size
        rawCategories.add("★ Favorites")
        displayCategories.add("★ Favorites ($favCount)")

        val grouped = allLoadedChannels.groupBy { it.category }
        for (cat in grouped.keys.sorted()) {
            val count = grouped[cat]?.size ?: 0
            rawCategories.add(cat)
            displayCategories.add("$cat ($count)")
        }

        val spinnerAdapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, displayCategories)
        spinnerCategory.adapter = spinnerAdapter
        spinnerCategory.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                updateDisplayedChannels(preserveScroll = false)
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        updateDisplayedChannels(preserveScroll = false)
    }

    private fun updateDisplayedChannels(preserveScroll: Boolean) {
        val scrollIndex = lvChannels.firstVisiblePosition
        val scrollTop = lvChannels.getChildAt(0)?.top ?: 0

        val selected = getSelectedRawCategory()
        val baseList = when (selected) {
            "All Channels" -> allLoadedChannels
            "★ Favorites" -> storage.getFavorites()
            else -> allLoadedChannels.filter { it.category == selected }
        }

        val query = etSearchChannel.text.toString().trim()
        displayedChannels = if (query.isEmpty()) {
            baseList
        } else {
            baseList.filter { it.name.contains(query, ignoreCase = true) }
        }

        channelAdapter.notifyDataSetChanged()

        if (preserveScroll) {
            lvChannels.setSelectionFromTop(scrollIndex, scrollTop)
        }
    }
}

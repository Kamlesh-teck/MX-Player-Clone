package com.example.mxclone

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class IptvChannel(
    val name: String,
    val url: String,
    val logo: String = "",
    val category: String = "Uncategorized"
)

data class SavedPlaylist(
    val name: String,
    val content: String
)

object IptvManager {
    var activeChannels: List<IptvChannel> = emptyList()

    fun parseM3u(m3uContent: String): List<IptvChannel> {
        val list = ArrayList<IptvChannel>()
        val lines = m3uContent.lines()
        var currentName = "Unknown Channel"
        var currentLogo = ""
        var currentGroup = "Uncategorized"

        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue

            if (line.startsWith("#EXTINF", ignoreCase = true)) {
                currentLogo = Regex("""tvg-logo="([^"]*)"""").find(line)?.groupValues?.get(1) ?: ""
                currentGroup = Regex("""group-title="([^"]*)"""").find(line)?.groupValues?.get(1)
                    ?.ifBlank { "Uncategorized" } ?: "Uncategorized"
                val commaIdx = line.lastIndexOf(',')
                currentName = if (commaIdx != -1 && commaIdx + 1 < line.length) {
                    line.substring(commaIdx + 1).trim()
                } else "Unknown Channel"
            } else if (!line.startsWith("#")) {
                list.add(IptvChannel(currentName, line, currentLogo, currentGroup))
                currentName = "Unknown Channel"
                currentLogo = ""
                currentGroup = "Uncategorized"
            }
        }
        return list
    }

    fun exportToM3u(channels: List<IptvChannel>): String {
        val sb = StringBuilder("#EXTM3U\n")
        for (ch in channels) {
            sb.append("#EXTINF:-1 tvg-logo=\"${ch.logo}\" group-title=\"${ch.category}\",${ch.name}\n")
            sb.append("${ch.url}\n")
        }
        return sb.toString()
    }
}

class IptvStorage(context: Context) {
    private val prefs = context.getSharedPreferences("iptv_storage", Context.MODE_PRIVATE)

    fun getPlaylists(): MutableList<SavedPlaylist> {
        val jsonStr = prefs.getString("playlists", "[]") ?: "[]"
        val arr = JSONArray(jsonStr)
        val result = ArrayList<SavedPlaylist>()
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            result.add(SavedPlaylist(obj.getString("name"), obj.getString("content")))
        }
        return result
    }

    fun savePlaylist(name: String, content: String) {
        val list = getPlaylists()
        list.removeAll { it.name.equals(name, ignoreCase = true) }
        list.add(0, SavedPlaylist(name, content))
        savePlaylistsList(list)
    }

    fun deletePlaylist(name: String) {
        val list = getPlaylists()
        list.removeAll { it.name == name }
        savePlaylistsList(list)
    }

    private fun savePlaylistsList(list: List<SavedPlaylist>) {
        val arr = JSONArray()
        for (p in list) {
            val obj = JSONObject()
            obj.put("name", p.name)
            obj.put("content", p.content)
            arr.put(obj)
        }
        prefs.edit().putString("playlists", arr.toString()).apply()
    }

    fun getFavorites(): MutableList<IptvChannel> {
        val jsonStr = prefs.getString("favorites", "[]") ?: "[]"
        val arr = JSONArray(jsonStr)
        val result = ArrayList<IptvChannel>()
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            result.add(
                IptvChannel(
                    obj.getString("name"),
                    obj.getString("url"),
                    obj.optString("logo", ""),
                    obj.optString("category", "Favorites")
                )
            )
        }
        return result
    }

    fun isFavorite(url: String): Boolean {
        return getFavorites().any { it.url == url }
    }

    fun toggleFavorite(channel: IptvChannel): Boolean {
        val favs = getFavorites()
        val exists = favs.any { it.url == channel.url }
        if (exists) {
            favs.removeAll { it.url == channel.url }
        } else {
            favs.add(0, channel)
        }
        val arr = JSONArray()
        for (c in favs) {
            val obj = JSONObject()
            obj.put("name", c.name)
            obj.put("url", c.url)
            obj.put("logo", c.logo)
            obj.put("category", c.category)
            arr.put(obj)
        }
        prefs.edit().putString("favorites", arr.toString()).apply()
        return !exists
    }
}

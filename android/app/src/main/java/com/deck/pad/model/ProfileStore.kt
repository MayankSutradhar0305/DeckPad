package com.deck.pad.model

import android.content.Context
import android.content.SharedPreferences
import com.deck.pad.ui.ShortcutItem
import org.json.JSONArray
import org.json.JSONObject

data class ShortcutProfile(
    val id: String,
    val name: String,
    val exeMatchCsv: String,
    val shortcuts: List<ShortcutItem>
)

/**
 * Persists editable shortcut decks and per-app profiles, with foreground .exe matching.
 */
class ProfileStore(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("deckpad_profiles", Context.MODE_PRIVATE)

    var activeProfileId: String
        get() = prefs.getString("active_profile_id", "default") ?: "default"
        set(value) = prefs.edit().putString("active_profile_id", value).apply()

    fun listProfiles(): MutableList<ShortcutProfile> {
        val raw = prefs.getString("profiles_json", null)
        if (raw == null) {
            val defaults = defaultProfiles()
            saveProfiles(defaults)
            return defaults
        }
        return try {
            val arr = JSONArray(raw)
            val out = ArrayList<ShortcutProfile>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val scArr = o.optJSONArray("shortcuts") ?: JSONArray()
                val scList = ArrayList<ShortcutItem>(scArr.length())
                for (j in 0 until scArr.length()) {
                    val s = scArr.optJSONObject(j) ?: continue
                    scList.add(ShortcutItem(s.optString("label"), s.optString("combo")))
                }
                out.add(
                    ShortcutProfile(
                        id = o.optString("id"),
                        name = o.optString("name"),
                        exeMatchCsv = o.optString("exe_match", ""),
                        shortcuts = scList
                    )
                )
            }
            if (out.isEmpty()) defaultProfiles() else out
        } catch (_: Exception) {
            defaultProfiles()
        }
    }

    fun getActiveProfile(): ShortcutProfile {
        val all = listProfiles()
        val id = activeProfileId
        return all.firstOrNull { it.id == id } ?: all.first()
    }

    fun findProfileForExe(exeName: String): ShortcutProfile {
        val lower = exeName.trim().lowercase()
        val all = listProfiles()
        if (lower.isNotEmpty()) {
            for (p in all) {
                val patterns = p.exeMatchCsv.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() && it != "*" }
                if (patterns.any { lower == it || lower.contains(it.removeSuffix(".exe")) }) {
                    return p
                }
            }
        }
        return all.firstOrNull { it.id == "default" } ?: all.first()
    }

    fun saveProfile(profile: ShortcutProfile) {
        val list = listProfiles()
        val idx = list.indexOfFirst { it.id == profile.id }
        if (idx >= 0) list[idx] = profile else list.add(profile)
        saveProfiles(list)
    }

    fun deleteProfile(id: String) {
        if (id == "default") return
        val list = listProfiles().filter { it.id != id }
        saveProfiles(list)
        if (activeProfileId == id) activeProfileId = "default"
    }

    private fun saveProfiles(list: List<ShortcutProfile>) {
        val arr = JSONArray()
        for (p in list) {
            val o = JSONObject()
            o.put("id", p.id)
            o.put("name", p.name)
            o.put("exe_match", p.exeMatchCsv)
            val scArr = JSONArray()
            for (s in p.shortcuts) {
                scArr.put(JSONObject().apply {
                    put("label", s.label)
                    put("combo", s.combo)
                })
            }
            o.put("shortcuts", scArr)
            arr.put(o)
        }
        prefs.edit().putString("profiles_json", arr.toString()).apply()
    }

    private fun defaultProfiles(): MutableList<ShortcutProfile> = mutableListOf(
        ShortcutProfile(
            id = "default",
            name = "Windows Default",
            exeMatchCsv = "*",
            shortcuts = listOf(
                ShortcutItem("Copy", "ctrl+c"),
                ShortcutItem("Paste", "ctrl+v"),
                ShortcutItem("Undo", "ctrl+z"),
                ShortcutItem("Save", "ctrl+s"),
                ShortcutItem("Switch", "alt+tab"),
                ShortcutItem("Desk", "win+d"),
                ShortcutItem("Find", "ctrl+f"),
                ShortcutItem("Close", "ctrl+w")
            )
        ),
        ShortcutProfile(
            id = "vscode",
            name = "VS Code / IDE",
            exeMatchCsv = "code.exe,devenv.exe,idea64.exe,pycharm64.exe,cursor.exe",
            shortcuts = listOf(
                ShortcutItem("Palette", "ctrl+shift+p"),
                ShortcutItem("Files", "ctrl+p"),
                ShortcutItem("Term", "ctrl+`"),
                ShortcutItem("Comment", "ctrl+/"),
                ShortcutItem("Format", "shift+alt+f"),
                ShortcutItem("GoDef", "f12"),
                ShortcutItem("FindAll", "ctrl+shift+f"),
                ShortcutItem("Run", "f5")
            )
        ),
        ShortcutProfile(
            id = "browser",
            name = "Browser",
            exeMatchCsv = "chrome.exe,msedge.exe,firefox.exe,brave.exe,opera.exe",
            shortcuts = listOf(
                ShortcutItem("NewTab", "ctrl+t"),
                ShortcutItem("CloseTab", "ctrl+w"),
                ShortcutItem("Reopen", "ctrl+shift+t"),
                ShortcutItem("NextTab", "ctrl+tab"),
                ShortcutItem("PrevTab", "ctrl+shift+tab"),
                ShortcutItem("Back", "alt+left"),
                ShortcutItem("Reload", "ctrl+r"),
                ShortcutItem("URL", "ctrl+l")
            )
        ),
        ShortcutProfile(
            id = "media",
            name = "Media",
            exeMatchCsv = "vlc.exe,mpv.exe,spotify.exe,potplayermini64.exe",
            shortcuts = listOf(
                ShortcutItem("Play", "play"),
                ShortcutItem("Prev", "prev"),
                ShortcutItem("Next", "next"),
                ShortcutItem("Mute", "mute"),
                ShortcutItem("Vol-", "voldown"),
                ShortcutItem("Vol+", "volup"),
                ShortcutItem("Full", "f"),
                ShortcutItem("Pause", "space")
            )
        )
    )
}

package com.f20pro_mp.player.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Backend de playlists: persistencia local en JSON (filesDir/playlists.json)
 * expuesta como [StateFlow] para que la UI reaccione a altas/bajas/ediciones.
 * Las canciones se referencian por id de MediaStore; las que desaparezcan de la
 * biblioteca se ignoran al resolver ([songsOf]).
 */
object PlaylistStore {

    data class Playlist(
        val id: String,
        val name: String,
        val songIds: List<Long>,
        val createdAt: Long,
    )

    private val _playlists = MutableStateFlow<List<Playlist>>(emptyList())
    val playlists: StateFlow<List<Playlist>> = _playlists

    private var loaded = false
    private val lock = Any()

    fun ensureLoaded(context: Context) {
        synchronized(lock) {
            if (loaded) return
            loaded = true
            _playlists.value = load(context)
        }
    }

    private fun file(context: Context): File = File(context.filesDir, "playlists.json")

    private fun load(context: Context): List<Playlist> = runCatching {
        val f = file(context)
        if (!f.exists()) return emptyList()
        val arr = JSONArray(f.readText())
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val ids = JSONArray(o.optString("songs", "[]"))
            Playlist(
                id = o.getString("id"),
                name = o.optString("name", ""),
                songIds = (0 until ids.length()).map { ids.getLong(it) },
                createdAt = o.optLong("createdAt", 0L),
            )
        }.sortedBy { it.name.lowercase() }
    }.getOrDefault(emptyList())

    private fun save(context: Context, list: List<Playlist>) {
        runCatching {
            val arr = JSONArray()
            list.forEach { p ->
                val o = JSONObject()
                o.put("id", p.id)
                o.put("name", p.name)
                o.put("createdAt", p.createdAt)
                o.put("songs", JSONArray(p.songIds))
                arr.put(o)
            }
            file(context).writeText(arr.toString())
        }
    }

    private fun publish(context: Context, list: List<Playlist>) {
        val sorted = list.sortedBy { it.name.lowercase() }
        save(context, sorted)
        _playlists.value = sorted
    }

    fun create(context: Context, name: String): Playlist {
        synchronized(lock) {
            val list = load(context).toMutableList()
            val p = Playlist(UUID.randomUUID().toString(), name.trim(), emptyList(), System.currentTimeMillis())
            list += p
            publish(context, list)
            return p
        }
    }

    fun delete(context: Context, id: String) {
        synchronized(lock) { publish(context, load(context).filterNot { it.id == id }) }
    }

    fun rename(context: Context, id: String, name: String) {
        synchronized(lock) {
            publish(context, load(context).map { if (it.id == id) it.copy(name = name.trim()) else it })
        }
    }

    fun addSong(context: Context, playlistId: String, songId: Long) {
        synchronized(lock) {
            publish(context, load(context).map {
                if (it.id == playlistId && songId !in it.songIds) it.copy(songIds = it.songIds + songId) else it
            })
        }
    }

    fun removeSong(context: Context, playlistId: String, songId: Long) {
        synchronized(lock) {
            publish(context, load(context).map {
                if (it.id == playlistId) it.copy(songIds = it.songIds - songId) else it
            })
        }
    }

    /** Resuelve los ids de una playlist contra la biblioteca actual, en su orden. */
    fun songsOf(playlist: Playlist, allSongs: List<Song>): List<Song> =
        playlist.songIds.mapNotNull { id -> allSongs.firstOrNull { it.id == id } }
}
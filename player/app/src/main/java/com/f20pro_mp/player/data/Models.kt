package com.f20pro_mp.player.data

/** Una pista del MediaStore. */
data class Song(
    val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: Long,
    val durationMs: Long,
    val trackNo: Int,
    val path: String,
    val genre: String? = null,
)

/** Un artista de la biblioteca. [albumId] es el álbum del que se toma la
 *  portada de la miniatura de la lista (0 si ninguna de sus pistas trae
 *  álbum conocido, y la miniatura cae en el degradado). */
data class Artist(val name: String, val songCount: Int, val albumId: Long = 0)

data class Genre(val name: String, val songCount: Int)

/** Agrupa una colección (canciones, artista o género) con su índice alfabético. */
data class LibrarySection(
    val letter: Char,
    val rows: List<LibraryRow>,
)

sealed interface LibraryRow {
    data class SongRow(val song: Song) : LibraryRow
    data class ArtistRow(val artist: Artist) : LibraryRow
    data class GenreRow(val genre: Genre) : LibraryRow
}

/** Estado de reproducción del motor de audio. */
data class PlayerState(
    val current: Song? = null,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val shuffle: Boolean = false,
    val repeat: RepeatMode = RepeatMode.OFF,
    /** Formato real de la pista que suena, p.ej. «FLAC · 24-bit / 96 kHz». */
    val formatLabel: String? = null,
)

enum class RepeatMode { OFF, ALL, ONE }
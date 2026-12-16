package com.f20pro_mp.player.data

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore

/**
 * Biblioteca basada en MediaStore. En Android 12 (API 31) el permiso es
 * READ_EXTERNAL_STORAGE; en 13+ se usaría READ_MEDIA_AUDIO (declarado por compatibilidad).
 */
object Library {

    private val AUDIO_EXT = setOf("flac", "mp3", "m4a", "aac", "alac", "wav", "ogg", "opus", "ape", "dsf", "dff")

    /** Rutas de las carpetas de música por defecto (interno y SD montada). */
    fun defaultMusicDirs(context: Context): List<Pair<String, String>> {
        // par: ruta absoluta, etiqueta ("internal" / "sd")
        val out = ArrayList<Pair<String, String>>()
        runCatching {
            val internal = android.os.Environment.getExternalStoragePublicDirectory(
                android.os.Environment.DIRECTORY_MUSIC
            ).absolutePath
            out += internal to "internal"
        }
        if (android.os.Build.VERSION.SDK_INT >= 24) {
            runCatching {
                val sm = context.getSystemService(Context.STORAGE_SERVICE) as android.os.storage.StorageManager
                sm.storageVolumes.forEach { v ->
                    if (v.isRemovable && v.state == "mounted") {
                        val dir = v.directory
                        if (dir != null) out += "${dir.absolutePath}/Music" to "sd"
                    }
                }
            }
        }
        return out
    }

    /** Canciones de MediaStore excluyendo las carpetas marcadas como eliminadas en Ajustes. */
    fun songs(context: Context): List<Song> {
        val out = ArrayList<Song>()
        val excluded = Prefs.get(context).excludedFolders()
        val prefixes = excluded.mapNotNull { ex ->
            when (ex) {
                "internal" -> defaultMusicDirs(context).firstOrNull { it.second == "internal" }?.first
                "sd" -> defaultMusicDirs(context).firstOrNull { it.second == "sd" }?.first
                else -> ex
            }
        }.filterNotNull()
        val coll = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val proj = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.TRACK,
            MediaStore.Audio.Media.DATA,
        )
        val sel = "${MediaStore.Audio.Media.IS_MUSIC}!=0"
        context.contentResolver.query(coll, proj, sel, null, "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC")?.use { c ->
            val idI = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val titleI = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val artistI = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val albumI = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
            val albumIdI = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
            val durI = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            val trackI = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TRACK)
            val dataI = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)
            while (c.moveToNext()) {
                val path = c.getString(dataI) ?: continue
                val ext = path.substringAfterLast('.', "").lowercase()
                if (ext !in AUDIO_EXT) continue
                if (prefixes.any { path.startsWith(it) }) continue
                out += Song(
                    id = c.getLong(idI),
                    title = c.getString(titleI) ?: "(sin título)",
                    artist = cleanArtist(c.getString(artistI)),
                    album = c.getString(albumI) ?: "(sin álbum)",
                    albumId = c.getLong(albumIdI),
                    durationMs = c.getLong(durI),
                    trackNo = c.getInt(trackI),
                    path = path,
                )
            }
        }
        return out
    }

    private fun cleanArtist(a: String?): String =
        if (a.isNullOrBlank() || a == "<unknown>") "Artista desconocido" else a

    /** Marcadores de colaboración dentro del campo ARTIST de las etiquetas:
     *  «feat.», «ft.», «featuring», «starring», «con.» o «with» (con o sin punto
     *  final). */
    private val FEAT_MARK = Regex(
        """\s*(?:feat\.?|ft\.?|featuring|starring|con\.?|with)\s+""",
        RegexOption.IGNORE_CASE,
    )

    /** Colaboración entre paréntesis o corchetes: «(feat. B)», «[ft. B]»… */
    private val FEAT_PAREN = Regex(
        """\s*[\(\[]\s*(?:feat\.?|ft\.?|featuring|starring|con\.?|with)\b[^)\]]*[\)\]]""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Artista principal de una cadena que puede traer colaboradores: corta en el
     * primer marcador de colaboración («Bad Bunny feat. Rosalía» → «Bad Bunny»;
     * «A feat. B feat. C» → «A»), descarta las colaboraciones entre paréntesis
     * («A (ft. B)» → «A») y trata «;», «,» y «&» como separadores de
     * colaboraciones o créditos múltiples («A & B» → «A»; MediaStore une con «;»
     * a los artistas de una misma pista). Protecciones contra nombres de grupo
     * reales: los nombres en mayúsculas sostenidas («DANCE WITH THE DEAD») no se
     * parten por los marcadores de palabra (feat./with/…), y el «&» seguido de
     * «the » tampoco parte («Royal & the Serpent»). A cambio, los dúos escritos
     * con «&» («Simon & Garfunkel») se parten: es el precio de agrupar las
     * colaboraciones «A & B». Sin colaboradores devuelve el nombre tal cual.
     */
    fun mainArtistOf(artist: String): String {
        val a = artist.trim()
        if (a.isEmpty()) return a
        var cut = FEAT_PAREN.replace(a, " ")
            .split(";", ",")
            .first()
        // «&» separa colaboraciones («Joji & BENEE»), salvo cuando lo que sigue
        // empieza por «the » («Royal & the Serpent» es el nombre del grupo).
        val amp = cut.indexOf('&')
        if (amp >= 0 && !cut.substring(amp + 1).trimStart().startsWith("the ")) {
            cut = cut.substring(0, amp)
        }
        // Nombres de grupo en mayúsculas sostenidas («DANCE WITH THE DEAD»): ahí
        // el «WITH» es nombre, no marcador de colaboración, así que los
        // marcadores de palabra no se aplican; «&»/«;»/«,'' sí, porque en
        // mayúsculas sostenidas también hay colaboraciones («F.O.O.L & SKUM»).
        // Los nombres sin latinas (kanji, kana…) no tienen mayúsculas y no
        // entran en este caso: «米津玄師 & 宇多田ヒカル» sí se parte.
        val allCaps = a.any { it.isUpperCase() } && a.none { it.isLowerCase() }
        if (!allCaps) cut = FEAT_MARK.split(cut).first()
        return cut.trim().trim(',').trim().ifBlank { a }
    }

    /**
     * Artistas derivados de la lista de canciones (evita la columna
     * NUMBER_OF_TRACKS). Con [ArtistGrouping.MAIN_ONLY] las pistas con
     * colaboraciones se agrupan bajo su artista principal ([mainArtistOf]) y
     * las grafías que solo difieren en mayúsculas («DAOKO»/«Daoko») se funden
     * en una entrada con la grafía más frecuente; con [ArtistGrouping.SEPARATE]
     * cada cadena de artista es su propia entrada.
     */
    fun artistsFrom(songs: List<Song>, grouping: ArtistGrouping = ArtistGrouping.SEPARATE): List<Artist> {
        if (grouping == ArtistGrouping.SEPARATE) {
            return songs.groupBy { it.artist }
                .map { (name, list) -> Artist(name, list.size) }
                .sortedBy { it.name.lowercase() }
        }
        // «Solo principal»: una entrada por artista principal. Las grafías que
        // solo difieren en mayúsculas («DAOKO» y «Daoko») son el mismo artista:
        // la clave es el nombre principal en minúsculas y la grafía que se
        // muestra es la que tiene más canciones (empate: la primera en orden
        // de pistas).
        return songs.groupBy { mainArtistOf(it.artist).lowercase() }
            .map { (_, list) ->
                val display = list.groupBy { mainArtistOf(it.artist) }
                    .maxByOrNull { it.value.size }?.key
                    ?: mainArtistOf(list.first().artist)
                Artist(display, list.size)
            }
            .sortedBy { it.name.lowercase() }
    }

    fun genres(context: Context): List<Genre> {
        val out = ArrayList<Genre>()
        val proj = arrayOf(MediaStore.Audio.Genres.NAME)
        context.contentResolver.query(
            MediaStore.Audio.Genres.EXTERNAL_CONTENT_URI, proj, null, null,
            "${MediaStore.Audio.Genres.NAME} COLLATE NOCASE ASC"
        )?.use { c ->
            val nameI = c.getColumnIndexOrThrow(MediaStore.Audio.Genres.NAME)
            while (c.moveToNext()) {
                val n = c.getString(nameI) ?: continue
                if (n.isNotBlank()) out += Genre(n, 0)
            }
        }
        return out
    }

    /**
     * Canciones de un artista. Con [ArtistGrouping.MAIN_ONLY] incluye también
     * sus colaboraciones («A feat. B» pertenece al artista «A»), que es lo que
     * se muestra al abrir un artista de la lista agrupada.
     */
    fun songsByArtist(
        songs: List<Song>,
        artist: String,
        grouping: ArtistGrouping = ArtistGrouping.SEPARATE,
    ): List<Song> =
        if (grouping == ArtistGrouping.MAIN_ONLY)
            songs.filter { mainArtistOf(it.artist).equals(artist, ignoreCase = true) }
        else
            songs.filter { it.artist.equals(artist, ignoreCase = true) }

    /** Canciones de un género: consulta la URI de MIEMBROS del género
     *  (Genres.Members), no la URI del género: esta última solo acepta columnas
     *  de géneros y consultarla con columnas de Media lanza
     *  IllegalArgumentException: "Invalid column title". */
    fun songsByGenre(context: Context, genre: String): List<Song> {
        val gid = genreId(context, genre)
        if (gid < 0) return emptyList()
        val genreUri = MediaStore.Audio.Genres.Members.getContentUri("external", gid)
        val out = ArrayList<Song>()
        val proj = arrayOf(
            MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.ALBUM_ID, MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.TRACK, MediaStore.Audio.Media.DATA,
        )
        runCatching {
            context.contentResolver.query(genreUri, proj, null, null, null)?.use { c ->
                val idI = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleI = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val artistI = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val albumI = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                val albumIdI = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
                val durI = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val trackI = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TRACK)
                val dataI = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)
                while (c.moveToNext()) {
                    val path = c.getString(dataI) ?: continue
                    val ext = path.substringAfterLast('.', "").lowercase()
                    if (ext !in AUDIO_EXT) continue
                    out += Song(
                        c.getLong(idI), c.getString(titleI) ?: "(sin título)",
                        cleanArtist(c.getString(artistI)), c.getString(albumI) ?: "(sin álbum)",
                        c.getLong(albumIdI), c.getLong(durI), c.getInt(trackI), path,
                    )
                }
            }
        }
        return out
    }

    private fun genreId(context: Context, genre: String): Long {
        return runCatching {
            context.contentResolver.query(
                MediaStore.Audio.Genres.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Audio.Genres._ID),
                "${MediaStore.Audio.Genres.NAME}=?", arrayOf(genre), null
            )?.use { c -> if (c.moveToFirst()) c.getLong(0) else -1 } ?: -1
        }.getOrDefault(-1)
    }

    /** URI de la carátula del álbum (MediaStore album art). */
    fun albumArtUri(context: Context, albumId: Long): Uri =
        ContentUris.withAppendedId(MediaStore.Audio.Albums.EXTERNAL_CONTENT_URI, albumId)

    /** Dispara el escáner MediaStore sobre una carpeta (para "Escanear ahora"). */
    fun scanFolder(context: Context, dir: java.io.File) {
        android.media.MediaScannerConnection.scanFile(
            context, arrayOf(dir.absolutePath), null, null
        )
    }
}
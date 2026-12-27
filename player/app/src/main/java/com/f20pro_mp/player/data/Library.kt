package com.f20pro_mp.player.data

import android.content.ContentUris
import android.content.Context
import android.media.MediaScannerConnection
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

    /**
     * Rutas de fichero REALES de las carpetas excluidas de la biblioteca
     * (Ajustes → Almacenamiento, botón de papelera). Las entradas pueden ser
     * marcadores («internal» / «sd», resueltos a la ruta de la carpeta de
     * música por defecto) o rutas absolutas de carpetas añadidas con el
     * selector y luego eliminadas. Se comparan con [isExcludedPath].
     *
     * Una carpeta AÑADIDA a mano gana a la exclusión de la carpeta por defecto
     * que exactamente coincide: si el usuario excluyó «Tarjeta SD» pero luego
     * añadió a mano la carpeta Music de la SD, la adición explícita manda y sus
     * canciones vuelven a verse (evita el estado contradictorio en que la marca
     * «sd» quedaba excluida y la carpeta añadida a mano no se veía).
     */
    fun excludedPaths(context: Context): List<String> {
        val prefs = Prefs.get(context)
        val excluded = prefs.excludedFolders()
        if (excluded.isEmpty()) return emptyList()
        val paths = excluded.mapNotNull { ex ->
            when (ex) {
                "internal" -> defaultMusicDirs(context).firstOrNull { it.second == "internal" }?.first
                "sd" -> defaultMusicDirs(context).firstOrNull { it.second == "sd" }?.first
                else -> ex
            }
        }.filterNotNull()
        // La carpeta añadida explícitamente (con su ruta real resuelta) cancela
        // la exclusión de la carpeta por defecto que coincide exactamente.
        val added = prefs.folders().mapNotNull { fsPathOfFolderUri(context, it) }.toSet()
        return if (added.isEmpty()) paths else paths.filter { p -> added.none { a -> p == a } }
    }

    /**
     * ¿Está [path] dentro (o es) alguna de las rutas excluidas? Compara por
     * segmentos de ruta: excluir «/storage/emulated/0/Music» no debe excluir
     * también una vecina como «/storage/emulated/0/MusicBackup».
     */
    fun isExcludedPath(path: String, excluded: List<String>): Boolean =
        excluded.any { p -> path == p || path.startsWith(if (p.endsWith('/')) p else "$p/") }

    /**
     * Ruta de fichero real de una carpeta elegida con el selector de Android.
     * El selector (SAF, proveedor de almacenamiento externo) devuelve URIs tipo
     * «content://com.android.externalstorage.documents/tree/primary%3AMusic»:
     * su identificador de documento («primary:Music», «1A2B-3C4D:Music/X») se
     * traduce aquí a «/storage/emulated/0/Music» o «/storage/1A2B-3C4D/Music/X»
     * para poder compararlas con las rutas DATA de MediaStore y pasarlas a
     * [android.media.MediaScannerConnection.scanFile]. La ruta del URI
     * («/tree/primary:Music») NO es una ruta de fichero: antes se pasaba tal
     * cual al escáner, que la ignoraba en silencio. Devuelve null si la URI no
     * procede del proveedor de almacenamiento externo (no se puede mapear a
     * disco).
     */
    fun fsPathOfFolderUri(context: Context, uriStr: String): String? = runCatching {
        val uri = android.net.Uri.parse(uriStr)
        when (uri.scheme) {
            "file" -> uri.path
            "content" -> {
                // El selector (OpenDocumentTree) devuelve URIs de tipo TREE
                // («…/tree/<docId>»); DocumentsContract.getDocumentId sólo entiende
                // «…/document/<docId>» y devuelve null para los tree (la carpeta
                // no se resolvía a ruta de disco y la exclusión/inclusión fallaba
                // en silencio). El docId se saca directo de la ruta decodificada
                // (uri.path ya viene sin %XX), válido para tree y document.
                val rawPath = uri.path
                val docId = when {
                    rawPath == null -> null
                    rawPath.startsWith("/tree/") -> rawPath.removePrefix("/tree/")
                    rawPath.startsWith("/document/") -> rawPath.removePrefix("/document/")
                    else -> null
                }
                if (docId != null && uri.authority == "com.android.externalstorage.documents") {
                    val sep = docId.indexOf(':')
                    if (sep <= 0) null else {
                        val vol = docId.substring(0, sep)
                        val rel = docId.substring(sep + 1)
                        val base = if (vol.equals("primary", ignoreCase = true)) {
                            android.os.Environment.getExternalStorageDirectory().absolutePath
                        } else {
                            val sm = context.getSystemService(Context.STORAGE_SERVICE)
                                as? android.os.storage.StorageManager
                            sm?.storageVolumes?.firstOrNull { it.directory?.name.equals(vol, true) }?.directory?.absolutePath
                                ?: java.io.File("/storage/$vol").takeIf { it.isDirectory }?.absolutePath
                        }
                        when {
                            base == null -> null
                            rel.isEmpty() -> base
                            else -> "$base/$rel"
                        }
                    }
                } else rawPath?.takeIf { it.startsWith("/storage") }
            }
            else -> null
        }
    }.getOrNull()

    /** Canciones de MediaStore excluyendo las carpetas marcadas como eliminadas en Ajustes. */
    fun songs(context: Context): List<Song> {
        val out = ArrayList<Song>()
        val excluded = excludedPaths(context)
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
        // MediaStore puede lanzar excepciones transitorias en este dispositivo
        // («Volume external_primary not found» cuando la SD se está remontando o
        // MediaProvider se reinicia). Sin contener, la excepción revienta el hilo
        // de recarga de la biblioteca (FATAL EXCEPTION en Thread-2 y muerte de la
        // app). Si falla, devolvemos lo recogido hasta entonces (vacío al primer
        // intento) y el próximo recarga (onResume / «Escanear») lo reintenta.
        runCatching {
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
                    if (isExcludedPath(path, excluded)) continue
                    out += Song(
                        id = c.getLong(idI),
                        title = c.getString(titleI) ?: Strings.current.noTitle,
                        artist = cleanArtist(c.getString(artistI)),
                        album = c.getString(albumI) ?: Strings.current.noAlbum,
                        albumId = c.getLong(albumIdI),
                        durationMs = c.getLong(durI),
                        trackNo = c.getInt(trackI),
                        path = path,
                    )
                }
            }
        }
        return out
    }

    private fun cleanArtist(a: String?): String =
        if (a.isNullOrBlank() || a == "<unknown>") Strings.current.unknownArtist else a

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
                .map { (name, list) -> Artist(name, list.size, coverAlbumOf(list)) }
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
                Artist(display, list.size, coverAlbumOf(list))
            }
            .sortedBy { it.name.lowercase() }
    }

    /** Portada de la miniatura de un artista: el álbum de la primera pista del
     *  grupo con álbum conocido (`songs` llega ordenada por título); 0 si
     *  ninguna trae álbum, y la miniatura cae en el degradado. */
    private fun coverAlbumOf(list: List<Song>): Long =
        list.firstOrNull { it.albumId > 0 }?.albumId ?: 0L

    /**
     * Géneros de MediaStore. Con carpetas excluidas (Ajustes → Almacenamiento),
     * solo se listan los géneros que tienen alguna pista fuera de ellas: un
     * género cuyas canciones vivan todas en carpetas excluidas desaparece de la
     * pestaña «Géneros» en vez de seguir mostrando pistas que ya no están en
     * la biblioteca. Sin exclusiones activas se listan todos (comportamiento
     * de siempre, sin consultas extra).
     */
    fun genres(context: Context): List<Genre> {
        val excluded = excludedPaths(context)
        val out = ArrayList<Genre>()
        val proj = arrayOf(MediaStore.Audio.Genres._ID, MediaStore.Audio.Genres.NAME)
        // runCatching: misma contención que en [songs] contra los fallos
        // transitorios de MediaStore («Volume external_primary not found»).
        runCatching {
            context.contentResolver.query(
                MediaStore.Audio.Genres.EXTERNAL_CONTENT_URI, proj, null, null,
                "${MediaStore.Audio.Genres.NAME} COLLATE NOCASE ASC"
            )?.use { c ->
                val idI = c.getColumnIndexOrThrow(MediaStore.Audio.Genres._ID)
                val nameI = c.getColumnIndexOrThrow(MediaStore.Audio.Genres.NAME)
                while (c.moveToNext()) {
                    val n = c.getString(nameI) ?: continue
                    if (n.isBlank()) continue
                    if (excluded.isNotEmpty() && !genreHasIncludedSong(context, c.getLong(idI), excluded)) continue
                    out += Genre(n, 0)
                }
            }
        }
        return out
    }

    /**
     * ¿Tiene el género alguna pista fuera de las rutas [excluded]? Se consulta
     * la tabla de miembros del género ([MediaStore.Audio.Genres.Members]) y se
     * corta en cuanto aparece una pista incluida; si la consulta falla se
     * conserva el género (comportamiento anterior, «fail-open»). Solo se llama
     * con exclusiones activas.
     */
    private fun genreHasIncludedSong(context: Context, genreId: Long, excluded: List<String>): Boolean =
        runCatching {
            val uri = MediaStore.Audio.Genres.Members.getContentUri("external", genreId)
            context.contentResolver.query(uri, arrayOf(MediaStore.Audio.Media.DATA), null, null, null)?.use { c ->
                val dataI = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)
                var found = false
                while (c.moveToNext() && !found) {
                    val p = c.getString(dataI)
                    if (p != null && !isExcludedPath(p, excluded)) found = true
                }
                found
            } ?: false
        }.getOrDefault(true)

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
        // Mismo filtro de carpetas excluidas que [songs]: el detalle de un
        // género no puede reproducir pistas de carpetas deseleccionadas.
        val excluded = excludedPaths(context)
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
                    if (isExcludedPath(path, excluded)) continue
                    out += Song(
                        c.getLong(idI), c.getString(titleI) ?: Strings.current.noTitle,
                        cleanArtist(c.getString(artistI)), c.getString(albumI) ?: Strings.current.noAlbum,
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
        MediaScannerConnection.scanFile(
            context, arrayOf(dir.absolutePath), null, null
        )
    }

    /**
     * Lanza MediaScanner sobre las carpetas de música INCLUIDAS: las carpetas
     * por defecto (interna/SD) que no estén excluidas y las carpetas añadidas
     * con el selector, resueltas a su ruta de fichero real (la ruta del URI
     * SAF, como «/tree/primary:Music», no es una ruta de disco y el escáner
     * la ignoraba en silencio). Las carpetas excluidas se omiten: escanear
     * no debe re-indexar lo que el usuario quitó de la biblioteca.
     *
     * Solo indexa: el llamador debe esperar a que el escáner actualice el
     * índice y luego consultar [songs]. Sin este escaneo, [songs] solo lee
     * lo que MediaStore ya tenía indexado: en el primer arranque, al copiar
     * canciones o al remontar la SD/MediaProvider, el índice puede estar
     * vacío aunque haya ficheros en disco (por eso «Escanear ahora»
     * funcionaba y el arranque no).
     */
    fun scanIncludedFolders(context: Context) {
        val prefs = Prefs.get(context)
        val excluded = prefs.excludedFolders()
        val excludedPaths = excludedPaths(context)
        val paths = mutableListOf<String>()
        defaultMusicDirs(context).forEach { (path, tag) ->
            if (tag !in excluded && !isExcludedPath(path, excludedPaths)) paths += path
        }
        prefs.folders().forEach { uriStr ->
            fsPathOfFolderUri(context, uriStr)?.let { p ->
                if (!isExcludedPath(p, excludedPaths) && paths.none { it == p }) paths += p
            }
        }
        if (paths.isNotEmpty()) MediaScannerConnection.scanFile(context, paths.toTypedArray(), null, null)
    }
}
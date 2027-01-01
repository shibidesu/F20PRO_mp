package com.f20pro_mp.player.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale

/**
 * Backend de playlists: un archivo `.m3u` por playlist en
 * `filesDir/playlist/<slug>.m3u` (formato [M3U]), expuesto como [StateFlow]
 * para que la UI reaccione a altas/bajas/ediciones. El `id` de una playlist
 * es el slug del nombre de archivo sin extensión, normalizado a minúsculas
 * (canónico: lo que la UI ve y lo que se escribe al crear), y `createdAt`
 * es el `File.lastModified()` del archivo. Si existen variantes externas
 * con distinta capitalización (`Rock.m3u` y `rock.m3u`), [load] expone una
 * sola, prefiriendo el archivo en minúsculas, y [file] resuelve la variante
 * real en disco en vez de normalizar a ciegas. Las canciones se
 * referencian por su ruta absoluta; las que desaparezcan de la biblioteca
 * se ignoran al resolver ([songsOf]).
 *
 * Toda escritura va primero a `<slug>.tmp` y se publica con `Files.move`
 * (`ATOMIC_MOVE` + `REPLACE_EXISTING`, sin borrar el destino antes); el
 * [StateFlow] solo se actualiza tras una escritura exitosa y todas las
 * operaciones mutantes se serializan con el mismo [lock]. La playlist
 * «Favoritos» es el archivo fijo `favoritos.m3u` (id `favoritos`): se crea
 * vacío en [ensureLoaded] si falta, no se puede borrar ni renombrar y su
 * nombre de pantalla viene de [Strings.favorites], no del archivo.
 */
object PlaylistStore {

    const val FAVORITES_ID = "favoritos"

    data class Playlist(
        val id: String,
        val name: String,
        /** Pistas en orden, sin duplicados por [M3U.Entry.path] exacto. */
        val entries: List<M3U.Entry>,
        val createdAt: Long,
    ) {
        val paths: List<String> get() = entries.map { it.path }
    }

    private val _playlists = MutableStateFlow<List<Playlist>>(emptyList())
    val playlists: StateFlow<List<Playlist>> = _playlists

    private var loaded = false
    private val lock = Any()

    fun ensureLoaded(context: Context) {
        synchronized(lock) {
            if (loaded) return
            // Favoritos: archivo fijo creado eager y vacío si falta. No es
            // una migración: no depende del permiso ni de la biblioteca.
            // `loaded` solo se marca tras la escritura/carga: si la creación
            // falla, la próxima llamada reintenta.
            val favoritesFile = file(context, FAVORITES_ID)
            if (!favoritesFile.exists()) {
                if (!writeAtomically(context, FAVORITES_ID, M3U.format(Strings.current.favorites, emptyList()))) {
                    return
                }
            }
            _playlists.value = load(context)
            loaded = true
        }
    }

    private fun dir(context: Context): File = File(context.filesDir, "playlist")

    /**
     * Archivo de [id] tal como existe en disco: primero la forma en
     * minúsculas (canónica), luego cualquier variante con otra
     * capitalización (determinista, por nombre). Sin normalizar a ciegas:
     * si solo existe `Rock.m3u`, operar sobre `rock.m3u` crearía un
     * duplicado; si existen ambas, se usa siempre la de minúsculas, la
     * misma que expone [load]. Sin archivo previo, la forma en minúsculas.
     */
    private fun file(context: Context, id: String): File {
        val d = dir(context)
        val wanted = id.lowercase(Locale.ROOT)
        val variants = d.listFiles()
            ?.filter { it.isFile && it.nameWithoutExtension.lowercase(Locale.ROOT) == wanted && it.name.lowercase(Locale.ROOT).endsWith(".m3u") }
            .orEmpty()
        return variants.firstOrNull { it.name == "$wanted.m3u" }
            ?: variants.minByOrNull { it.name }
            ?: File(d, "$wanted.m3u")
    }

    private fun legacyFile(context: Context): File = File(context.filesDir, "playlists.json")

    private fun load(context: Context): List<Playlist> {
        val d = dir(context)
        if (!d.isDirectory) return emptyList()
        return runCatching {
            // Agrupar por id en minúsculas: `Rock.m3u` y `rock.m3u` son la
            // misma playlist, no dos. Se prefiere el archivo en minúsculas
            // (canónico); sin él, la variante determinista por nombre.
            val files = d.listFiles()
                ?.filter { it.isFile && it.name.lowercase(Locale.ROOT).endsWith(".m3u") }
                ?.groupBy { it.nameWithoutExtension.lowercase(Locale.ROOT) }
                .orEmpty()
            files.mapNotNull { (id, variants) ->
                val f = variants.firstOrNull { it.name == "$id.m3u" } ?: variants.minByOrNull { it.name } ?: return@mapNotNull null
                val parsed = runCatching { M3U.parse(f.readText(Charsets.UTF_8)) }.getOrNull()
                    ?: return@mapNotNull null
                Playlist(
                    id = id,
                    // Favoritos: nombre de pantalla desde I18n, no del archivo.
                    name = if (id == FAVORITES_ID) Strings.current.favorites
                        else parsed.name?.takeIf { it.isNotBlank() } ?: id,
                    // Dedup solo por path no vacío: los EXTINF sin ruta
                    // (flushPending en parse) no deben colapsarse entre sí.
                    entries = run {
                        val seen = mutableSetOf<String>()
                        parsed.entries.filter { it.path.isEmpty() || seen.add(it.path) }
                    },
                    createdAt = f.lastModified(),
                )
            }
                .sortedWith(
                    compareBy<Playlist> { if (it.id == FAVORITES_ID) 0 else 1 }
                        .thenBy { it.name.lowercase(Locale.ROOT) }
                )
        }.getOrDefault(emptyList())
    }

    /**
     * Escribe [content] a `<id>.tmp` y lo publica con `Files.move`
     * (`ATOMIC_MOVE` + `REPLACE_EXISTING`); si el FS no soporta movimiento
     * atómico, reintenta con solo `REPLACE_EXISTING`, sin borrar el destino
     * antes: una copia buena previa nunca se destruye en el fallback.
     * Devuelve false si falla (el `.tmp` se limpia, el destino queda intacto).
     */
    private fun writeAtomically(context: Context, id: String, content: String): Boolean {
        val d = dir(context)
        if (!d.exists()) d.mkdirs()
        val targetFile = file(context, id)
        // El .tmp va junto a la variante real del destino (p. ej. Rock.tmp
        // para Rock.m3u), no junto a una forma normalizada inexistente.
        val tmp = File(targetFile.parentFile, targetFile.nameWithoutExtension + ".tmp").toPath()
        val target = targetFile.toPath()
        return runCatching {
            Files.write(tmp, content.toByteArray(Charsets.UTF_8))
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (e: AtomicMoveNotSupportedException) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
            }
            true
        }.getOrElse {
            runCatching { Files.deleteIfExists(tmp) }
            false
        }
    }

    /** Publica en el StateFlow releyendo el disco (solo tras éxito en disco). */
    private fun refresh(context: Context) {
        _playlists.value = load(context)
    }

    /**
     * Slug único contra los ids ya presentes (salvo [excludeId]), comparando
     * en minúsculas; `-2`, `-3`, … Devuelve siempre el slug en minúsculas.
     */
    private fun uniqueSlug(base: String, taken: Set<String>, excludeId: String? = null): String {
        val normalizedBase = base.lowercase(Locale.ROOT)
        val normalizedTaken = taken.map { it.lowercase(Locale.ROOT) }.toSet()
        val normalizedExclude = excludeId?.lowercase(Locale.ROOT)
        if (normalizedBase !in normalizedTaken || normalizedBase == normalizedExclude) return normalizedBase
        var n = 2
        while (true) {
            val candidate = "$normalizedBase-$n"
            if (candidate !in normalizedTaken || candidate == normalizedExclude) return candidate
            n++
        }
    }

    private fun entryOf(song: Song): M3U.Entry =
        M3U.Entry(M3U.secondsOf(song.durationMs), song.artist, song.title, song.path)

    /**
     * Crea una playlist vacía. Nombre en blanco: no crea nada (null).
     * Nombre sin caracteres alfanuméricos: slug fallback `playlist` con
     * sufijo único; colisión de slug: `-2`, `-3`, … conservando el nombre
     * de pantalla en `#PLAYLIST`. `favoritos` queda reservado.
     */
    fun create(context: Context, name: String): Playlist? {
        val display = name.trim()
        if (display.isBlank()) return null
        synchronized(lock) {
            val base = M3U.slugify(display).ifEmpty { "playlist" }
            val id = uniqueSlug(base, load(context).map { it.id }.toSet() + FAVORITES_ID)
            val playlist = Playlist(id, display, emptyList(), System.currentTimeMillis())
            if (!writeAtomically(context, id, M3U.format(display, emptyList()))) return null
            refresh(context)
            return playlist.copy(createdAt = file(context, id).lastModified())
        }
    }

    fun delete(context: Context, id: String) {
        val pid = id.lowercase(Locale.ROOT)
        if (pid == FAVORITES_ID) return
        synchronized(lock) {
            val target = file(context, pid)
            val existed = target.exists()
            if (existed && !target.delete()) return
            refresh(context)
        }
    }

    fun rename(context: Context, id: String, name: String) {
        val pid = id.lowercase(Locale.ROOT)
        if (pid == FAVORITES_ID) return
        val display = name.trim()
        if (display.isBlank()) return
        synchronized(lock) {
            val current = load(context).firstOrNull { it.id == pid } ?: return
            if (current.name == display && M3U.slugify(display).ifEmpty { "playlist" } == pid) return
            val base = M3U.slugify(display).ifEmpty { "playlist" }
            val newId = uniqueSlug(base, load(context).map { it.id }.toSet() + FAVORITES_ID, excludeId = pid)
            if (!writeAtomically(context, newId, M3U.format(display, current.entries))) return
            if (newId != pid && !file(context, pid).delete()) {
                // Rollback: el archivo nuevo ya está en disco pero el viejo
                // no pudo borrarse; quitar el nuevo y dejar el viejo intacto.
                if (!file(context, newId).delete()) {
                    // Ni el viejo ni el nuevo se pudieron borrar: el disco
                    // tiene ambos, así que la UI debe reflejarlo.
                    refresh(context)
                }
                return
            }
            refresh(context)
        }
    }

    fun addSong(context: Context, playlistId: String, song: Song) {
        val pid = playlistId.lowercase(Locale.ROOT)
        synchronized(lock) {
            val current = load(context).firstOrNull { it.id == pid } ?: return
            if (song.path in current.paths) return // dedup por path exacto
            val updated = current.copy(entries = current.entries + entryOf(song))
            if (writeAtomically(context, pid, M3U.format(updated.name, updated.entries))) {
                refresh(context)
            }
        }
    }

    fun removeSong(context: Context, playlistId: String, song: Song) {
        val pid = playlistId.lowercase(Locale.ROOT)
        synchronized(lock) {
            val current = load(context).firstOrNull { it.id == pid } ?: return
            if (song.path !in current.paths) return
            val updated = current.copy(entries = current.entries.filterNot { it.path == song.path })
            if (writeAtomically(context, pid, M3U.format(updated.name, updated.entries))) {
                refresh(context)
            }
        }
    }

    /** Añade la canción a Favoritos si no está, o la quita si ya está (por path). */
    fun toggleFavorite(context: Context, song: Song) {
        synchronized(lock) {
            val current = load(context).firstOrNull { it.id == FAVORITES_ID }
                ?: Playlist(FAVORITES_ID, Strings.current.favorites, emptyList(), System.currentTimeMillis())
            val updated = if (song.path in current.paths) {
                current.copy(entries = current.entries.filterNot { it.path == song.path })
            } else {
                current.copy(entries = current.entries + entryOf(song))
            }
            if (writeAtomically(context, FAVORITES_ID, M3U.format(updated.name, updated.entries))) {
                refresh(context)
            }
        }
    }

    fun isFavorite(playlist: Playlist, song: Song): Boolean = song.path in playlist.paths

    /**
     * Resuelve las rutas de una playlist contra el mapa `path -> Song` de la
     * biblioteca actual, en su orden; las rutas ausentes se omiten.
     */
    fun songsOf(playlist: Playlist, byPath: Map<String, Song>): List<Song> =
        playlist.entries.mapNotNull { byPath[it.path] }

    // ------------------------------------------------------------ migración
    /** Playlist del JSON legado: nombre y ids de MediaStore, sin resolver. */
    internal data class LegacyPlaylist(val name: String, val songIds: List<Long>)

    /** Playlist lista para escribir: nombre de pantalla y pistas resueltas. */
    internal data class PlannedPlaylist(val name: String, val entries: List<M3U.Entry>)

    /**
     * Planifica la migración sin tocar disco ni MediaStore (puro, testeable):
     * devuelve null si algún `songId` legado no resuelve en [byId] (huérfano:
     * abortar sin borrar el JSON ni marcar la flag). Si resuelve todo,
     * conserva el orden de cada playlist, deduplica por path y usa el nombre
     * `playlist` si el legado está en blanco.
     */
    internal fun planMigration(legacy: List<LegacyPlaylist>, byId: Map<Long, Song>): List<PlannedPlaylist>? {
        if (legacy.flatMap { it.songIds }.any { it !in byId }) return null
        return legacy.map { legacyPlaylist ->
            PlannedPlaylist(
                name = legacyPlaylist.name.trim().ifBlank { "playlist" },
                entries = legacyPlaylist.songIds.map { entryOf(byId.getValue(it)) }.distinctBy { it.path },
            )
        }
    }

    /**
     * Migra `filesDir/playlists.json` (ids de MediaStore) a `.m3u` resolviendo
     * los ids con [Library.songs]. Idempotente y guardada por
     * [Prefs.playlistsM3uMigrated]: si algún id no resuelve, aborta sin
     * escribir nada, sin borrar el JSON y sin marcar la flag. Antes de borrar
     * se re-lee cada `.m3u` de disco y se compara el conjunto/orden de rutas
     * con el resuelto. Un reintento tras un intento incompleto reutiliza los
     * `.m3u` ya escritos con el mismo nombre y las mismas rutas (en vez de
     * crear un duplicado con sufijo) y solo escribe los que faltan. La flag
     * solo se marca tras el borrado del JSON. No se llama desde
     * [ensureLoaded]: corre antes del permiso.
     */
    fun migrateLegacyIfNeeded(context: Context) {
        synchronized(lock) {
            val prefs = Prefs.get(context)
            if (prefs.playlistsM3uMigrated) return
            val legacy = legacyFile(context)
            if (!legacy.exists()) {
                prefs.playlistsM3uMigrated = true
                return
            }
            val legacyParsed: List<LegacyPlaylist> = runCatching {
                val arr = JSONArray(legacy.readText())
                (0 until arr.length()).map { i ->
                    val o = arr.getJSONObject(i)
                    val ids = JSONArray(o.optString("songs", "[]"))
                    LegacyPlaylist(o.optString("name", ""), (0 until ids.length()).map { ids.getLong(it) })
                }
            }.getOrElse { return } // legado corrupto: no borrar ni marcar

            // Planificar antes de escribir nada: un huérfano aborta entero.
            val planned = planMigration(legacyParsed, Library.songs(context).associateBy { it.id })
                ?: return

            data class Target(val id: String, val name: String, val expectedPaths: List<String>)
            val targets = mutableListOf<Target>()
            val taken = load(context).map { it.id }.toMutableSet()
            taken += FAVORITES_ID // reservado
            val writtenThisRun = mutableSetOf<String>()
            for (playlist in planned) {
                val expectedPaths = playlist.entries.map { it.path }
                // Reintento tras intento incompleto: un .m3u ya escrito en un
                // intento anterior (mismo nombre y mismas rutas) se reutiliza;
                // los escritos en esta misma ejecución no cuentan, para que
                // dos playlists legadas idénticas sigan siendo dos archivos.
                val alreadyWritten = load(context).firstOrNull { existing ->
                    existing.id != FAVORITES_ID &&
                        existing.id !in writtenThisRun &&
                        existing.name == playlist.name &&
                        existing.paths == expectedPaths
                }
                if (alreadyWritten != null) {
                    targets += Target(alreadyWritten.id, playlist.name, expectedPaths)
                    continue
                }
                val id = uniqueSlug(M3U.slugify(playlist.name).ifEmpty { "playlist" }, taken)
                if (!writeAtomically(context, id, M3U.format(playlist.name, playlist.entries))) return
                taken += id
                writtenThisRun += id
                targets += Target(id, playlist.name, expectedPaths)
            }
            // Verificar en disco, no solo la existencia: el conjunto y el
            // orden de rutas de cada .m3u deben ser los resueltos.
            for (target in targets) {
                val onDisk = runCatching {
                    M3U.parse(file(context, target.id).readText(Charsets.UTF_8))
                        .entries.map { it.path }
                }.getOrNull()
                if (onDisk != target.expectedPaths) return
            }
            if (!legacy.delete()) return
            prefs.playlistsM3uMigrated = true
            refresh(context)
        }
    }
}
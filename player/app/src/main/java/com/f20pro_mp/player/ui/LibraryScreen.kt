@file:OptIn(ExperimentalFoundationApi::class)

package com.f20pro_mp.player.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.Icon
import androidx.compose.material.Text
import androidx.compose.material.TextField
import androidx.compose.material.TextFieldDefaults
import androidx.compose.material.AlertDialog
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.f20pro_mp.player.data.AlbumArt
import com.f20pro_mp.player.data.Artist
import com.f20pro_mp.player.data.Genre
import com.f20pro_mp.player.data.Library
import com.f20pro_mp.player.data.LocalStrings
import com.f20pro_mp.player.data.PlaylistStore
import com.f20pro_mp.player.data.Prefs
import com.f20pro_mp.player.data.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

private val GRADIENTS = listOf(
    listOf(0xFF7B2D64, 0xFFF7764A), listOf(0xFF1F6F8B, 0xFF54CBC0),
    listOf(0xFF41295A, 0xFF2F0743), listOf(0xFFC33764, 0xFF1D2671),
    listOf(0xFF0F2027, 0xFF2C5364), listOf(0xFFE65C00, 0xFFF9D423),
    listOf(0xFF3A1C71, 0xFFD76D77), listOf(0xFF134E5E, 0xFF71B280),
)

private fun gradFor(name: String): Brush {
    val g = GRADIENTS[Math.abs(name.hashCode()) % GRADIENTS.size]
    return Brush.linearGradient(listOf(Color(g[0]), Color(g[1])))
}

/**
 * Canal de navegación por botones físicos del dispositivo, registrado por la
 * lista visible mientras es la página activa (diseño #74 + botones físicos):
 *  - [scrollStep]: la rueda (giro) mueve la selección fila a fila, sin tocar
 *    el volumen del sistema.
 *  - [activate]: el botón físico de play reproduce la canción seleccionada o
 *    abre el elemento seleccionado (artista/género/playlist).
 */
object LibraryNav {
    var scrollStep: ((Int) -> Unit)? = null
    var activate: (() -> Unit)? = null

    /** Botones físicos atrás/siguiente: ciclan las pestañas de la biblioteca
     *  (canciones → artistas → géneros → playlists), +1 adelante / -1 atrás. */
    var cycleTab: ((Int) -> Unit)? = null
}

private const val ROW_DP = 52

/**
 * Navegación por rueda de una lista: la rueda mueve la selección fila a fila
 * (desplazándola hasta dejarla visible) y el botón físico de play la activa
 * ([LibraryNav]). Con la aceleración de la rueda activa (menú de depuración),
 * los clics seguidos en el mismo sentido recorren varias filas por paso
 * ([WheelAccelState]). La selección siempre está resaltada; por defecto, el
 * primer elemento. El scroll con el dedo o la barra también sincroniza la
 * selección con la primera fila visible.
 *
 * @param itemFlat para cada elemento, su índice de fila en el LazyColumn
 *   (contando los separadores de letra pegajosos).
 * @param flatToItem para cada fila, el índice de elemento que representa (-1 en
 *   separadores); null en listas sin separadores (identidad).
 */
@Suppress("UNUSED_PARAMETER")
@Composable
private fun WheelNav(
    listState: LazyListState,
    selected: Int,
    itemCount: Int,
    itemFlat: IntArray,
    flatToItem: IntArray?,
    prefs: Prefs,
    onSelectedChange: (Int) -> Unit,
    onActivate: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val sel by rememberUpdatedState(selected)
    val count by rememberUpdatedState(itemCount)
    val flat by rememberUpdatedState(itemFlat)
    val change by rememberUpdatedState(onSelectedChange)
    val act by rememberUpdatedState(onActivate)
    val flatMap by rememberUpdatedState(flatToItem)
    val lastWheelStep = remember { mutableLongStateOf(0L) }
    // Aceleración progresiva de la rueda (menú de depuración): los clics seguidos
    // en el mismo sentido acumulan un multiplicador de filas por paso. El estado
    // vive por lista, así que cambiar de pestaña reinicia la aceleración.
    val accel = remember { WheelAccelState() }
    DisposableEffect(listState, itemCount) {
        val step: (Int) -> Unit = { dir ->
            val now = System.currentTimeMillis()
            val rows = accel.rows(now, dir, WheelAccelConfig.read(prefs))
            lastWheelStep.longValue = now
            val n = (sel + dir * rows).coerceIn(0, (count - 1).coerceAtLeast(0))
            if (count > 0 && n != sel) {
                change(n)
                // La seleccionada queda centrada en pantalla: se ven por igual las
                // canciones de antes y las de después (no pegada al borde superior).
                scope.launch { listState.centerRow(flat[n], flat) }
            }
        }
        val activateNow: () -> Unit = { if (count > 0) act() }
        LibraryNav.scrollStep = step
        LibraryNav.activate = activateNow
        onDispose {
            if (LibraryNav.scrollStep === step) LibraryNav.scrollStep = null
            if (LibraryNav.activate === activateNow) LibraryNav.activate = null
        }
    }
    // Arrastre con el dedo o con la barra de desplazamiento: la selección sigue al
    // elemento que queda en el centro de la pantalla a medida que se desplaza, en
    // vez de quedarse atrás. Se dispara por cambio de posición de scroll (cubre
    // tanto el arrastre de la lista como el de la barra fina); se ignora la
    // emisión inicial y los 600 ms posteriores a un paso de rueda para no pelear
    // con su centrado.
    LaunchedEffect(listState) {
        var last = listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset
        snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
            .collect { pos ->
                if (System.currentTimeMillis() - lastWheelStep.longValue < 600) return@collect
                if (pos == last) return@collect
                last = pos
                val info = listState.layoutInfo
                val mid = (info.viewportStartOffset + info.viewportEndOffset) / 2f
                var best = -1
                var bestDist = Float.MAX_VALUE
                val map = flatMap
                for (it in info.visibleItemsInfo) {
                    val item = if (map == null) it.index else map[it.index]
                    if (item < 0) continue // separador: no seleccionable
                    val d = kotlin.math.abs(it.offset + it.size / 2f - mid)
                    if (d < bestDist) {
                        bestDist = d
                        best = item
                    }
                }
                if (best >= 0 && best != sel) change(best)
            }
    }
}

/** Centra la fila [row] calculando el índice de la fila que debe quedar arriba
 *  para que [row] quede a la mitad del viewport, con elementos visibles antes y
 *  después. En los extremos el destino se clama al primer/último desplazamiento
 *  posible, así la selección nunca queda fuera de pantalla. */
private suspend fun LazyListState.centerRow(row: Int, flat: IntArray) {
    val info = layoutInfo
    if (info.visibleItemsInfo.isEmpty()) return
    // Altura media de las filas visibles (en listas con separadores las cabeceras
    // son más bajas; el promedio se acerca a la altura de una fila de contenido).
    val rowH = info.visibleItemsInfo.map { it.size }.average().toFloat()
    val viewport = info.viewportEndOffset - info.viewportStartOffset
    val visCount = (viewport / rowH).toInt().coerceAtLeast(1)
    val totalRows = if (flat.isEmpty()) 0 else flat[flat.size - 1] + 1
    val maxTop = (totalRows - visCount).coerceAtLeast(0)
    scrollToItem((row - visCount / 2).coerceIn(0, maxTop))
}

/**
 * Para listas con separadores de letra: mapea cada elemento (en orden de
 * visualización) a su índice de fila en el LazyColumn contando las cabeceras
 * pegajosas, y la correspondencia inversa (fila -> elemento, -1 en cabeceras).
 * Con [withRandomRow] la fila 0 es la entrada «Aleatorio» (índice de elemento
 * 0) y las cabeceras y elementos se desplazán una fila más abajo.
 */
private fun <T> sectionedMaps(sections: Map<Char, List<T>>, withRandomRow: Boolean = false): Pair<IntArray, IntArray> {
    val extra = if (withRandomRow) 1 else 0
    val totalItems = sections.values.sumOf { it.size } + extra
    val itemFlat = IntArray(totalItems)
    val flatToItem = IntArray(totalItems + sections.size) { -1 }
    var flat = 0
    // Con fila «Aleatorio», el elemento 0 ya es esa fila: el bucle de items
    // arranca en el elemento 1. Si no, sobrescribiría itemFlat[0] y dejaría el
    // último elemento sin mapear (0), y centerRow calcularía totalRows = 1:
    // la rueda movería la selección pero la lista no seguiría (siempre a 0).
    var gi = if (withRandomRow) 1 else 0
    if (withRandomRow) {
        // La fila «Aleatorio» ocupa la fila 0 del LazyColumn (elemento 0).
        itemFlat[0] = flat
        flatToItem[flat] = 0
        flat++
    }
    for ((_, items) in sections) {
        flat++ // cabecera pegajosa
        for (i in items.indices) {
            itemFlat[gi] = flat
            flatToItem[flat] = gi
            flat++; gi++
        }
    }
    return itemFlat to flatToItem
}

/**
 * Estado persistente de la biblioteca. Vive a nivel de Activity (se crea una vez
 * y se pasa a [LibraryScreen]) para sobrevivir a la disposición de las páginas
 * del HorizontalPager (al ir al reproductor y volver), al cambio de pestaña y a
 * los drill-down: la pestaña activa, el scroll y la selección de cada lista, y
 * el detalle abierto se conservan tal cual estaban.
 */
class LibraryUiState {
    /** 0 canciones, 1 artistas, 2 géneros, 3 playlists */
    var tab by mutableIntStateOf(0)
    var drillArtist by mutableStateOf<Artist?>(null)
    var drillGenre by mutableStateOf<Genre?>(null)
    var drillPlaylist by mutableStateOf<PlaylistStore.Playlist?>(null)
    var drillSongs by mutableStateOf<List<Song>>(emptyList())
    var genres by mutableStateOf<List<Genre>>(emptyList())

    val songsListState = LazyListState()
    val artistsListState = LazyListState()
    val genresListState = LazyListState()
    val playlistsListState = LazyListState()
    // Estado del detalle (artista/género/playlist) también a nivel de
    // Activity: antes vivía en `remember` dentro de DrillList, así que al
    // salir del detalle (o al cambiar de pestaña/ventana) se perdían el
    // scroll y la selección. Ahora sobrevive igual que las otras listas.
    val drillListState = LazyListState()

    var selSongs by mutableIntStateOf(0)
    var selArtists by mutableIntStateOf(0)
    var selGenres by mutableIntStateOf(0)
    var selPlaylists by mutableIntStateOf(0)
    var selDrill by mutableIntStateOf(0)

    // Identidad de los datos de ORIGEN con los que se fijó scroll/selección por
    // última vez: solo se resetean cuando los datos cambian de verdad (p. ej. un
    // rescaneo), no al entrar/salir de una pestaña o del reproductor. Ha de
    // compararse con la fuente (`songs`, estable a nivel de Activity), no con
    // las listas derivadas: al recomponerse la página (el pager la descarta al
    // ir al reproductor) las derivadas se recalculan con identidad nueva y un
    // reset por identidad malinterpretaría eso como «datos nuevos».
    var songsKey by mutableStateOf<Any?>(null)
    var genresLoadedFor by mutableStateOf<Any?>(null)
    var genresKey by mutableStateOf<Any?>(null)
    var playlistsKey by mutableStateOf<Any?>(null)
}

@Composable
fun LibraryScreen(
    songs: List<Song>,
    permissionGranted: Boolean,
    onRequestPermission: () -> Unit,
    onPlaySongs: (List<Song>, Int) -> Unit,
    onPlaySongsShuffled: (List<Song>) -> Unit,
    onScanNow: () -> Unit,
    prefs: Prefs,
    lib: LibraryUiState = remember { LibraryUiState() },
) {
    val c = LocalColors.current
    val t = LocalStrings.current
    val ctx = LocalContext.current
    val tab = lib.tab
    var addSongFor by remember { mutableStateOf<Song?>(null) }
    var deletePlaylist by remember { mutableStateOf<PlaylistStore.Playlist?>(null) }

    // Los botones físicos atrás/siguiente ciclan las pestañas de la biblioteca.
    LibraryNav.cycleTab = { dir ->
        lib.tab = ((lib.tab + dir) % 4 + 4) % 4
        lib.drillArtist = null; lib.drillGenre = null; lib.drillPlaylist = null
    }

    val playlists by PlaylistStore.playlists.collectAsState()
    // Escaneo/carga en curso (primer arranque…): las listas de canciones,
    // artistas y géneros muestran el donut giratorio hasta que acabe.
    val scanning by LibraryScanningState.scanning.collectAsState()
    LaunchedEffect(Unit) { PlaylistStore.ensureLoaded(ctx) }

    // Lista de artistas según el ajuste «Artistas» (Ajustes → Biblioteca): en
    // modo «Solo principal» las colaboraciones («A feat. B») se agrupan bajo
    // «A» y cada artista aparece una sola vez. La clave incluye `grouping` y
    // se relee en cada recomposición: al volver de Ajustes (la página se
    // recompon) la lista se recalcula al instante. El modo también entra en la
    // clave del efecto del detalle para que el listado del artista abierto
    // use el mismo criterio.
    val grouping = prefs.artistGrouping
    val artists = remember(songs, grouping) { Library.artistsFrom(songs, grouping) }
    val sortedSongs = remember(songs) { songs.sortedBy { it.title.lowercase() } }

    // Opción «Aleatorio» (primera fila de las listas de artistas y géneros):
    // elige un artista/género al azar y reproduce una de sus canciones al azar.
    val scope = rememberCoroutineScope()
    val playRandomSong: () -> Unit = {
        // Opción «Aleatorio» de la lista de canciones: reproduce una canción al azar.
        val list = sortedSongs
        if (list.isNotEmpty()) onPlaySongs(list, list.indices.random())
    }
    val playRandomArtist: () -> Unit = {
        val a = artists.randomOrNull()
        if (a != null) scope.launch {
            val list = withContext(Dispatchers.IO) { Library.songsByArtist(songs, a.name, grouping) }
            if (list.isNotEmpty()) onPlaySongs(list, list.indices.random())
        }
    }
    val playRandomGenre: () -> Unit = {
        val g = lib.genres.randomOrNull()
        if (g != null) scope.launch {
            val list = withContext(Dispatchers.IO) { Library.songsByGenre(ctx, g.name) }
            if (list.isNotEmpty()) onPlaySongs(list, list.indices.random())
        }
    }
    // Opción «Aleatorio» de la lista de playlists: elige una playlist al azar
    // entre las que tienen al menos una canción presente en la biblioteca
    // actual y reproduce una de sus canciones al azar.
    val playRandomPlaylist: () -> Unit = {
        val byPath = songs.associateBy { it.path }
        val p = playlists.filter { PlaylistStore.songsOf(it, byPath).isNotEmpty() }.randomOrNull()
        if (p != null) {
            val list = PlaylistStore.songsOf(p, byPath)
            if (list.isNotEmpty()) onPlaySongs(list, list.indices.random())
        }
    }

    // Si cambia el modo de agrupación y el artista del detalle abierto ya no
    // existe en la nueva lista (p. ej. «A feat. B» al pasar a «Solo principal»),
    // se cierra el detalle en vez de dejarlo vacío.
    LaunchedEffect(artists) {
        val a = lib.drillArtist
        if (a != null && artists.none { it.name == a.name }) lib.drillArtist = null
    }

    // Las consultas a MediaStore van fuera del hilo principal: hacerlo dentro de
    // la recomposición bloqueaba la UI (y el provider podía lanzar excepciones).
    // Solo se recargan cuando cambian los datos de origen (p. ej. un rescaneo),
    // no al recomponer la página (el pager la descarta al ir al reproductor).
    LaunchedEffect(permissionGranted, songs) {
        if (permissionGranted && lib.genresLoadedFor !== songs) {
            lib.genresLoadedFor = songs
            lib.genres = withContext(Dispatchers.IO) { Library.genres(ctx) }
        }
    }

    LaunchedEffect(lib.drillArtist, lib.drillGenre, lib.drillPlaylist, songs, playlists, grouping) {
        lib.drillSongs = withContext(Dispatchers.IO) {
            when {
                lib.drillArtist != null -> Library.songsByArtist(songs, lib.drillArtist!!.name, grouping)
                lib.drillGenre != null -> Library.songsByGenre(ctx, lib.drillGenre!!.name)
                lib.drillPlaylist != null -> PlaylistStore.songsOf(lib.drillPlaylist!!, songs.associateBy { it.path })
                else -> emptyList()
            }
        }
    }

    // Scroll y selección se conservan al cambiar de pestaña, entrar en un detalle
    // o ir al reproductor y volver; solo se resetean si los datos de origen cambian
    // (se compara la identidad de `songs`, estable, no la de las listas derivadas,
    // que se recalculan en cada recomposición con identidad nueva).
    LaunchedEffect(songs) {
        if (lib.songsKey !== songs) {
            lib.songsKey = songs
            lib.selSongs = 0; lib.selArtists = 0
            lib.songsListState.scrollToItem(0)
            lib.artistsListState.scrollToItem(0)
        }
    }
    LaunchedEffect(lib.genres) {
        if (lib.genresKey !== lib.genres) {
            lib.genresKey = lib.genres
            lib.selGenres = 0; lib.genresListState.scrollToItem(0)
        }
        // Si el género abierto ya no existe (p. ej. todas sus canciones quedaron
        // en una carpeta excluida y se recargó la biblioteca), se cierra el
        // detalle en vez de dejarlo vacío (igual que con los artistas).
        val g = lib.drillGenre
        if (g != null && lib.genres.none { it.name == g.name }) lib.drillGenre = null
    }
    LaunchedEffect(playlists) {
        if (lib.playlistsKey !== playlists) { lib.playlistsKey = playlists; lib.selPlaylists = 0; lib.playlistsListState.scrollToItem(0) }
    }

    Column(Modifier.fillMaxSize().background(c.bg)) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                !permissionGranted -> PermissionPrompt(onRequestPermission)
                lib.drillArtist != null || lib.drillGenre != null || lib.drillPlaylist != null -> {
                    val list = lib.drillSongs
                    val title = lib.drillArtist?.name ?: lib.drillGenre?.name
                        ?: if (lib.drillPlaylist?.id == PlaylistStore.FAVORITES_ID) t.favorites
                        else lib.drillPlaylist?.name ?: ""
                    DrillList(
                        title = title, songs = list, prefs = prefs,
                        listState = lib.drillListState, selected = lib.selDrill,
                        onSelectedChange = { lib.selDrill = it },
                        onBack = { lib.drillArtist = null; lib.drillGenre = null; lib.drillPlaylist = null },
                        onPlay = { i -> onPlaySongs(list, i) },
                        // Random solo en el detalle de playlist (incl. Favoritos):
                        // `list` ya son las canciones resueltas por path vía
                        // songsOf, con las huérfanas fuera. En artista/género, null.
                        onPlayRandom = if (lib.drillPlaylist != null) {
                            { if (list.isNotEmpty()) onPlaySongsShuffled(list) }
                        } else null,
                        onLongPressSong = { s -> addSongFor = s },
                    )
                }
                tab == 0 -> SongsList(
                    sortedSongs, lib.songsListState, lib.selSongs, { lib.selSongs = it },
                    onPlaySongs, onPlayRandom = playRandomSong, onLongPressSong = { addSongFor = it }, prefs = prefs,
                    scanning = scanning, onScanNow = onScanNow,
                )
                tab == 1 -> ArtistsList(
                    artists, lib.artistsListState, lib.selArtists, { lib.selArtists = it },
                    prefs = prefs, onPlayRandom = playRandomArtist, scanning = scanning,
                    hasSongs = songs.isNotEmpty(),
                ) { lib.drillArtist = it }
                tab == 2 -> GenresList(
                    lib.genres, lib.genresListState, lib.selGenres, { lib.selGenres = it },
                    prefs = prefs, onPlayRandom = playRandomGenre, scanning = scanning,
                    hasSongs = songs.isNotEmpty(),
                ) { lib.drillGenre = it }
                else -> PlaylistsList(
                    playlists, lib.playlistsListState, lib.selPlaylists, { lib.selPlaylists = it },
                    onOpen = { lib.drillPlaylist = it },
                    onLongPress = { if (it.id != PlaylistStore.FAVORITES_ID) deletePlaylist = it },
                    prefs = prefs, songs = songs, onPlayRandom = playRandomPlaylist,
                )
            }
        }
        TabBar(tab) {
            lib.tab = it
            lib.drillArtist = null; lib.drillGenre = null; lib.drillPlaylist = null
        }
    }

    // Añadir canción a playlist (pulsación larga en una canción)
    addSongFor?.let { song ->
        AddToPlaylistDialog(
            song = song,
            playlists = playlists,
            onAdd = { p -> PlaylistStore.addSong(ctx, p.id, song); addSongFor = null },
            onCreate = { name -> PlaylistStore.create(ctx, name)?.also { PlaylistStore.addSong(ctx, it.id, song) } },
            onDismiss = { addSongFor = null },
        )
    }
    deletePlaylist?.let { p ->
        AlertDialog(
            onDismissRequest = { deletePlaylist = null },
            title = { Text(t.deletePlaylist, color = c.text, fontWeight = FontWeight.SemiBold) },
            text = { Text(t.deletePlaylistMsg.format(p.name), color = c.textDim) },
            confirmButton = {
                Text(
                    t.deleteBtn, color = Color(0xFFFF6B6B), fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clickable { PlaylistStore.delete(ctx, p.id); deletePlaylist = null }.padding(8.dp),
                )
            },
            dismissButton = {
                Text(t.cancel, color = c.textDim, modifier = Modifier.clickable { deletePlaylist = null }.padding(8.dp))
            },
            backgroundColor = c.surface,
        )
    }
}

@Composable
private fun PermissionPrompt(onRequest: () -> Unit) {
    val c = LocalColors.current
    val t = LocalStrings.current
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(t.storagePermission, color = c.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(6.dp))
            Text(t.storagePermissionDesc, color = c.textDim, fontSize = 12.sp)
            Spacer(Modifier.height(14.dp))
            Box(
                Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(c.accent)
                    .clickable(onClick = onRequest)
                    .padding(horizontal = 20.dp, vertical = 10.dp)
            ) { Text(t.grantPermission, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
        }
    }
}

@Composable
private fun TabBar(tab: Int, onSelect: (Int) -> Unit) {
    val c = LocalColors.current
    val t = LocalStrings.current
    val tabs = listOf(t.tabSongs, t.tabArtists, t.tabGenres, t.tabPlaylists)
    Row(
        Modifier
            .fillMaxWidth()
            .background(c.bg)
            .border(1.dp, c.surface2),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
    ) {
        tabs.forEachIndexed { i, label ->
            val active = i == tab
            Column(
                Modifier
                    .weight(1f)
                    .clickable { onSelect(i) }
                    .padding(vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    label,
                    color = if (active) c.text else c.textDim,
                    fontSize = 12.sp,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                )
                Spacer(Modifier.height(5.dp))
                // indicador de pestaña activa ABAJO (diseño #37)
                Box(
                    Modifier
                        .width(28.dp)
                        .height(2.5.dp)
                        .background(if (active) c.accent else Color.Transparent, RoundedCornerShape(2.dp))
                )
            }
        }
    }
}

/**
 * Barra de desplazamiento ancha con pulgar corto y ancho (diseño #72/#73):
 * el pulgar sigue el scroll de la lista y arrastrarlo desplaza la lista.
 * La selección por rueda la sincroniza [WheelNav] al detenerse el scroll.
 */
@Composable
private fun ScrollRail(listState: LazyListState, itemCount: Int, onInteract: () -> Unit) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val frac by remember(listState, itemCount) {
        derivedStateOf {
            if (itemCount <= 0) 0f else {
                val h = listState.layoutInfo.visibleItemsInfo.firstOrNull()?.size?.toFloat()
                    ?: (ROW_DP * density.density)
                ((listState.firstVisibleItemIndex + listState.firstVisibleItemScrollOffset / h) / itemCount).coerceIn(0f, 1f)
            }
        }
    }
    BoxWithConstraints(
        Modifier
            .width(28.dp)
            .fillMaxHeight()
            .padding(vertical = 6.dp),
    ) {
        val railH = constraints.maxHeight.toFloat()
        val thumbH = with(density) { 64.dp.toPx() }
        val maxTop = (railH - thumbH).coerceAtLeast(1f)
        val contentH = itemCount * ROW_DP * density.density
        Box(
            Modifier
                .align(Alignment.TopStart)
                .offset { IntOffset(0, (frac * maxTop).toInt()) }
                .padding(start = 6.dp)
                .width(18.dp)
                .height(64.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(Color.White.copy(alpha = 0.38f))
                .pointerInput(itemCount) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        var lastY = down.position.y
                        var total = 0f
                        while (true) {
                            val e = awaitPointerEvent()
                            val ch = e.changes.firstOrNull() ?: continue
                            if (!ch.pressed) {
                                if (abs(total) < 8f) {
                                    // toque simple: salta a la posición del pulgar
                                    val f = ((down.position.y - thumbH / 2f) / maxTop).coerceIn(0f, 1f)
                                    scope.launch {
                                        listState.scrollToItem((f * itemCount).toInt().coerceIn(0, (itemCount - 1).coerceAtLeast(0)))
                                    }
                                    onInteract()
                                }
                                break
                            }
                            val d = ch.position.y - lastY
                            lastY = ch.position.y
                            total += d
                            if (d != 0f) {
                                onInteract()
                                // un paso de fila por cada tramo arrastrado (diseño #74)
                                val rowPx = ROW_DP * density.density
                                val delta = (d / maxTop * contentH / rowPx).toInt()
                                if (delta != 0) {
                                    scope.launch {
                                        listState.scrollToItem(
                                            (listState.firstVisibleItemIndex + delta)
                                                .coerceIn(0, (itemCount - 1).coerceAtLeast(0))
                                        )
                                    }
                                }
                            }
                        }
                    }
                },
        )
    }
}

@Composable
private fun LetterHeader(letter: Char) {
    val c = LocalColors.current
    Text(
        letter.toString(),
        color = c.accent, fontSize = 11.sp, fontWeight = FontWeight.Bold,
        letterSpacing = 0.9.sp,
        modifier = Modifier.fillMaxWidth().background(c.bg).padding(start = 14.dp, top = 6.dp, bottom = 3.dp),
    )
}

@Composable
private fun SongsList(
    songs: List<Song>,
    listState: LazyListState,
    selected: Int,
    onSelectedChange: (Int) -> Unit,
    onPlaySongs: (List<Song>, Int) -> Unit,
    onPlayRandom: () -> Unit,
    onLongPressSong: (Song) -> Unit,
    prefs: Prefs,
    scanning: Boolean,
    onScanNow: () -> Unit,
) {
    // La selección y el scroll viven en LibraryUiState (persisten entre pestañas
    // y páginas); la rueda los mueve y el botón play reproduce la seleccionada.
    // La fila «Aleatorio» (elemento 0) solo existe si hay al menos una canción
    // que reproducir: sin canciones (p. ej. antes del primer escaneo) no se
    // muestra y la canción i ocupa el elemento i. Con ella, la canción i ocupa
    // el elemento i+1.
    val showRandom = songs.isNotEmpty()
    val offset = if (showRandom) 1 else 0
    val count = songs.size + offset
    WheelNav(
        listState = listState,
        selected = selected,
        itemCount = count,
        itemFlat = remember(songs) { IntArray(count) { it } },
        // Sin separadores, fila y elemento coinciden: identidad.
        flatToItem = null,
        prefs = prefs,
        onSelectedChange = onSelectedChange,
        onActivate = {
            if (showRandom && selected == 0) onPlayRandom()
            else if (selected - offset in songs.indices) onPlaySongs(songs, selected - offset)
        },
    )
    Column(Modifier.fillMaxSize()) {
        if (scanning) ScanningRow()
        else if (songs.isEmpty()) ScanNowRow(onClick = onScanNow)
        Row(Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(
                state = listState, modifier = Modifier.weight(1f).fillMaxHeight(),
                contentPadding = PaddingValues(4.dp, 0.dp, 0.dp, 12.dp),
            ) {
                if (showRandom) {
                    item(key = "random") {
                        RandomRow(highlighted = selected == 0, onClick = onPlayRandom)
                    }
                }
                itemsIndexed(songs, key = { _, s -> s.id }) { index, song ->
                    SongRow(
                        song,
                        highlighted = index + offset == selected,
                        onClick = { onPlaySongs(songs, index) },
                        onLongClick = { onLongPressSong(song) },
                    )
                }
            }
            ScrollRail(listState, count) {}
        }
    }
}

@Composable
private fun ArtistsList(
    artists: List<Artist>,
    listState: LazyListState,
    selected: Int,
    onSelectedChange: (Int) -> Unit,
    prefs: Prefs,
    onPlayRandom: () -> Unit,
    scanning: Boolean,
    hasSongs: Boolean,
    onOpen: (Artist) -> Unit,
) {
    val sections = remember(artists) { artists.groupBy { it.name.trim().uppercase().firstOrNull() ?: '#' }.toSortedMap() }
    val ordered = remember(sections) { sections.values.flatten() }
    // La fila «Aleatorio» (elemento 0) solo existe si hay al menos una canción
    // que reproducir y al menos un artista; sin eso no se muestra y el primer
    // artista ocupa el elemento 0.
    val showRandom = hasSongs && ordered.isNotEmpty()
    val offset = if (showRandom) 1 else 0
    val count = ordered.size + offset
    val (itemFlat, flatToItem) = remember(sections, showRandom) { sectionedMaps(sections, withRandomRow = showRandom) }
    val sectionStart = remember(sections, showRandom) {
        val s = mutableListOf<Int>(); var acc = offset
        sections.values.forEach { s.add(acc); acc += it.size }
        s
    }
    WheelNav(
        listState = listState,
        selected = selected,
        itemCount = count,
        itemFlat = itemFlat,
        flatToItem = flatToItem,
        prefs = prefs,
        onSelectedChange = onSelectedChange,
        onActivate = {
            if (showRandom && selected == 0) onPlayRandom()
            else ordered.getOrNull(selected - offset)?.let(onOpen)
        },
    )
    Column(Modifier.fillMaxSize()) {
        if (scanning) ScanningRow()
        Row(Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(
                state = listState, modifier = Modifier.weight(1f).fillMaxHeight(),
                contentPadding = PaddingValues(4.dp, 0.dp, 0.dp, 12.dp),
            ) {
                if (showRandom) {
                    item(key = "random") {
                        RandomRow(highlighted = selected == 0, onClick = onPlayRandom)
                    }
                }
                sections.entries.forEachIndexed { si, (letter, items) ->
                    stickyHeader(key = "h$letter") { LetterHeader(letter) }
                    itemsIndexed(items) { li, a ->
                        ArtistRow(a, highlighted = sectionStart[si] + li == selected) { onOpen(a) }
                    }
                }
            }
            ScrollRail(listState, count) {}
        }
    }
}

@Composable
private fun GenresList(
    genres: List<Genre>,
    listState: LazyListState,
    selected: Int,
    onSelectedChange: (Int) -> Unit,
    prefs: Prefs,
    onPlayRandom: () -> Unit,
    scanning: Boolean,
    hasSongs: Boolean,
    onOpen: (Genre) -> Unit,
) {
    val sections = remember(genres) { genres.groupBy { it.name.trim().uppercase().firstOrNull() ?: '#' }.toSortedMap() }
    val ordered = remember(sections) { sections.values.flatten() }
    // La fila «Aleatorio» (elemento 0) solo existe si hay al menos una canción
    // que reproducir y al menos un género; sin eso no se muestra y el primer
    // género ocupa el elemento 0.
    val showRandom = hasSongs && ordered.isNotEmpty()
    val offset = if (showRandom) 1 else 0
    val count = ordered.size + offset
    val (itemFlat, flatToItem) = remember(sections, showRandom) { sectionedMaps(sections, withRandomRow = showRandom) }
    val sectionStart = remember(sections, showRandom) {
        val s = mutableListOf<Int>(); var acc = offset
        sections.values.forEach { s.add(acc); acc += it.size }
        s
    }
    WheelNav(
        listState = listState,
        selected = selected,
        itemCount = count,
        itemFlat = itemFlat,
        flatToItem = flatToItem,
        prefs = prefs,
        onSelectedChange = onSelectedChange,
        onActivate = {
            if (showRandom && selected == 0) onPlayRandom()
            else ordered.getOrNull(selected - offset)?.let(onOpen)
        },
    )
    Column(Modifier.fillMaxSize()) {
        if (scanning) ScanningRow()
        Row(Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(
                state = listState, modifier = Modifier.weight(1f).fillMaxHeight(),
                contentPadding = PaddingValues(4.dp, 0.dp, 0.dp, 12.dp),
            ) {
                if (showRandom) {
                    item(key = "random") {
                        RandomRow(highlighted = selected == 0, onClick = onPlayRandom)
                    }
                }
                sections.entries.forEachIndexed { si, (letter, items) ->
                    stickyHeader(key = "h$letter") { LetterHeader(letter) }
                    itemsIndexed(items) { li, g ->
                        GenreRow(g, highlighted = sectionStart[si] + li == selected) { onOpen(g) }
                    }
                }
            }
            ScrollRail(listState, count) {}
        }
    }
}

@Composable
private fun PlaylistsList(
    playlists: List<PlaylistStore.Playlist>,
    listState: LazyListState,
    selected: Int,
    onSelectedChange: (Int) -> Unit,
    onOpen: (PlaylistStore.Playlist) -> Unit,
    onLongPress: (PlaylistStore.Playlist) -> Unit,
    prefs: Prefs,
    songs: List<Song>,
    onPlayRandom: () -> Unit,
) {
    val c = LocalColors.current
    val t = LocalStrings.current
    // Favoritos siempre primero (sin cabecera de letra ni opción de borrar);
    // el resto se agrupa por letra como antes.
    val favorite = playlists.firstOrNull { it.id == PlaylistStore.FAVORITES_ID }
    val rest = remember(playlists) { playlists.filter { it.id != PlaylistStore.FAVORITES_ID } }
    val sections = remember(rest) { rest.groupBy { it.name.trim().uppercase().firstOrNull() ?: '#' }.toSortedMap() }
    val ordered = remember(favorite, sections) {
        (if (favorite != null) listOf(favorite) else emptyList()) + sections.values.flatten()
    }
    // La fila «Aleatorio» (elemento 0) solo existe si alguna playlist tiene
    // al menos una canción presente en la biblioteca actual (reproducible);
    // sin eso no se muestra y la primera playlist ocupa el elemento 0.
    val songPaths = remember(songs) { songs.mapTo(HashSet()) { it.path } }
    val showRandom = playlists.any { p -> p.entries.any { it.path in songPaths } }
    val offset = if (showRandom) 1 else 0
    val (itemFlat, flatToItem) = remember(favorite != null, sections, showRandom) {
        val itemFlat = IntArray(ordered.size + offset)
        val flatToItem = IntArray(ordered.size + offset + sections.size) { -1 }
        var flat = 0
        var gi = offset
        if (showRandom) { itemFlat[0] = flat; flatToItem[flat] = 0; flat++ }
        if (favorite != null) { itemFlat[gi] = flat; flatToItem[flat] = gi; flat++; gi++ }
        for ((_, items) in sections) {
            flat++ // cabecera pegajosa
            for (i in items.indices) { itemFlat[gi] = flat; flatToItem[flat] = gi; flat++; gi++ }
        }
        itemFlat to flatToItem
    }
    val sectionStart = remember(favorite != null, sections, showRandom) {
        val s = mutableListOf<Int>(); var acc = offset + if (favorite != null) 1 else 0
        sections.values.forEach { s.add(acc); acc += it.size }
        s
    }
    WheelNav(
        listState = listState,
        selected = selected,
        itemCount = ordered.size + offset,
        itemFlat = itemFlat,
        flatToItem = flatToItem,
        prefs = prefs,
        onSelectedChange = onSelectedChange,
        onActivate = {
            if (showRandom && selected == 0) onPlayRandom()
            else ordered.getOrNull(selected - offset)?.let(onOpen)
        },
    )
    if (playlists.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                t.playlistEmptyHint,
                color = c.textDim, fontSize = 13.sp, textAlign = TextAlign.Center,
            )
        }
        return
    }
    Row(Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState, modifier = Modifier.weight(1f).fillMaxHeight(),
            contentPadding = PaddingValues(4.dp, 0.dp, 0.dp, 12.dp),
        ) {
            if (showRandom) {
                item(key = "random") {
                    RandomRow(highlighted = selected == 0, onClick = onPlayRandom)
                }
            }
            if (favorite != null) {
                item(key = favorite.id) {
                    PlaylistRow(
                        favorite,
                        highlighted = offset == selected,
                        onClick = { onOpen(favorite) },
                        onLongClick = { /* Favoritos no se borra */ },
                    )
                }
            }
            sections.entries.forEachIndexed { si, (letter, items) ->
                stickyHeader(key = "h$letter") { LetterHeader(letter) }
                itemsIndexed(items, key = { _, p -> p.id }) { li, p ->
                    PlaylistRow(
                        p,
                        highlighted = sectionStart[si] + li == selected,
                        onClick = { onOpen(p) },
                        onLongClick = { onLongPress(p) },
                    )
                }
            }
        }
        ScrollRail(listState, ordered.size + offset) {}
    }
}

@Composable
private fun DrillList(
    title: String,
    songs: List<Song>,
    prefs: Prefs,
    listState: LazyListState,
    selected: Int,
    onSelectedChange: (Int) -> Unit,
    onBack: () -> Unit,
    onPlay: (Int) -> Unit,
    onPlayRandom: (() -> Unit)? = null,
    onLongPressSong: (Song) -> Unit,
) {
    val c = LocalColors.current
    val t = LocalStrings.current
    // listState/selected vienen de LibraryUiState (a nivel de Activity):
    // el scroll y la selección del detalle se conservan al cambiar de
    // pestaña y al ir al reproductor y volver, igual que las demás listas.
    LaunchedEffect(songs) { onSelectedChange(0); listState.scrollToItem(0) }
    // La fila «Aleatorio» (elemento 0) solo existe en el detalle de playlist
    // (onPlayRandom != null, incl. Favoritos) y si hay canciones: sin ella,
    // la canción i ocupa el elemento i; con ella, el elemento i+1.
    val showRandom = onPlayRandom != null && songs.isNotEmpty()
    val offset = if (showRandom) 1 else 0
    WheelNav(
        listState = listState,
        selected = selected,
        itemCount = songs.size + offset,
        itemFlat = remember(songs, showRandom) { IntArray(songs.size + offset) { it } },
        flatToItem = null,
        prefs = prefs,
        onSelectedChange = onSelectedChange,
        onActivate = {
            if (showRandom && selected == 0) onPlayRandom!!()
            else if (selected - offset in songs.indices) onPlay(selected - offset)
        },
    )
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, t.back, tint = c.text, modifier = Modifier.size(20.dp).clickable(onClick = onBack))
            Spacer(Modifier.width(8.dp))
            Text(title, color = c.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Row(Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(
                state = listState, modifier = Modifier.weight(1f).fillMaxHeight(),
                contentPadding = PaddingValues(0.dp, 0.dp, 0.dp, 12.dp),
            ) {
                if (showRandom) {
                    item(key = "random") {
                        RandomRow(highlighted = selected == 0, onClick = onPlayRandom!!)
                    }
                }
                itemsIndexed(songs, key = { _, s -> s.id }) { index, song ->
                    SongRow(
                        song,
                        highlighted = index + offset == selected,
                        onClick = { onPlay(index) },
                        onLongClick = { onLongPressSong(song) },
                    )
                }
            }
            ScrollRail(listState, songs.size + offset) {}
        }
    }
}

@Composable
private fun SongRow(song: Song, highlighted: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
    val c = LocalColors.current
    val ctx = LocalContext.current
    val art = remember(song.albumId) {
        android.content.ContentUris.withAppendedId(android.provider.MediaStore.Audio.Albums.EXTERNAL_CONTENT_URI, song.albumId)
    }
    Row(
        Modifier
            .fillMaxWidth()
            .background(if (highlighted) c.accent.copy(alpha = 0.22f) else Color.Transparent)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(Dimens.thumbSize).clip(RoundedCornerShape(9.dp)).background(gradFor(song.album)),
            contentAlignment = Alignment.Center,
        ) {
            AsyncImage(
                model = ImageRequest.Builder(ctx).data(art).crossfade(true).build(),
                contentDescription = null, contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(9.dp)),
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                song.title,
                color = if (highlighted) c.accent else c.text,
                fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(
                song.artist,
                color = if (highlighted) c.text else c.textDim,
                fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Fila «Aleatorio» (primera opción de las listas de artistas y géneros): al
 * activarla se reproduce una canción de un artista/género elegido al azar.
 */
@Composable
private fun RandomRow(highlighted: Boolean, onClick: () -> Unit) {
    val c = LocalColors.current
    val t = LocalStrings.current
    Row(
        Modifier
            .fillMaxWidth()
            .background(if (highlighted) c.accent.copy(alpha = 0.22f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(Dimens.thumbSize).clip(RoundedCornerShape(9.dp))
                .background(Brush.linearGradient(listOf(Color(0xFF7B2D64), Color(0xFFF7764A)))),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.Shuffle, null, tint = Color.White, modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(12.dp))
        Text(
            t.randomOption,
            color = if (highlighted) c.accent else c.text,
            fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ArtistRow(artist: Artist, highlighted: Boolean, onClick: () -> Unit) {
    val c = LocalColors.current
    val ctx = LocalContext.current
    Row(
        Modifier
            .fillMaxWidth()
            .background(if (highlighted) c.accent.copy(alpha = 0.22f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Miniatura circular con la portada del álbum de una de sus canciones
        // (la miniatura de MediaStore basta para 40 dp); el degradado del
        // nombre queda de fondo mientras carga o si la pista no trae álbum.
        Box(
            Modifier.size(Dimens.thumbSize).clip(CircleShape).background(gradFor(artist.name)),
            contentAlignment = Alignment.Center,
        ) {
            if (artist.albumId > 0) {
                AsyncImage(
                    model = ImageRequest.Builder(ctx).data(AlbumArt.thumbnailUri(artist.albumId)).crossfade(true).build(),
                    contentDescription = null, contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().clip(CircleShape),
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                artist.name,
                color = if (highlighted) c.accent else c.text,
                fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun GenreRow(genre: Genre, highlighted: Boolean, onClick: () -> Unit) {
    val c = LocalColors.current
    Row(
        Modifier
            .fillMaxWidth()
            .background(if (highlighted) c.accent.copy(alpha = 0.22f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(Dimens.thumbSize).clip(RoundedCornerShape(9.dp)).background(gradFor(genre.name)))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                genre.name,
                color = if (highlighted) c.accent else c.text,
                fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun PlaylistRow(playlist: PlaylistStore.Playlist, highlighted: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
    val c = LocalColors.current
    val t = LocalStrings.current
    val displayName = if (playlist.id == PlaylistStore.FAVORITES_ID) t.favorites else playlist.name
    Row(
        Modifier
            .fillMaxWidth()
            .background(if (highlighted) c.accent.copy(alpha = 0.22f) else Color.Transparent)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(Dimens.thumbSize).clip(RoundedCornerShape(9.dp)).background(gradFor(displayName)))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                displayName,
                color = if (highlighted) c.accent else c.text,
                fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(
                "${playlist.entries.size} ${if (playlist.entries.size == 1) t.songCountOne else t.songCountMany}",
                color = if (highlighted) c.text else c.textDim, fontSize = 12.sp,
            )
        }
    }
}

/** Diálogo para añadir una canción a una playlist existente o crear una nueva. */
@Composable
private fun AddToPlaylistDialog(
    song: Song,
    playlists: List<PlaylistStore.Playlist>,
    onAdd: (PlaylistStore.Playlist) -> Unit,
    onCreate: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = LocalColors.current
    val t = LocalStrings.current
    var name by remember { mutableStateOf("") }
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth(0.86f)
                .clip(RoundedCornerShape(14.dp))
                .background(c.surface)
                .padding(14.dp),
        ) {
            Text(t.addToPlaylist, color = c.text, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(2.dp))
            Text(song.title, color = c.textDim, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(10.dp))
            if (playlists.isEmpty()) {
                Text(t.noPlaylists, color = c.textDim, fontSize = 13.sp)
                Spacer(Modifier.height(8.dp))
            } else {
                playlists.forEach { p ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onAdd(p) }
                            .padding(vertical = 9.dp, horizontal = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(26.dp).clip(RoundedCornerShape(7.dp)).background(gradFor(if (p.id == PlaylistStore.FAVORITES_ID) t.favorites else p.name)))
                        Spacer(Modifier.width(10.dp))
                        Text(if (p.id == PlaylistStore.FAVORITES_ID) t.favorites else p.name, color = c.text, fontSize = 14.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${p.entries.size}", color = c.textDim, fontSize = 12.sp)
                    }
                }
                Box(Modifier.fillMaxWidth().height(1.dp).background(c.surface2))
                Spacer(Modifier.height(10.dp))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextField(
                    value = name,
                    onValueChange = { name = it },
                    placeholder = { Text(t.newPlaylist, color = c.textDim, fontSize = 13.sp) },
                    singleLine = true,
                    colors = TextFieldDefaults.outlinedTextFieldColors(
                        focusedBorderColor = c.accent, unfocusedBorderColor = c.surface2,
                        textColor = c.text, cursorColor = c.accent,
                    ),
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Box(
                    Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(c.accent)
                        .clickable(enabled = name.isNotBlank()) { onCreate(name) }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) { Text(t.create, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                t.cancel, color = c.textDim, fontSize = 13.sp,
                modifier = Modifier.fillMaxWidth().clickable(onClick = onDismiss).padding(vertical = 6.dp),
                textAlign = TextAlign.Center,
            )
        }
    }
}
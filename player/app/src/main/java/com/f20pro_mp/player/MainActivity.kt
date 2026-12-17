package com.f20pro_mp.player

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.lifecycle.Lifecycle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import android.app.NotificationChannel
import android.app.NotificationManager
import com.f20pro_mp.player.audio.AppContext
import com.f20pro_mp.player.audio.PlaybackController
import com.f20pro_mp.player.audio.PlaybackService
import com.f20pro_mp.player.data.Accent
import com.f20pro_mp.player.data.AppLang
import com.f20pro_mp.player.data.DominantColors
import com.f20pro_mp.player.data.Library
import com.f20pro_mp.player.data.LocalStrings
import com.f20pro_mp.player.data.PlaylistStore
import com.f20pro_mp.player.data.Prefs
import com.f20pro_mp.player.data.Song
import com.f20pro_mp.player.data.ThemeMode
import com.f20pro_mp.player.ui.LibraryNav
import com.f20pro_mp.player.ui.LibraryUiState
import com.f20pro_mp.player.ui.LocalColors
import com.f20pro_mp.player.ui.LibraryScreen
import com.f20pro_mp.player.ui.DebugScaleDialog
import com.f20pro_mp.player.ui.PlayerScreen
import com.f20pro_mp.player.ui.ScaledUi
import com.f20pro_mp.player.ui.SettingsScreen
import com.f20pro_mp.player.ui.VolumeOverlayState
import com.f20pro_mp.player.ui.f20proMpColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalFoundationApi::class)
class MainActivity : ComponentActivity() {

    private lateinit var prefs: Prefs
    private var songs by mutableStateOf<List<Song>>(emptyList())
    private var permissionGranted by mutableStateOf(false)

    // Pager accesible desde onKeyDown (rueda = cambiar de pantalla)
    private var pagerRef: PagerState? = null

    // Estado de la biblioteca a nivel de Activity: sobrevive a la disposición de
    // la página del pager (ir al reproductor y volver), a los cambios de pestaña
    // y a los drill-down, recordrando pestaña, scroll y selección en cada lista.
    private var libraryUi by mutableStateOf(LibraryUiState())

    // La configuración se abre solo desde el engranaje del overlay del reproductor;
    // estado a nivel de Activity para poder cerrarla también con la rueda (F7/F8/F9)
    private var showSettings by mutableStateOf(false)
    private var showDebug by mutableStateOf(false)

    // Dedup de la rueda: el dispositivo puede emitir varios códigos por mismo giro
    // (p. ej. VOLUME_UP y F7). Solo se cuenta el primero de cada grupo en 150 ms.
    private var lastWheelGroup = -1
    private var lastWheelAt = 0L

    /** Silencia la MediaSession del servicio mientras la app está en primer plano:
     *  la Activity gestiona las teclas de transporte ella misma (en la biblioteca
     *  las remapea y en el reproductor las mantiene para el avance rápido).
     *  En segundo plano vuelve a false para que auriculares/notificación manden. */
    private fun updateMediaKeyMode() {
        PlaybackController.swallowHardwareMediaKeys =
            lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
    }

    // ---------------------------------------------------------- mantener sig/ant
    // Mantener pulsado siguiente/anterior avanza o rebobina la canción (la
    // velocidad se configura en Ajustes → Depuración → «Avance al mantener»).
    // La pulsación corta sigue saltando de pista: la acción se retrasa hasta
    // soltar la tecla para poder distinguir pulsación corta de pulsación larga.
    private val keyHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var holdKey = -1
    private var holdScrubbing = false
    private val holdCheck = Runnable {
        if (holdKey != -1) {
            holdScrubbing = true
            keyHandler.post(scrubTick)
        }
    }
    private val scrubTick = object : Runnable {
        override fun run() {
            if (holdKey == -1) return
            // Segundos de pista por segundo real mantenido (5 s/s × multiplicador).
            val rateMs = (AppContext.prefs?.holdSeekMult ?: 1) * HOLD_SEEK_BASE_MS
            val delta = if (holdKey == KeyEvent.KEYCODE_MEDIA_NEXT) rateMs / 10 else -rateMs / 10
            PlaybackController.scrubBy(delta)
            keyHandler.postDelayed(this, 100)
        }
    }
    private fun cancelHoldSeek() {
        keyHandler.removeCallbacks(holdCheck)
        keyHandler.removeCallbacks(scrubTick)
        holdKey = -1
        holdScrubbing = false
    }

    private fun audioPerm() = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
    else Manifest.permission.READ_EXTERNAL_STORAGE

    private val audioManager by lazy { getSystemService(AudioManager::class.java) }

    /**
     * Ajusta el volumen del sistema (STREAM_MUSIC, el stream que usa el
     * AudioTrack del motor) SIN mostrar la barra de volumen del sistema
     * (flags = 0, sin FLAG_SHOW_UI). Si [showOverlay] (pantalla de
     * reproducción), informa del nivel resultante al overlay de la app.
     */
    private fun adjustSystemVolume(up: Boolean, showOverlay: Boolean) {
        val am = audioManager
        am.adjustStreamVolume(
            AudioManager.STREAM_MUSIC,
            if (up) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER,
            0,
        )
        if (showOverlay) {
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            if (max > 0) {
                VolumeOverlayState.show(am.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / max)
            }
        }
    }

    // Scope de la composición: animateScrollToPage necesita un MonotonicFrameClock
    private var pagerScope: kotlinx.coroutines.CoroutineScope? = null

    private val permLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            permissionGranted = granted
            if (granted) reloadLibrary()
        }

    @OptIn(ExperimentalFoundationApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppContext.init(this)
        prefs = Prefs.get(this)
        PlaylistStore.ensureLoaded(this)
        // Shuffle/repeat sobreviven al arranque: el estado nace con las prefs.
        PlaybackController.restorePrefs()

        // Inmersivo: sin barra de estado ni navegación (pantalla cuadrada 320x320)
        window.setFlags(
            WindowManager.LayoutParams.FLAG_FULLSCREEN,
            WindowManager.LayoutParams.FLAG_FULLSCREEN
        )
        hideSystemBars()

        val perm = audioPerm()
        permissionGranted = checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED
        if (!permissionGranted) permLauncher.launch(perm)

        PlaybackService.start(this)

        setContent {
            // Tema: oscuro / claro / automático (sigue al sistema)
            val systemDark = isSystemInDarkTheme()
            var themeMode by remember { mutableStateOf(prefs.theme) }
            var accentPref by remember { mutableStateOf(prefs.accent) }
            // Idioma de la interfaz: cambiarlo recompon todo el árbol porque el
            // proveedor de LocalStrings depende de este estado (ver abajo).
            var langPref by remember { mutableStateOf(prefs.language) }
            var dynAccent by remember { mutableStateOf<Int?>(null) }
            val dark = when (themeMode) {
                ThemeMode.DARK -> true
                ThemeMode.LIGHT -> false
                ThemeMode.AUTO -> systemDark
            }
            // El estado de reproducción se observa SOLO dentro de la página del
            // reproductor: así el resto de la UI (biblioteca, ajustes) no se
            // recompon 4 veces por segundo mientras suena música.
            // Acento «Dinámico»: color dominante de la portada en reproducción;
            // si coincide con la franja inferior de la portada (detrás de la
            // barra de progreso), DominantColors elige un secundario que contraste.
            LaunchedEffect(accentPref) {
                if (accentPref == Accent.DINAMICO) {
                    PlaybackController.state
                        .map { it.current?.albumId }
                        .distinctUntilChanged()
                        .collect { albumId ->
                            dynAccent = if (albumId != null) {
                                withContext(Dispatchers.IO) { DominantColors.dominant(this@MainActivity, albumId) }
                            } else null
                        }
                } else {
                    dynAccent = null
                }
            }
            val accentHex = if (accentPref == Accent.DINAMICO) {
                (dynAccent ?: Accent.VIOLETA.hex.toInt()).toLong() and 0xFFFFFFFFL
            } else {
                accentPref.hex
            }
            val colors = f20proMpColors(dark, accentHex)
            CompositionLocalProvider(LocalColors provides colors, LocalStrings provides langPref.strings) {
                val pager = rememberPagerState(pageCount = { 2 })
                pagerRef = pager
                val scope = rememberCoroutineScope()
                pagerScope = scope
                // Mantener sincronizada la banderuola de teclas de transporte con
                // la pantalla visible (la biblioteca silencia la MediaSession).
                // Al cambiar de pantalla o abrir ajustes se oculta el overlay de volumen.
                LaunchedEffect(pager.currentPage, showSettings) {
                    updateMediaKeyMode()
                    VolumeOverlayState.hide()
                }
                // escalado por pantalla (menú de debug), en multiplicador
                var playerScale by remember { mutableStateOf(prefs.playerScale) }
                var libraryScale by remember { mutableStateOf(prefs.libraryScale) }
                var settingsScale by remember { mutableStateOf(prefs.settingsScale) }
                var menuScale by remember { mutableStateOf(prefs.menuScale) }
                // lambdas estables: sin esto la biblioteca y los ajustes se
                // recomponen en cada tick de reproducción
                val openSettings: () -> Unit = remember { { showSettings = true } }
                val openDebug: () -> Unit = remember { { showDebug = true } }
                val rescan: () -> Unit = remember { { reloadLibrary() } }
                val changeTheme: (ThemeMode) -> Unit = remember { { m: ThemeMode -> themeMode = m } }
                val changeAccent: (Accent) -> Unit = remember { { a: Accent -> accentPref = a } }
                // Cambiar idioma: persiste, recompon la UI (langPref), rescanea la
                // biblioteca (textos de respaldo) y renombra el canal de notificación.
                val changeLanguage: (AppLang) -> Unit = remember { { l: AppLang ->
                    prefs.language = l
                    langPref = l
                    reloadLibrary()
                    refreshNotificationChannel(l)
                } }
                val playSongs: (List<Song>, Int) -> Unit = remember(pager, scope) {
                    { list: List<Song>, index: Int ->
                        PlaybackController.setQueue(list, index)
                        PlaybackService.start(this@MainActivity)
                        scope.launch { pager.animateScrollToPage(0) }
                    }
                }
                val askPerm: () -> Unit = remember { { permLauncher.launch(audioPerm()) } }

                Box(Modifier.fillMaxSize().background(LocalColors.current.bg)) {
                    // Pager de 2 páginas: reproductor y biblioteca. La configuración
                    // NO es una página: solo se abre con el engranaje del overlay
                    // del reproductor (mantener pulsado) y se cierra con el botón
                    // de volver del sistema. Con ajustes abiertos el pager queda
                    // bloqueado (userScrollEnabled) en vez de interceptar toques.
                    HorizontalPager(
                        state = pager,
                        modifier = Modifier.fillMaxSize(),
                        userScrollEnabled = !showSettings,
                    ) { page ->
                        when (page) {
                            0 -> PlayerPage(playerScale, active = !showSettings, onOpenSettings = openSettings)
                            1 -> ScaledUi(libraryScale) {
                                LibraryScreen(
                                    songs = songs,
                                    permissionGranted = permissionGranted,
                                    onRequestPermission = askPerm,
                                    onPlaySongs = playSongs,
                                    prefs = prefs,
                                    lib = libraryUi,
                                )
                            }
                        }
                    }
                    if (showSettings) {
                        BackHandler { showSettings = false }
                        ScaledUi(settingsScale) {
                            SettingsScreen(
                                prefs = prefs,
                                onThemeChange = changeTheme,
                                onAccentChange = changeAccent,
                                onLanguageChange = changeLanguage,
                                onRescan = rescan,
                                onOpenDebug = openDebug,
                                menuScale = menuScale,
                            )
                        }
                    }
                    if (showDebug) {
                        DebugScaleDialog(
                            playerScale = playerScale,
                            libraryScale = libraryScale,
                            settingsScale = settingsScale,
                            menuScale = menuScale,
                            onPlayer = { prefs.playerScale = it; playerScale = it },
                            onLibrary = { prefs.libraryScale = it; libraryScale = it },
                            onSettings = { prefs.settingsScale = it; settingsScale = it },
                            onMenu = { prefs.menuScale = it; menuScale = it },
                            onClose = { showDebug = false },
                        )
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        hideSystemBars()
        updateMediaKeyMode()
        if (permissionGranted && songs.isEmpty()) reloadLibrary()
    }

    /** El SystemUI vuelve a pintar la píldora del gesto al recobrar el foco o
     *  tras un swipe transitorio, así que se reaplica en cada recobro. */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    /**
     * Inmersivo: sin barra de estado ni barra de navegación. Con la navegación
     * por gestos activada, el SystemUI de este ROM pinta además una píldora de
     * gesto (`SecondaryHomeHandle`) por encima de la app que sobrevive a
     * `hide(systemBars())`, a `BEHAVIOR_DEFAULT` y a los flags inmersivos
     * legacy (probado en el F20 Pro, Android 12): los insets de la
     * barra sí quedan ocultos (contenido a sangre y gestos activos), pero la
     * píldora es una capa de SystemUI que la app no puede ocultar. Se re-aplica
     * el hide en cada recobro de foco y cada vez que las barras reaparecen
     * (swipe transitorio), que es lo máximo que controla la app.
     */
    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        ViewCompat.setOnApplyWindowInsetsListener(window.decorView) { _, insets ->
            if (insets.isVisible(WindowInsetsCompat.Type.systemBars())) hideSystemBars()
            insets
        }
    }

    override fun onPause() {
        // En segundo plano los botones de auriculares/notificación vuelven a ir
        // directos a la MediaSession del servicio.
        PlaybackController.swallowHardwareMediaKeys = false
        cancelHoldSeek()
        super.onPause()
    }

    /**
     * Soltar siguiente/anterior: si la tecla se mantuvo más que el umbral, el
     * avance rápido ya ocurrió y la reproducción continúa desde el nuevo punto;
     * si fue una pulsación corta, se salta de pista como siempre.
     */
    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_MEDIA_NEXT || keyCode == KeyEvent.KEYCODE_MEDIA_PREVIOUS) {
            if (keyCode == holdKey) {
                val wasHold = holdScrubbing
                cancelHoldSeek()
                if (!wasHold) {
                    if (keyCode == KeyEvent.KEYCODE_MEDIA_NEXT) PlaybackController.next(fromHardware = true)
                    else PlaybackController.previous(fromHardware = true)
                }
                return true
            }
        }
        return super.onKeyUp(keyCode, event)
    }

    private fun reloadLibrary() {
        // runCatching: MediaStore puede lanzar excepciones transitorias en este
        // dispositivo («Volume external_primary not found» cuando la SD se
        // remonta o MediaProvider se reinicia). Library.songs() ya las contiene
        // y devuelve lista vacía, pero una excepción no capturada en este hilo
        // tumbaría toda la app (FATAL EXCEPTION); el catch es la red de seguridad.
        Thread { runCatching { songs = Library.songs(this) } }.start()
    }

    /**
     * Renombra el canal de la notificación de reproducción con el nombre en el
     * idioma activo. recreateNotificationChannel con el mismo id actualiza el
     * nombre/descripción en Android 8+ (el resto de propiedades se ignoran).
     */
    private fun refreshNotificationChannel(lang: AppLang) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                PlaybackService.CH,
                lang.strings.notificationChannel,
                NotificationManager.IMPORTANCE_LOW,
            )
            ch.setShowBadge(false)
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    /**
     * Botones físicos del F20 Pro, enrutados según la pantalla activa:
     *  - rueda (giro): en la biblioteca recorre la selección fila a fila SIN tocar
     *    el volumen (se consumen VOLUME_UP/DOWN y F7/F8/DPAD, con dedup de códigos
     *    duplicados); en el reproductor F7/F8 siguen cambiando de pantalla y las
     *    teclas de volumen ajustan el volumen SIN la barra del sistema: la app
     *    mueve STREAM_MUSIC (flags = 0, sin FLAG_SHOW_UI) y muestra su propio
     *    overlay de volumen (donut, diseño player-volumen).
     *  - F9 -> cambia de pantalla (o cierra ajustes)
     *  - play/pausa: en la biblioteca reproduce/abre la selección; en el resto,
     *    play/pausa como siempre
     *  - siguiente/anterior: en la biblioteca ciclan las pestañas; con los
     *    ajustes abiertos «atrás» (anterior) vuelve a la reproducción en curso;
     *    en el resto saltan de pista (corta = al soltar la tecla, larga =
     *    rebobina/avanza rápido). Con la biblioteca en primer plano la MediaSession
     *    del servicio queda silenciada (swallowHardwareMediaKeys) para no
     *    doble-disparar.
     *
     *    Nota: el F20 Pro no tiene tecla KEYCODE_BACK; su botón físico
     *    «atrás» emite MEDIA_PREVIOUS (tecla 115 del layout Generic.kl), el mismo
     *    que la biblioteca ya trata como «atrás» para ciclar pestañas.
     */
    @OptIn(ExperimentalFoundationApi::class)
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val pager = pagerRef
        val onLibrary = pager?.currentPage == 1 && !showSettings
        updateMediaKeyMode()
        fun cyclePage() {
            val p = pager ?: return
            pagerScope?.launch { p.animateScrollToPage((p.currentPage + 1) % p.pageCount) }
        }
        // La rueda puede emitir varios códigos por mismo giro (VOLUME_UP/DOWN y/o
        // F7/F8, DPAD): solo se cuenta el primero de cada grupo en 150 ms.
        fun wheelDir(): Int? {
            val up = keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_F7 ||
                keyCode == KeyEvent.KEYCODE_DPAD_UP
            val down = keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_F8 ||
                keyCode == KeyEvent.KEYCODE_DPAD_DOWN
            if (!up && !down) return null
            val group = if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) 1 else 2
            val now = android.os.SystemClock.uptimeMillis()
            val dup = group != lastWheelGroup && now - lastWheelAt < 150
            // Solo se refresca la marca cuando el código se cuenta: así un giro
            // rápido del mismo grupo nunca se traga pasos.
            if (!dup) {
                lastWheelGroup = group
                lastWheelAt = now
            }
            // Sentido invertido a petición: girar para SUBIR el volumen sube la
            // selección en la lista, y bajarla la baja (antes era al revés).
            return if (dup) null else if (up) 1 else -1
        }
        return when (keyCode) {
            KeyEvent.KEYCODE_F9 -> {
                if (showSettings) showSettings = false else cyclePage()
                true
            }
            KeyEvent.KEYCODE_F7, KeyEvent.KEYCODE_F8,
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN,
            -> {
                val isVol = keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
                when {
                    // Ajustes abiertos: F7/F8/DPAD la cierran; el volumen mantiene
                    // su comportamiento de sistema (no se toca).
                    showSettings && !isVol -> { showSettings = false; true }
                    // Biblioteca: la rueda mueve la selección y NUNCA toca el volumen.
                    onLibrary -> {
                        val d = wheelDir()
                        if (d != null) LibraryNav.scrollStep?.invoke(d)
                        true
                    }
                    // Reproductor/ajustes: las teclas de volumen ya NO pasan al
                    // sistema (sin barra de volumen del sistema): la app ajusta
                    // STREAM_MUSIC ella misma y, en el reproductor, enseña su
                    // overlay de volumen. Con ajustes abiertos solo ajusta el
                    // volumen en silencio (el overlay vive en la pantalla de reproducción).
                    isVol -> {
                        adjustSystemVolume(
                            up = keyCode == KeyEvent.KEYCODE_VOLUME_UP,
                            showOverlay = !showSettings,
                        )
                        true
                    }
                    // Resto del reproductor: F7/F8/DPAD cambian de pantalla (igual que antes).
                    else -> { cyclePage(); true }
                }
            }
            // Play en la biblioteca: reproduce/abre la selección. En el resto de
            // pantallas: play/pausa como siempre. La MediaSession queda silenciada
            // por updateMediaKeyMode() para que no se dispare doble.
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY,
            KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK,
            -> {
                if (onLibrary && LibraryNav.activate != null) {
                    LibraryNav.activate?.invoke()
                } else {
                    when (keyCode) {
                        KeyEvent.KEYCODE_MEDIA_PAUSE -> PlaybackController.pause(fromHardware = true)
                        KeyEvent.KEYCODE_MEDIA_PLAY -> PlaybackController.play(fromHardware = true)
                        else -> PlaybackController.togglePlayPause(fromHardware = true)
                    }
                }
                true
            }
            // Siguiente/atrás en la biblioteca: cambian de pestaña (canciones /
            // artistas / géneros / playlists, ciclando). Con los ajustes abiertos,
            // «atrás» (anterior) vuelve a la reproducción en curso en vez de
            // rebobinar. En el resto: pulsación corta = saltar de pista (al soltar
            // la tecla), pulsación larga = avance/rebobino rápido. Las repeticiones
            // de tecla (repeatCount>0) se ignoran: sólo importa el primer pulsar.
            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                val isRepeat = (event?.repeatCount ?: 0) > 0
                when {
                    // Ajustes abiertos: el botón físico «atrás» (MEDIA_PREVIOUS)
                    // vuelve a la reproducción en curso. La repetición se ignora
                    // para que mantener la tecla no dispare el rebobino al soltar.
                    showSettings && keyCode == KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                        if (!isRepeat) {
                            cancelHoldSeek()
                            showSettings = false
                        }
                    }
                    onLibrary -> LibraryNav.cycleTab?.invoke(if (keyCode == KeyEvent.KEYCODE_MEDIA_NEXT) 1 else -1)
                    holdKey == -1 && !isRepeat -> {
                        holdKey = keyCode
                        holdScrubbing = false
                        keyHandler.postDelayed(holdCheck, HOLD_SEEK_THRESHOLD_MS)
                    }
                }
                true
            }
            // Atrás en la biblioteca: pestaña anterior (ciclo inverso). Fuera de la
            // biblioteca se comporta como el back del sistema.
            KeyEvent.KEYCODE_BACK -> {
                if (onLibrary && LibraryNav.cycleTab != null) {
                    LibraryNav.cycleTab?.invoke(-1)
                    true
                } else {
                    super.onKeyDown(keyCode, event)
                }
            }
            else -> super.onKeyDown(keyCode, event)
        }
    }

    private companion object {
        /** Ms manteniendo la tecla antes de empezar a avance rápido. */
        const val HOLD_SEEK_THRESHOLD_MS = 400L

        /** Segundos de pista avanzados por cada segundo mantenido (× multiplicador). */
        const val HOLD_SEEK_BASE_MS = 5_000L
    }
}

/** Página del reproductor: única que observa el estado de reproducción,
 *  para que biblioteca y ajustes no se recompongan con cada tick.
 *  Con la configuración abierta queda congelada (no visible): cero
 *  recomposiciones de fondo mientras se usa el menú. */
@Composable
private fun PlayerPage(scale: Float, active: Boolean, onOpenSettings: () -> Unit) {
    val state by if (active) {
        PlaybackController.state.collectAsState()
    } else {
        remember { mutableStateOf(PlaybackController.state.value) }
    }
    ScaledUi(scale) {
        PlayerScreen(
            state = state,
            onTogglePlay = { PlaybackController.togglePlayPause() },
            onToggleShuffle = { PlaybackController.toggleShuffle() },
            onCycleRepeat = { PlaybackController.cycleRepeat() },
            onSetShuffle = { PlaybackController.setShuffleEnabled(it) },
            onSetRepeat = { PlaybackController.setRepeatEnabled(it) },
            onSeek = { PlaybackController.seekTo(it) },
            onOpenSettings = onOpenSettings,
        )
    }
}
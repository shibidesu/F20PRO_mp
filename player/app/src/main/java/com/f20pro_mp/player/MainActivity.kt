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
import androidx.compose.ui.graphics.Color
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
import com.f20pro_mp.player.ui.LibraryScanningState
import com.f20pro_mp.player.ui.PlayerScreen
import com.f20pro_mp.player.ui.ScaledUi
import com.f20pro_mp.player.ui.SettingsScreen
import com.f20pro_mp.player.ui.BrightnessOverlayState
import com.f20pro_mp.player.ui.VolumeOverlayState
import com.f20pro_mp.player.ui.f20proMpColors
import com.f20pro_mp.player.ui.rememberSmoothAccent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@OptIn(ExperimentalFoundationApi::class)
class MainActivity : ComponentActivity() {

    private lateinit var prefs: Prefs
    private var songs by mutableStateOf<List<Song>>(emptyList())
    private var permissionGranted by mutableStateOf(false)

    // Carga/escaneo de la biblioteca: guardas para no lanzar consultas ni
    // escaneos duplicados cuando onCreate y onResume se encadenan al arrancar
    // o cuando el usuario pulsa «Escanear ahora» mientras ya hay uno en curso.
    private var libraryLoadInFlight = false
    private var libraryScanInFlight = false
    private var lastLibraryScanAt = 0L

    // Trabajos de biblioteca en curso (escaneos y recargas pueden solaparse:
    // un escaneo no debe apagar el indicador mientras aún carga, ni una
    // recarga lanzada antes de que el índice se actualice). El indicador de
    // la biblioteca se enciende al primero y se apaga al último.
    private val libraryWorkInFlight = java.util.concurrent.atomic.AtomicInteger(0)

    private fun beginLibraryWork() {
        if (libraryWorkInFlight.incrementAndGet() == 1) LibraryScanningState.setScanning(true)
    }

    private fun endLibraryWork() {
        if (libraryWorkInFlight.decrementAndGet() <= 0) {
            libraryWorkInFlight.set(0)
            LibraryScanningState.setScanning(false)
        }
    }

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

    // Reintentos automáticos cuando la biblioteca queda VACÍA tras un
    // escaneo/carga. Causa típica (reinicio en frío): al abrir la app la SD
    // aún no está montada o MediaProvider/MediaScanner no han indexado, así
    // que el único escaneo de onCreate (scanFile es fire-and-forget y la
    // carga es una sola lectura tras 1,6 s) devuelve vacío y el indicador se
    // apaga. Antes no había ningún reintento mientras la app quedaba en
    // primer plano: onResume solo disparaba con la biblioteca vacía y, por
    // el throttle, degradaba a una mera releída del índice. Ahora cada
    // intento vacío reprograma otro escaneo real, hasta
    // [MAX_EMPTY_SCAN_RETRIES]; en cuanto aparece ≥1 canción se cancela y se
    // reinicia el contador. El botón «Escanear ahora» de la lista vacía
    // también reinicia el contador (escaneo manual con presupuesto nuevo).
    private var emptyScanAttempts = 0
    private val emptyScanRetry = Runnable {
        if (!isFinishing && permissionGranted && songs.isEmpty() && !libraryScanInFlight) {
            scanAndLoadLibrary(force = true)
        }
    }

    private fun maybeScheduleEmptyRetry() {
        if (!permissionGranted || songs.isNotEmpty() || emptyScanAttempts >= MAX_EMPTY_SCAN_RETRIES) return
        emptyScanAttempts++
        keyHandler.removeCallbacks(emptyScanRetry)
        keyHandler.postDelayed(emptyScanRetry, EMPTY_SCAN_RETRY_DELAY_MS)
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

    // ---------------------------------------------------------- brillo (modo brillo)
    /**
     * Brillo de la ventana de la Activity (0..1), en pasos de [BRIGHTNESS_STEPS]
     * y sin suelo: el mínimo es 0, la rueda se vacía por completo. Se aplica a la
     * ventana (no con WRITE_SETTINGS / Settings.System): es la ventana a
     * sangre del reproductor, no necesita permiso extra y basta para el uso
     * de la rueda. Si nunca se ha elegido un brillo manual, la ventana sigue
     * al automático del sistema; la primera vez que se pulsa el botón se toma
     * como base el valor actual de la ventana (o 60 % si es automático) y
     * desde el primer giro queda guardado en [Prefs.brightnessStep].
     */
    private fun currentBrightnessStep(): Int {
        prefs.brightnessStep?.let { return it.coerceIn(BRIGHTNESS_MIN_STEP, BRIGHTNESS_STEPS) }
        val current = window.attributes.screenBrightness
        return if (current >= 0f) {
            (current * BRIGHTNESS_STEPS).roundToInt().coerceIn(BRIGHTNESS_MIN_STEP, BRIGHTNESS_STEPS)
        } else {
            BRIGHTNESS_DEFAULT_STEP
        }
    }

    private fun applyWindowBrightness(step: Int) {
        val attrs = window.attributes
        attrs.screenBrightness = step.toFloat() / BRIGHTNESS_STEPS
        window.attributes = attrs
    }

    /**
     * Entrada en modo brillo desde el botón del submenú de controles: muestra
     * la rueda con el brillo actual (sin cambiarlo todavía). Mientras el
     * overlay esté visible, [onKeyDown] enruta la rueda al brillo; el
     * temporizador de 1,6 s de [BrightnessOverlayState] apaga el modo solo.
     */
    fun enterBrightnessMode() {
        if (showSettings || pagerRef?.currentPage != 0) return
        val step = currentBrightnessStep()
        applyWindowBrightness(step)
        BrightnessOverlayState.show(step.toFloat() / BRIGHTNESS_STEPS)
    }

    /** Un giro de la rueda en modo brillo: ±1 paso y guarda el nuevo valor. */
    private fun adjustBrightness(up: Boolean) {
        val step = (currentBrightnessStep() + if (up) 1 else -1)
            .coerceIn(BRIGHTNESS_MIN_STEP, BRIGHTNESS_STEPS)
        prefs.brightnessStep = step
        applyWindowBrightness(step)
        BrightnessOverlayState.show(step.toFloat() / BRIGHTNESS_STEPS)
    }

    // Scope de la composición: animateScrollToPage necesita un MonotonicFrameClock
    private var pagerScope: kotlinx.coroutines.CoroutineScope? = null

    private val permLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            permissionGranted = granted
            // Primera vez con permiso: escaneo + carga (no solo releer el
            // índice, que aún no se ha indexado).
            if (granted) { emptyScanAttempts = 0; scanAndLoadLibrary(force = true) }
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
        // Brillo manual elegido antes: reaplicarlo a la ventana nueva. Sin
        // elección previa, la ventana queda en automático (ver Prefs.brightnessStep).
        prefs.brightnessStep?.let { applyWindowBrightness(it.coerceIn(BRIGHTNESS_MIN_STEP, BRIGHTNESS_STEPS)) }

        val perm = audioPerm()
        permissionGranted = checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED
        if (!permissionGranted) permLauncher.launch(perm)
        else {
            // Arranque en frío (primer arranque o app cerrada del todo):
            // escanea las carpetas incluidas y luego carga. Solo releer
            // MediaStore dejaba la biblioteca vacía cuando el índice estaba
            // vacío (primer arranque, canciones copiadas, SD remontada).
            scanAndLoadLibrary(force = true)
        }

        PlaybackService.start(this)

        setContent {
            // Tema: oscuro / claro / automático (sigue al sistema)
            val systemDark = isSystemInDarkTheme()
            var themeMode by remember { mutableStateOf(prefs.theme) }
            var accentPref by remember { mutableStateOf(prefs.accent) }
            var dynamicFallbackPref by remember { mutableStateOf(prefs.dynamicFallbackAccent) }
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
            // Objetivo del acento: el dominante de la portada en reproducción
            // (o el color por defecto configurado mientras se extrae) o el acento fijo
            // elegido. rememberSmoothAccent lo acerca de forma progresiva en
            // vez de aplicarlo de golpe al cambiar de pista o de acento.
            // (dynAccent es un Int ARGB: toLong() sign-extiende, de ahí la
            // máscara a 32 bits, igual que antes de la transición suave.)
            val accentTarget = Color(
                if (accentPref == Accent.DINAMICO) {
                    (dynAccent?.toLong() ?: dynamicFallbackPref.hex) and 0xFFFFFFFFL
                } else {
                    accentPref.hex
                }
            )
            val colors = f20proMpColors(dark, rememberSmoothAccent(accentTarget))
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
                    BrightnessOverlayState.hide()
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
                // Botón «Escanear ahora» de la lista de canciones vacía: escaneo
                // REAL (no solo releer el índice) con presupuesto de reintentos
                // renovado; el botón desaparece en cuanto haya ≥1 canción.
                val scanNow: () -> Unit = remember { { emptyScanAttempts = 0; scanAndLoadLibrary(force = true) } }
                val changeTheme: (ThemeMode) -> Unit = remember { { m: ThemeMode -> themeMode = m } }
                val changeAccent: (Accent) -> Unit = remember { { a: Accent -> accentPref = a } }
                val changeDynamicFallback: (Accent) -> Unit = remember { { a: Accent -> dynamicFallbackPref = a } }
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
                // Random del detalle de playlist: primera pista al azar y
                // resto en orden aleatorio (reshuffle de setQueue), con el
                // shuffle activado y persistido, y salto al reproductor.
                val playSongsShuffled: (List<Song>) -> Unit = remember(pager, scope) {
                    { list: List<Song> ->
                        if (list.isNotEmpty()) {
                            PlaybackController.setShuffleEnabled(true)
                            PlaybackController.setQueue(list, list.indices.random(), shuffle = true)
                            PlaybackService.start(this@MainActivity)
                            scope.launch { pager.animateScrollToPage(0) }
                        }
                    }
                }
                val askPerm: () -> Unit = remember { { permLauncher.launch(audioPerm()) } }

                Box(Modifier.fillMaxSize().background(LocalColors.current.bg)) {
                    // Pager de 2 páginas: reproductor y biblioteca. La configuración
                    // NO es una página: solo se abre con el engranaje del overlay
                    // del reproductor (mantener pulsado) y se cierra con el botón
                    // de volver del sistema. Con ajustes abiertos el pager queda
                    // bloqueado (userScrollEnabled) en vez de interceptar toques.
                    // Ambas ventanas (reproductor y biblioteca) se mantienen
                    // SIEMPRE compuestas y en memoria: con solo 2 páginas,
                    // beyondBoundsPageCount = 1 retiene la página no visible
                    // en vez de disponerla al cambiar de ventana. Así el
                    // cambio de pantalla es instantáneo y sin recarga: la
                    // portada ya decodificada, el scroll y la selección de
                    // cada lista, el overlay de controles y los diálogos
                    // sobreviven al ir y volver (el estado de la biblioteca
                    // vive además en LibraryUiState, a nivel de Activity).
                    HorizontalPager(
                        state = pager,
                        modifier = Modifier.fillMaxSize(),
                        userScrollEnabled = !showSettings,
                        beyondBoundsPageCount = 1,
                    ) { page ->
                        when (page) {
                            0 -> PlayerPage(playerScale, onOpenSettings = openSettings)
                            1 -> ScaledUi(libraryScale) {
                                LibraryScreen(
                                    songs = songs,
                                    permissionGranted = permissionGranted,
                                    onRequestPermission = askPerm,
                                    onPlaySongs = playSongs,
                                    onPlaySongsShuffled = playSongsShuffled,
                                    onScanNow = scanNow,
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
                                onDynamicFallbackChange = changeDynamicFallback,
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
        // Biblioteca vacía al volver a primer plano (índice perdido al
        // remontar la SD/MediaProvider, o el escaneo de onCreate aún no
        // terminaba): escaneo real (con la biblioteca vacía el throttle no
        // degrada a una mera releída). Si ya hay canciones, no se toca
        // nada: volver de segundo plano no reescanéa.
        if (permissionGranted && songs.isEmpty()) scanAndLoadLibrary(force = false)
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
        BrightnessOverlayState.hide()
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

    /** Lee MediaStore y publica el resultado. Solo desde un hilo de fondo. */
    private fun loadLibraryBlocking() {
        // runCatching: MediaStore puede lanzar excepciones transitorias en este
        // dispositivo («Volume external_primary not found» cuando la SD se
        // remonta o MediaProvider se reinicia). Library.songs() ya las contiene
        // y devuelve lista vacía, pero una excepción no capturada en este hilo
        // tumbaría toda la app (FATAL EXCEPTION); el catch es la red de seguridad.
        runCatching { songs = Library.songs(this) }
        // Migración playlists.json -> playlist/*.m3u, tras permiso/escaneo
        // (nunca en ensureLoaded, que corre antes del permiso). Guardada por
        // Prefs.playlistsM3uMigrated e idempotente; si la biblioteca aún
        // está vacía, PlaylistStore no migra y lo reintenta en la próxima carga.
        runCatching { PlaylistStore.migrateLegacyIfNeeded(this) }
        // Con canciones ya no hay nada que reintentar: se cancela cualquier
        // reintento programado y se reinicia el presupuesto para la próxima vez
        // que la biblioteca quede vacía.
        if (songs.isNotEmpty()) {
            emptyScanAttempts = 0
            keyHandler.removeCallbacks(emptyScanRetry)
        }
    }

    private fun reloadLibrary() {
        // Recarga sin escaneo: solo relee el índice de MediaStore. La usa
        // «Escanear ahora» (que ya escaneó) y los cambios que no añaden
        // ficheros (idioma, carpetas excluidas…). Si ya hay una recarga en
        // curso se ignora: la en curso ya leerá el índice actualizado.
        if (libraryLoadInFlight) return
        libraryLoadInFlight = true
        beginLibraryWork()
        Thread {
            try {
                loadLibraryBlocking()
            } finally {
                libraryLoadInFlight = false
                endLibraryWork()
                maybeScheduleEmptyRetry()
            }
        }.start()
    }

    /**
     * Escanea las carpetas de música incluidas (MediaScanner) y, tras la pausa
     * en que el índice se actualiza, recarga la biblioteca.
     *
     * [force] = arranque en frío ([onCreate] con permiso ya concedido o
     * permiso recién concedido): siempre escanea, aunque [songs] no esté
     * vacía (en un proceso nuevo siempre lo está). Sin force ([onResume])
     * el throttle [SCAN_MIN_INTERVAL_MS] solo degrada a releer el índice
     * cuando YA hay canciones; con la biblioteca vacía siempre escanea de
     * verdad, porque una releída sin escaneo es justo lo que fallaba tras
     * un reinicio en frío (SD/MediaProvider aún sin indexar). Un escaneo ya
     * en curso bloquea otro.
     */
    private fun scanAndLoadLibrary(force: Boolean) {
        if (!permissionGranted || libraryScanInFlight) return
        val now = android.os.SystemClock.uptimeMillis()
        if (!force && songs.isNotEmpty() && now - lastLibraryScanAt < SCAN_MIN_INTERVAL_MS) {
            reloadLibrary()
            return
        }
        libraryScanInFlight = true
        lastLibraryScanAt = now
        beginLibraryWork()
        Thread {
            try {
                runCatching { Library.scanIncludedFolders(this) }
                Thread.sleep(SCAN_SETTLE_MS)
            } finally {
                libraryScanInFlight = false
            }
            // Carga directa, sin el guard de reloadLibrary: la consulta debe
            // ser posterior al escaneo, no la de una recarga concurrente
            // lanzada antes de que el índice se actualizara.
            try {
                loadLibraryBlocking()
            } finally {
                endLibraryWork()
                maybeScheduleEmptyRetry()
            }
        }.start()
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
     *    overlay de volumen (donut, diseño player-volumen). Con el modo brillo
     *    activo (botón de brillo del submenú de controles), la misma rueda
     *    ajusta el brillo de la ventana con la misma rueda hasta que el
     *    temporizador de 1,6 s del último giro apaga el overlay.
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
                    // Modo brillo (overlay de brillo visible): la rueda entera
                    // (VOLUME/F7/F8/DPAD, con el mismo dedup) ajusta el brillo
                    // de la pantalla; no toca el volumen ni cambia de pantalla.
                    // El temporizador de 1,6 s del último giro apaga el modo solo.
                    !showSettings && !onLibrary && BrightnessOverlayState.visible.value -> {
                        val d = wheelDir()
                        if (d != null) adjustBrightness(d > 0)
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
        /** Ms que se espera tras lanzar el escaneo antes de releer MediaStore
         *  (mismo valor que el de «Escanear ahora» en Ajustes). */
        const val SCAN_SETTLE_MS = 1_600L

        /** Intervalo mínimo entre escaneos no forzados (retornos a primer
         *  plano con canciones ya cargadas). */
        const val SCAN_MIN_INTERVAL_MS = 10_000L

        /** Pausa entre reintentos de escaneo cuando la biblioteca queda vacía
         *  (reinicio en frío: la SD/MediaProvider pueden tardar en estar listos). */
        const val EMPTY_SCAN_RETRY_DELAY_MS = 6_000L

        /** Reintentos automáticos tras el primer intento vacío (4 × 6 s ≈ 30 s
         *  de ventana para que el almacenamiento/MediaProvider se asiente). */
        const val MAX_EMPTY_SCAN_RETRIES = 4

        /** Ms manteniendo la tecla antes de empezar a avance rápido. */
        const val HOLD_SEEK_THRESHOLD_MS = 400L

        /** Segundos de pista avanzados por cada segundo mantenido (× multiplicador). */
        const val HOLD_SEEK_BASE_MS = 5_000L

        /** Pasos de brillo de la ventana: 20 pasos = 5 % cada uno. */
        const val BRIGHTNESS_STEPS = 20

        /** Paso mínimo de brillo: 0 (la rueda se vacía por completo). */
        const val BRIGHTNESS_MIN_STEP = 0

        /** Brillo por defecto (60 %) la primera vez que se entra en modo brillo sin valor previo. */
        const val BRIGHTNESS_DEFAULT_STEP = 12
    }
}

/** Página del reproductor: se mantiene SIEMPRE compuesta y en memoria
 *  (ver beyondBoundsPageCount en el pager), también con la configuración
 *  abierta encima o la biblioteca visible: observa el estado de
 *  reproducción en todo momento, así al volver a la ventana ya está al
 *  día (posición, pista, portada) sin resincronizar ni recomponer nada
 *  desde cero. El resto de la UI (biblioteca, ajustes) no lo observa:
 *  solo esta página se recompone con cada tick de reproducción. */
@Composable
private fun PlayerPage(scale: Float, onOpenSettings: () -> Unit) {
    val state by PlaybackController.state.collectAsState()
    val activity = LocalContext.current as? MainActivity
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
            onBrightness = { activity?.enterBrightnessMode() },
        )
    }
}
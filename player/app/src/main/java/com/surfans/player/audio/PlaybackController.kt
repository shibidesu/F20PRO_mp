package com.surfans.player.audio

import com.surfans.player.data.PlayerState
import com.surfans.player.data.RepeatMode
import com.surfans.player.data.Song
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/**
 * Estado global de reproducción (singleton en proceso). La UI lo observa;
 * PlaybackService lo alimenta y recibe los comandos de los botones físicos.
 */
object PlaybackController {

    private val _state = MutableStateFlow(PlayerState())
    val state: StateFlow<PlayerState> = _state

    /** Motor activo (salida de audio bit-perfect de una sola pista). */
    var engine = AudioEngine(AppContext.get())
        private set

    private var queue: List<Song> = emptyList()
    @Volatile private var index = -1
    private var shuffleOrder: List<Int> = emptyList()
    private var shufflePos = 0

    private var preparedAt = 0L
    private var fastFails = 0

    // Hilo único para operaciones de audiofx (Equalizer): fuera del hilo de UI.
    private val eqExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()

    init {
        engine.listener = listenerFor { }
    }

    private fun listenerFor(onPreparedExtra: (AudioEngine) -> Unit) = object : AudioEngine.Listener {
        override fun onPrepared(song: Song, sampleRate: Int, bitDepth: Int, channels: Int) {
            preparedAt = android.os.SystemClock.uptimeMillis()
            onPreparedExtra(engine)
            _state.update { it.copy(isPlaying = true, formatLabel = engine.formatLabel()) }
        }

        override fun onPosition(positionMs: Long) {
            _state.update { it.copy(positionMs = positionMs) }
        }

        override fun onEnded() {
            when (_state.value.repeat) {
                RepeatMode.ONE -> engine.play(current() ?: return, 0)
                else -> next(auto = true)
            }
        }

        override fun onError(msg: String) {
            // Guard: si las pistas fallan de inmediato en cadena, no bucle infinito.
            val fast = android.os.SystemClock.uptimeMillis() - preparedAt < 1500
            fastFails = if (fast) fastFails + 1 else 0
            if (fastFails >= 3) {
                fastFails = 0
                _state.update { it.copy(isPlaying = false) }
                return
            }
            _state.update { it.copy(isPlaying = false) }
            next(auto = true)
        }
    }

    /** Aplica bit-perfect / curva del ecualizador gráfico al motor activo.
     *  La creación del Equalizer es una llamada nativa cara: nunca en el hilo de UI.
     *  Se puede llamar en cada cambio de banda del gráfico: el diálogo hace debounce. */
    fun applyEq() {
        val p = AppContext.prefs ?: return
        val bp = p.bitPerfect
        val gains = p.eqGains
        eqExecutor.execute {
            runCatching { engine.applyEqConfig(bp, gains) }
        }
    }

    /** Detiene la reproducción. */
    @Synchronized
    fun stopAll() {
        engine.stop()
    }

    private fun nextIndex(): Int? {
        if (queue.isEmpty()) return null
        val st = _state.value
        if (st.repeat == RepeatMode.ONE) return null
        if (st.shuffle) {
            val n = shufflePos + 1
            return when {
                n < shuffleOrder.size -> shuffleOrder[n]
                st.repeat == RepeatMode.ALL -> { reshuffle(); shuffleOrder.firstOrNull() }
                else -> null
            }
        }
        val n = index + 1
        return when {
            n < queue.size -> n
            st.repeat == RepeatMode.ALL -> 0
            else -> null
        }
    }

    fun current(): Song? = queue.getOrNull(index)

    fun setQueue(songs: List<Song>, startIndex: Int = 0, shuffle: Boolean = _state.value.shuffle) {
        queue = songs
        _state.update { it.copy(shuffle = shuffle) }
        reshuffle()
        if (shuffle && songs.isNotEmpty()) {
            // El usuario eligió una canción concreta: se reproduce YA y se pone
            // de cabeza en el orden aleatorio, para que "siguiente" continúe
            // en aleatorio desde esa posición (sin saltar a otra aleatoria).
            val target = startIndex.coerceIn(songs.indices)
            shuffleOrder = listOf(target) + shuffleOrder.filter { it != target }
            shufflePos = 0
            playIndex(target)
        } else {
            playIndex(if (shuffle) shuffleOrder.firstOrNull() ?: 0 else startIndex)
        }
    }

    private fun reshuffle() {
        shuffleOrder = queue.indices.toMutableList().also { it.shuffle() }
        shufflePos = 0
    }

    private fun playIndex(i: Int) {
        if (i !in queue.indices) return
        index = i
        // Sincroniza el cursor aleatorio cuando se reproduce una canción
        // concreta (clic en la lista, MediaSession): el "siguiente" continúa
        // desde la posición de esta pista dentro del orden aleatorio.
        if (_state.value.shuffle) {
            val p = shuffleOrder.indexOf(i)
            if (p >= 0) shufflePos = p
        }
        preparedAt = android.os.SystemClock.uptimeMillis()
        _state.update { it.copy(current = queue[i], positionMs = 0, durationMs = queue[i].durationMs) }
        engine.play(queue[i])
    }

    fun playSong(song: Song) {
        val i = queue.indexOfFirst { it.id == song.id }
        if (i >= 0) playIndex(i) else setQueue(listOf(song), 0)
    }

    /** Reproduce por id (lo usa la MediaSession desde botones externos). */
    fun playById(id: Long) {
        val i = queue.indexOfFirst { it.id == id }
        if (i >= 0) playIndex(i)
    }

    // El botón físico puede llegar por dos vías a la vez (Activity.onKeyDown y la
    // MediaSession del servicio), lo que doble-dispara el comando. Ignoramos la
    // repetición del mismo botón físico en una ventana corta; los botones de la UI
    // (fromHardware=false) nunca se debouncer.
    private var lastHwTransportAt = 0L
    private fun hwTransportAllowed(): Boolean {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastHwTransportAt < 300) return false
        lastHwTransportAt = now
        return true
    }

    /**
     * Cuando la UI gestiona por sí misma las teclas de transporte físico (en la
     * biblioteca: play = reproducir la canción seleccionada, siguiente/anterior =
     * no hacer nada), la MediaSession del servicio no debe volver a despacharlas.
     * La Activity lo pone a `true` mientras la biblioteca está en primer plano y
     * en `false` en cuanto sale de ella (auriculares / segundo plano siguen
     * funcionando con normalidad).
     */
    @Volatile
    var swallowHardwareMediaKeys = false

    /** Reproduce o reanuda. Idempotente: si ya suena, no hace nada. */
    fun play(fromHardware: Boolean = false) {
        if (fromHardware && !hwTransportAllowed()) return
        val s = _state.value
        if (s.current == null) { if (queue.isNotEmpty()) playIndex(0); return }
        if (!s.isPlaying) {
            engine.resume()
            _state.update { it.copy(isPlaying = true) }
        }
    }

    /** Pausa la reproducción SIN cortarla (no salta a la siguiente pista). Idempotente. */
    fun pause(fromHardware: Boolean = false) {
        if (fromHardware && !hwTransportAllowed()) return
        val s = _state.value
        if (s.current != null && s.isPlaying) {
            engine.pause()
            _state.update { it.copy(isPlaying = false) }
        }
    }

    fun togglePlayPause(fromHardware: Boolean = false) {
        if (fromHardware && !hwTransportAllowed()) return
        val s = _state.value
        if (s.current == null) { if (queue.isNotEmpty()) playIndex(0); return }
        if (s.isPlaying) { engine.pause(); _state.update { it.copy(isPlaying = false) } }
        else { engine.resume(); _state.update { it.copy(isPlaying = true) } }
    }

    fun next(auto: Boolean = false, fromHardware: Boolean = false) {
        if (fromHardware && !hwTransportAllowed()) return
        if (queue.isEmpty()) return
        val st = _state.value
        if (!auto && st.repeat == RepeatMode.ONE) { engine.play(st.current!!, 0); return }
        if (st.shuffle) {
            shufflePos++
            if (shufflePos >= shuffleOrder.size) {
                if (st.repeat == RepeatMode.ALL || auto) { shufflePos = 0; reshuffle() }
                else { shufflePos = shuffleOrder.size - 1; return }
            }
            playIndex(shuffleOrder[shufflePos])
        } else {
            var ni = index + 1
            if (ni >= queue.size) {
                if (st.repeat == RepeatMode.ALL) ni = 0 else { ni = queue.size - 1; if (!auto) return else playIndex(ni) }
            }
            playIndex(ni)
        }
    }

    fun previous(fromHardware: Boolean = false) {
        if (fromHardware && !hwTransportAllowed()) return
        if (queue.isEmpty()) return
        val pos = _state.value.positionMs
        if (pos > 3000) { engine.seekTo(0); return }
        var pi = index - 1
        if (pi < 0) pi = if (_state.value.repeat == RepeatMode.ALL) queue.size - 1 else 0
        if (_state.value.shuffle) { shufflePos = (shufflePos - 1).coerceAtLeast(0); playIndex(shuffleOrder[shufflePos]) }
        else playIndex(pi)
    }

    fun seekTo(ms: Long) {
        engine.seekTo(ms)
        _state.update { it.copy(positionMs = ms) }
    }

    /**
     * Avanza o rebobina la pista una [deltaMs] relativa a la posición actual.
     * Lo usa la Activity mientras se mantiene pulsado el botón físico de
     * siguiente/anterior (avanza hacia delante, rebobina hacia atrás); la
     * velocidad la marca Prefs.holdSeekMult (menú de depuración). Al soltar la
     * tecla la reproducción continúa desde el nuevo punto, sin pausar.
     */
    fun scrubBy(deltaMs: Long) {
        val st = _state.value
        if (st.current == null) return
        val target = if (st.durationMs > 0) (st.positionMs + deltaMs).coerceIn(0, st.durationMs)
        else (st.positionMs + deltaMs).coerceAtLeast(0)
        engine.seekTo(target)
        _state.update { it.copy(positionMs = target) }
    }

    /**
     * Carga en el estado inicial las preferencias guardadas (shuffle/repeat).
     * [PlayerState] nace con shuffle=false / repeat=OFF; sin esto, el ajuste
     * elegido se perdía en cada arranque del proceso: la UI mostraba el botón
     * de aleatorio apagado aunque [Prefs.shuffle] fuese true, y la cola volvía
     * a orden de lista sin que el usuario lo hubiera pedido.
     */
    fun restorePrefs() {
        val p = AppContext.prefs ?: return
        _state.update { it.copy(shuffle = p.shuffle, repeat = p.repeat) }
    }

    fun toggleShuffle() = setShuffleEnabled(!_state.value.shuffle)

    /**
     * Activar/desactivar aleatorio (botón del reproductor y gesto de arrastre).
     * La canción que suena NO se toca: sólo se reordena la cola poniendo la
     * actual de cabeza, de modo que lo aleatorio arranca en la SIGUIENTE. Antes
     * activar aleatorio saltaba a `shuffleOrder.first()` (una pista aleatoria
     * empezaba sola justo al tocar el interruptor).
     */
    fun setShuffleEnabled(on: Boolean) {
        if (_state.value.shuffle == on) return
        _state.update { it.copy(shuffle = on) }
        AppContext.prefs?.shuffle = on
        if (queue.isEmpty()) return
        if (on) {
            // Pista actual de cabeza: siguiente = aleatorio, actual = sigue sonando.
            val cur = index.coerceIn(queue.indices)
            shuffleOrder = listOf(cur) + queue.indices.filter { it != cur }.shuffled()
            shufflePos = 0
        } else {
            // Vuelta al orden de lista desde la pista actual.
            shuffleOrder = queue.indices.toList()
            shufflePos = index.coerceIn(queue.indices)
        }
    }

    fun cycleRepeat() {
        val nv = when (_state.value.repeat) {
            RepeatMode.OFF -> RepeatMode.ALL
            RepeatMode.ALL -> RepeatMode.ONE
            RepeatMode.ONE -> RepeatMode.OFF
        }
        _state.update { it.copy(repeat = nv) }
        AppContext.prefs?.repeat = nv
    }

    /** Activar/desactivar repetir desde el gesto de arrastre del reproductor. */
    fun setRepeatEnabled(on: Boolean) {
        val nv = if (on) RepeatMode.ALL else RepeatMode.OFF
        if (_state.value.repeat == nv) return
        _state.update { it.copy(repeat = nv) }
        AppContext.prefs?.repeat = nv
    }
}

/** Contexto/prefs globales para que el singleton acceda sin Activity. */
object AppContext {
    lateinit var appContext: android.content.Context private set
    var prefs: com.surfans.player.data.Prefs? = null
    fun init(ctx: android.content.Context) {
        if (!::appContext.isInitialized) {
            appContext = ctx.applicationContext
            prefs = com.surfans.player.data.Prefs.get(ctx)
        }
    }
    fun get(): android.content.Context = appContext
}
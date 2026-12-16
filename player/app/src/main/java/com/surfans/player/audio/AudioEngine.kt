package com.surfans.player.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.audiofx.Equalizer
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.surfans.player.data.EqGraph
import com.surfans.player.data.Song
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min

/**
 * Motor de audio bit-perfect.
 *
 *  - WAV PCM: se parsea el RIFF directamente y se transmiten los frames tal cual
 *    del fichero al AudioTrack (RandomAccessFile, sin decodificador ni extractor).
 *    Bit-perfect real y seek exacto por frame, con ficheros de cualquier tamaño.
 *  - Comprimidos (flac / mp3 / alac / …): MediaCodec decodifica y se usa el
 *    encoding de salida del decoder (p.ej. 24-bit en FLAC 24/96) para el AudioTrack.
 *
 * El AudioTrack se recrea por pista con su sample-rate y profundidad nativos; el
 * HAL del SURFANS abre un hilo DIRECT cuando la tasa es nativa (<=96 kHz): el
 * camino Hi-Fi hacia los dos ES9018K2M.
 *
 * Nota de hardware: el HAL del SURFANS sólo admite UNA salida de audio activa a la
 * vez (un segundo AudioTrack concurrente muere con ERROR_DEAD_OBJECT). Por eso no
 * hay crossfade por doble track; la transición entre canciones es un corte limpio.
 */
class AudioEngine(private val context: Context) {

    interface Listener {
        fun onPrepared(song: Song, sampleRate: Int, bitDepth: Int, channels: Int)
        fun onPosition(positionMs: Long)
        fun onEnded()
        fun onError(msg: String)
    }

    var listener: Listener? = null

    private var track: AudioTrack? = null
    private var thread: Thread? = null
    @Volatile var sampleRate = 0
        private set
    @Volatile var bitDepth = 0
        private set
    @Volatile private var codecName = ""
    @Volatile private var volumeLevel = 1f
    private var eq: Equalizer? = null
    private var eqTrack: AudioTrack? = null
    @Volatile private var running = false
    @Volatile private var paused = false

    /**
     * Generación de reproducción: se incrementa en cada [play] y en [stopInternal].
     * El hilo de decodificación de una canción anterior puede seguir vivo unos
     * instantes después de [play] (su `join(600)` de [stopInternal] expira si el
     * hilo viejo está bloqueado en un write() del AudioTrack —bloqueo de hasta
     * segundos por chunk, o pista atascada en el HAL). Sin este guard, ese hilo
     * zombie despertaba con `running` ya a true y disparaba un onEnded/onError
     * espurio: PlaybackController lo interpretaba como «fin de la canción actual»
     * y saltaba a la siguiente (aleatoria con shuffle activo), sustituyendo la
     * pista que el usuario acababa de elegir. Con la generación, un hilo viejo
     * (gen distinto) no toca el estado ni dispara callbacks: solo libera sus
     * recursos y termina en silencio.
     */
    @Volatile private var generation = 0
    @Volatile private var startOffsetUs = 0L
    @Volatile private var lastPositionMs = 0L
    @Volatile private var pendingSeekUs = -1L
    @Volatile private var logCount = 0

    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            listener?.onPosition(positionMs())
            handler.postDelayed(this, 250)
        }
    }

    /** Etiqueta del formato real de la pista actual, p.ej. «FLAC · 24-bit / 96 kHz». */
    fun formatLabel(): String {
        if (sampleRate <= 0 || bitDepth <= 0) return ""
        val kHz = sampleRate / 1000.0
        val rateStr = if (kHz % 1.0 == 0.0) "${kHz.toInt()}" else String.format("%.1f", kHz)
        val codec = codecName.ifBlank { "AUDIO" }
        return "$codec · $bitDepth-bit / $rateStr kHz"
    }

    /** Volumen lineal del track actual (0..1). */
    fun setVolume(v: Float) {
        volumeLevel = v.coerceIn(0f, 1f)
        runCatching { track?.setVolume(volumeLevel) }
    }

    // ------------------------------------------------------------------ ecualizador (EQ)

    /**
     * Aplica el ecualizador gráfico por software cuando el bit-perfect está
     * desactivado. Se engancha como efecto de sesión al AudioTrack; si el HAL no
     * lo soporta, se ignora silenciosamente (el bit-perfect sigue siendo el
     * camino por defecto).
     *
     * [gainsDb] es la curva de 5 bandas de la UI (ver [EqGraph]). El HAL puede
     * exponer otro número de bandas, así que cada banda física se ajusta con la
     * ganancia de la curva evaluada en SU frecuencia central (interpolación
     * log-frecuencia): si el HAL trae las 5 bandas estándar, la correspondencia
     * es 1:1; si trae más o menos, la curva se muestrea igualmente.
     */
    fun applyEqConfig(bitPerfect: Boolean, gainsDb: FloatArray) {
        runCatching {
            val t = track ?: return
            if (bitPerfect || EqGraph.isFlat(gainsDb)) {
                eq?.release()
                eq = null
                eqTrack = null
                return
            }
            val e = eq ?: Equalizer(t.audioSessionId, 0).also { eq = it; eqTrack = t }
            e.enabled = true
            val range = e.bandLevelRange
            val bands = e.numberOfBands.toInt()
            if (bands <= 0) return
            for (i in 0 until bands) {
                // getCenterFreq(short) existe desde API 1 (deprecado desde 24 pero
                // funcional) y evita la clase Equalizer.Band, no disponible en
                // todos los HAL; si falla, se asume 1 kHz (neutro).
                @Suppress("DEPRECATION")
                val hz = runCatching { e.getCenterFreq(i.toShort()).toDouble() }.getOrNull() ?: 1000.0
                val g = gainAtFreq(gainsDb, hz)
                e.setBandLevel(i.toShort(), (g * 100).toInt().coerceIn(range[0].toInt(), range[1].toInt()).toShort())
            }
        }
    }

    /**
     * Evalúa la curva de 5 bandas en [freqHz] interpolando logarítmicamente
     * entre las frecuencias centrales adyacentes; fuera del rango, plano
     * (extremo izquierdo/derecho). Si el HAL expone otro número de bandas o
     * frecuencias distintas, la curva de la UI se muestrea igualmente.
     */
    internal fun gainAtFreq(gains: FloatArray, freqHz: Double): Float {
        if (gains.isEmpty()) return 0f
        val f = EqGraph.FREQS_HZ
        if (freqHz <= f.first()) return gains.first()
        if (freqHz >= f.last()) return gains.last()
        for (i in 0 until f.size - 1) {
            if (freqHz <= f[i + 1]) {
                val lo = log(f[i].toDouble()); val hi = log(f[i + 1].toDouble())
                val t = (log(freqHz) - lo) / (hi - lo)
                return gains[i] + (gains[i + 1] - gains[i]) * t.toFloat()
            }
        }
        return gains.last()
    }

    private fun log(x: Double) = kotlin.math.ln(x)

    fun play(song: Song, positionMs: Long = 0) {
        stopInternal()
        // Nueva generación: cualquier hilo de una reproducción anterior queda
        // invalidado (ver [generation]).
        val gen = ++generation
        running = true
        paused = false
        startOffsetUs = 0L
        lastPositionMs = 0L
        pendingSeekUs = if (positionMs > 0) positionMs * 1000 else -1L
        logCount = 0
        thread = Thread({ decodeLoop(song, gen) }, "audio-engine").apply { start() }
        handler.postDelayed(ticker, 250)
    }

    fun pause() {
        if (paused) return
        // Congela la posición que ve la UI: en pausa el AudioTrack no está
        // PLAYSTATE_PLAYING y el ticker dejaría de reportar el progreso real.
        lastPositionMs = positionMs()
        paused = true
        runCatching { track?.pause() }
    }

    fun resume() {
        if (!paused) return
        paused = false
        runCatching { track?.play() }
    }

    fun stop() {
        stopInternal()
    }

    fun seekTo(positionMs: Long) {
        pendingSeekUs = positionMs * 1000
    }

    /** Posición de reproducción audible actual (ms), según el head del AudioTrack. */
    fun positionMs(): Long {
        val t = track ?: return startOffsetUs / 1000
        return if (t.playState == AudioTrack.PLAYSTATE_PLAYING) {
            val pos = (startOffsetUs + t.playbackHeadPosition * 1_000_000L / sampleRate) / 1000
            lastPositionMs = pos
            pos
        } else {
            // En pausa/stopped: mantener la última posición conocida en vez de
            // resetear a 0 (tiempo y barra de progreso se congelan donde paró).
            lastPositionMs
        }
    }

    private fun stopInternal() {
        // Invalida primero la generación vigente: un hilo de decodificación que
        // sobreviva al join(600) de abajo ve su gen obsoleta y muere en silencio.
        generation++
        running = false
        handler.removeCallbacksAndMessages(null)
        // OJO: si stopInternal() se llama desde el propio hilo de decodificación
        // (fin de canción -> onEnded -> play()), NO se hace join a sí mismo: se
        // bloquearía 600 ms (hueco audible) y el hilo viejo, al terminar, borraría
        // el ticker que la canción nueva acaba de encolar (progreso congelado).
        thread?.let { th -> if (th !== Thread.currentThread()) runCatching { th.join(600) } }
        thread = null
        val t = track
        track = null
        runCatching { t?.stop() }
        runCatching { t?.release() }
        if (eqTrack === t) {
            runCatching { eq?.release() }
            eq = null
            eqTrack = null
        }
    }

    // ------------------------------------------------------------------ playback

    private fun decodeLoop(song: Song, gen: Int) {
        var t: AudioTrack? = null
        var codec: MediaCodec? = null
        var ex: MediaExtractor? = null
        var wav: WavStream? = null
        var naturalEnd = false
        try {
            val file = File(song.path)
            val frames: Long = if (isWavFile(file)) {
                val w = WavStream(file)
                wav = w
                sampleRate = w.sampleRate
                bitDepth = w.bitsPerSample
                val mask = channelMaskFor(w.channels)
                val minBuf = AudioTrack.getMinBufferSize(w.sampleRate, mask, w.pcmEncoding)
                val bufSize = if (minBuf > 0) minBuf * 2 else w.sampleRate * w.frameSize
                val tr = buildTrack(w.sampleRate, mask, w.pcmEncoding, bufSize)
                t = tr
                track = tr
                codecName = "WAV"
                applyEqConfig(AppContext.prefs?.bitPerfect ?: true, AppContext.prefs?.eqGains ?: EqGraph.flat())
                tr.setVolume(volumeLevel)
                tr.play()
                Log.i(
                    TAG, "wav play ${song.title} rate=${w.sampleRate} bits=${w.bitsPerSample} " +
                        "ch=${w.channels} enc=${w.pcmEncoding} state=${tr.state} " +
                        "playState=${tr.playState} buf=$bufSize dur=${w.durationMs}ms data=${w.dataLength}"
                )
                if (generation == gen) listener?.onPrepared(song, w.sampleRate, w.bitsPerSample, w.channels)
                pumpWav(w, tr, gen)
            } else {
                val extractor = MediaExtractor()
                extractor.setDataSource(song.path)
                ex = extractor
                val idx = pickAudioTrackIdx(extractor)
                extractor.selectTrack(idx)
                val fmt = extractor.getTrackFormat(idx)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: throw IllegalStateException("sin mime")
                val rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                val ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                val uncompressed = !isCompressedMime(mime)

                val codecOut: MediaFormat?
                val enc: Int
                if (uncompressed) {
                    enc = fmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                    codecOut = null
                } else {
                    val c = MediaCodec.createDecoderByType(mime)
                    c.configure(fmt, null, null, 0)
                    c.start()
                    codec = c
                    codecOut = c.getOutputFormat()
                    enc = codecOut?.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        ?: AudioFormat.ENCODING_PCM_16BIT
                }
                val outCh = codecOut?.getInteger(MediaFormat.KEY_CHANNEL_COUNT) ?: ch
                sampleRate = rate
                bitDepth = bitDepthOf(enc)
                val frameSize = outCh * bytesPerSampleOf(enc)
                val mask = channelMaskFor(outCh)
                val minBuf = AudioTrack.getMinBufferSize(rate, mask, enc)
                val bufSize = if (minBuf > 0) minBuf * 2 else rate * frameSize
                val tr = buildTrack(rate, mask, enc, bufSize)
                t = tr
                track = tr
                codecName = codecLabelFor(song.path, mime)
                applyEqConfig(AppContext.prefs?.bitPerfect ?: true, AppContext.prefs?.eqGains ?: EqGraph.flat())
                tr.setVolume(volumeLevel)
                tr.play()
                Log.i(
                    TAG, "codec play ${song.title} mime=$mime rate=$rate enc=$enc ch=$outCh " +
                        "state=${tr.state} playState=${tr.playState} buf=$bufSize"
                )
                if (generation == gen) listener?.onPrepared(song, rate, bitDepth, outCh)
                if (uncompressed) pumpPcm(extractor, tr, frameSize, gen) else pumpCodec(extractor, codec!!, tr, frameSize, gen)
            }
            // Solo la generación vigente decide el final: un hilo zombie (gen
            // obsoleta) nunca dispara onEnded/onError espurios (ver [generation]).
            if (running && generation == gen) {
                if (frames > 0) {
                    naturalEnd = true
                    listener?.onEnded()
                } else {
                    listener?.onError("0 frames escritos")
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "error reproduciendo ${song.path}", e)
            // Un hilo viejo que revienta sobre recursos ya liberados (track/codec
            // released por el play() siguiente) no debe reportar error: el error
            // espurio saltaría a la siguiente pista (aleatoria con shuffle).
            if (generation == gen) listener?.onError(e.message ?: "error")
        } finally {
            // El ticker sólo lo borra el hilo que lo encoló. Si play() se llamó desde
            // este mismo hilo (fin de canción -> siguiente), el ticker ya pertenece a
            // la canción nueva y NO hay que tocarlo (si no, el progreso se congela).
            if (thread === Thread.currentThread() && generation == gen) handler.removeCallbacks(ticker)
            if (naturalEnd) {
                // Fin natural del flujo: NO se libera el AudioTrack. El buffer aún
                // contiene audio sin sonar y se liberará en el siguiente play()/stop().
                Log.i(TAG, "fin natural: track se mantiene vivo para drain")
            } else {
                // Libera SOLO los objetos de esta ejecución (nunca los de un play() posterior).
                runCatching { t?.stop() }
                runCatching { t?.release() }
                runCatching { codec?.stop() }
                runCatching { codec?.release() }
                runCatching { ex?.release() }
                runCatching { wav?.close() }
                if (eqTrack === t) {
                    runCatching { eq?.release() }
                    eq = null
                    eqTrack = null
                }
                if (track === t) track = null
            }
        }
    }

    /** WAV PCM: streaming directo del fichero, frame a frame, bit-perfect. */
    private fun pumpWav(wav: WavStream, t: AudioTrack, gen: Int): Long {
        val frameSize = wav.frameSize
        val bigChunk = (512 * 1024 / frameSize) * frameSize
        val arr = ByteArray(bigChunk)
        var frames = 0L
        while (running && generation == gen) {
            handleSeekWav(wav, t, gen)
            while (paused && running && generation == gen) Thread.sleep(40)
            if (!running) break
            val remainingBytes = wav.dataLength - (wav.raf.filePointer - wav.dataOffset)
            val remainingFrames = remainingBytes / frameSize
            if (remainingFrames <= 0) break
            val n = min(bigChunk, ((remainingBytes / frameSize) * frameSize).toInt())
            val read = wav.raf.read(arr, 0, n)
            if (read <= 0) break
            val aligned = (read / frameSize) * frameSize
            val w = writeTrack(t, arr, 0, aligned, gen)
            if (w < aligned) {
                Log.w(TAG, "wav write incompleto $w/$aligned state=${t.state} playState=${t.playState}")
                break
            }
            frames += aligned / frameSize
            if (logCount < 3) {
                logCount++
                Log.i(TAG, "wav chunk read=$read wrote=$frames state=${t.state} playState=${t.playState}")
            }
        }
        Log.i(TAG, "wav fin frames=$frames (~${frames * 1000 / wav.sampleRate}ms)")
        return frames
    }

    /** PCM sin comprimir vía MediaExtractor (no-WAV): lecturas parciales del sample actual. */
    private fun pumpPcm(ex: MediaExtractor, t: AudioTrack, frameSize: Int, gen: Int): Long {
        val buf = ByteBuffer.allocate(EXTRA_BUFFER)
        var frames = 0L
        while (running && generation == gen) {
            handleSeek(ex, t, gen)
            while (paused && running && generation == gen) Thread.sleep(40)
            if (!running) break
            val read = ex.readSampleData(buf, 0)
            if (read < 0) break
            buf.position(0)
            val aligned = (min(read, buf.capacity()) / frameSize) * frameSize
            if (aligned > 0) {
                val arr = ByteArray(aligned)
                buf.get(arr, 0, aligned)
                val w = writeTrack(t, arr, 0, aligned, gen)
                if (w < aligned) break
                frames += aligned / frameSize
            }
            ex.advance()
        }
        Log.i(TAG, "pcm fin frames=$frames")
        return frames
    }

    private fun pumpCodec(ex: MediaExtractor, c: MediaCodec, t: AudioTrack, frameSize: Int, gen: Int): Long {
        val bi = MediaCodec.BufferInfo()
        var inputDone = false
        var outDone = false
        val buf = ByteBuffer.allocate(EXTRA_BUFFER)
        var frames = 0L
        while (running && generation == gen && !outDone) {
            handleSeek(ex, t, gen)
            while (paused && running && generation == gen) Thread.sleep(40)
            if (!running) break
            if (!inputDone) {
                val ii = c.dequeueInputBuffer(TIMEOUT_US)
                if (ii >= 0) {
                    val ib = c.getInputBuffer(ii)!!
                    ib.clear()
                    val read = ex.readSampleData(ib, 0)
                    if (read < 0) {
                        c.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        c.queueInputBuffer(ii, 0, read, ex.sampleTime, 0)
                        ex.advance()
                    }
                }
            }
            val oi = c.dequeueOutputBuffer(bi, TIMEOUT_US)
            if (oi >= 0) {
                val ob = c.getOutputBuffer(oi)
                if (ob != null && bi.size > 0) {
                    ob.position(bi.offset)
                    ob.limit(bi.offset + bi.size)
                    val aligned = (bi.size / frameSize) * frameSize
                    if (aligned > 0) {
                        val arr = ByteArray(aligned)
                        ob.get(arr, 0, aligned)
                        val w = writeTrack(t, arr, 0, aligned, gen)
                        if (w < aligned) break
                        frames += aligned / frameSize
                    }
                }
                c.releaseOutputBuffer(oi, false)
                if (bi.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outDone = true
            }
        }
        Log.i(TAG, "codec fin frames=$frames")
        return frames
    }

    // ------------------------------------------------------------------ aux

    private fun handleSeekWav(wav: WavStream, t: AudioTrack, gen: Int) {
        val target = pendingSeekUs
        if (target < 0 || generation != gen) return
        pendingSeekUs = -1L
        runCatching {
            val frame = target * wav.sampleRate / 1_000_000
            wav.seekToFrame(frame)
            startOffsetUs = frame * 1_000_000L / wav.sampleRate
            lastPositionMs = startOffsetUs / 1000
            t.stop()
            t.play()
        }
    }

    private fun handleSeek(ex: MediaExtractor, t: AudioTrack, gen: Int) {
        val target = pendingSeekUs
        if (target < 0 || generation != gen) return
        pendingSeekUs = -1L
        runCatching {
            ex.seekTo(target, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            startOffsetUs = target
            lastPositionMs = startOffsetUs / 1000
            t.stop()
            t.play()
        }
    }

    /**
     * Escribe [n] bytes de [arr] (desde [off]) en el track. OJO: offset y size han de ser
     * múltiplos del frame size y off+size <= arr.size, si no write() devuelve ERROR_BAD_VALUE (-2).
     */
    private fun writeTrack(t: AudioTrack, arr: ByteArray, off: Int, n: Int, gen: Int): Int {
        var written = 0
        // Además de `running`, la generación: si llega un play()/stop() nuevo,
        // este hilo sale aunque `running` vuelva a true con la pista nueva.
        while (written < n && running && generation == gen) {
            // En pausa el HAL puede rechazar el write bloqueante. En vez de abortar la pista
            // (lo que se interpretaría como "fin de canción" y saltaría a la siguiente),
            // esperamos a la reanudación y reintentamos: pausar nunca corta la decodificación.
            if (paused) {
                runCatching { Thread.sleep(20) }
                continue
            }
            val w = t.write(arr, off + written, n - written, AudioTrack.WRITE_BLOCKING)
            if (w <= 0) {
                if (paused) {
                    runCatching { Thread.sleep(20) }
                    continue
                }
                Log.w(TAG, "write devolvió $w state=${t.state} playState=${t.playState} offset=$off+$written/$n")
                break
            }
            written += w
        }
        return written
    }

    private fun buildTrack(rate: Int, mask: Int, enc: Int, bufSize: Int): AudioTrack =
        AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder().setSampleRate(rate).setChannelMask(mask).setEncoding(enc).build()
            )
            .setBufferSizeInBytes(bufSize)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

    companion object {
        const val TAG = "SurfansAudio"
        private const val TIMEOUT_US = 10_000L
        private const val EXTRA_BUFFER = 1 shl 20
    }
}

// ---------------------------------------------------------------------- helpers de formato

internal fun isCompressedMime(mime: String): Boolean = mime !in COMPRESSED_MIMES

internal val COMPRESSED_MIMES = setOf(
    "audio/flac", "audio/x-flac", "audio/mp4", "audio/mpeg", "audio/ogg",
    "application/ogg", "audio/opus", "audio/aac", "audio/amrnb", "audio/amrwb",
    "audio/3gpp", "audio/3gpp2", "audio/webm"
)

internal fun bytesPerSampleOf(enc: Int) = when (enc) {
    AudioFormat.ENCODING_PCM_8BIT -> 1
    AudioFormat.ENCODING_PCM_16BIT -> 2
    AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
    AudioFormat.ENCODING_PCM_FLOAT, AudioFormat.ENCODING_PCM_32BIT -> 4
    else -> 2
}

internal fun bitDepthOf(enc: Int) = when (enc) {
    AudioFormat.ENCODING_PCM_8BIT -> 8
    AudioFormat.ENCODING_PCM_16BIT -> 16
    AudioFormat.ENCODING_PCM_24BIT_PACKED -> 24
    AudioFormat.ENCODING_PCM_FLOAT -> 32
    AudioFormat.ENCODING_PCM_32BIT -> 32
    else -> 16
}

internal fun pickAudioTrackIdx(ex: MediaExtractor): Int {
    for (i in 0 until ex.trackCount) {
        val mime = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
        if (mime.startsWith("audio/")) return i
    }
    return 0
}

internal fun codecLabelFor(path: String, mime: String?): String {
    val ext = path.substringAfterLast('.', "").lowercase()
    return when (ext) {
        "flac" -> "FLAC"
        "mp3" -> "MP3"
        "wav" -> "WAV"
        "m4a", "mp4" -> "M4A"
        "mkv" -> "MKV"
        "alac" -> "ALAC"
        "opus" -> "OPUS"
        "ogg" -> "OGG"
        "dsf" -> "DSD"
        "dff" -> "DST"
        "aac" -> "AAC"
        else -> mime?.substringAfterLast('/', "")?.uppercase()?.ifBlank { "AUDIO" } ?: "AUDIO"
    }
}

/** ¿Fichero WAV? (magic RIFF....WAVE, sin depender de la extensión). */
internal fun isWavFile(f: File): Boolean = runCatching {
    RandomAccessFile(f, "r").use { raf ->
        val h = ByteArray(12)
        raf.readFully(h)
        String(h, 0, 4, Charsets.US_ASCII) == "RIFF" && String(h, 8, 4, Charsets.US_ASCII) == "WAVE"
    }
}.getOrDefault(false)

internal fun channelMaskFor(ch: Int) = when (ch) {
    1 -> AudioFormat.CHANNEL_OUT_MONO
    2 -> AudioFormat.CHANNEL_OUT_STEREO
    4 -> AudioFormat.CHANNEL_OUT_QUAD
    6 -> AudioFormat.CHANNEL_OUT_5POINT1
    else -> AudioFormat.CHANNEL_OUT_STEREO
}

/**
 * Parser RIFF/WAVE mínimo: formato, rate, canales, bits y ubicación del chunk "data".
 * Lee el fichero directamente (RandomAccessFile) => bit-perfect y seek por frame.
 */
internal class WavStream(private val file: File) : java.io.Closeable {
    val raf = RandomAccessFile(file, "r")
    val sampleRate: Int
    val channels: Int
    val bitsPerSample: Int
    val pcmEncoding: Int
    val frameSize: Int
    val dataOffset: Long
    val dataLength: Long
    val durationMs: Long

    init {
        val h = ByteArray(12)
        raf.seek(0)
        raf.readFully(h)
        if (str(h, 0) != "RIFF" || str(h, 8) != "WAVE") throw IllegalStateException("no es RIFF/WAVE")
        var fmtOk = false
        var sr = 0; var ch = 0; var bits = 0; var enc = 0
        var dataOff = 0L; var dataLen = 0L
        var done = false
        while (!done) {
            val id = ByteArray(4); val szB = ByteArray(4)
            if (raf.read(id) != 4 || raf.read(szB) != 4) break
            val sz = le32B(szB, 0).toLong() and 0xFFFFFFFFL
            when (str(id, 0)) {
                "fmt " -> {
                    val f = ByteArray(40)
                    val n = raf.read(f, 0, min(sz, 40L).toInt())
                    if (n < 16) throw IllegalStateException("chunk fmt incompleto")
                    val fmt = le16B(f, 0)
                    ch = le16B(f, 2); sr = le32B(f, 4); bits = le16B(f, 14)
                    var tag = fmt
                    if (fmt == 0xFFFE && n >= 30) {
                        tag = when (le32B(f, 26)) {
                            1 -> 1   // KSDATAFORMAT_SUBTYPE_PCM
                            3 -> 3   // KSDATAFORMAT_SUBTYPE_IEEE_FLOAT
                            else -> fmt
                        }
                    }
                    when {
                        tag == 1 && bits == 16 -> { enc = AudioFormat.ENCODING_PCM_16BIT; fmtOk = true }
                        tag == 1 && bits == 24 -> { enc = AudioFormat.ENCODING_PCM_24BIT_PACKED; fmtOk = true }
                        tag == 1 && bits == 8 -> { enc = AudioFormat.ENCODING_PCM_8BIT; fmtOk = true }
                        tag == 3 && bits == 32 -> { enc = AudioFormat.ENCODING_PCM_FLOAT; fmtOk = true }
                        else -> throw IllegalStateException("WAV no soportado: fmt=$tag bits=$bits")
                    }
                    val consumed = min(sz, 40L).toInt()
                    val rest = sz + (sz and 1L) - consumed
                    if (rest > 0) raf.skipBytes(rest.toInt())
                }
                "data" -> {
                    dataOff = raf.filePointer
                    dataLen = min(sz, file.length() - dataOff)
                    done = true
                }
                else -> {
                    val skip = sz + (sz and 1L)
                    if (skip > 0) raf.skipBytes(min(skip, Int.MAX_VALUE.toLong()).toInt())
                }
            }
        }
        if (!fmtOk || dataLen <= 0 || ch !in 1..8 || sr <= 0) {
            throw IllegalStateException("WAV inválido: fmtOk=$fmtOk dataLen=$dataLen ch=$ch sr=$sr")
        }
        sampleRate = sr; channels = ch; bitsPerSample = bits; pcmEncoding = enc
        frameSize = ch * bits / 8
        dataOffset = dataOff; dataLength = dataLen
        durationMs = dataLen * 1000 / (sr.toLong() * frameSize)
    }

    fun seekToFrame(frame: Long) {
        val maxFrame = dataLength / frameSize
        raf.seek(dataOffset + frame.coerceIn(0, maxFrame) * frameSize)
    }

    override fun close() {
        runCatching { raf.close() }
    }

    companion object {
        private fun str(b: ByteArray, o: Int) = String(b, o, 4, Charsets.US_ASCII)
        private fun le16B(b: ByteArray, o: Int) =
            (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
        private fun le32B(b: ByteArray, o: Int) =
            (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) or
                ((b[o + 2].toInt() and 0xFF) shl 16) or ((b[o + 3].toInt() and 0xFF) shl 24)
    }
}
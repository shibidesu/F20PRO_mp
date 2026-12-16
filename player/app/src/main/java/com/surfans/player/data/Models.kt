package com.surfans.player.data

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

data class Artist(val name: String, val songCount: Int)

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

/**
 * Ecualizador gráfico de 5 bandas (ajuste "Bit-perfect" desactivado en Ajustes).
 *
 * ¿Por qué 5 bandas? El [android.media.audiofx.Equalizer] del HAL de Android
 * expone de serie 5 bandas con estas frecuencias centrales (60 Hz, 230 Hz,
 * 910 Hz, 3.6 kHz, 14 kHz — el reparto clásico de graves/medios/agudos). Los
 * ecualizadores de escritorio usan 10 bandas (31 Hz…16 kHz), pero en la
 * pantalla cuadrada de 320 px cada pista quedaría de ~25 px (imposible de
 * tocar) y habría que interpolar fuera de las bandas reales del hardware.
 * Con 5 bandas hay correspondencia 1:1 con el Equalizer, targets táctiles
 * anchos y las zonas que el usuario quiere mover (graves, medios, agudos).
 *
 * Las ganancias se guardan en dB (rango ±[RANGE_DB]) y se mapean a las bandas
 * físicas del dispositivo por frecuencia (ver AudioEngine.applyEqConfig).
 */
object EqGraph {
    /** Frecuencias centrales de las 5 bandas (Hz), graves → agudos. */
    val FREQS_HZ = intArrayOf(60, 230, 910, 3600, 14000)

    /** Etiquetas cortas para el eje de frecuencias del gráfico. */
    val LABELS = listOf("60", "230", "910", "3.6k", "14k")

    /** Nombres descriptivos de cada zona del espectro. */
    val NAMES = listOf("Graves", "Medios-graves", "Medios", "Presencia", "Agudos")

    /** Rango de ganancia de la interfaz en dB (el hardware suele dar ±15). */
    const val RANGE_DB = 12f

    /** Paso de ajuste al arrastrar (dB). */
    const val STEP_DB = 0.5f

    fun flat(): FloatArray = FloatArray(FREQS_HZ.size)

    fun isFlat(gains: FloatArray): Boolean = gains.all { kotlin.math.abs(it) < 0.01f }
}

/**
 * Preajustes rápidos del ecualizador gráfico. Son simples combinaciones de
 * ganancias de [EqGraph]; si el usuario mueve una banda a mano, el ajuste
 * pasa a ser «Personalizado» (ningún preajuste coincide).
 */
enum class EqPreset(val label: String, val gainsDb: FloatArray) {
    PLANO("Plano", floatArrayOf(0f, 0f, 0f, 0f, 0f)),
    ROCK("Rock", floatArrayOf(6f, 3f, 0f, 3f, 6f)),
    POP("Pop", floatArrayOf(2f, 3f, 4f, 3f, 1f)),
    BAJOS("Bajos", floatArrayOf(8f, 5f, 0f, 1f, 2f)),
    ;

    /** Etiqueta del ajuste actual: preajuste coincidente, «Personalizado» o «Plano». */
    companion object {
        fun labelFor(gains: FloatArray): String =
            if (EqGraph.isFlat(gains)) PLANO.label
            else entries.firstOrNull { p -> matches(p, gains) }?.label ?: "Personalizado"

        fun match(gains: FloatArray): EqPreset? =
            entries.firstOrNull { matches(it, gains) }

        private fun matches(p: EqPreset, gains: FloatArray): Boolean =
            p.gainsDb.size == gains.size && p.gainsDb.indices.all {
                kotlin.math.abs(p.gainsDb[it] - gains[it]) < 0.01f
            }
    }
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
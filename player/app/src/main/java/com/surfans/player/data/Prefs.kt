package com.surfans.player.data

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

enum class ThemeMode { DARK, LIGHT, AUTO }

/**
 * Cómo muestra la biblioteca a los artistas cuando las pistas traen
 * colaboraciones en el campo artista («Bad Bunny feat. Rosalía», «A; B»,…).
 * Se elige en Ajustes → Biblioteca → «Artistas».
 */
enum class ArtistGrouping(val label: String) {
    /** Cada colaboración es un artista propio: «A feat. B» y «A feat. C» son
     *  dos entradas distintas de la lista (comportamiento histórico). */
    SEPARATE("Separados"),

    /** Solo el artista principal, una sola vez: todas sus colaboraciones se
     *  agrupan dentro de él (ver [Library.mainArtistOf]) y las grafías que solo
     *  difieren en mayúsculas («DAOKO» y «Daoko») se funden en una entrada. */
    MAIN_ONLY("Solo principal"),
}

/**
 * Paleta de acento del diseño (design/music-player/settings.html): siete colores
 * fijos más «Dinámico», que sigue el color dominante de la portada en reproducción.
 */
enum class Accent(val hex: Long, val label: String) {
    NARANJA(0xFFF7764A, "Naranja"),
    AMBAR(0xFFE6C229, "Ámbar"),
    TURQUESA(0xFF54CBC0, "Turquesa"),
    AZUL(0xFF4A9DF7, "Azul"),
    VIOLETA(0xFF8B78FF, "Violeta"),
    MAGENTA(0xFFC74AE0, "Magenta"),
    ROSA(0xFFF74A76, "Rosa"),
    DINAMICO(0xFF8B78FF, "Dinámico"),
    ;

    companion object {
        /** Migra nombres antiguos de la paleta (VIOLET, AMBER, …). */
        fun fromStored(name: String?): Accent {
            val mapped = when (name) {
                "VIOLET" -> VIOLETA
                "AMBER" -> AMBAR
                "TEAL" -> TURQUESA
                "ROSE" -> ROSA
                "GREEN" -> TURQUESA
                else -> name
            }
            return entries.firstOrNull { it.name == mapped } ?: VIOLETA
        }
    }
}

/** Preferencias persistentes (tema, acento, carpetas, shuffle/repeat, EQ…). */
class Prefs private constructor(context: Context) {
    private val sp = context.getSharedPreferences("surfans", Context.MODE_PRIVATE)

    companion object {
        /**
         * Instancia única por proceso. Todas las pantallas (Activity, Ajustes,
         * biblioteca, motor de audio) comparten [Prefs]: si hubiera dos instancias
         * sobre el mismo fichero, cada una tendría su propio [revision] y el
         * [revision] que lee la UI nunca cambiaría al escribir desde otra
         * instancia (los setters sólo incrementan el suyo).
         */
        @Volatile
        private var instance: Prefs? = null
        fun get(context: Context): Prefs =
            instance ?: synchronized(this) {
                instance ?: Prefs(context.applicationContext).also { instance = it }
            }
    }

    /**
     * Estado snapshot que se incrementa con CADA cambio de preferencia: cualquier
     * composable que lea [revision] se recompon en el acto, de modo que los
     * cambios hechos en Ajustes (p. ej. la batería del reproductor) se reflejan
     * al instante, sin esperar al siguiente tick de reproducción ni a un cambio
     * de pantalla. Se incrementa en el propio setter (hilo de UI) porque el
     * listener de SharedPreferences no resultó fiable en este dispositivo:
     * con `apply()` no llegaba a dispararse y la UI quedaba con valores
     * obsoletos hasta rehacer la composición.
     */
    var revision by mutableIntStateOf(0)
        private set

    /** Escribe en SharedPreferences e incrementa [revision] (ver arriba). */
    private fun persist(edit: SharedPreferences.Editor.() -> Unit) {
        val e = sp.edit()
        e.run(edit)
        e.apply()
        revision++
    }

    var theme: ThemeMode
        get() = when (sp.getString("theme", "dark")) {
            "light" -> ThemeMode.LIGHT
            "auto" -> ThemeMode.AUTO
            else -> ThemeMode.DARK
        }
        set(v) = persist { putString("theme", v.name.lowercase()) }

    var accent: Accent
        get() = Accent.fromStored(sp.getString("accent", "VIOLETA"))
        set(v) = persist { putString("accent", v.name) }

    var shuffle: Boolean
        get() = sp.getBoolean("shuffle", false)
        set(v) = persist { putBoolean("shuffle", v) }

    var repeat: RepeatMode
        get() = runCatching { RepeatMode.valueOf(sp.getString("repeat", "OFF")!!) }.getOrDefault(RepeatMode.OFF)
        set(v) = persist { putString("repeat", v.name) }

    /** Bit-perfect: sin procesado de audio (camino directo al DAC Hi-Fi). */
    var bitPerfect: Boolean
        get() = sp.getBoolean("bit_perfect", true)
        set(v) = persist { putBoolean("bit_perfect", v) }

    /**
     * Ganancias del ecualizador gráfico en dB, una por banda de [EqGraph]
     * (sólo activas con bit-perfect desactivado). Se guardan como CSV.
     *
     * Migración: las versiones anteriores guardaban un preajuste fijo
     * ("eq_preset": PLANO/ROCK/POP/BAJOS); si no existe "eq_gains" se
     * convierte el preajuste guardado en sus ganancias de bandas.
     */
    var eqGains: FloatArray
        get() {
            val csv = sp.getString("eq_gains", null)
            if (csv != null) {
                val arr = csv.split(",").mapNotNull { it.trim().toFloatOrNull() }.toFloatArray()
                if (arr.size == EqGraph.FREQS_HZ.size) return arr
            }
            val legacy = sp.getString("eq_preset", null)
            return runCatching { EqPreset.valueOf(legacy!!) }.getOrDefault(EqPreset.PLANO).gainsDb.copyOf()
        }
        set(v) = persist {
            putString("eq_gains", v.joinToString(",") { "%.2f".format(it) })
            remove("eq_preset")
        }

    /** Símbolo de batería: siempre visible o sólo al mantener pulsado. */
    var batteryAlways: Boolean
        get() = sp.getBoolean("battery_always", true)
        set(v) = persist { putBoolean("battery_always", v) }

    /**
     * Escalado por pantalla (menú de debug), en multiplicador; 1.0 = 100%.
     * Por defecto todas las pantallas van al 150 % (el diseño de 320 px se
     * acerca a la proporción del mockup de 512 dp) y los submenús emergentes
     * al 160 % ([menuScale]).
     */
    var playerScale: Float
        get() = sp.getFloat("scale_player", 1.5f)
        set(v) = persist { putFloat("scale_player", v) }

    var libraryScale: Float
        get() = sp.getFloat("scale_library", 1.5f)
        set(v) = persist { putFloat("scale_library", v) }

    var settingsScale: Float
        get() = sp.getFloat("scale_settings", 1.5f)
        set(v) = persist { putFloat("scale_settings", v) }

    /**
     * Escalado de los submenús emergentes (hojas de tema, acento, batería
     * y diálogos de depuración), en multiplicador; 1.0 = 100%.
     * Los diálogos de Compose no heredan la densidad de la pantalla que los
     * abre, así que se escalan de forma independiente (ScaledUi en Sheet).
     * Por defecto 160 %, un punto por encima de las pantallas (150 %).
     */
    var menuScale: Float
        get() = sp.getFloat("scale_menu", 1.6f)
        set(v) = persist { putFloat("scale_menu", v.coerceIn(0.5f, 2f)) }

    /** Mostrar formato/calidad de audio de la pista actual en el reproductor. */
    var showQuality: Boolean
        get() = sp.getBoolean("show_quality", true)
        set(v) = persist { putBoolean("show_quality", v) }

    /**
     * Agrupación de artistas en la biblioteca: «Solo principal» (por defecto,
     * las colaboraciones se agrupan bajo el artista principal) o «Separados»
     * (cada colaboración cuenta como un artista propio). Ver [ArtistGrouping].
     */
    var artistGrouping: ArtistGrouping
        get() = runCatching { ArtistGrouping.valueOf(sp.getString("artist_grouping", "MAIN_ONLY")!!) }
            .getOrDefault(ArtistGrouping.MAIN_ONLY)
        set(v) = persist { putString("artist_grouping", v.name) }

    // ---------------------------------------------------- rueda (menú de depuración)
    // Aceleración progresiva del giro de la rueda en las listas de la
    // biblioteca (canciones, artistas, géneros, playlists): al girar sin pausa,
    // cada clic recorre más filas, del estilo de la rueda del iPod.

    /** Activa la aceleración de la rueda. */
    var wheelAccel: Boolean
        get() = sp.getBoolean("wheel_accel", false)
        set(v) = persist { putBoolean("wheel_accel", v) }

    /** Cómo se mide el giro continuo: «time» (ms) o «steps» (pulsaciones seguidas). */
    var wheelAccelMode: String
        get() = sp.getString("wheel_accel_mode", "time") ?: "time"
        set(v) = persist { putString("wheel_accel_mode", v) }

    /** Modo «tiempo»: ms de giro continuo hasta que arranca la aceleración. */
    var wheelAccelMs: Int
        get() = sp.getInt("wheel_accel_ms", 500)
        set(v) = persist { putInt("wheel_accel_ms", v.coerceIn(200, 3000)) }

    /** Modo «pulsaciones»: clics seguidos hasta que arranca la aceleración. */
    var wheelAccelClicks: Int
        get() = sp.getInt("wheel_accel_clicks", 5)
        set(v) = persist { putInt("wheel_accel_clicks", v.coerceIn(2, 20)) }

    /** Aumento del multiplicador por cada nivel de aceleración, en %. */
    var wheelAccelStep: Int
        get() = sp.getInt("wheel_accel_step", 100)
        set(v) = persist { putInt("wheel_accel_step", v.coerceIn(25, 200)) }

    /** Multiplicador máximo de filas por clic de rueda. */
    var wheelAccelMax: Int
        get() = sp.getInt("wheel_accel_max", 4)
        set(v) = persist { putInt("wheel_accel_max", v.coerceIn(2, 8)) }

    // ------------------------------------------------- avance al mantener (debug)
    // Al mantener pulsado siguiente/anterior (botones físicos) la canción avanza
    // o rebobina; la velocidad se elige aquí (menú de depuración).

    /**
     * Multiplicador de velocidad del avance al mantener pulsado siguiente /
     * anterior: mientras se mantiene la tecla la canción avanza 5 segundos de
     * pista por segundo real × multiplicador (1× = 5 s/s, 2× = 10 s/s,
     * 3× = 15 s/s). Al soltar, la reproducción continúa desde el nuevo punto.
     */
    var holdSeekMult: Int
        get() = sp.getInt("hold_seek_mult", 1)
        set(v) = persist { putInt("hold_seek_mult", v.coerceIn(1, 3)) }

    /** Carpetas de música añadidas manualmente (URI persistibles). */
    fun folders(): List<String> = sp.getStringSet("folders", emptySet())?.toList() ?: emptyList()
    fun addFolder(uri: String) {
        val s = folders().toMutableSet(); s += uri
        persist { putStringSet("folders", s) }
    }

    fun removeFolder(uri: String) {
        val s = folders().toMutableSet(); s -= uri
        persist { putStringSet("folders", s) }
    }

    fun hasFolderPreference(): Boolean = sp.contains("folders")

    /**
     * Carpetas de música escaneadas eliminadas de la lista («basura» en Ajustes):
     * sus rutas absolutas o marcadores «internal» / «sd». Se excluyen del escaneo
     * y de la biblioteca hasta que el usuario las vuelva a añadir.
     */
    fun excludedFolders(): Set<String> = sp.getStringSet("excluded_folders", emptySet()) ?: emptySet()
    fun addExcludedFolder(path: String) {
        val s = excludedFolders().toMutableSet(); s += path
        persist { putStringSet("excluded_folders", s) }
    }

    fun removeExcludedFolder(path: String) {
        val s = excludedFolders().toMutableSet(); s -= path
        persist { putStringSet("excluded_folders", s) }
    }
}
package com.f20pro_mp.player.data

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

enum class ThemeMode { DARK, LIGHT, AUTO }

/**
 * Cómo muestra la biblioteca a los artistas cuando las pistas traen
 * colaboraciones en el campo artista («Bad Bunny feat. Rosalía», «A; B»,…).
 * Se elige en Ajustes → Biblioteca → «Artistas». La etiqueta traducida vive en
 * [Strings.groupingLabels] (catálogo [Strings]).
 */
enum class ArtistGrouping {
    /** Cada colaboración es un artista propio: «A feat. B» y «A feat. C» son
     *  dos entradas distintas de la lista (comportamiento histórico). */
    SEPARATE,

    /** Solo el artista principal, una sola vez: todas sus colaboraciones se
     *  agrupan dentro de él (ver [Library.mainArtistOf]) y las grafías que solo
     *  difieren en mayúsculas («DAOKO» y «Daoko») se funden en una entrada. */
    MAIN_ONLY,
}

/**
 * Paleta de acento del diseño (design/music-player/settings.html): siete colores
 * fijos más «Dinámico», que sigue el color dominante de la portada en reproducción.
 * La etiqueta traducida vive en [Strings.accentNames] (catálogo [Strings]).
 */
enum class Accent(val hex: Long) {
    NARANJA(0xFFF7764A),
    AMBAR(0xFFE6C229),
    TURQUESA(0xFF54CBC0),
    AZUL(0xFF4A9DF7),
    VIOLETA(0xFF8B78FF),
    MAGENTA(0xFFC74AE0),
    ROSA(0xFFF74A76),
    DINAMICO(0xFF8B78FF),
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

/** Preferencias persistentes (tema, acento, carpetas, shuffle/repeat…). */
class Prefs private constructor(context: Context) {
    private val sp = context.getSharedPreferences("f20pro_mp", Context.MODE_PRIVATE)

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

    /**
     * Idioma de la interfaz (Ajustes → Apariencia → Idioma). Se guarda como
     * [AppLang.name] y se sincroniza con [AppLang.current] para que el código
     * no-composable (notificación, biblioteca) lea el idioma activo. Cambiarlo
     * incrementa [revision], así la UI recompon con las cadenas nuevas.
     */
    var language: AppLang
        get() = runCatching { AppLang.valueOf(sp.getString("language", "ES")!!) }
            .getOrDefault(AppLang.ES)
        set(v) {
            AppLang.current = v
            persist { putString("language", v.name) }
        }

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

    /** Color por defecto cuando el acento es Dinámico y no hay canción o portada. */
    var dynamicFallbackAccent: Accent
        get() = when (val stored = Accent.fromStored(sp.getString("dynamic_fallback_accent", "VIOLETA"))) {
            Accent.DINAMICO -> Accent.VIOLETA
            else -> stored
        }
        set(v) = persist {
            putString("dynamic_fallback_accent", if (v == Accent.DINAMICO) Accent.VIOLETA.name else v.name)
        }

    var shuffle: Boolean
        get() = sp.getBoolean("shuffle", false)
        set(v) = persist { putBoolean("shuffle", v) }

    var repeat: RepeatMode
        get() = runCatching { RepeatMode.valueOf(sp.getString("repeat", "OFF")!!) }.getOrDefault(RepeatMode.OFF)
        set(v) = persist { putString("repeat", v.name) }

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
     * Brillo manual de la ventana elegido con el botón de brillo del
     * reproductor, en pasos de 20 (0..20 = 0..100 %). `null` = nunca
     * elegido: la ventana sigue al brillo automático del sistema hasta la
     * primera vez que se usa el botón, para no imponer un brillo fijo a
     * quien nunca abre esa rueda. Ver [MainActivity.enterBrightnessMode].
     */
    var brightnessStep: Int?
        get() = if (sp.contains("brightness_step")) sp.getInt("brightness_step", 12) else null
        set(v) {
            val step = v ?: return
            persist { putInt("brightness_step", step.coerceIn(0, 20)) }
        }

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
     * Migración de `playlists.json` (ids de MediaStore) a ficheros `.m3u`
     * ya realizada ([PlaylistStore.migrateLegacyIfNeeded]). Solo se marca
     * tras verificar que cada `.m3u` existe y borrar el JSON legado.
     */
    var playlistsM3uMigrated: Boolean
        get() = sp.getBoolean("playlists_m3u_migrated", false)
        set(v) = persist { putBoolean("playlists_m3u_migrated", v) }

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
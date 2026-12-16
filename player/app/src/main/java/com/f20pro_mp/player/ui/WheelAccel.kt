package com.f20pro_mp.player.ui

import com.f20pro_mp.player.data.Prefs

/**
 * Aceleración progresiva de la rueda (ajuste del menú de depuración).
 *
 * El dispositivo emite un clic por detente de la rueda; sin aceleración cada
 * clic recorre una fila de la lista. Con la aceleración activa, los clics
 * consecutivos en el mismo sentido acumulan un multiplicador que recorre
 * varias filas por clic, del estilo de la rueda del iPod: cuanto más se gira
 * sin pausa, más rápido avanza la lista, hasta un tope configurable. Al pausar
 * el giro o cambiar de sentido, la aceleración vuelve a 1×.
 */
enum class WheelAccelMode(val label: String) {
    /** Arranca la aceleración tras X ms de giro continuo. */
    TIME("Por tiempo"),

    /** Arranca la aceleración tras X pulsaciones seguidas. */
    STEPS("Por pulsaciones"),
}

/**
 * Ajustes de la aceleración (menú de depuración). Se leen de [Prefs] en cada
 * paso de rueda, así que los cambios del menú surten efecto al instante.
 */
data class WheelAccelConfig(
    val enabled: Boolean,
    val mode: WheelAccelMode,
    val thresholdMs: Int,
    val thresholdClicks: Int,
    val stepPct: Int,
    val maxMult: Int,
) {
    /** Frase explicativa para el menú de depuración. */
    val hint: String
        get() = when {
            !enabled -> "Desactivada: cada clic de la rueda recorre una fila."
            mode == WheelAccelMode.TIME ->
                "Tras ${thresholdMs} ms girando sin pausa, cada tramo suma +${stepPct}% de velocidad, hasta ${maxMult}×."
            else ->
                "Tras ${thresholdClicks} pulsaciones seguidas, cada clic suma +${stepPct}% de velocidad, hasta ${maxMult}×."
        }

    fun save(prefs: Prefs) {
        prefs.wheelAccel = enabled
        prefs.wheelAccelMode = mode.name
        prefs.wheelAccelMs = thresholdMs
        prefs.wheelAccelClicks = thresholdClicks
        prefs.wheelAccelStep = stepPct
        prefs.wheelAccelMax = maxMult
    }

    companion object {
        fun read(prefs: Prefs) = WheelAccelConfig(
            enabled = prefs.wheelAccel,
            mode = WheelAccelMode.entries.firstOrNull { it.name == prefs.wheelAccelMode }
                ?: WheelAccelMode.TIME,
            thresholdMs = prefs.wheelAccelMs,
            thresholdClicks = prefs.wheelAccelClicks,
            stepPct = prefs.wheelAccelStep,
            maxMult = prefs.wheelAccelMax,
        )
    }
}

/**
 * Estado de la sesión de giro: cuenta los clics consecutivos en el mismo
 * sentido y acumula las filas fraccionarias que corresponden al multiplicador
 * actual. Se reinicia al pausar el giro ([RESET_MS] sin clics) o al cambiar de
 * sentido. Vive por lista (se recrea al cambiar de pestaña), así cada lista
 * arranca la aceleración desde cero.
 *
 * Las filas fraccionarias se acumulan ([pending]): con 1,5× la lista recorre
 * 1, 2, 1, 2… filas por clic, de modo que la aceleración se nota progresiva y
 * no a saltos.
 */
class WheelAccelState {
    private var lastMs = 0L
    private var lastDir = 0
    private var clicks = 0
    private var sessionStart = 0L
    private var pending = 0f

    /** Filas que debe recorrer este paso de rueda (1 si no hay aceleración). */
    fun rows(now: Long, dir: Int, cfg: WheelAccelConfig): Int {
        if (!cfg.enabled) {
            clicks = 0; pending = 0f; lastMs = now; lastDir = dir
            return 1
        }
        // Sesión nueva: primer clic, pausa larga o cambio de sentido.
        if (lastMs == 0L || now - lastMs > RESET_MS || dir != lastDir) {
            clicks = 0
            pending = 0f
            sessionStart = now
        }
        lastMs = now
        lastDir = dir
        clicks++
        val level = when (cfg.mode) {
            // Por tiempo: un nivel extra por cada umbral de ms de giro continuo.
            WheelAccelMode.TIME -> ((now - sessionStart) / cfg.thresholdMs.coerceAtLeast(50)).toInt()
            // Por pulsaciones: tras el umbral, cada clic extra suma un nivel.
            WheelAccelMode.STEPS -> (clicks - cfg.thresholdClicks).coerceAtLeast(0)
        }
        val mult = (1f + level * cfg.stepPct / 100f).coerceIn(1f, cfg.maxMult.coerceAtLeast(1).toFloat())
        pending += mult
        val rows = pending.toInt()
        pending -= rows
        return rows.coerceAtLeast(1)
    }

    companion object {
        /** Sin clics este tiempo (o cambio de sentido), la sesión se reinicia. */
        const val RESET_MS = 900L
    }
}
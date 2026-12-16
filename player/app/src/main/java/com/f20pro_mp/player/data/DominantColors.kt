package com.f20pro_mp.player.data

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import android.util.Size
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Color dominante de la portada del álbum que suena ahora (acento «Dinámico»
 * del diseño). Cuantiza la miniatura en cubos de 4 bits por canal y elige el
 * cubo con mayor área ponderada por saturación (frente para pastels y grises
 * casi neutros), promediado dentro del cubo ganador. La luminancia se acota
 * para que el acento sea legible sobre el fondo oscuro. Cacheado por albumId.
 *
 * Además de dominante, el acento se usa para la barra de progreso a sangre del
 * reproductor: si el dominante coincide con el color de la franja inferior de
 * la portada (lo que queda detrás de la barra), la barra se confunde con el
 * fondo. En ese caso se elige el siguiente color dominante de la portada que
 * contraste con esa franja.
 */
object DominantColors {

    /**
     * Distancia perceptiva mínima (escala YIQ ponderada, 0..~765) entre el
     * acento y el color de la franja inferior de la portada. Por debajo, la
     * barra de progreso se funde con el fondo y no se aprecia.
     */
    private const val MIN_BAR_CONTRAST = 100.0

    /** Fracción de la altura visible de la portada que ocupa la franja inferior muestreada. */
    private const val BOTTOM_BAND = 0.10f

    private val cache = ConcurrentHashMap<Long, Int>()

    fun albumArtUri(albumId: Long): Uri =
        android.content.ContentUris.withAppendedId(
            MediaStore.Audio.Albums.EXTERNAL_CONTENT_URI, albumId
        )

    /** Devuelve el color dominante (ARGB) o null si no se puede extraer. */
    fun dominant(context: Context, albumId: Long): Int? {
        if (albumId <= 0) return null
        cache[albumId]?.let { return it }
        val color = extract(context, albumId) ?: return null
        cache[albumId] = color
        return color
    }

    fun invalidate(albumId: Long) = cache.remove(albumId)

    private fun extract(context: Context, albumId: Long): Int? {
        val bmp = runCatching {
            context.contentResolver.loadThumbnail(albumArtUri(albumId), Size(64, 64), null)
        }.getOrNull() ?: runCatching { embeddedArt(context, albumId) }.getOrNull() ?: return null
        return try {
            val w = bmp.width
            val h = bmp.height
            if (w <= 0 || h <= 0) null
            else {
                val pixels = IntArray(w * h)
                bmp.getPixels(pixels, 0, w, 0, 0, w, h)
                quantizePixels(pixels, w, h)
            }
        } finally {
            runCatching { bmp.recycle() }
        }
    }

    private fun embeddedArt(context: Context, albumId: Long): Bitmap? = runCatching {
        val art = runCatching {
            MediaStore.Images.Media.getBitmap(
                context.contentResolver, albumArtUri(albumId)
            )
        }.getOrNull()
        if (art != null && art.width > 0) art else null
    }.getOrNull()

    /**
     * Algoritmo puro (sin dependencias de Android, testeable en JVM):
     *  1. Cuantiza los píxeles cromáticos en cubos de 4 bits por canal y los
     *     puntúa por área × saturación → candidatos por orden de prominencia.
     *     Dominante PERCIBIDO: un pastel de gran área (p. ej. la portada de
     *     Dreamland) gana sobre un detalle vivo y pequeño (logo rojo).
     *  2. Promedia la franja inferior de la portada visible (lo que queda
     *     detrás de la barra de progreso), teniendo en cuenta el recorte de
     *     ContentScale.Crop.
     *  3. Devuelve el candidato más prominente que contraste con esa franja; si
     *     ninguno contrasta, el de mayor distancia. La luminancia de cada
     *     candidato se acota antes de medir (es el color que se verá).
     */
    internal fun quantizePixels(pixels: IntArray, w: Int, h: Int): Int? {
        if (w <= 0 || h <= 0) return null

        // La portada se muestra con ContentScale.Crop en pantalla cuadrada:
        // con una portada vertical, la parte inferior de la pantalla muestra el
        // centro de la imagen, no su borde inferior. La franja que se muestrea
        // detrás de la barra es la del borde inferior VISIBLE (el dominante se
        // calcula sobre la imagen completa, como siempre).
        val visTop: Int
        val visH: Int
        if (h > w) { visTop = (h - w) / 2; visH = w } else { visTop = 0; visH = h }
        val bandH = (visH * BOTTOM_BAND).toInt().coerceIn(1, visH)
        val bandTop = visTop + visH - bandH

        // [0]=píxeles, [1]=Σr, [2]=Σg, [3]=Σb: acumuladores por separado. El
        // truco de empaquetar en un long (r<<16|g<<8|b) solo es válido si cada
        // suma de canal cabe en 8 bits; con cubos grandes los canales se
        // desbordaban entre sí y la «media» salía negra.
        val counts = HashMap<Int, LongArray>(512)
        var bR = 0L; var bG = 0L; var bB = 0L; var bN = 0
        for (y in 0 until h) {
            val row = y * w
            val inBand = y in bandTop until bandTop + bandH
            for (x in 0 until w) {
                val p = pixels[row + x]
                val a = (p shr 24) and 0xFF
                if (a < 128) continue
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                // La franja inferior acumula todos los píxeles (cromáticos o
                // no): la barra se dibuja sobre lo que haya ahí.
                if (inBand) { bR += r; bG += g; bB += b; bN++ }
                // descarta neutros puros (bordes/fondos grises o negros): no
                // aportan un acento cromático
                val mx = maxOf(r, g, b); val mn = minOf(r, g, b)
                if (mx - mn < 12) continue
                val key = ((r shr 4) shl 8) or ((g shr 4) shl 4) or (b shr 4)
                val acc = counts.getOrPut(key) { LongArray(4) }
                // r/g/b son Int: el += sobre LongArray exige Long explícito
                acc[0]++
                acc[1] += r.toLong(); acc[2] += g.toLong(); acc[3] += b.toLong()
            }
        }
        if (counts.isEmpty()) return null

        data class Cand(val argb: Int, val score: Double)
        val cands = ArrayList<Cand>(counts.size)
        for (acc in counts.values) {
            val n = acc[0]
            val r = (acc[1] / n).toInt()
            val g = (acc[2] / n).toInt()
            val b = (acc[3] / n).toInt()
            val sat = (maxOf(r, g, b) - minOf(r, g, b)) / 255.0
            cands += Cand(clampValue(r, g, b), n * (sat + 0.05))
        }
        cands.sortByDescending { it.score }

        // Color de la franja inferior de la portada visible: el fondo real de
        // la barra de progreso.
        val bottom: Int? = if (bN > 0) {
            val r = (bR / bN).toInt() and 0xFF
            val g = (bG / bN).toInt() and 0xFF
            val b = (bB / bN).toInt() and 0xFF
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        } else null

        if (bottom == null) return cands.first().argb
        // Gana el más prominente salvo que se confunda con la franja inferior;
        // en ese caso, el siguiente que contraste (y si no, el más distante).
        for (c in cands) {
            if (colorDist(c.argb, bottom) >= MIN_BAR_CONTRAST) return c.argb
        }
        return cands.maxByOrNull { colorDist(it.argb, bottom) }!!.argb
    }

    /**
     * Acota la luminancia a [0.5, 0.92] conservando matiz y saturación
     * (multiplica los canales por vClamped/v; HSV a mano: ColorUtils no existe
     * en el android.jar de este SDK).
     */
    private fun clampValue(rIn: Int, gIn: Int, bIn: Int): Int {
        val v = maxOf(rIn, gIn, bIn) / 255f
        val vClamped = v.coerceIn(0.5f, 0.92f)
        if (vClamped == v) return (0xFF shl 24) or (rIn shl 16) or (gIn shl 8) or bIn
        val s = vClamped / v
        return (0xFF shl 24) or
            ((rIn * s).toInt().coerceIn(0, 255) shl 16) or
            ((gIn * s).toInt().coerceIn(0, 255) shl 8) or
            (bIn * s).toInt().coerceIn(0, 255)
    }

    /** Distancia perceptiva entre dos ARGB (ponderación YIQ, 0..~765). */
    private fun colorDist(a: Int, b: Int): Double {
        val r1 = (a shr 16) and 0xFF; val g1 = (a shr 8) and 0xFF; val b1 = a and 0xFF
        val r2 = (b shr 16) and 0xFF; val g2 = (b shr 8) and 0xFF; val b2 = b and 0xFF
        val rMean = (r1 + r2) / 2.0
        val dr = (r1 - r2).toDouble(); val dg = (g1 - g2).toDouble(); val db = (b1 - b2).toDouble()
        return sqrt((2 + rMean / 256) * dr * dr + 4 * dg * dg + (2 + (255 - rMean) / 256) * db * db)
    }
}
package com.f20pro_mp.player.data

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Portada del álbum a resolución nativa.
 *
 * La URI de MediaStore `audio/albums/<albumId>` NO sirve la portada embebida:
 * MediaProvider la resuelve como una MINIATURA (`ensureThumbnail` →
 * `mAudioThumbnailer`), un JPEG de `min(ancho, alto de pantalla) / 2` px
 * cacheado en `.thumbnails` (≈160 px en la pantalla cuadrada del F20 Pro).
 * Estirada a sangre en el reproductor se ve pixelada («muy baja resolución»).
 *
 * La portada completa sólo vive embebida en el archivo de audio, y se saca con
 * [MediaMetadataRetriever.embeddedPicture] desde la URI de la pista (vía
 * ContentResolver, compatible con scoped storage). Se decodifica acotada a
 * [MAX_DIM] px —sobra para la pantalla y acota la RAM— y se cachea por álbum:
 * cambiar de pista dentro del mismo álbum no vuelve a decodificar. Si el
 * archivo no trae portada embebida se devuelve null y la UI cae en la
 * miniatura de MediaStore (el comportamiento de antes, siempre presente como
 * respaldo mientras carga o si no hay embebida).
 */
object AlbumArt {

    /** URI de la miniatura de álbum de MediaStore (baja resolución: respaldo). */
    fun thumbnailUri(albumId: Long): Uri =
        ContentUris.withAppendedId(MediaStore.Audio.Albums.EXTERNAL_CONTENT_URI, albumId)

    /** URI del archivo de audio en MediaStore (de donde se saca la portada). */
    fun mediaUri(songId: Long): Uri =
        ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, songId)

    /**
     * Lado máximo decodificado: sobra para dibujar la portada a sangre y
     * acota la memoria (1024² ARGB_8888 ≈ 4 MB por portada en el caché).
     */
    private const val MAX_DIM = 1024

    /** Portadas ya decodificadas por álbum; el LRU va desechando las viejas. */
    private val cache = object : LruCache<Long, Bitmap>(16 * 1024 * 1024) {
        // Al expulsar una del LRU NO se recicla: Coil y la UI aún pueden
        // estar dibujando ese Bitmap (Coil lo referencia en su propia caché).
        override fun sizeOf(key: Long, value: Bitmap): Int = value.byteCount
    }

    /** Portada ya en caché para el álbum, sin I/O (null si todavía no está). */
    fun peek(albumId: Long): Bitmap? = if (albumId <= 0) null else cache.get(albumId)

    /**
     * Portada embebida del álbum a resolución nativa (cacheada por álbum), o
     * null si la pista no trae portada embebida o falla la lectura.
     *
     * Bloqueante: usar desde [Dispatchers.IO] (o dentro de un `withContext`).
     */
    suspend fun embedded(context: Context, albumId: Long, songId: Long): Bitmap? {
        if (albumId <= 0 || songId <= 0) return null
        cache.get(albumId)?.let { return it }
        val bmp = withContext(Dispatchers.IO) {
            runCatching {
                val mmr = MediaMetadataRetriever()
                try {
                    mmr.setDataSource(context, mediaUri(songId))
                    val bytes = mmr.embeddedPicture ?: return@runCatching null
                    decodeCapped(bytes)
                } finally {
                    runCatching { mmr.release() }
                }
            }.getOrNull()
        }
        if (bmp != null) cache.put(albumId, bmp)
        return bmp
    }

    /**
     * Decodifica el bytes de la portada embebida (JPEG/PNG) recortándola a
     * [MAX_DIM] con muestreo por potencias de 2 (el mismo que usa Coil), para
     * no cargar en RAM portadas gigantes que nunca se ven completas.
     */
    private fun decodeCapped(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        if (longest <= 0) return null
        var sample = 1
        while (longest / sample > MAX_DIM) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) }.getOrNull()
    }
}
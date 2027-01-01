package com.f20pro_mp.player.data

import java.text.Normalizer

/**
 * Formato de playlists `.m3u` (puro Kotlin, sin Android, para poder testearlo
 * en unit tests JVM). Un archivo por playlist, UTF-8, líneas `\n` y salto
 * final:
 *
 * ```
 * #EXTM3U
 * #PLAYLIST:<nombre>
 * #EXTINF:<segundos enteros (-1 si desconocida)>,<artista> - <título>
 * <ruta absoluta de la canción>
 * ```
 *
 * Los saltos de línea (`\n`/`\r`) dentro de nombre, artista o título se
 * sustituyen por un espacio para no romper la estructura de líneas. En
 * artista/título todo ` -` (espacio + guion, con o sin espacio posterior)
 * se escribe escapado (` \-`) y la barra invertida como `\\`, para que
 * un ` -` dentro de un campo —p. ej. un artista que termina en ` -`— no se
 * confunda con el separador real al analizar ([parse] corta en el primer
 * separador no escapado y desescapa ambos campos).
 * La deduplicación es por [M3UEntry.path] exacto, conservando la primera
 * aparición y el orden de inserción (append al final).
 */
object M3U {

    /** Una pista de un `.m3u`: metadatos del `#EXTINF` y su ruta absoluta. */
    data class Entry(
        val durationSec: Int,
        val artist: String,
        val title: String,
        val path: String,
    )

    /** Resultado de [parse]: nombre de `#PLAYLIST` (null si falta) y pistas. */
    data class Parsed(val name: String?, val entries: List<Entry>)

    /** Segundos enteros de una duración en ms: -1 si desconocida (<= 0). */
    fun secondsOf(durationMs: Long): Int =
        if (durationMs <= 0L) -1 else (durationMs / 1000L).toInt()

    /**
     * Slug de un nombre: minúsculas, sin diacríticos (normalización NFD y
     * retirada de marcas combinantes), todo lo que no sea letra/dígito ASCII
     * pasa a `-`, se colapsan los `-` repetidos y se recortan los extremos.
     * Devuelve "" si no queda ningún carácter alfanumérico (el llamador
     * decide el fallback, p. ej. `PlaylistStore`).
     */
    fun slugify(raw: String): String {
        val stripped = Normalizer.normalize(raw, Normalizer.Form.NFD)
            .filterNot { Character.getType(it) == Character.NON_SPACING_MARK.toInt() }
        val dashed = buildString(stripped.length) {
            for (ch in stripped) {
                append(if (ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9') ch.lowercaseChar() else '-')
            }
        }
        return dashed.replace(Regex("-+"), "-").trim('-')
    }

    /** Serializa una playlist: cabecera + una pareja `#EXTINF`/ruta por pista. */
    fun format(name: String, entries: List<Entry>): String = buildString {
        appendLine("#EXTM3U")
        appendLine("#PLAYLIST:" + sanitize(name))
        for (entry in entries.distinctBy { it.path }) {
            appendLine(
                "#EXTINF:${entry.durationSec}," +
                    escapeField(entry.artist) + " - " + escapeField(entry.title)
            )
            appendLine(entry.path)
        }
    }

    /**
     * Analiza el contenido de un `.m3u`. Tolerante: ignora `#EXTM3U` y
     * cualquier línea `#…` desconocida, acepta `\r\n`. Una ruta sin
     * `#EXTINF` previo se conserva como `Entry(-1, "", "", ruta)`; un
     * `#EXTINF` anterior sin ruta se emite (con ruta vacía) al ver otro
     * `#EXTINF` o al llegar al final, en vez de perderse. Un `#EXTINF` sin
     * `,` o con duración no numérica vale -1; un display sin separador no
     * escapado se toma como título con artista vacío. No deduplica:
     * [format] ya lo hace al escribir.
     */
    fun parse(text: String): Parsed {
        var name: String? = null
        val entries = mutableListOf<Entry>()
        var pending: Entry? = null
        fun flushPending() {
            pending?.let { entries += it }
            pending = null
        }
        for (rawLine in text.split('\n')) {
            val line = rawLine.trimEnd('\r')
            when {
                line.startsWith("#EXTM3U") -> Unit
                line.startsWith("#PLAYLIST:") -> name = line.removePrefix("#PLAYLIST:")
                line.startsWith("#EXTINF:") -> {
                    flushPending()
                    val rest = line.removePrefix("#EXTINF:")
                    val comma = rest.indexOf(',')
                    val duration = if (comma >= 0) rest.substring(0, comma).toIntOrNull() ?: -1 else -1
                    val display = if (comma >= 0) rest.substring(comma + 1) else ""
                    val (artist, title) = splitDisplay(display)
                    pending = Entry(duration, artist, title, "")
                }
                line.startsWith("#") || line.isBlank() -> Unit
                else -> {
                    if (pending != null) entries += pending!!.copy(path = line) else entries += Entry(-1, "", "", line)
                    pending = null
                }
            }
        }
        flushPending()
        return Parsed(name, entries)
    }

    private fun sanitize(value: String): String =
        value.replace('\n', ' ').replace('\r', ' ')

    /** Escapa `\` y todo ` -` (espacio + guion) de un campo de `#EXTINF`. */
    private fun escapeField(value: String): String =
        sanitize(value).replace("\\", "\\\\").replace(" -", " \\-")

    /** Desescapa un campo: `\\` -> `\` y `\-` -> `-`; otra `\` queda tal cual. */
    private fun unescapeField(value: String): String = buildString {
        var i = 0
        while (i < value.length) {
            if (value[i] == '\\' && i + 1 < value.length && (value[i + 1] == '\\' || value[i + 1] == '-')) {
                append(value[i + 1])
                i += 2
            } else {
                append(value[i])
                i++
            }
        }
    }

    /** Corta en el primer separador ` - ` no escapado y desescapa ambos lados. */
    private fun splitDisplay(display: String): Pair<String, String> {
        var i = 0
        while (i < display.length) {
            if (display[i] == '\\' && i + 1 < display.length && (display[i + 1] == '\\' || display[i + 1] == '-')) {
                i += 2
                continue
            }
            if (display.startsWith(" - ", i)) {
                return unescapeField(display.substring(0, i)) to unescapeField(display.substring(i + 3))
            }
            i++
        }
        return "" to unescapeField(display)
    }
}
package com.f20pro_mp.player.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class M3UTest {

    private val entry1 = M3U.Entry(183, "Artista Uno", "Título Uno", "/storage/Music/uno.flac")
    private val entry2 = M3U.Entry(-1, "Artista Dos", "Título Dos", "/storage/Music/dos.mp3")

    @Test
    fun `format escribe cabecera, EXTINF y salto final`() {
        assertEquals(
            "#EXTM3U\n" +
                "#PLAYLIST:Mi Lista\n" +
                "#EXTINF:183,Artista Uno - Título Uno\n" +
                "/storage/Music/uno.flac\n" +
                "#EXTINF:-1,Artista Dos - Título Dos\n" +
                "/storage/Music/dos.mp3\n",
            M3U.format("Mi Lista", listOf(entry1, entry2)),
        )
    }

    @Test
    fun `format de playlist vacia solo lleva cabecera`() {
        assertEquals("#EXTM3U\n#PLAYLIST:Vacia\n", M3U.format("Vacia", emptyList()))
    }

    @Test
    fun `round-trip format y parse conserva nombre y pistas`() {
        val parsed = M3U.parse(M3U.format("Canción & Música", listOf(entry1, entry2)))
        assertEquals("Canción & Música", parsed.name)
        assertEquals(listOf(entry1, entry2), parsed.entries)
    }

    @Test
    fun `format deduplica por path exacto conservando la primera`() {
        val duplicate = entry1.copy(title = "Duplicada")
        val formatted = M3U.format("X", listOf(entry1, entry2, duplicate))
        assertEquals(
            "#EXTM3U\n#PLAYLIST:X\n" +
                "#EXTINF:183,Artista Uno - Título Uno\n/storage/Music/uno.flac\n" +
                "#EXTINF:-1,Artista Dos - Título Dos\n/storage/Music/dos.mp3\n",
            formatted,
        )
        assertEquals(listOf(entry1, entry2), M3U.parse(formatted).entries)
    }

    @Test
    fun `format sustituye saltos de linea por espacio`() {
        assertEquals(
            "#EXTM3U\n#PLAYLIST:Mi Lista\n#EXTINF:10,A B - C D\n/p.flac\n",
            M3U.format("Mi\nLista", listOf(M3U.Entry(10, "A\nB", "C\rD", "/p.flac"))),
        )
    }

    @Test
    fun `parse tolera CRLF, lineas desconocidas y EXTINF sin separador`() {
        val parsed = M3U.parse(
            "#EXTM3U\r\n#PLAYLIST:Lista\r\n#EXTM3X:cosa\r\n" +
                "#EXTINF:42,Solo titulo\r\n/p.flac\r\n",
        )
        assertEquals("Lista", parsed.name)
        assertEquals(listOf(M3U.Entry(42, "", "Solo titulo", "/p.flac")), parsed.entries)
    }

    @Test
    fun `parse sin PLAYLIST devuelve nombre null y duracion invalida vale -1`() {
        val parsed = M3U.parse("#EXTINF:xx,Artista - Titulo\n/p.flac\n")
        assertNull(parsed.name)
        assertEquals(listOf(M3U.Entry(-1, "Artista", "Titulo", "/p.flac")), parsed.entries)
    }

    @Test
    fun `slugify quita diacriticos, espacios y puntuacion`() {
        assertEquals("cancion-musica", M3U.slugify("Canción & Música!"))
        assertEquals("hola-mundo", M3U.slugify("  Hola   Mundo  "))
        assertEquals("buenos-dias", M3U.slugify("¡Buenos Días!"))
        assertEquals("creme-brulee", M3U.slugify("Crème brûlée"))
        assertEquals("a-b-c", M3U.slugify("A--B__C"))
        assertEquals("rock-2", M3U.slugify("Rock 2"))
    }

    @Test
    fun `slugify sin alfanumericos devuelve vacio`() {
        assertEquals("", M3U.slugify("---"))
        assertEquals("", M3U.slugify("   "))
        assertEquals("", M3U.slugify("¡!¿?"))
    }

    @Test
    fun `round-trip con separador en artista`() {
        val entry = M3U.Entry(10, "A - B", "Título", "/p.flac")
        assertEquals(
            "#EXTM3U\n#PLAYLIST:X\n#EXTINF:10,A \\- B - Título\n/p.flac\n",
            M3U.format("X", listOf(entry)),
        )
        assertEquals(listOf(entry), M3U.parse(M3U.format("X", listOf(entry))).entries)
    }

    @Test
    fun `round-trip con artista terminando en guion`() {
        val entry = M3U.Entry(10, "Artista -", "Título", "/p.flac")
        assertEquals(listOf(entry), M3U.parse(M3U.format("X", listOf(entry))).entries)
    }

    @Test
    fun `round-trip con separador en titulo`() {
        val entry = M3U.Entry(20, "Artista", "Tema - Parte 2", "/p.flac")
        assertEquals(listOf(entry), M3U.parse(M3U.format("X", listOf(entry))).entries)
    }

    @Test
    fun `round-trip con separador en artista y titulo`() {
        val entry = M3U.Entry(30, "A - B", "C - D", "/p.flac")
        assertEquals(listOf(entry), M3U.parse(M3U.format("X", listOf(entry))).entries)
    }

    @Test
    fun `round-trip con barra invertida y separador`() {
        val entry = M3U.Entry(40, "A\\\\B", "Tema - Con barra", "/p.flac")
        assertEquals(listOf(entry), M3U.parse(M3U.format("X", listOf(entry))).entries)
        val escaped = M3U.Entry(41, "A \\- B", "T", "/q.flac")
        assertEquals(listOf(escaped), M3U.parse(M3U.format("X", listOf(escaped))).entries)
    }

    @Test
    fun `parse conserva ruta huerfana sin EXTINF previo`() {
        val parsed = M3U.parse(
            "#EXTM3U\n/orfano.flac\n#EXTINF:10,Artista - Titulo\n/p.flac\n",
        )
        assertEquals(
            listOf(M3U.Entry(-1, "", "", "/orfano.flac"), M3U.Entry(10, "Artista", "Titulo", "/p.flac")),
            parsed.entries,
        )
    }

    @Test
    fun `parse emite pending anterior al ver otro EXTINF y al final`() {
        val parsed = M3U.parse(
            "#EXTINF:1,A - Primero\n#EXTINF:2,B - Segundo\n/p2.flac\n#EXTINF:3,C - Ultimo",
        )
        assertEquals(
            listOf(
                M3U.Entry(1, "A", "Primero", ""),
                M3U.Entry(2, "B", "Segundo", "/p2.flac"),
                M3U.Entry(3, "C", "Ultimo", ""),
            ),
            parsed.entries,
        )
    }

    @Test
    fun `planMigration aborta ante un songId huerfano`() {
        val song = Song(1L, "T", "A", "Alb", 1L, 183_000L, 1, "/p.flac")
        val legacy = listOf(
            PlaylistStore.LegacyPlaylist("Ok", listOf(1L)),
            PlaylistStore.LegacyPlaylist("Rota", listOf(1L, 99L)),
        )
        assertNull(PlaylistStore.planMigration(legacy, mapOf(1L to song)))
    }

    @Test
    fun `planMigration conserva orden, deduplica por path y nombre en blanco`() {
        val a = Song(1L, "T1", "A", "Alb", 1L, 60_000L, 1, "/a.flac")
        val b = Song(2L, "T2", "B", "Alb", 1L, 61_000L, 2, "/b.flac")
        val duplicatePath = Song(3L, "T1 bis", "A", "Alb", 1L, 60_000L, 1, "/a.flac")
        val planned = PlaylistStore.planMigration(
            listOf(PlaylistStore.LegacyPlaylist("   ", listOf(2L, 1L, 3L))),
            mapOf(1L to a, 2L to b, 3L to duplicatePath),
        )
        assertEquals(1, planned?.size)
        assertEquals("playlist", planned?.first()?.name)
        assertEquals(listOf("/b.flac", "/a.flac"), planned?.first()?.entries?.map { it.path })
        assertEquals(M3U.Entry(61, "B", "T2", "/b.flac"), planned?.first()?.entries?.first())
    }

    @Test
    fun `planMigration de lista legada vacia no aborta`() {
        assertEquals(emptyList<PlaylistStore.PlannedPlaylist>(), PlaylistStore.planMigration(emptyList(), emptyMap()))
    }

    @Test
    fun `secondsOf trunca y -1 si desconocida`() {
        assertEquals(-1, M3U.secondsOf(0L))
        assertEquals(-1, M3U.secondsOf(-5L))
        assertEquals(1, M3U.secondsOf(1_999L))
        assertEquals(183, M3U.secondsOf(183_000L))
    }
}
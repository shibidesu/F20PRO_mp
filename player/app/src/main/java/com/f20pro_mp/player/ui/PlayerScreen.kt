package com.f20pro_mp.player.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.Icon
import androidx.compose.material.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.graphics.Bitmap
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.f20pro_mp.player.audio.AppContext
import com.f20pro_mp.player.data.AlbumArt
import com.f20pro_mp.player.data.LocalStrings
import com.f20pro_mp.player.data.PlaylistStore
import com.f20pro_mp.player.data.PlayerState
import com.f20pro_mp.player.data.RepeatMode
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun rememberBattery(): Pair<Int, Boolean> {
    val ctx = LocalContext.current
    var level by remember { mutableIntStateOf(100) }
    var charging by remember { mutableStateOf(false) }
    DisposableEffect(ctx) {
        fun read(it: Intent?) {
            level = it?.getIntExtra("level", 100) ?: 100
            val st = it?.getIntExtra("status", -1)
            charging = st == 2 || st == 5
        }
        val filter = IntentFilter("android.intent.action.BATTERY_CHANGED")
        val recv = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) = read(i)
        }
        read(ctx.registerReceiver(null, filter))
        ctx.registerReceiver(recv, filter)
        onDispose { runCatching { ctx.unregisterReceiver(recv) } }
    }
    return level to charging
}

private fun fmt(ms: Long): String {
    if (ms <= 0) return "0:00"
    val s = ms / 1000
    return "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
}

/**
 * Reproductor según design/music-player/player-dark.html:
 * portada a sangre con fondo difuminado, degradado de acento arriba para la
 * legibilidad del título, metadatos arriba-izquierda, batería donut arriba-derecha,
 * engranaje de ajustes arriba a la izquierda siempre visible, overlay de controles
 * (aleatorio/repetir) al mantener pulsado — arrastrar a un lado los activa y al
 * otro los desactiva, ocultándose 900 ms después de soltar —, más el botón de
 * brillo arriba-centro (mismo tamaño y estilo que el engranaje)
 * que entra en modo brillo: la rueda ajusta el brillo de la pantalla con la
 * misma rueda que el volumen hasta que el temporizador de 1,6 s (el del
 * volumen) apaga el overlay —, tiempos y calidad abajo y barra de progreso a sangre de 14px.
 */
@Composable
fun PlayerScreen(
    state: PlayerState,
    onTogglePlay: () -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onSetShuffle: (Boolean) -> Unit,
    onSetRepeat: (Boolean) -> Unit,
    onSeek: (Long) -> Unit,
    onOpenSettings: () -> Unit,
    onBrightness: () -> Unit,
) {
    val c = LocalColors.current
    val t = LocalStrings.current
    val ctx = LocalContext.current
    val (batt, charging) = rememberBattery()
    val song = state.current
    val prefs = AppContext.prefs
    // `revision` es estado snapshot que se incrementa con cada cambio de
    // preferencia: usarlo como clave de remember hace que esta pantalla se
    // recomponga en el acto cuando Algo cambia en Ajustes (p. ej. la batería
    // del reproductor), sin esperar al siguiente tick de reproducción ni a un
    // cambio de página (antes el valor quedaba obsoleto hasta recargar la
    // pantalla porque era una lectura plana de SharedPreferences).
    val settingsRev = prefs?.revision
    val showQuality = remember(settingsRev) { prefs?.showQuality ?: true }
    val batteryAlways = remember(settingsRev) { prefs?.batteryAlways ?: true }

    // El overlay de controles (con el engranaje dentro) aparece al mantener
    // pulsado y se cierra tocando fuera o a los 5 s; el engranaje abre ajustes.
    var showControls by remember { mutableStateOf(false) }
    LaunchedEffect(showControls) {
        if (showControls) {
            delay(5000)
            showControls = false
        }
    }

    // Overlay de volumen (diseño player-volumen): la Activity lo muestra al
    // subir/bajar el volumen con la rueda (sin la barra del sistema) y se
    // oculta sola a los 1,6 s del último cambio. Mientras está visible no se
    // ven la batería ni el engranaje de ajustes (diseño: comentarios #76/#77).
    val volumeVisible by VolumeOverlayState.visible.collectAsState()
    // Favoritos para el corazón del overlay de controles: se observa fuera
    // del `if (controlsVisible)` para no componer condicionalmente el flujo.
    val playlists by PlaylistStore.playlists.collectAsState()
    // Overlay de brillo: el botón del submenú de controles entra en modo
    // brillo y la rueda pasa a ajustar la pantalla con la misma rueda; se
    // oculta sola a los 1,6 s del último giro, como el volumen (ver BrightnessOverlayState). Mientras
    // está visible no se ven la batería ni los controles.
    val brightnessVisible by BrightnessOverlayState.visible.collectAsState()
    val volumeReveal by VolumeOverlayState.reveal.collectAsState()
    LaunchedEffect(volumeReveal) {
        if (volumeVisible) {
            delay(VolumeOverlayState.HIDE_AFTER_MS)
            VolumeOverlayState.hide()
        }
    }

    // La URI de MediaStore `audio/albums/<id>` sirve la MINIATURA que genera
    // MediaProvider (min(pantalla)/2 px, ~160 px aquí): a sangre se ve pixelada.
    // Queda sólo como respaldo (mientras carga la portada buena o si la pista
    // no trae embebida); la portada de pantalla es la embebida a resolución
    // nativa, cacheada por álbum (ver AlbumArt).
    val artUri = remember(song?.albumId) {
        song?.let { AlbumArt.thumbnailUri(it.albumId) }
    }
    // Si el álbum ya está en caché la portada nace en la primera composición
    // (sin parpadeo de la miniatura); si no, se carga en IO y se intercambia
    // con crossfade en cuanto llega.
    var artBmp by remember(song?.albumId, song?.id) {
        mutableStateOf(song?.let { AlbumArt.peek(it.albumId) })
    }
    LaunchedEffect(song?.id) {
        val s = song
        if (s != null && artBmp == null) artBmp = AlbumArt.embedded(ctx, s.albumId, s.id)
    }
    // Miniatura de MediaStore mientras carga / si no hay embebida; en cuanto
    // llega la embebida el crossfade de Coil pasa a la de resolución nativa.
    val artModel: Any? = artBmp ?: artUri

    Box(
        Modifier
            .fillMaxSize()
            .background(c.bg)
            // mantener pulsado muestra los controles; arrastrar → los activa / desactiva
            .pointerInput(showControls, brightnessVisible) {
                detectTapGestures(
                    onLongPress = { if (!brightnessVisible) showControls = true },
                    onTap = { if (showControls) showControls = false },
                )
            }
            // el arrastre horizontal sólo se captura con el overlay visible;
            // con el overlay oculto el swipe pertenece al pager
            .then(
                if (showControls) {
                    Modifier.pointerInput(state.shuffle, state.repeat) {
                        var acc = 0f
                        detectHorizontalDragGestures(
                            onDragStart = { acc = 0f },
                            onDragEnd = { },
                            onDragCancel = { },
                        ) { _, drag ->
                            acc += drag
                            if (acc > 40f) { onSetShuffle(true); onSetRepeat(true); acc = 0f }
                            else if (acc < -40f) { onSetShuffle(false); onSetRepeat(false); acc = 0f }
                        }
                    }
                } else Modifier
            )
    ) {
        // Portada a sangre: una sola capa nítida. Había una copia difuminada
        // (blur 48 dp) detrás, pero queda tapada por completo bajo la copia
        // nítida: costaba un pase de blur a pantalla completa (GPU) cada vez
        // que la capa se redibujaba (cambio de pista, crossfade) más una
        // textura a pantalla completa compuesta cada frame, sin verse nunca.
        Box(Modifier.fillMaxSize()) {
            if (artUri != null) {
                AsyncImage(
                    model = ImageRequest.Builder(ctx).data(artModel).crossfade(true).build(),
                    contentDescription = song?.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                PlaceholderCover(Modifier.fillMaxSize())
            }
            Box(Modifier.fillMaxSize().background(c.bg.copy(alpha = if (c.isDark) 0.25f else 0.1f)))
        }

        // Degradado del acento en la esquina superior izquierda (diseño): se
        // apaga en diagonal hacia el resto de la portada en vez de cubrir la
        // franja superior entera; queda por detrás del título para legibilidad.
        // Sin start/end explícitos el degradado va de la esquina superior
        // izquierda a la inferior derecha y los stops son fracción de la diagonal.
        // Sólo con portada: el placeholder ya lleva sus propios degradados.
        if (artUri != null) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(
                        Brush.linearGradient(
                            0f to c.accent.copy(alpha = 0.55f),
                            0.10f to c.accent.copy(alpha = 0.28f),
                            0.22f to Color.Transparent,
                            1f to Color.Transparent,
                        )
                    )
            )
        }

        // Meta: título + artista·álbum, horizontal, arriba a la izquierda
        Column(
            Modifier.align(Alignment.TopStart).padding(start = 18.dp, top = 16.dp, end = 60.dp)
        ) {
            Text(
                song?.title ?: "f20pro_mp",
                color = c.text, fontSize = 26.sp, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(
                song?.let { "${it.artist}  ·  ${it.album}" } ?: "—",
                color = c.text.copy(alpha = 0.85f), fontSize = 14.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        }

        // Batería donut (aro continuo) arriba a la derecha. Con el ajuste
        // «siempre» queda visible incluso por debajo del difuminado del overlay
        // de volumen; con «al mantener» sólo aparece en el menú de aleatorio /
        // repetir (mantener pulsado), nunca bajo el overlay de volumen.
        // Cuando el menú de controles está abierto el aro NO se pinta aquí sino
        // dentro del overlay (más abajo), por encima del velo oscuro, para que
        // conserve su color de acento en vez de aparecer apagado por detrás.
        val controlsVisible = showControls && !volumeVisible && !brightnessVisible
        if (batteryAlways && !controlsVisible) {
            // Mismo tamaño y altura que brillo y engranaje (44 dp, 12 dp
            // de margen superior) para que los tres círculos coincidan.
            BatteryRing(batt, charging, 44.dp, Modifier.align(Alignment.TopEnd).padding(12.dp))
        }

        // Tiempos + calidad: actual a la izquierda, total a la derecha, calidad centrada
        Row(
            Modifier.align(Alignment.BottomStart).fillMaxWidth()
                .padding(start = 18.dp, end = 18.dp, bottom = 26.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(fmt(state.positionMs), color = c.text, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            if (showQuality && !state.formatLabel.isNullOrBlank()) {
                Text(
                    state.formatLabel ?: "",
                    color = c.text.copy(alpha = 0.78f), fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f), textAlign = TextAlign.Center,
                )
            } else {
                Spacer(Modifier.weight(1f))
            }
            Text(fmt(state.durationMs), color = c.text.copy(alpha = 0.75f), fontSize = 17.sp, fontWeight = FontWeight.Bold)
        }

        // Barra de progreso a sangre, abajo. El motor reporta la posición cada
        // 250 ms; en vez de saltar de tick en tick, la barra se anima de forma
        // continua hacia la posición real (tween lineal apenas algo más largo que
        // el intervalo del ticker): avanza suave entre ticks y siempre converge
        // al tiempo exacto que reporta el reproductor, sin deriva ni adelanto.
        val targetProgress =
            if (state.durationMs > 0) state.positionMs.toFloat() / state.durationMs else 0f
        val smoothProgress = rememberSmoothProgress(targetProgress, song?.id)
        ProgressBar(
            progress = smoothProgress,
            accent = c.accent,
            modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth().height(Dimens.progressHeight),
            onSeek = { frac -> if (state.durationMs > 0) onSeek((frac * state.durationMs).toLong()) },
        )

        // Overlay de controles: aparece al mantener pulsado, se oculta 900 ms al soltar.
        // El engranaje de ajustes solo vive aquí: la configuración se alcanza
        // únicamente desde este botón (no hay página ni swipe hacia ella).
        // Se oculta mientras el overlay de volumen está visible (diseño #76).
        if (controlsVisible) {
            Box(
                Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)),
                contentAlignment = Alignment.Center,
            ) {
                // Batería encima del velo oscuro (mismo sitio arriba-derecha):
                // con «al mantener» aquí es su único momento visible y sobre el
                // fondo negro el aro conserva su color de acento. Mismo
                // tamaño y altura que brillo y engranaje (44 dp, 12 dp).
                BatteryRing(batt, charging, 44.dp, Modifier.align(Alignment.TopEnd).padding(12.dp))
                // Brillo: círculo arriba-centro, mismo tamaño y estilo
                // que el engranaje (44 dp, icono de 22 dp, negro 28 % + borde
                // blanco 1,5 dp). Al pulsarlo se cierra este submenú y se entra
                // en modo brillo: la rueda ajusta el brillo hasta que el
                // temporizador de 1,6 s del último giro apaga el overlay.
                Box(
                    Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 12.dp)
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.28f))
                        .border(1.5.dp, Color.White.copy(alpha = 0.4f), CircleShape)
                        .clickable {
                            showControls = false
                            onBrightness()
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.WbSunny, t.brightness, tint = Color.White, modifier = Modifier.size(22.dp))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(30.dp)) {
                    RoundCtrl(
                        active = state.shuffle, size = 72.dp, onClick = onToggleShuffle,
                        icon = { Icon(Icons.Rounded.Shuffle, null, tint = Color.White, modifier = Modifier.size(34.dp)) },
                    )
                    RoundCtrl(
                        active = state.repeat != RepeatMode.OFF, size = 72.dp, onClick = onCycleRepeat,
                        icon = {
                            Icon(
                                if (state.repeat == RepeatMode.ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                                null, tint = Color.White, modifier = Modifier.size(34.dp),
                            )
                        },
                    )
                }
                // Corazón de Favoritos: abajo-centro, mismo estilo que brillo
                // y engranaje (44 dp, negro 28 % + borde blanco 1,5 dp, icono
                // de 22 dp); activo con fondo de acento (patrón RoundCtrl).
                // Al pulsar alterna la canción y NO cierra el submenú.
                if (song != null) {
                    val isFavorite = playlists
                        .firstOrNull { it.id == PlaylistStore.FAVORITES_ID }
                        ?.let { PlaylistStore.isFavorite(it, song) } ?: false
                    Box(
                        Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 52.dp)
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(if (isFavorite) c.accent else Color.Black.copy(alpha = 0.28f))
                            .then(if (isFavorite) Modifier else Modifier.border(1.5.dp, Color.White.copy(alpha = 0.4f), CircleShape))
                            .clickable { PlaylistStore.toggleFavorite(ctx, song) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            if (isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                            t.favorites, tint = Color.White, modifier = Modifier.size(22.dp),
                        )
                    }
                }
                // Engranaje: arriba a la izquierda, sobre el overlay (diseño #75),
                // mismo tamaño y altura que brillo y batería (44 dp, 12 dp).
                Box(
                    Modifier
                        .align(Alignment.TopStart)
                        .padding(12.dp)
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.28f))
                        .border(1.5.dp, Color.White.copy(alpha = 0.4f), CircleShape)
                        .clickable {
                            showControls = false
                            onOpenSettings()
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Settings, t.settings, tint = Color.White, modifier = Modifier.size(22.dp))
                }
            }
        }

        // Overlay de volumen: donut de 240° que sigue la rueda con progresión
        // suave, encima de todo (fondo oscuro 45 % como el menú de mantener).
        VolumeOverlay(accent = c.accent)

        // Overlay de brillo: la misma rueda y el mismo fondo que el volumen,
        // encima de todo; la Activity lo alimenta con la rueda mientras el
        // modo brillo está activo.
        BrightnessOverlay(accent = c.accent)
    }
}

/**
 * Progreso de reproducción suavizado para la barra.
 *
 * El motor reporta la posición cada 250 ms; en vez de saltar de tick en tick,
 * esta barra avanza de forma continua con un tween lineal apenas algo más largo
 * que el intervalo del ticker: entre ticks interpola hacia la posición real y
 * siempre converge a ella (sin deriva, sin adelantar). Al cambiar de canción el
 * valor salta directamente al nuevo principio en vez de rebobinar animado.
 */
@Composable
private fun rememberSmoothProgress(target: Float, songId: Long?): Float {
    val anim = remember { Animatable(0f) }
    // Cambio de pista: saltar al nuevo valor sin animar el rebobinado.
    LaunchedEffect(songId) { anim.snapTo(target) }
    // Cada tick del motor anima suavemente desde el valor actual hacia el nuevo.
    LaunchedEffect(target) {
        if (anim.value != target) {
            anim.animateTo(target, animationSpec = tween(durationMillis = 280, easing = LinearEasing))
        }
    }
    return anim.value
}

@Composable
private fun RoundCtrl(active: Boolean, size: androidx.compose.ui.unit.Dp, onClick: () -> Unit, icon: @Composable () -> Unit) {
    val c = LocalColors.current
    val shape = CircleShape
    Box(
        Modifier
            .size(size)
            .clip(shape)
            .background(if (active) c.accent else Color.Black.copy(alpha = 0.28f))
            .then(if (active) Modifier else Modifier.border(1.5.dp, Color.White.copy(alpha = 0.4f), shape))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { icon() }
}

@Composable
private fun ProgressBar(progress: Float, accent: Color, modifier: Modifier = Modifier, onSeek: (Float) -> Unit) {
    Box(
        modifier
            .pointerInput(Unit) {
                detectTapGestures { offset -> onSeek((offset.x / size.width).coerceIn(0f, 1f)) }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        val frac = progress.coerceIn(0f, 1f)
        // Pista de fondo a sangre: cubre las 14 filas (306-319) en todo el
        // ancho desde progress == 0, para que no se vean píxeles
        // transparentes del fondo/caratula en los primeros segundos. Va
        // DIBUJADA ANTES del relleno (quedando por debajo de él) y usa el
        // acento atenuado: banda distinguible del relleno completo sin
        // tapar la carátula por completo.
        // Mínimo visible de 1 px cuando ya hay progreso: fillMaxWidth(frac)
        // redondea a 0 px mientras frac*320 < 1 (primeros ~0,5-1 s de una
        // pista de minutos), así que la barra —incluida la fila inferior—
        // quedaba totalmente ausente aunque ya sonara.
        // widthIn va ANTES de fillMaxWidth: como modificador de layout
        // exterior es el que impone el mínimo sobre el tamaño medido.
        // 1 dp = 0,94 px a la densidad efectiva (0,9375 px/dp): se redondea a 1 px.
        Box(
            Modifier
                .fillMaxWidth()
                .fillMaxHeight()
                .background(accent.copy(alpha = 0.30f))
        )
        Box(
            Modifier
                .widthIn(min = if (frac > 0f) 1.dp else Dp.Unspecified)
                .fillMaxWidth(frac)
                .fillMaxHeight()
                .background(accent)
        )
    }
}
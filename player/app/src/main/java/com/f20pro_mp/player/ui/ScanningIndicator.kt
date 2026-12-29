package com.f20pro_mp.player.ui

import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.f20pro_mp.player.data.LocalStrings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Estado del escaneo/carga de la biblioteca (primer arranque, «Escanear
 * ahora» y retornos a primer plano con la biblioteca vacía).
 *
 * Lo alimenta [com.f20pro_mp.player.MainActivity] desde sus hilos de fondo
 * (escaneo MediaScanner + lectura de MediaStore) y lo observa la biblioteca
 * para mostrar el donut giratorio mientras dura el trabajo. Un flujo
 * global (igual que [VolumeOverlayState]) evita pasar el estado por el
 * pager: la página de la biblioteca se mantiene compuesta con
 * `beyondBoundsPageCount = 1`, así que el indicador aparece aunque el
 * usuario ya haya entrado en la biblioteca antes de que acabe el escaneo.
 */
object LibraryScanningState {

    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning.asStateFlow()

    fun setScanning(scanning: Boolean) {
        _scanning.value = scanning
    }
}

/**
 * Donut giratorio de «escaneando»: misma geometría que el donut de volumen
 * ([VolumeDonut] en VolumeOverlay.kt) — pista al 22 % y arco de acento de
 * 240° con extremos redondos sobre una caja del 82 % — pero en vez de
 * seguir un nivel, el arco de acento da una vuelta completa cada 1,1 s
 * (sentido horario). Sin punto central ni halo, como el volumen.
 */
@Composable
fun ScanningDonut(
    accent: Color,
    track: Color,
    modifier: Modifier = Modifier,
    size: Dp = Dimens.thumbSize,
) {
    val rotation by rememberInfiniteTransition(label = "scanning-donut")
        .animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1100, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "scanning-donut-rotation",
        )
    Canvas(modifier.size(size)) {
        val w = size.toPx()
        val stroke = w * 0.075f // grosor del trazo (15/200 del diseño del volumen)
        val box = w * 0.82f // caja del arco: radio central 0,41·w
        val topLeft = Offset((w - box) / 2f, (w - box) / 2f)
        val arcSize = Size(box, box)
        // Pista: aro completo, tono del texto al 22 % (blanco 22 % en oscuro,
        // oscuro 22 % en claro: visible en ambos temas).
        drawArc(
            color = track,
            startAngle = 0f, sweepAngle = 360f, useCenter = false,
            topLeft = topLeft, size = arcSize,
            style = Stroke(width = stroke, cap = StrokeCap.Round),
        )
        // Arco de acento de 240° (como el de volumen) girando en sentido
        // horario: el hueco de 120° delata la rotación.
        drawArc(
            color = accent,
            startAngle = rotation, sweepAngle = 240f, useCenter = false,
            topLeft = topLeft, size = arcSize,
            style = Stroke(width = stroke, cap = StrokeCap.Round),
        )
    }
}

/**
 * Fila superior de la lista «Escaneando…» con el donut giratorio. Va
 * FUERA del LazyColumn (encima de él, dentro de la columna de la lista)
 * para no desplazar los índices de fila que [WheelNav] usa para mapear
 * la rueda a las canciones/artistas: no es seleccionable ni cuenta como
 * fila. Desaparece sola cuando el escaneo/carga termina.
 */
@Composable
fun ScanningRow() {
    val c = LocalColors.current
    val t = LocalStrings.current
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ScanningDonut(accent = c.accent, track = c.text.copy(alpha = 0.22f))
        Spacer(Modifier.width(12.dp))
        Text(
            t.scanning,
            color = c.text,
            fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

/**
 * Botón «Escanear ahora» de la lista de canciones VACÍA: mismo estilo que el
 * de Ajustes → Almacenamiento (fondo de acento, texto blanco, esquinas de
 * 10 dp), pero dentro de la propia lista y fuera del LazyColumn (como
 * [ScanningRow], para no desplazar los índices de [WheelNav]). Solo se
 * muestra cuando no se está escaneando y no hay ninguna canción: en cuanto
 * aparece ≥1, la lista lo ocupa y el botón desaparece. Al pulsarlo escanea
 * de verdad (MainActivity), no solo relee el índice.
 */
@Composable
fun ScanNowRow(onClick: () -> Unit) {
    val c = LocalColors.current
    val t = LocalStrings.current
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(c.accent)
            .clickable(onClick = onClick)
            .padding(vertical = 11.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            t.scanNow,
            color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
    }
}
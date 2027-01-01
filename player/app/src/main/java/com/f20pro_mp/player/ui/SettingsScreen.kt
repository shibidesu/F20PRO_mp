package com.f20pro_mp.player.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.BatteryFull
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.SdCard
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.Icon
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import com.f20pro_mp.player.R
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.f20pro_mp.player.audio.PlaybackController
import com.f20pro_mp.player.data.Accent
import com.f20pro_mp.player.data.AppLang
import com.f20pro_mp.player.data.ArtistGrouping
import com.f20pro_mp.player.data.Library
import com.f20pro_mp.player.data.LocalStrings
import com.f20pro_mp.player.data.Prefs
import com.f20pro_mp.player.data.ThemeMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToInt

private val iPurple = Color(0xFF8B78FF)
private val iBlue = Color(0xFF4A9DE8)
private val iPink = Color(0xFFE85D8A)
private val iGreen = Color(0xFF3FB97F)
private val iOrange = Color(0xFFE8934A)
private val iGray = Color(0xFF5A5A68)

/** Ventana entre toques para que cuenten como «seguidos» en el truco de versión. */
private const val VERSION_TAP_WINDOW_MS = 1_500L
private const val VERSION_TAPS_TO_TOGGLE = 5

private data class StorageInfo(
    val totalBytes: Long,
    val freeBytes: Long,
    val musicDir: String,
    val removable: Boolean,
)

private fun fmtGb(bytes: Long): String {
    val gb = bytes / 1e9
    val s = String.format(Locale.ROOT, "%.1f", gb)
    return s.removeSuffix(".0").replace('.', ',')
}

private fun storagesOf(ctx: Context): List<StorageInfo> {
    val out = mutableListOf<StorageInfo>()
    runCatching {
        val dir = Environment.getExternalStorageDirectory()
        val st = StatFs(dir.path)
        val music = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC).absolutePath
        out += StorageInfo(st.totalBytes, st.availableBytes, music, false)
    }
    if (Build.VERSION.SDK_INT >= 24) {
        runCatching {
            val sm = ctx.getSystemService(Context.STORAGE_SERVICE) as StorageManager
            sm.storageVolumes.forEach { v ->
                if (v.isRemovable && v.state == "mounted") {
                    val dir = v.directory ?: return@forEach
                    val st = StatFs(dir.absolutePath)
                    out += StorageInfo(st.totalBytes, st.availableBytes, "${dir.absolutePath}/Music", true)
                }
            }
        }
    }
    return out
}

@Composable
fun SettingsScreen(
    prefs: Prefs,
    onThemeChange: (ThemeMode) -> Unit,
    onAccentChange: (Accent) -> Unit,
    onDynamicFallbackChange: (Accent) -> Unit = {},
    onLanguageChange: (AppLang) -> Unit = {},
    onRescan: () -> Unit,
    onOpenDebug: () -> Unit = {},
    menuScale: Float = 1f,
) {
    val c = LocalColors.current
    val ctx = LocalContext.current
    val t = LocalStrings.current
    // Estado reactivo en objetos State: el padre NO los lee directamente, así
    // alternar un switch recompon solo su grupo, no la pantalla completa.
    val theme = remember { mutableStateOf(prefs.theme) }
    val accent = remember { mutableStateOf(prefs.accent) }
    val dynamicFallback = remember { mutableStateOf(prefs.dynamicFallbackAccent) }
    val batteryAlways = remember { mutableStateOf(prefs.batteryAlways) }
    val showQuality = remember { mutableStateOf(prefs.showQuality) }
    val artistGrouping = remember { mutableStateOf(prefs.artistGrouping) }
    val language = remember { mutableStateOf(prefs.language) }
    val folders = remember { mutableStateOf(prefs.folders()) }
    val excluded = remember { mutableStateOf(prefs.excludedFolders()) }
    val storages = remember { mutableStateOf<List<StorageInfo>>(emptyList()) }
    val scanning = remember { mutableStateOf(false) }
    var sheet by remember { mutableStateOf<String?>(null) }
    // Depuración: aceleración de la rueda (se lee de Prefs en cada paso de rueda,
    // así los cambios surten efecto al instante sin recomponer nada).
    val wheelCfg = remember { mutableStateOf(WheelAccelConfig.read(prefs)) }
    var showWheelDebug by remember { mutableStateOf(false) }
    // Avance al mantener pulsado siguiente/anterior (se lee de Prefs en cada
    // pulsación larga, así el cambio surte efecto al instante).
    val holdMult = remember { mutableStateOf(prefs.holdSeekMult) }

    // Menú de depuración oculto: se muestra y se oculta pulsando 5 veces
    // seguidas la fila «Versión» del final del menú (estilo Android). La
    // versión se lee del paquete; no persiste entre aperturas de Ajustes.
    val debugVisible = remember { mutableStateOf(false) }
    val versionTaps = remember { mutableStateOf(0) }
    val lastVersionTapAt = remember { mutableStateOf(0L) }
    val versionName = remember {
        runCatching {
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName
        }.getOrNull() ?: "?"
    }
    val onVersionTap: () -> Unit = remember {
        {
            val now = System.currentTimeMillis()
            // Solo cuentan los toques seguidos: si pasa demasiado tiempo entre
            // uno y otro, la cuenta vuelve a empezar desde cero.
            versionTaps.value =
                if (now - lastVersionTapAt.value in 1 until VERSION_TAP_WINDOW_MS) versionTaps.value + 1 else 1
            lastVersionTapAt.value = now
            if (versionTaps.value >= VERSION_TAPS_TO_TOGGLE) {
                versionTaps.value = 0
                debugVisible.value = !debugVisible.value
                if (!debugVisible.value) showWheelDebug = false
            }
        }
    }

    // El StatFs corre fuera del hilo de UI para no trabar la apertura.
    LaunchedEffect(Unit) {
        storages.value = withContext(Dispatchers.IO) { storagesOf(ctx) }
    }
    LaunchedEffect(scanning.value) {
        if (scanning.value) {
            // «Escanear ahora» escanea de verdad: lanza MediaScanner sobre las
            // carpetas incluidas (las excluidas se omiten) y, tras la pausa,
            // recarga la biblioteca.
            Library.scanIncludedFolders(ctx)
            delay(1600)
            scanning.value = false
            storages.value = withContext(Dispatchers.IO) { storagesOf(ctx) }
            onRescan()
        }
    }

    val folderPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        uri?.let {
            runCatching {
                ctx.contentResolver.takePersistableUriPermission(
                    it, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            // La URI del selector (SAF) se resuelve a ruta de fichero real para
            // poder excluirla/incluirla en la biblioteca y escanearla (la ruta
            // del URI, «/tree/primary:Music», no es una ruta de disco).
            val path = Library.fsPathOfFolderUri(ctx, it.toString())
            val defaultDir = Library.defaultMusicDirs(ctx).firstOrNull { d -> d.first == path }
            if (defaultDir != null) {
                // La carpeta elegida es la de música por defecto (interna o SD):
                // en vez de duplicarla como «carpeta añadida», se quita su
                // marcador de exclusión y la fila «Música · …» vuelve a la lista.
                prefs.removeExcludedFolder(defaultDir.second)
            } else {
                prefs.addFolder(it.toString())
                // Si la carpeta estaba excluida (papelera), vuelve a incluirse.
                path?.let { p -> prefs.removeExcludedFolder(p) }
            }
            folders.value = prefs.folders()
            excluded.value = prefs.excludedFolders()
            // Escanea la carpeta (con su ruta real) y recarga la biblioteca.
            scanning.value = true
        }
    }

    // Callbacks estables: los grupos no se recomponen al abrir/cerrar sheets.
    val openSheet: (String) -> Unit = remember { { sheet = it } }
    val closeSheet: () -> Unit = remember { { sheet = null } }
    val setTheme: (ThemeMode) -> Unit = remember {
        { m: ThemeMode -> theme.value = m; prefs.theme = m; onThemeChange(m) }
    }
    val setAccent: (Accent) -> Unit = remember {
        { a: Accent -> accent.value = a; prefs.accent = a; onAccentChange(a) }
    }
    val setDynamicFallback: (Accent) -> Unit = remember {
        { a: Accent -> dynamicFallback.value = a; prefs.dynamicFallbackAccent = a; onDynamicFallbackChange(a) }
    }
    val setLanguage: (AppLang) -> Unit = remember {
        { l: AppLang -> language.value = l; prefs.language = l; onLanguageChange(l) }
    }
    val onAddFolder: () -> Unit = remember(folderPicker) {
        { folderPicker.launch(Uri.parse("content://com.android.externalstorage.documents/root")) }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(c.bg)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
    ) {
        Text(
            t.settingsTitle, color = c.text, fontSize = 22.sp,
            fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 18.dp, bottom = 4.dp),
        )

        // ---------------------------------------------------------- Reproducción
        GroupLabel(t.groupPlayback)
        PlaybackGroup()

        // ------------------------------------------------------------ Apariencia
        GroupLabel(t.groupAppearance)
        AppearanceGroup(prefs, theme, accent, dynamicFallback, language, batteryAlways, showQuality, openSheet, setTheme, setAccent, setDynamicFallback)

        // ---------------------------------------------------------- Biblioteca
        GroupLabel(t.groupLibrary)
        Group {
            Row(
                label = t.artists,
                value = t.groupingLabels[artistGrouping.value] ?: artistGrouping.value.name,
                icon = { Icon(Icons.Rounded.Groups, null, tint = Color.White, modifier = Modifier.size(17.dp)) },
                iconBg = iBlue,
                onClick = { openSheet("artistas") },
            )
        }

        // --------------------------------------------------------- Almacenamiento
        GroupLabel(t.groupStorage)
        StorageGroup(prefs, folders, excluded, storages, scanning, onAddFolder, onRescan)

        // ------------------------------------------------------------- Depuración
        // Oculta por defecto: solo aparece al pulsar 5 veces seguidas la fila
        // «Versión» de abajo; otras 5 pulsaciones la vuelven a ocultar.
        if (debugVisible.value) {
            GroupLabel(t.groupDebug)
            Group {
                Row(
                    label = t.screenScaling,
                    value = t.open,
                    icon = { Icon(Icons.Rounded.AspectRatio, null, tint = Color.White, modifier = Modifier.size(17.dp)) },
                    iconBg = iGray,
                    onClick = onOpenDebug,
                )
                Row(
                    label = t.wheelAcceleration,
                    value = if (wheelCfg.value.enabled)
                        "${t.wheelModeLabels[wheelCfg.value.mode]} · ${t.wheelMaxMult} ${wheelCfg.value.maxMult}×"
                    else t.wheelAccelOff,
                    icon = { Icon(Icons.Rounded.Speed, null, tint = Color.White, modifier = Modifier.size(17.dp)) },
                    iconBg = iPurple,
                    onClick = { showWheelDebug = true },
                )
                Row(
                    label = t.holdSeek,
                    value = "${5 * holdMult.value} ${t.secondsPerSec} · ${holdMult.value}×",
                    icon = { Icon(Icons.Rounded.FastForward, null, tint = Color.White, modifier = Modifier.size(17.dp)) },
                    iconBg = iOrange,
                    onClick = { openSheet("mantener") },
                )
            }
        }

        // ---------------------------------------------------------------- Versión
        GroupLabel(t.groupVersion)
        Group {
            Row(
                label = "shibidesu/F20PRO_mp",
                value = versionName,
                icon = {
                    Icon(
                        painterResource(R.drawable.ic_github), null,
                        tint = Color.White, modifier = Modifier.size(17.dp),
                    )
                },
                iconBg = iGray,
                // Sin «›»: la fila no parece pulsable y el truco de los 5 toques
                // para revelar «Depuración» pasa más desapercibido.
                showChevron = false,
                onClick = onVersionTap,
            )
        }
        Spacer(Modifier.height(20.dp))
    }

    // ------------------------------------------------------------- diálogos
    if (sheet == "tema") {
        Sheet(t.theme, scale = menuScale, onDismiss = closeSheet) {
            MenuOption(t.themeDark, theme.value == ThemeMode.DARK) { setTheme(ThemeMode.DARK); sheet = null }
            MenuOption(t.themeLight, theme.value == ThemeMode.LIGHT) { setTheme(ThemeMode.LIGHT); sheet = null }
            MenuOption(t.themeAuto, theme.value == ThemeMode.AUTO) { setTheme(ThemeMode.AUTO); sheet = null }
        }
    }
    if (sheet == "acento") {
        Sheet(t.accentColor, scale = menuScale, onDismiss = closeSheet) {
            Column(Modifier.fillMaxWidth()) {
                Accent.entries.chunked(4).forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        row.forEach { a ->
                            AccentDot(a, accent.value == a) { setAccent(a); sheet = null }
                        }
                        repeat(4 - row.size) { Spacer(Modifier.width(48.dp)) }
                    }
                    Spacer(Modifier.height(10.dp))
                }
            }
        }
    }
    if (sheet == "acento-respaldo") {
        Sheet(t.accentFallbackSheetTitle, scale = menuScale, onDismiss = closeSheet) {
            Text(
                t.accentFallbackDetail,
                color = c.textDim, fontSize = 11.sp,
                modifier = Modifier.padding(start = 4.dp, bottom = 8.dp),
            )
            Column(Modifier.fillMaxWidth()) {
                Accent.entries.filterNot { it == Accent.DINAMICO }.chunked(4).forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        row.forEach { a ->
                            AccentDot(a, dynamicFallback.value == a) { setDynamicFallback(a); sheet = null }
                        }
                        repeat(4 - row.size) { Spacer(Modifier.width(48.dp)) }
                    }
                    Spacer(Modifier.height(10.dp))
                }
            }
        }
    }
    if (sheet == "idioma") {
        Sheet(t.language, scale = menuScale, onDismiss = closeSheet) {
            MenuOption(t.langEs, language.value == AppLang.ES) { setLanguage(AppLang.ES); sheet = null }
            MenuOption(t.langEn, language.value == AppLang.EN) { setLanguage(AppLang.EN); sheet = null }
        }
    }
    if (sheet == "bateria") {
        Sheet(t.batterySheetTitle, scale = menuScale, onDismiss = closeSheet) {
            MenuOption(t.batteryAlways, batteryAlways.value) { batteryAlways.value = true; prefs.batteryAlways = true; sheet = null }
            MenuOption(t.batteryOnHold, !batteryAlways.value) { batteryAlways.value = false; prefs.batteryAlways = false; sheet = null }
        }
    }
    if (sheet == "artistas") {
        Sheet(t.artistsSheetTitle, scale = menuScale, onDismiss = closeSheet) {
            MenuOption(
                t.groupingSeparate, artistGrouping.value == ArtistGrouping.SEPARATE,
                detail = t.groupingSeparateDetail,
            ) {
                artistGrouping.value = ArtistGrouping.SEPARATE
                prefs.artistGrouping = ArtistGrouping.SEPARATE
                sheet = null
            }
            MenuOption(
                t.groupingMainOnly, artistGrouping.value == ArtistGrouping.MAIN_ONLY,
                detail = t.groupingMainOnlyDetail,
            ) {
                artistGrouping.value = ArtistGrouping.MAIN_ONLY
                prefs.artistGrouping = ArtistGrouping.MAIN_ONLY
                sheet = null
            }
        }
    }
    if (sheet == "mantener") {
        Sheet(t.holdSeek, scale = menuScale, onDismiss = closeSheet) {
            Text(
                t.holdSeekDesc,
                color = c.textDim, fontSize = 11.sp,
                modifier = Modifier.padding(start = 4.dp, bottom = 8.dp),
            )
            MenuOption(t.holdSeek1x, holdMult.value == 1) {
                holdMult.value = 1; prefs.holdSeekMult = 1; sheet = null
            }
            MenuOption(t.holdSeek2x, holdMult.value == 2) {
                holdMult.value = 2; prefs.holdSeekMult = 2; sheet = null
            }
            MenuOption(t.holdSeek3x, holdMult.value == 3) {
                holdMult.value = 3; prefs.holdSeekMult = 3; sheet = null
            }
        }
    }
    if (showWheelDebug) {
        DebugWheelDialog(
            cfg = wheelCfg.value,
            menuScale = menuScale,
            onChange = { wheelCfg.value = it; it.save(prefs) },
            onClose = { showWheelDebug = false },
        )
    }
}

/**
 * Grupo «Reproducción»: confirmación de la salida bit-perfect DIRECT.
 *
 * El motor siempre escribe PCM a la tasa y profundidad nativas del fichero en
 * el AudioTrack (sin re-muestrear ni mezclar) y el HAL del F20 Pro
 * enruta esa música por su hilo de salida DIRECT hasta el DAC Hi-Fi
 * (verificado con `dumpsys media.audio_flinger`: la pista de la app suena en
 * un output «type 1 (DIRECT)»). El ecualizador y el conmutador bit-perfect se
 * eliminaron: el Equalizer de sesión del HAL no suena en los hilos DIRECT
 * (AudioFlinger no aplica efectos ahí — «0 Effect Chains» en dumpsys con la
 * pista activa), así que el bit-perfect pasa a ser el único modo, permanente.
 */
@Composable
private fun PlaybackGroup() {
    val t = LocalStrings.current
    Group {
        Row(
            label = t.bitPerfect,
            value = "DIRECT",
            icon = { Icon(Icons.Rounded.Check, null, tint = Color.White, modifier = Modifier.size(17.dp)) },
            iconBg = iGreen,
            valueOk = true,
        )
    }
}

/** Grupo «Apariencia»: tema, acento, batería y calidad de audio. */
@Composable
private fun AppearanceGroup(
    prefs: Prefs,
    theme: MutableState<ThemeMode>,
    accent: MutableState<Accent>,
    dynamicFallback: MutableState<Accent>,
    language: MutableState<AppLang>,
    batteryAlways: MutableState<Boolean>,
    showQuality: MutableState<Boolean>,
    openSheet: (String) -> Unit,
    setTheme: (ThemeMode) -> Unit,
    setAccent: (Accent) -> Unit,
    setDynamicFallback: (Accent) -> Unit,
) {
    val t = LocalStrings.current
    Group {
        Row(
            label = t.theme,
            value = when (theme.value) {
                ThemeMode.DARK -> t.themeDark
                ThemeMode.LIGHT -> t.themeLight
                ThemeMode.AUTO -> t.themeAuto
            },
            icon = { Icon(Icons.Rounded.LightMode, null, tint = Color.White, modifier = Modifier.size(17.dp)) },
            iconBg = iOrange,
            onClick = { openSheet("tema") },
        )
        Row(
            label = t.accentColor,
            value = t.accentNames[accent.value] ?: accent.value.name,
            icon = { Icon(Icons.Rounded.Palette, null, tint = Color.White, modifier = Modifier.size(17.dp)) },
            iconBg = iPink,
            onClick = { openSheet("acento") },
        )
        if (accent.value == Accent.DINAMICO) {
            Row(
                label = t.accentFallback,
                value = t.accentNames[dynamicFallback.value] ?: dynamicFallback.value.name,
                icon = { Icon(Icons.Rounded.Palette, null, tint = Color.White, modifier = Modifier.size(17.dp)) },
                iconBg = iPurple,
                onClick = { openSheet("acento-respaldo") },
            )
        }
        Row(
            label = t.language,
            value = if (language.value == AppLang.EN) t.langEn else t.langEs,
            icon = { Icon(Icons.Rounded.Language, null, tint = Color.White, modifier = Modifier.size(17.dp)) },
            iconBg = iBlue,
            onClick = { openSheet("idioma") },
        )
        Row(
            label = t.battery,
            value = if (batteryAlways.value) t.batteryAlways else t.batteryOnHold,
            icon = { Icon(Icons.Rounded.BatteryFull, null, tint = Color.White, modifier = Modifier.size(17.dp)) },
            iconBg = iGreen,
            onClick = { openSheet("bateria") },
        )
        SwitchRow(
            label = t.showAudioQuality, iconBg = iPurple,
            icon = { Icon(Icons.Rounded.LibraryMusic, null, tint = Color.White, modifier = Modifier.size(17.dp)) },
            checked = showQuality.value,
            onChange = { showQuality.value = it; prefs.showQuality = it },
        )
    }
}

/** Grupo «Almacenamiento»: gráficos, carpetas y escaneo. */
@Composable
private fun StorageGroup(
    prefs: Prefs,
    folders: MutableState<List<String>>,
    excluded: MutableState<Set<String>>,
    storages: MutableState<List<StorageInfo>>,
    scanning: MutableState<Boolean>,
    onAddFolder: () -> Unit,
    onRescan: () -> Unit,
) {
    val c = LocalColors.current
    val t = LocalStrings.current
    val ctx = LocalContext.current
    val internal = storages.value.firstOrNull { !it.removable }
    val sd = storages.value.firstOrNull { it.removable }
    Group {
        internal?.let { StorageChart(it) }
        sd?.let { StorageChart(it) }
        Row(
            Modifier.fillMaxWidth().clickable { onAddFolder() }
                .padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(30.dp).clip(RoundedCornerShape(8.dp)).background(iBlue), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.CreateNewFolder, null, tint = Color.White, modifier = Modifier.size(17.dp))
            }
            Spacer(Modifier.width(12.dp))
            Text(t.addFolders, color = c.text, fontSize = 14.sp, modifier = Modifier.weight(1f))
            Text("›", color = c.textDim, fontSize = 18.sp)
        }
        // Quitar una carpeta la EXCLuye de la biblioteca (no solo de la lista de
        // escaneo): sus canciones deben desaparecer de canciones/artistas/géneros
        // y no poder reproducirse. La biblioteca se recarga al instante.
        if (internal != null && "internal" !in excluded.value) {
            Divider(c)
            FolderRow("${t.musicFolder} · ${t.internalStorage}", iPurple, Icons.Rounded.Folder) {
                prefs.addExcludedFolder("internal"); excluded.value = prefs.excludedFolders(); onRescan()
            }
        }
        if (sd != null && "sd" !in excluded.value) {
            Divider(c)
            FolderRow("${t.musicFolder} · ${t.sdCard}", iGreen, Icons.Rounded.SdCard) {
                prefs.addExcludedFolder("sd"); excluded.value = prefs.excludedFolders(); onRescan()
            }
        }
        folders.value.forEach { uri ->
            Divider(c)
            FolderRow(shortFolder(ctx, uri), iPurple, Icons.Rounded.Folder) {
                prefs.removeFolder(uri)
                // Al quitar una carpeta añadida se excluye su ruta real (o el
                // marcador «internal»/«sd» si coincide con la carpeta de música
                // por defecto, y así la fila correspondiente reaparece): sus
                // canciones dejan de aparecer en la biblioteca.
                val path = Library.fsPathOfFolderUri(ctx, uri)
                val marker = Library.defaultMusicDirs(ctx).firstOrNull { it.first == path }?.second
                if (marker != null) prefs.addExcludedFolder(marker) else path?.let { prefs.addExcludedFolder(it) }
                folders.value = prefs.folders()
                excluded.value = prefs.excludedFolders()
                onRescan()
            }
        }
        Divider(c)
        // Botón de ancho completo al final del grupo (diseño #65)
        Box(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(c.accent)
                .clickable(enabled = !scanning.value) { scanning.value = true }
                .padding(vertical = 11.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                if (scanning.value) t.scanning else t.scanNow,
                color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

/**
 * Hoja emergente de ajuste (tema, acento, batería…). El diálogo de
 * Compose vive en su propia ventana y re-proporciona la densidad base, así que
 * no hereda el escalado de la pantalla de ajustes: [scale] lo aplica aquí con
 * ScaledUi para poder agrandarlo desde «Escalado por pantalla → Submenús».
 */
@Composable
private fun Sheet(
    title: String,
    scale: Float = 1f,
    onDismiss: () -> Unit,
    content: @Composable () -> Unit,
) {
    val c = LocalColors.current
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f))
                .clickable(onClick = onDismiss),
            contentAlignment = Alignment.Center,
        ) {
            ScaledUi(scale) {
                Column(
                    Modifier
                        .width(250.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(c.surface)
                        .clickable(
                            indication = null,
                            interactionSource = remember { MutableInteractionSource() },
                        ) {}
                        .padding(12.dp),
                ) {
                    Text(title, color = c.text, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 4.dp, bottom = 10.dp))
                    content()
                }
            }
        }
    }
}

@Composable
private fun MenuOption(label: String, selected: Boolean, detail: String? = null, onSelect: () -> Unit) {
    val c = LocalColors.current
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onSelect).padding(horizontal = 10.dp, vertical = 9.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = c.text, fontSize = 13.sp, modifier = Modifier.weight(1f))
            if (selected) Icon(Icons.Rounded.Check, null, tint = c.accent, modifier = Modifier.size(16.dp))
        }
        if (detail != null) {
            Spacer(Modifier.height(2.dp))
            Text(detail, color = c.textDim, fontSize = 10.sp)
        }
    }
}

@Composable
private fun AccentDot(accent: Accent, active: Boolean, onClick: () -> Unit) {
    val c = LocalColors.current
    val t = LocalStrings.current
    val brush = if (accent == Accent.DINAMICO) {
        Brush.sweepGradient(
            listOf(
                Color(0xFFF7764A), Color(0xFFE6C229), Color(0xFF54CBC0), Color(0xFF4A9DF7),
                Color(0xFF8B78FF), Color(0xFFC74AE0), Color(0xFFF74A76), Color(0xFFF7764A),
            )
        )
    } else Brush.linearGradient(listOf(Color(accent.hex), Color(accent.hex)))
    Column(
        Modifier.width(48.dp).clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(38.dp).clip(CircleShape).background(brush)
                .border(if (active) 2.dp else 0.dp, Color.White, CircleShape),
        )
        Spacer(Modifier.height(5.dp))
        Text(
            t.accentNames[accent] ?: accent.name,
            color = if (active) c.text else c.textDim,
            fontSize = 10.sp, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun GroupLabel(text: String) {
    val c = LocalColors.current
    Text(
        text.uppercase(), color = c.textDim, fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(start = 8.dp, top = 16.dp, bottom = 6.dp),
        letterSpacing = 0.6.sp,
    )
}

@Composable
private fun Group(content: @Composable ColumnScope.() -> Unit) {
    val c = LocalColors.current
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(c.surface),
        content = content,
    )
}

private typealias ColumnScope = androidx.compose.foundation.layout.ColumnScope

@Composable
private fun StorageChart(info: StorageInfo) {
    val c = LocalColors.current
    val t = LocalStrings.current
    val used = info.totalBytes - info.freeBytes
    val frac = (used.toFloat() / info.totalBytes.coerceAtLeast(1)).coerceIn(0.02f, 1f)
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text(if (info.removable) t.sdCard else t.internalStorage, color = c.textDim, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.4.sp)
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)).background(c.surface2)) {
            Box(Modifier.weight(frac).fillMaxSize().background(c.accent))
            Box(Modifier.weight(1f - frac).fillMaxSize())
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Dot(c.accent)
            Text("${fmtGb(used)} ${t.gbUsed}", color = c.textDim, fontSize = 12.sp, maxLines = 1)
            Spacer(Modifier.weight(1f))
            Text("${fmtGb(info.totalBytes)} ${t.gbTotal}", color = c.textDim, fontSize = 12.sp, maxLines = 1)
        }
    }
}

@Composable
private fun FolderRow(label: String, iconBg: Color, icon: ImageVector, onRemove: () -> Unit) {
    val c = LocalColors.current
    val t = LocalStrings.current
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(30.dp).clip(RoundedCornerShape(8.dp)).background(iconBg), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = Color.White, modifier = Modifier.size(17.dp))
        }
        Spacer(Modifier.width(12.dp))
        Text(label, color = c.text, fontSize = 13.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Box(
            Modifier.size(30.dp).clip(RoundedCornerShape(8.dp))
                .background(Color(0x1FFF6B6B)).clickable { onRemove() },
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Rounded.Delete, t.delete, tint = Color(0xFFFF6B6B), modifier = Modifier.size(16.dp)) }
    }
}

/** Menú de depuración: escalado por pantalla y de submenús, en %. */
@Composable
fun DebugScaleDialog(
    playerScale: Float,
    libraryScale: Float,
    settingsScale: Float,
    menuScale: Float,
    onPlayer: (Float) -> Unit,
    onLibrary: (Float) -> Unit,
    onSettings: (Float) -> Unit,
    onMenu: (Float) -> Unit,
    onClose: () -> Unit,
) {
    val c = LocalColors.current
    val t = LocalStrings.current
    Dialog(onDismissRequest = onClose) {
        // Este diálogo también se escala con «Submenús»: al tocar esa fila se
        // redimensiona en vivo, que sirve de previsualización.
        ScaledUi(menuScale) {
            Column(
                Modifier
                    .fillMaxWidth(0.92f)
                    .verticalScroll(rememberScrollState())
                    .clip(RoundedCornerShape(16.dp))
                    .background(c.surface)
                    .padding(16.dp),
            ) {
                Text(t.screenScaling, color = c.text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                Text(t.screenScalingDesc, color = c.textDim, fontSize = 11.sp)
                Spacer(Modifier.height(10.dp))
                ScaleRow(t.scalePlayer, playerScale, onPlayer)
                ScaleRow(t.scaleLibrary, libraryScale, onLibrary)
                ScaleRow(t.scaleSettings, settingsScale, onSettings)
                ScaleRow(t.scaleMenus, menuScale, onMenu)
                Spacer(Modifier.height(12.dp))
                Box(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(c.accent)
                        .clickable(onClick = onClose).padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) { Text(t.close, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
            }
        }
    }
}

@Composable
private fun ScaleRow(label: String, value: Float, onChange: (Float) -> Unit) {
    val c = LocalColors.current
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = c.text, fontSize = 14.sp, modifier = Modifier.weight(1f))
        StepBtn(Icons.Rounded.Remove, value > 0.5f) { onChange((value - 0.1f).coerceIn(0.5f, 2f)) }
        Text(
            // roundToInt: los pasos de ±0.1 en float acumulan deriva (1.5 →
            // 1.4999999) y toInt() truncaba «150 %» a «149 %».
            "${(value * 100).roundToInt()}%", color = c.text, fontSize = 14.sp,
            modifier = Modifier.width(52.dp), textAlign = TextAlign.Center,
        )
        StepBtn(Icons.Rounded.Add, value < 2f) { onChange((value + 0.1f).coerceIn(0.5f, 2f)) }
    }
}

/**
 * Menú de depuración: aceleración progresiva de la rueda en las listas de la
 * biblioteca (canciones, artistas, géneros, playlists). Al girar sin pausa, los
 * clics consecutivos recorren más filas por paso, del estilo iPod; todo es
 * configurable para poder probar qué ajuste gusta más.
 */
@Composable
fun DebugWheelDialog(
    cfg: WheelAccelConfig,
    menuScale: Float,
    onChange: (WheelAccelConfig) -> Unit,
    onClose: () -> Unit,
) {
    val c = LocalColors.current
    val t = LocalStrings.current
    Dialog(onDismissRequest = onClose) {
        ScaledUi(menuScale) {
            Column(
                Modifier
                    .fillMaxWidth(0.92f)
                    .verticalScroll(rememberScrollState())
                    .clip(RoundedCornerShape(16.dp))
                    .background(c.surface)
                    .padding(16.dp),
            ) {
                Text(t.wheelAcceleration, color = c.text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                Text(cfg.hint(t), color = c.textDim, fontSize = 11.sp)
                Spacer(Modifier.height(8.dp))
                SwitchRow(
                    label = t.acceleration, iconBg = iPurple,
                    icon = { Icon(Icons.Rounded.Speed, null, tint = Color.White, modifier = Modifier.size(17.dp)) },
                    checked = cfg.enabled,
                    onChange = { onChange(cfg.copy(enabled = it)) },
                )
                Spacer(Modifier.height(6.dp))
                // Con la aceleración apagada los ajustes quedan atenuados, pero se
                // pueden preconfigurar antes de activarla.
                Column(Modifier.alpha(if (cfg.enabled) 1f else 0.45f)) {
                    Text(
                        t.wheelMode, color = c.textDim, fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.4.sp, modifier = Modifier.padding(bottom = 6.dp),
                    )
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(c.surface2).padding(2.dp),
                    ) {
                        WheelAccelMode.entries.forEach { m ->
                            val active = m == cfg.mode
                            Box(
                                Modifier.weight(1f)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (active) c.accent else Color.Transparent)
                                    .clickable { onChange(cfg.copy(mode = m)) }
                                    .padding(vertical = 6.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    t.wheelModeLabels[m] ?: m.name, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                                    color = if (active) Color.White else c.textDim, maxLines = 1,
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    if (cfg.mode == WheelAccelMode.TIME) {
                        StepRow(
                            t.wheelThreshold, "${cfg.thresholdMs} ms",
                            canMinus = cfg.thresholdMs > 200, canPlus = cfg.thresholdMs < 3000,
                            onMinus = { onChange(cfg.copy(thresholdMs = cfg.thresholdMs - 100)) },
                            onPlus = { onChange(cfg.copy(thresholdMs = cfg.thresholdMs + 100)) },
                        )
                    } else {
                        StepRow(
                            t.wheelThreshold, "${cfg.thresholdClicks} ${t.wheelClicks}",
                            canMinus = cfg.thresholdClicks > 2, canPlus = cfg.thresholdClicks < 20,
                            onMinus = { onChange(cfg.copy(thresholdClicks = cfg.thresholdClicks - 1)) },
                            onPlus = { onChange(cfg.copy(thresholdClicks = cfg.thresholdClicks + 1)) },
                        )
                    }
                    StepRow(
                        t.wheelIncrement, "+${cfg.stepPct} %",
                        canMinus = cfg.stepPct > 25, canPlus = cfg.stepPct < 200,
                        onMinus = { onChange(cfg.copy(stepPct = cfg.stepPct - 25)) },
                        onPlus = { onChange(cfg.copy(stepPct = cfg.stepPct + 25)) },
                    )
                    StepRow(
                        t.wheelMax, "${cfg.maxMult}×",
                        canMinus = cfg.maxMult > 2, canPlus = cfg.maxMult < 8,
                        onMinus = { onChange(cfg.copy(maxMult = cfg.maxMult - 1)) },
                        onPlus = { onChange(cfg.copy(maxMult = cfg.maxMult + 1)) },
                    )
                }
                Spacer(Modifier.height(12.dp))
                Box(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(c.accent)
                        .clickable(onClick = onClose).padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) { Text(t.close, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
            }
        }
    }
}

/** Fila de ajuste con botones − / + y el valor en el centro (como [ScaleRow]). */
@Composable
private fun StepRow(
    label: String,
    value: String,
    canMinus: Boolean,
    canPlus: Boolean,
    onMinus: () -> Unit,
    onPlus: () -> Unit,
) {
    val c = LocalColors.current
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = c.text, fontSize = 13.sp, modifier = Modifier.weight(1f))
        StepBtn(Icons.Rounded.Remove, canMinus, onMinus)
        Text(
            value, color = c.text, fontSize = 13.sp,
            modifier = Modifier.width(86.dp), textAlign = TextAlign.Center,
        )
        StepBtn(Icons.Rounded.Add, canPlus, onPlus)
    }
}

@Composable
private fun StepBtn(icon: ImageVector, enabled: Boolean, onClick: () -> Unit) {
    val c = LocalColors.current
    Box(
        Modifier.size(30.dp).clip(RoundedCornerShape(8.dp))
            .background(if (enabled) c.surface2 else c.surface2.copy(alpha = 0.4f))
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, null, tint = if (enabled) c.text else c.textDim, modifier = Modifier.size(16.dp)) }
}

@Composable
private fun SwitchRow(
    label: String,
    icon: @Composable () -> Unit,
    iconBg: Color,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    val c = LocalColors.current
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(30.dp).clip(RoundedCornerShape(8.dp)).background(iconBg), contentAlignment = Alignment.Center) { icon() }
        Spacer(Modifier.width(12.dp))
        Text(label, color = c.text, fontSize = 14.sp, modifier = Modifier.weight(1f))
        Box(
            Modifier.width(46.dp).height(26.dp).clip(RoundedCornerShape(13.dp))
                .background(if (checked) c.ok else c.surface2)
                .clickable { onChange(!checked) },
            contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart,
        ) {
            Box(Modifier.padding(3.dp).size(20.dp).clip(CircleShape).background(Color.White))
        }
    }
}

@Composable
private fun Row(
    label: String,
    value: String,
    icon: @Composable () -> Unit,
    iconBg: Color,
    valueOk: Boolean = false,
    onClick: (() -> Unit)? = null,
    showChevron: Boolean = true,
) {
    val c = LocalColors.current
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(30.dp).clip(RoundedCornerShape(8.dp)).background(iconBg),
            contentAlignment = Alignment.Center,
        ) { icon() }
        Spacer(Modifier.width(12.dp))
        Text(label, color = c.text, fontSize = 14.sp, modifier = Modifier.weight(1f))
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (valueOk) {
                Icon(Icons.Rounded.Check, null, tint = c.ok, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(4.dp))
            }
            Text(value, color = if (valueOk) c.ok else c.textDim, fontSize = 13.sp, fontWeight = if (valueOk) FontWeight.SemiBold else FontWeight.Normal)
        }
        if (onClick != null && showChevron) {
            Spacer(Modifier.width(6.dp))
            Text("›", color = c.textDim, fontSize = 18.sp)
        }
    }
}

/**
 * Nombre legible de una carpeta añadida: la última sección de su ruta real
 * resuelta («/storage/emulated/0/Music» → «Music») en vez del id de documento
 * del URI SAF («primary:Music»). Si la URI no se puede resolver (proveedor
 * ajeno al almacenamiento externo), se cae al último segmento del URI.
 */
private fun shortFolder(ctx: Context, uri: String): String {
    val real = Library.fsPathOfFolderUri(ctx, uri)
    val name = real?.substringAfterLast('/') ?: uri.substringAfterLast('/').replace("%20", " ")
    return name.ifBlank { uri }
}

@Composable
private fun Dot(color: Color) {
    Box(Modifier.size(8.dp).clip(CircleShape).background(color))
    Spacer(Modifier.width(6.dp))
}

@Composable
private fun Divider(c: com.f20pro_mp.player.ui.F20proMpColors) {
    Box(Modifier.fillMaxWidth().height(1.dp).background(c.surface2))
}
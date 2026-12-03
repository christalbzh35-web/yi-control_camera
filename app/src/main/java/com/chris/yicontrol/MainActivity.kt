package com.chris.yicontrol

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ---------------------------------------------------------------------------
// Thème : clair ou sombre selon le réglage du téléphone
// ---------------------------------------------------------------------------
private val LightColors = lightColorScheme(
    primary = Color(0xFF0B5FA5), onPrimary = Color.White,
    primaryContainer = Color(0xFFD3E4FF), onPrimaryContainer = Color(0xFF001C38),
    secondary = Color(0xFF00696B), onSecondary = Color.White,
    secondaryContainer = Color(0xFFB4ECEE), onSecondaryContainer = Color(0xFF002021),
    background = Color(0xFFF6F8FB), onBackground = Color(0xFF181C20),
    surface = Color(0xFFF6F8FB), onSurface = Color(0xFF181C20),
    surfaceVariant = Color(0xFFDFE3EB), onSurfaceVariant = Color(0xFF42474E),
    outline = Color(0xFF72777F),
    error = Color(0xFFBA1A1A), onError = Color.White
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFA2C9FF), onPrimary = Color(0xFF00315A),
    primaryContainer = Color(0xFF00487F), onPrimaryContainer = Color(0xFFD3E4FF),
    secondary = Color(0xFF8CD0D2), onSecondary = Color(0xFF003738),
    secondaryContainer = Color(0xFF004F51), onSecondaryContainer = Color(0xFFB4ECEE),
    background = Color(0xFF101417), onBackground = Color(0xFFE0E3E8),
    surface = Color(0xFF101417), onSurface = Color(0xFFE0E3E8),
    surfaceVariant = Color(0xFF42474E), onSurfaceVariant = Color(0xFFC2C7CF),
    outline = Color(0xFF8C9199),
    error = Color(0xFFFFB4AB), onError = Color(0xFF690005)
)

@Composable
private fun YiTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val scheme = if (dark) DarkColors else LightColors
    val view = LocalView.current
    SideEffect {
        val w = (view.context as android.app.Activity).window
        w.statusBarColor = scheme.background.toArgb()
        w.navigationBarColor = scheme.background.toArgb()
        WindowCompat.getInsetsController(w, view).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

// ---------------------------------------------------------------------------
// Mise en forme des valeurs renvoyées par la caméra
// ---------------------------------------------------------------------------
private fun prettyVideo(s: String): String {
    val m = Regex("""(\d+)x(\d+)\s+(\d+)P\s+(\d+:\d+)(\s+super)?""").matchEntire(s.trim()) ?: return s
    val (w, h, fps, ratio, sup) = m.destructured
    return "$w×$h · $fps i/s · $ratio" + (if (sup.isNotBlank()) " · super" else "")
}

private fun prettyPhoto(s: String): String {
    val champ = when {
        s.endsWith("fov:w") -> " · champ large"
        s.endsWith("fov:m") -> " · champ moyen"
        else -> ""
    }
    val base = s.replace(Regex("""\s*fov:[a-z]\s*$"""), "").trim()
    return base.replace("x", "×") + champ
}

private fun fovLabel(v: String) = when (v) {
    "wide" -> "Large"
    "medium" -> "Moyen"
    "narrow" -> "Étroit"
    else -> v
}

private fun mmss(s: Int) = "%02d:%02d".format(s / 60, s % 60)

// ---------------------------------------------------------------------------
// Petits éléments d'interface réutilisables
// ---------------------------------------------------------------------------
@Composable
private fun Pill(text: String, container: Color, content: Color) {
    Surface(color = container, contentColor = content, shape = RoundedCornerShape(50)) {
        Text(text, Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
            style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun SectionCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            content()
        }
    }
}

@Composable
private fun SettingRow(title: String, value: String, enabled: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.bodyLarge)
        }
        Text("Changer", style = MaterialTheme.typography.labelLarge,
            color = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline)
    }
}

@Composable
private fun ChoiceDialog(
    title: String, options: List<String>, current: String?,
    label: (String) -> String, onPick: (String) -> Unit, onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Fermer") } },
        title = { Text(title) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                options.forEach { o ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onPick(o) }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = o == current, onClick = { onPick(o) })
                        Text(label(o), Modifier.padding(start = 8.dp))
                    }
                }
            }
        }
    )
}

// ---------------------------------------------------------------------------
// Activité
// ---------------------------------------------------------------------------
class MainActivity : ComponentActivity() {
    private val cam = CameraClient()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent {
            YiTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { Screen() }
            }
        }
    }

    override fun onDestroy() { cam.close(); super.onDestroy() }

    @Composable
    fun PreviewBox(p: ExoPlayer, modifier: Modifier) {
        AndroidView(
            factory = { PlayerView(it).apply { useController = false; player = p } },
            update = { it.player = p },
            modifier = modifier)
    }

    @Composable
    fun Screen() {
        val ctx = LocalContext.current
        val scope = rememberCoroutineScope()
        val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
        var status by remember { mutableStateOf("Connectez le téléphone au WiFi de la caméra, puis appuyez sur Connecter.") }
        var connected by remember { mutableStateOf(false) }
        var recording by remember { mutableStateOf(false) }
        var recSeconds by remember { mutableStateOf(0) }
        var files by remember { mutableStateOf(listOf<String>()) }
        var info by remember { mutableStateOf("") }
        var photo by remember { mutableStateOf<Bitmap?>(null) }
        var player by remember { mutableStateOf<ExoPlayer?>(null) }
        var battery by remember { mutableStateOf<Int?>(null) }
        var all by remember { mutableStateOf(mapOf<String, String>()) }
        var optVideo by remember { mutableStateOf(listOf<String>()) }
        var optPhoto by remember { mutableStateOf(listOf<String>()) }
        var optFov by remember { mutableStateOf(listOf<String>()) }
        var dialog by remember { mutableStateOf<String?>(null) }

        fun run(label: String, block: suspend () -> Unit) = scope.launch {
            status = "$label…"
            try {
                withContext(Dispatchers.IO) { block() }
                cam.battery?.let { battery = it }
                status = "$label : OK"
            } catch (e: Exception) { status = "$label : erreur (${e.message})" }
        }

        fun stopPlayer() { player?.release(); player = null }
        fun startPlayer() {
            stopPlayer()
            player = ExoPlayer.Builder(ctx).build().apply {
                setMediaSource(RtspMediaSource.Factory().setTimeoutMs(8000)
                    .createMediaSource(MediaItem.fromUri(CameraClient.RTSP)))
                addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) {
                        status = "Aperçu : erreur ${error.errorCodeName} ${error.cause?.message ?: ""}"
                    }
                    override fun onPlaybackStateChanged(state: Int) {
                        if (state == Player.STATE_READY) status = "Aperçu en cours"
                    }
                })
                prepare(); playWhenReady = true
            }
        }
        DisposableEffect(Unit) { onDispose { player?.release() } }

        LaunchedEffect(recording) {
            recSeconds = 0
            while (recording) { delay(1000); recSeconds++ }
        }

        // Relit les réglages et les options autorisées (à appeler hors du fil principal).
        suspend fun refresh() {
            val m = cam.readAll()
            all = m
            optVideo = cam.optionsOf("video_resolution")
            optPhoto = cam.optionsOf("photo_size")
            optFov = if (m.containsKey("fov")) cam.optionsOf("fov") else emptyList()
            recording = m["app_status"] == "record"
        }

        // Change un réglage, vérifie que la caméra l'a bien pris, puis relit les options.
        fun applySetting(label: String, key: String, value: String) = run(label) {
            cam.setSetting(key, value)
            withContext(Dispatchers.Main) { stopPlayer() }   // l'aperçu est à relancer après un changement
            refresh()
            if (all[key] != value) throw Exception("la caméra indique « ${all[key]} »")
        }

        // ---------------- Boutons de prise de vue ----------------
        @Composable
        fun ShutterButton() {
            Button(
                onClick = {
                    run("Photo") {
                        val p = cam.takePhoto() ?: throw Exception("photo déclenchée, mais chemin non reçu")
                        val b = cam.fetchBytes(p)
                        photo = BitmapFactory.decodeByteArray(b, 0, b.size,
                            BitmapFactory.Options().apply { inSampleSize = 4 })
                    }
                },
                modifier = Modifier.size(84.dp), shape = CircleShape, contentPadding = PaddingValues(0.dp)
            ) { Text("Photo", fontWeight = FontWeight.Bold) }
        }

        @Composable
        fun VideoButton() {
            Button(
                onClick = {
                    run(if (recording) "Arrêt vidéo" else "Début vidéo") {
                        if (recording) cam.stopRecording() else cam.startRecording()
                        recording = !recording
                    }
                },
                modifier = Modifier.size(64.dp), shape = CircleShape, contentPadding = PaddingValues(0.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (recording) Color(0xFFD32F2F) else MaterialTheme.colorScheme.secondary,
                    contentColor = Color.White)
            ) { Text(if (recording) "Stop" else "Vidéo", fontSize = 13.sp) }
        }

        @Composable
        fun PreviewToggle() {
            OutlinedButton(
                onClick = {
                    if (player == null) run("Aperçu") {
                        try { cam.startPreview() } catch (e: Exception) { status = "Aperçu : commande ignorée (${e.message})" }
                        Thread.sleep(1500)
                        withContext(Dispatchers.Main) { startPlayer() }
                    } else stopPlayer()
                },
                modifier = Modifier.size(64.dp), shape = CircleShape, contentPadding = PaddingValues(0.dp)
            ) { Text(if (player != null) "Masquer" else "Aperçu", fontSize = 12.sp) }
        }

        @Composable
        fun RecPill() {
            if (recording) Pill("● REC ${mmss(recSeconds)}", Color(0xFFD32F2F), Color.White)
        }

        // ---------------- Panneau « Image » ----------------
        @Composable
        fun ImagePanel() {
            val dewarpOff = all["dewarp_support_status"] == "off"
            SectionCard("Image") {
                if (optVideo.isNotEmpty()) {
                    SettingRow("Résolution vidéo", prettyVideo(all["video_resolution"] ?: "—"), !recording) { dialog = "video" }
                }
                if (optPhoto.isNotEmpty()) {
                    SettingRow("Taille de photo", prettyPhoto(all["photo_size"] ?: "—"), !recording) { dialog = "photo" }
                }
                if (all.containsKey("fov")) {
                    Text("Largeur de plan (vidéo)", style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
                    val known = listOf("wide", "medium", "narrow")
                    val choices = known + optFov.filter { it !in known }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        choices.forEach { v ->
                            val ok = v in optFov && !recording
                            if (all["fov"] == v) {
                                FilledTonalButton(onClick = {}, enabled = ok, modifier = Modifier.weight(1f),
                                    contentPadding = PaddingValues(horizontal = 4.dp)) { Text(fovLabel(v)) }
                            } else {
                                OutlinedButton(onClick = { applySetting("Largeur de plan", "fov", v) }, enabled = ok,
                                    modifier = Modifier.weight(1f),
                                    contentPadding = PaddingValues(horizontal = 4.dp)) { Text(fovLabel(v)) }
                            }
                        }
                    }
                    if (choices.any { it !in optFov }) {
                        Text("Moyen et étroit ne sont proposés qu'à certaines résolutions (par exemple 1080p à 30 ou 60 i/s). " +
                            "Changez d'abord la résolution.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Correction fish-eye", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            if (dewarpOff) "Non disponible avec les réglages actuels (signalé par la caméra)"
                            else "Redresse l'image grand-angle",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(
                        checked = all["warp_enable"] == "on", enabled = !recording,
                        onCheckedChange = { want ->
                            applySetting("Correction fish-eye", "warp_enable", if (want) "on" else "off")
                        })
                }
            }
        }

        when (dialog) {
            "video" -> ChoiceDialog("Résolution vidéo", optVideo, all["video_resolution"],
                { prettyVideo(it) }, { v -> dialog = null; applySetting("Résolution vidéo", "video_resolution", v) },
                { dialog = null })
            "photo" -> ChoiceDialog("Taille de photo", optPhoto, all["photo_size"],
                { prettyPhoto(it) }, { v -> dialog = null; applySetting("Taille de photo", "photo_size", v) },
                { dialog = null })
            else -> {}
        }

        val p = player
        if (landscape && connected && p != null) {
            Row(Modifier.fillMaxSize().systemBarsPadding().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PreviewBox(p, Modifier.weight(1f).fillMaxHeight())
                Column(Modifier.width(170.dp).verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    RecPill()
                    battery?.let { Pill("Batterie $it %", MaterialTheme.colorScheme.secondaryContainer,
                        MaterialTheme.colorScheme.onSecondaryContainer) }
                    ShutterButton()
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { VideoButton(); PreviewToggle() }
                    Text(status, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else {
            Column(
                Modifier.fillMaxSize().systemBarsPadding().padding(16.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // En-tête
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Yi Control", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                        Text(if (connected) "Caméra connectée" else "Non connectée",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    FilledTonalButton(onClick = {
                        run("Connexion") {
                            if (!CameraClient.bindToWifi(ctx)) throw Exception("WiFi introuvable")
                            cam.connect(); connected = true
                            try { cam.syncClock() } catch (_: Exception) {}
                            refresh()
                            battery = cam.readBattery()
                        }
                    }) { Text(if (connected) "Reconnecter" else "Connecter") }
                }

                if (connected) {
                    // Pastilles d'état
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        RecPill()
                        battery?.let { Pill("Batterie $it %", MaterialTheme.colorScheme.secondaryContainer,
                            MaterialTheme.colorScheme.onSecondaryContainer) }
                        if (all["sd_card_status"] == "insert") Pill("Carte SD",
                            MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer)
                    }

                    // Aperçu
                    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = Color.Black)) {
                        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f), contentAlignment = Alignment.Center) {
                            if (p != null) PreviewBox(p, Modifier.fillMaxSize())
                            else Text("Aperçu masqué", color = Color.White.copy(alpha = 0.7f))
                        }
                    }

                    // Déclenchement
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically) {
                        PreviewToggle(); ShutterButton(); VideoButton()
                    }
                }

                Text(status, style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)

                if (connected) {
                    ImagePanel()

                    photo?.let { bmp ->
                        SectionCard("Dernière photo") {
                            Image(bitmap = bmp.asImageBitmap(), contentDescription = "Dernière photo",
                                modifier = Modifier.fillMaxWidth().heightIn(max = 300.dp).clip(RoundedCornerShape(12.dp)))
                            OutlinedButton(onClick = {
                                run("Sauvegarde") { cam.download(ctx, cam.lastPhotoPath!!) }
                            }) { Text("Enregistrer (Téléchargements/YiControl)") }
                        }
                    }

                    SectionCard("Fichiers de la caméra") {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { run("Liste des fichiers") { files = cam.listFiles() } }) { Text("Galerie") }
                            OutlinedButton(onClick = { run("Diagnostic") { info = cam.diagnostic() } }) { Text("Diagnostic") }
                        }
                        if (files.isNotEmpty()) Text("${files.size} fichiers (récents en premier)",
                            style = MaterialTheme.typography.bodyMedium)
                        files.forEach { f ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically) {
                                Text(f.removePrefix("/DCIM/"), Modifier.weight(1f))
                                TextButton(onClick = { run("Téléchargement") { cam.download(ctx, f) } }) { Text("Télécharger") }
                            }
                        }
                        if (info.isNotEmpty()) SelectionContainer { Text(info, fontSize = 10.sp) }
                    }
                }
            }
        }
    }
}

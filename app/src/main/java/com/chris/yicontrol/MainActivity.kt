package com.chris.yicontrol

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Yi 4K : le champ de vision photo est lié à la taille de la photo (options lues sur la caméra).
private const val PHOTO_LARGE = "12MP (4000x3000 4:3) fov:w"
private const val PHOTO_MOYEN = "7MP (3008x2256 4:3) fov:m"

class MainActivity : ComponentActivity() {
    private val cam = CameraClient()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent { MaterialTheme { Screen() } }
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
        var files by remember { mutableStateOf(listOf<String>()) }
        var info by remember { mutableStateOf("") }
        var photo by remember { mutableStateOf<Bitmap?>(null) }
        var warp by remember { mutableStateOf<Boolean?>(null) }
        var hasFov by remember { mutableStateOf(false) }
        var photoSize by remember { mutableStateOf<String?>(null) }
        var player by remember { mutableStateOf<ExoPlayer?>(null) }

        fun run(label: String, block: suspend () -> Unit) = scope.launch {
            status = "$label…"
            try { withContext(Dispatchers.IO) { block() }; status = "$label : OK" }
            catch (e: Exception) { status = "$label : erreur (${e.message})" }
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

        @Composable
        fun CaptureButtons() {
            Button(onClick = {
                run("Photo") {
                    val p = cam.takePhoto() ?: throw Exception("photo déclenchée, mais chemin non reçu")
                    val b = cam.fetchBytes(p)
                    photo = BitmapFactory.decodeByteArray(b, 0, b.size, BitmapFactory.Options().apply { inSampleSize = 4 })
                }
            }) { Text("Photo") }
            Button(onClick = {
                run(if (recording) "Arrêt vidéo" else "Début vidéo") {
                    if (recording) cam.stopRecording() else cam.startRecording()
                    recording = !recording
                }
            }) { Text(if (recording) "Stop" else "Vidéo") }
            OutlinedButton(onClick = {
                if (player == null) run("Aperçu") {
                    try { cam.startPreview() } catch (e: Exception) { status = "Aperçu : commande ignorée (${e.message})" }
                    Thread.sleep(1500)
                    withContext(Dispatchers.Main) { startPlayer() }
                } else stopPlayer()
            }) { Text(if (player != null) "Masquer" else "Aperçu") }
        }

        @Composable
        fun WarpSwitch() {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Correction fish-eye", Modifier.weight(1f))
                Switch(checked = warp == true, onCheckedChange = { want ->
                    run("Correction fish-eye") {
                        cam.setSetting("warp_enable", if (want) "on" else "off")
                        val now = cam.getSetting("warp_enable") == "on"
                        warp = now
                        if (now != want) throw Exception("la caméra indique encore « ${if (now) "on" else "off"} »")
                    }
                })
            }
        }

        @Composable
        fun FovButton() {
            if (hasFov) {
                val moyen = photoSize?.endsWith("fov:m") == true
                OutlinedButton(onClick = {
                    run("Champ de vision photo") {
                        val cible = if (moyen) PHOTO_LARGE else PHOTO_MOYEN
                        cam.setSetting("photo_size", cible)
                        photoSize = cam.readAll()["photo_size"]
                        if (photoSize != cible) throw Exception("la caméra indique « $photoSize »")
                    }
                }, Modifier.fillMaxWidth()) {
                    Text("Photo : champ " + (if (moyen) "moyen (7 MP)" else "large (12 MP)"))
                }
            }
        }

        val p = player
        if (landscape && connected && p != null) {
            Row(Modifier.fillMaxSize().systemBarsPadding().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PreviewBox(p, Modifier.weight(1f).fillMaxHeight())
                Column(Modifier.width(170.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(status, fontSize = 12.sp)
                    CaptureButtons()
                    WarpSwitch()
                    FovButton()
                }
            }
        } else {
            Column(Modifier.fillMaxSize().systemBarsPadding().padding(12.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Yi Control", style = MaterialTheme.typography.headlineSmall)
                Text(status, style = MaterialTheme.typography.bodyMedium)
                Button(onClick = {
                    run("Connexion") {
                        if (!CameraClient.bindToWifi(ctx)) throw Exception("WiFi introuvable")
                        cam.connect(); connected = true
                        try { cam.syncClock() } catch (_: Exception) {}
                        val all = cam.readAll()
                        warp = all["warp_enable"] == "on"
                        hasFov = all.containsKey("fov")
                        photoSize = all["photo_size"]
                    }
                }, Modifier.fillMaxWidth()) { Text(if (connected) "Reconnecter" else "Connecter") }

                if (connected) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { CaptureButtons() }
                    if (p != null) PreviewBox(p, Modifier.fillMaxWidth().aspectRatio(16f / 9f))
                    WarpSwitch()
                    FovButton()
                    photo?.let { bmp ->
                        Image(bitmap = bmp.asImageBitmap(), contentDescription = "Dernière photo",
                            modifier = Modifier.fillMaxWidth().heightIn(max = 300.dp))
                        OutlinedButton(onClick = {
                            run("Sauvegarde") { cam.download(ctx, cam.lastPhotoPath!!) }
                        }) { Text("Enregistrer cette photo (Téléchargements/YiControl)") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { run("Liste des fichiers") { files = cam.listFiles() } }) { Text("Galerie") }
                        OutlinedButton(onClick = { run("Diagnostic") { info = cam.diagnostic() } }) { Text("Diagnostic") }
                    }
                    if (info.isNotEmpty()) SelectionContainer { Text(info, fontSize = 10.sp) }
                    if (files.isNotEmpty()) Text("${files.size} fichiers (récents en premier)")
                    files.forEach { f ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(f.removePrefix("/DCIM/"), Modifier.weight(1f))
                            TextButton(onClick = { run("Téléchargement") { cam.download(ctx, f) } }) { Text("Télécharger") }
                        }
                    }
                }
            }
        }
    }
}

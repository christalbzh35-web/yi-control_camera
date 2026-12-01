package com.chris.yicontrol

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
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

class MainActivity : ComponentActivity() {
    private val cam = CameraClient()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { Screen() } }
    }

    override fun onDestroy() { cam.close(); super.onDestroy() }

    @Composable
    fun Screen() {
        val scope = rememberCoroutineScope()
        var status by remember { mutableStateOf("Connectez le téléphone au WiFi de la caméra, puis appuyez sur Connecter.") }
        var connected by remember { mutableStateOf(false) }
        var recording by remember { mutableStateOf(false) }
        var preview by remember { mutableStateOf(false) }
        var files by remember { mutableStateOf(listOf<String>()) }
        var info by remember { mutableStateOf("") }
        var photo by remember { mutableStateOf<Bitmap?>(null) }

        fun run(label: String, block: suspend () -> Unit) = scope.launch {
            status = "$label…"
            try { withContext(Dispatchers.IO) { block() }; status = "$label : OK" }
            catch (e: Exception) { status = "$label : erreur (${e.message})" }
        }

        Column(Modifier.fillMaxSize().systemBarsPadding().padding(12.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Yi Control", style = MaterialTheme.typography.headlineSmall)
            Text(status, style = MaterialTheme.typography.bodyMedium)

            Button(onClick = {
                run("Connexion") {
                    if (!CameraClient.bindToWifi(this@MainActivity)) throw Exception("WiFi introuvable")
                    cam.connect(); connected = true
                }
            }, Modifier.fillMaxWidth()) { Text(if (connected) "Reconnecter" else "Connecter") }

            if (connected) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        run("Photo") {
                            val p = cam.takePhoto() ?: throw Exception("photo déclenchée, mais chemin non reçu")
                            val b = cam.fetchBytes(p)
                            photo = BitmapFactory.decodeByteArray(b, 0, b.size,
                                BitmapFactory.Options().apply { inSampleSize = 4 })
                        }
                    }) { Text("Photo") }
                    Button(onClick = {
                        run(if (recording) "Arrêt vidéo" else "Début vidéo") {
                            if (recording) cam.stopRecording() else cam.startRecording()
                            recording = !recording
                        }
                    }) { Text(if (recording) "Stop" else "Vidéo") }
                    OutlinedButton(onClick = {
                        if (!preview) run("Aperçu") {
                            try { cam.startPreview() } catch (e: Exception) { status = "Aperçu : commande ignorée (${e.message})" }
                            Thread.sleep(1500); preview = true
                        } else preview = false
                    }) { Text(if (preview) "Masquer" else "Aperçu") }
                }
                if (preview) Preview { status = it }
                photo?.let { bmp ->
                    Image(bitmap = bmp.asImageBitmap(), contentDescription = "Dernière photo",
                        modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp))
                    OutlinedButton(onClick = {
                        run("Sauvegarde") { cam.download(this@MainActivity, cam.lastPhotoPath!!) }
                    }) { Text("Enregistrer cette photo (Téléchargements/YiControl)") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { run("Liste des fichiers") { files = cam.listFiles() } }) { Text("Galerie") }
                    OutlinedButton(onClick = { run("Diagnostic") { info = cam.diagnostic() } }) { Text("Diagnostic") }
                }
                if (info.isNotEmpty()) SelectionContainer { Text(info, fontSize = 10.sp) }
                if (files.isNotEmpty()) Text("${files.size} fichiers (récents en premier)")
                files.forEach { f ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(f.removePrefix("/DCIM/"), Modifier.weight(1f))
                        TextButton(onClick = { run("Téléchargement") { cam.download(this@MainActivity, f) } }) { Text("Télécharger") }
                    }
                }
            }
        }
    }

    @Composable
    fun Preview(onMessage: (String) -> Unit) {
        val ctx = androidx.compose.ui.platform.LocalContext.current
        val player = remember {
            ExoPlayer.Builder(ctx).build().apply {
                setMediaSource(RtspMediaSource.Factory().setTimeoutMs(8000)
                    .createMediaSource(MediaItem.fromUri(CameraClient.RTSP)))
                addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) {
                        onMessage("Aperçu : erreur ${error.errorCodeName} ${error.cause?.message ?: ""}")
                    }
                    override fun onPlaybackStateChanged(state: Int) {
                        if (state == Player.STATE_READY) onMessage("Aperçu en cours")
                    }
                })
                prepare(); playWhenReady = true
            }
        }
        DisposableEffect(Unit) { onDispose { player.release() } }
        AndroidView(factory = { PlayerView(it).apply { this.player = player; useController = false } },
            modifier = Modifier.fillMaxWidth().height(240.dp))
    }
}

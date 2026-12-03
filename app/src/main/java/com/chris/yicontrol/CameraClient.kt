package com.chris.yicontrol

import android.content.ContentValues
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Environment
import android.provider.MediaStore
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL

/** Protocole des caméras Yi (Ambarella) : JSON sur TCP 7878, fichiers en HTTP. */
class CameraClient {
    companion object {
        const val IP = "192.168.42.1"
        const val RTSP = "rtsp://$IP/live"
        const val GET_SETTINGS = 3
        const val START_SESSION = 257
        const val TAKE_PHOTO = 769
        const val REC_START = 513
        const val REC_STOP = 514
        const val VIEWFINDER = 259
        val EXT = setOf("jpg", "jpeg", "mp4", "mov", "avi")

        fun bindToWifi(ctx: Context): Boolean {
            val cm = ctx.getSystemService(ConnectivityManager::class.java)
            val net = cm.allNetworks.firstOrNull {
                cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            } ?: return false
            return cm.bindProcessToNetwork(net)
        }
    }

    private var socket: Socket? = null
    private var token = 0
    var lastPhotoPath: String? = null

    /** Niveau de batterie en %, mis à jour par les évènements de la caméra (null = inconnu). */
    @Volatile var battery: Int? = null

    fun connect() {
        close()
        val s = Socket()
        s.connect(InetSocketAddress(IP, 7878), 4000)
        s.soTimeout = 6000
        socket = s
        token = 0
        val r = cmd(START_SESSION)
        if (r.optInt("rval", -1) != 0) throw IOException("Session refusée : $r")
        token = r.getInt("param")
    }

    fun close() { try { socket?.close() } catch (_: Exception) {}; socket = null }

    private fun readJson(): JSONObject {
        val inp = socket!!.getInputStream()
        val sb = StringBuilder(); var depth = 0
        while (true) {
            val c = inp.read()
            if (c < 0) throw IOException("Connexion fermée")
            sb.append(c.toChar())
            if (c == '{'.code) depth++
            else if (c == '}'.code && --depth == 0) return JSONObject(sb.toString()).also { noteEvent(it) }
        }
    }

    /** Évènements spontanés de la caméra : {"msg_id":7,"type":"battery","param":"87"}. */
    private fun noteEvent(r: JSONObject) {
        if (r.optInt("msg_id") == 7 && r.optString("type") in setOf("battery", "adapter")) {
            r.optString("param").toIntOrNull()?.let { battery = it }
        }
    }

    private fun write(id: Int, param: String?) {
        val m = JSONObject().put("msg_id", id).put("token", token)
        if (param != null) m.put("param", param)
        socket!!.getOutputStream().apply { write(m.toString().toByteArray()); flush() }
    }

    @Synchronized
    fun cmd(id: Int, param: String? = null): JSONObject {
        write(id, param)
        while (true) {
            val r = readJson()
            if (r.optInt("msg_id") == id) return r
        }
    }

    /** Déclenche la photo et attend l'événement « photo_taken » qui donne le chemin du fichier. */
    @Synchronized
    fun takePhoto(): String? {
        write(TAKE_PHOTO, null)
        var path: String? = null
        val s = socket!!
        val old = s.soTimeout
        s.soTimeout = 5000
        try {
            while (true) {
                val r = readJson()
                if (r.optString("type") == "photo_taken") { path = toHttpPath(r.optString("param")); break }
            }
        } catch (_: SocketTimeoutException) {
        } finally { s.soTimeout = old }
        lastPhotoPath = path
        return path
    }

    private fun toHttpPath(p: String) =
        if (p.startsWith("/tmp/fuse_d/")) "/" + p.removePrefix("/tmp/fuse_d/") else p

    fun startRecording() = cmd(REC_START)
    fun stopRecording() = cmd(REC_STOP)
    fun startPreview() = cmd(VIEWFINDER, "none_force")
    fun settings() = cmd(GET_SETTINGS)

    fun getSetting(name: String): String? {
        val arr = settings().optJSONArray("param") ?: return null
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (o.has(name)) return o.optString(name)
        }
        return null
    }

    /** Modifie un réglage (msg_id 2, documenté : {"msg_id":2,"type":...,"param":...}). */
    @Synchronized
    fun setSetting(type: String, param: String): JSONObject {
        val m = JSONObject().put("msg_id", 2).put("token", token).put("type", type).put("param", param)
        socket!!.getOutputStream().apply { write(m.toString().toByteArray()); flush() }
        while (true) {
            val r = readJson()
            if (r.optInt("msg_id") == 2) {
                if (r.optInt("rval", 0) != 0) throw IOException("réglage refusé : $r")
                return r
            }
        }
    }

    /** Valeurs autorisées d'un réglage, telles que la caméra les annonce (msg_id 9). */
    fun optionsOf(name: String): List<String> = try {
        val a = cmd(9, name).optJSONArray("options")
        if (a == null) emptyList() else (0 until a.length()).map { a.getString(it) }
    } catch (_: Exception) { emptyList() }

    /** Interroge la batterie (essai court : si la caméra ne répond pas, on garde la dernière valeur connue). */
    @Synchronized
    fun readBattery(): Int? {
        val s = socket ?: return battery
        val old = s.soTimeout
        s.soTimeout = 1500
        try {
            cmd(13).optString("param").toIntOrNull()?.let { battery = it }
        } catch (_: Exception) {
        } finally { s.soTimeout = old }
        return battery
    }

    /** Tous les réglages en une seule lecture : nom -> valeur. */
    fun readAll(): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        val arr = settings().optJSONArray("param") ?: return out
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val k = o.keys().next()
            out[k] = o.optString(k)
        }
        return out
    }

    /** Met l'horloge de la caméra à l'heure du téléphone (dates des fichiers correctes). */
    fun syncClock() {
        val now = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
            .format(java.util.Date())
        setSetting("camera_clock", now)
    }

    // ---------- Fichiers (HTTP) ----------
    private fun get(url: String): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 5000; c.readTimeout = 15000
        return c.inputStream.use { it.readBytes() }
    }

    fun fetchBytes(path: String): ByteArray = get("http://$IP$path")

    fun listFiles(): List<String> {
        val out = mutableListOf<String>()
        fun crawl(dir: String, depth: Int) {
            val html = String(get("http://$IP$dir"))
            Regex("href=\"([^\"]+)\"").findAll(html).map { it.groupValues[1] }.forEach { h ->
                val path = when {
                    h.startsWith("http") -> URL(h).path
                    h.startsWith("/") -> h
                    else -> dir + h
                }
                if (!path.startsWith("/DCIM/") || path.length <= dir.length || path == dir) return@forEach
                when {
                    path.endsWith("/") && depth < 3 -> crawl(path, depth + 1)
                    path.substringAfterLast('.').lowercase() in EXT -> out += path
                }
            }
        }
        crawl("/DCIM/", 0)
        // Tri par nom de fichier (YDXJ0303...) : plus fiable que la date, l'horloge de la caméra étant souvent fausse.
        return out.distinct().sortedWith(
            compareByDescending<String> { it.substringAfterLast('/') }.thenByDescending { it })
    }

    fun download(ctx: Context, path: String) {
        val name = path.substringAfterLast('/')
        val mime = if (name.endsWith(".jpg", true) || name.endsWith(".jpeg", true)) "image/jpeg" else "video/mp4"
        val v = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/YiControl")
        }
        val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v)!!
        val c = URL("http://$IP$path").openConnection() as HttpURLConnection
        c.connectTimeout = 5000; c.readTimeout = 30000
        c.inputStream.use { i -> ctx.contentResolver.openOutputStream(uri)!!.use { o -> i.copyTo(o) } }
    }

    /** Rapport complet pour dépanner : une seule fois, à copier-coller. */
    fun diagnostic(): String {
        val sb = StringBuilder()
        fun line(s: String) { sb.appendLine(s) }
        try {
            val r = settings()
            line("[Réglages] rval=${r.optInt("rval")}")
            val arr = r.optJSONArray("param")
            val all = mutableListOf<String>()
            if (arr != null) for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i); val k = o.keys().next(); all += "$k=${o.optString(k)}"
            }
            line(all.joinToString("; "))
        } catch (e: Exception) { line("[Réglages] ERREUR ${e.message}") }
        // Options autorisées de quelques réglages (msg_id 9) : valeurs possibles et droit de modification.
        for (n in listOf("warp_enable", "fov", "video_resolution", "photo_size")) {
            try {
                line("[Options $n] " + cmd(9, n))
            } catch (e: Exception) { line("[Options $n] ERREUR ${e.message}") }
        }
        try {
            line("[Aperçu 259] " + cmd(VIEWFINDER, "none_force"))
        } catch (e: Exception) { line("[Aperçu 259] ERREUR ${e.message}") }
        try {
            Socket().use { s ->
                s.connect(InetSocketAddress(IP, 554), 3000); s.soTimeout = 3000
                s.getOutputStream().write(
                    "DESCRIBE $RTSP RTSP/1.0\r\nCSeq: 1\r\nAccept: application/sdp\r\n\r\n".toByteArray())
                val buf = ByteArray(2048); val n = s.getInputStream().read(buf)
                line("[RTSP DESCRIBE] " + String(buf, 0, maxOf(n, 0)).replace("\r", "").take(500).replace("\n", " | "))
            }
        } catch (e: Exception) { line("[RTSP DESCRIBE] ERREUR ${e.message}") }
        try {
            fun dump(dir: String, depth: Int) {
                val html = String(get("http://$IP$dir"))
                val links = Regex("href=\"([^\"]+)\"").findAll(html).map { it.groupValues[1] }.toList()
                line("[HTTP $dir] ${links.size} liens : " + links.take(12).joinToString(" , "))
                if (depth < 2) links.filter { it.endsWith("/") && !it.startsWith("..") && it != "/" }
                    .forEach { l -> val p = if (l.startsWith("/")) l else dir + l; if (p != dir && p.startsWith("/DCIM/")) dump(p, depth + 1) }
            }
            dump("/DCIM/", 0)
            val f = listFiles()
            line("[Fichiers] ${f.size} trouvés, exemples : ${f.take(3)}")
        } catch (e: Exception) { line("[HTTP/Fichiers] ERREUR ${e.message}") }
        return sb.toString()
    }
}

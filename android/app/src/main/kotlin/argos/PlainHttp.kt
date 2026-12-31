package argos

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.util.Base64
import android.webkit.WebView
import androidx.core.content.FileProvider
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewCompat
import org.json.JSONObject
import java.io.File

/**
 * La parte Android di `http.js`: posizione e appunti per le piattaforme in
 * http, dove la WebView li spegne.
 */
@SuppressLint("RequiresFeature") // Controllato da PlatformActivity.supported.
class PlainHttp(private val activity: PlatformActivity, private val web: WebView, private val platform: Platform) {
    private val clipboard = activity.getSystemService(ClipboardManager::class.java)
    private val locations = activity.getSystemService(LocationManager::class.java)
    private val searches = HashMap<Int, Search>()

    fun attach() {
        val origins = Core.origins(platform).filter { it.startsWith("http://") }.toSet()
        if (origins.isEmpty()) return
        WebViewCompat.addWebMessageListener(web, "argosHttp", origins) { _, message, source, main, reply ->
            if (!Core.owns(platform, source.toString())) return@addWebMessageListener
            val ask = JSONObject(message.data ?: return@addWebMessageListener)
            val id = ask.getInt("id")
            fun answer(json: JSONObject) { reply.postMessage(json.put("id", id).toString()) }
            when (ask.getString("op")) {
                // Una pagina nuova: chi chiedeva la posizione non c'è più.
                "hello" -> if (main) clear()
                "copy" -> answer(runCatching { copy(ask); JSONObject().put("ok", true) }.getOrElse { JSONObject().put("error", "Copia non riuscita.") })
                "paste" -> answer(JSONObject().put("ok", paste()))
                "locate" -> Search(id, ask.getBoolean("precise"), ask.getLong("age"), reply).also { searches[id] = it }.ask()
                "leave" -> searches.remove(id)?.pause()
            }
        }
        val script = activity.assets.open("http.js").bufferedReader().use { it.readText() }
        WebViewCompat.addDocumentStartJavaScript(web, script, origins)
    }

    /** La posizione si segue solo con la piattaforma sullo schermo. */
    fun pause() = searches.values.forEach { it.pause() }
    fun resume() = searches.values.forEach { it.resume() }
    fun clear() { pause(); searches.clear() }

    private fun copy(ask: JSONObject) {
        val text = ask.optString("text")
        clipboard.setPrimaryClip(when {
            ask.has("html") -> ClipData.newHtmlText(platform.name, text, ask.getString("html"))
            ask.has("image") -> {
                val type = ask.getString("type")
                val file = File(File(activity.cacheDir, "shared/appunti").apply { mkdirs() }, "immagine" + Bridge.extension(type))
                file.writeBytes(Base64.decode(ask.getString("image"), Base64.DEFAULT))
                ClipData.newUri(activity.contentResolver, platform.name, FileProvider.getUriForFile(activity, "${activity.packageName}.files", file))
            }
            else -> ClipData.newPlainText(platform.name, text)
        })
    }

    private fun paste(): JSONObject {
        val item = clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)
        return JSONObject().put("text", item?.text?.toString()).put("html", item?.htmlText)
    }

    private inner class Search(val id: Int, val precise: Boolean, val age: Long, val reply: JavaScriptReplyProxy) : LocationListener {
        private var allowed = false

        private fun send(json: JSONObject) { if (searches[id] === this) reply.postMessage(json.put("id", id).toString()) }
        private fun failed(code: Int, message: String) = send(JSONObject().put("code", code).put("error", message))
        private fun has(permission: String) = activity.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

        fun ask() = activity.askPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) { granted ->
            when {
                searches[id] !== this -> Unit
                !granted -> failed(1, "Posizione non permessa.")
                else -> {
                    allowed = true
                    send(JSONObject().put("ready", true))
                    val now = System.currentTimeMillis()
                    val last = sources().mapNotNull { known(it) }.filter { now - it.time <= age }.maxByOrNull { it.time }
                    if (last != null) onLocationChanged(last)
                    resume()
                }
            }
        }

        private fun sources(): List<String> {
            // «fused» è quella che unisce le altre, da Android 12.
            val wanted = listOf("fused", LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)
            return wanted.filter { it in locations.allProviders && locations.isProviderEnabled(it) }
                .filter { it != LocationManager.GPS_PROVIDER || has(Manifest.permission.ACCESS_FINE_LOCATION) }
        }

        @SuppressLint("MissingPermission")
        private fun known(source: String) = runCatching { locations.getLastKnownLocation(source) }.getOrNull()

        @SuppressLint("MissingPermission")
        fun resume() {
            if (!allowed || searches[id] !== this) return
            pause()
            val all = sources()
            if (all.isEmpty()) return failed(2, "La posizione del telefono è spenta.")
            // Il GPS consuma: solo se serve precisione o se non c'è altro.
            all.filter { precise || it != LocationManager.GPS_PROVIDER || all.size == 1 }
                .forEach { locations.requestLocationUpdates(it, 1000L, 0f, this) }
        }

        fun pause() = locations.removeUpdates(this)

        override fun onLocationChanged(at: Location) {
            val coords = JSONObject()
                .put("latitude", at.latitude).put("longitude", at.longitude).put("accuracy", at.accuracy.toDouble())
                .put("altitude", if (at.hasAltitude()) at.altitude else JSONObject.NULL)
                .put("altitudeAccuracy", JSONObject.NULL)
                .put("heading", if (at.hasBearing()) at.bearing.toDouble() else JSONObject.NULL)
                .put("speed", if (at.hasSpeed()) at.speed.toDouble() else JSONObject.NULL)
            send(JSONObject().put("coords", coords).put("timestamp", at.time))
        }

        // Prima di Android 11 vanno scritti tutti, o l'app si chiude.
        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) = Unit
        @Deprecated("Serve fino ad Android 10")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
    }
}

package argos

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/** Richieste fatte da Argos stesso: icone e numero dell'ultima versione. */
object Web {
    fun open(url: String): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 10_000
        readTimeout = 10_000
    }

    /** Al massimo 4 MB, con l'indirizzo finale. */
    private fun get(url: String): Pair<ByteArray, String>? = runCatching {
        val connection = open(url)
        try {
            if (connection.responseCode != 200) return null
            val bytes = connection.inputStream.use { it.upTo(4 * 1024 * 1024) } ?: return null
            bytes to connection.url.toString()
        } finally { connection.disconnect() }
    }.getOrNull()

    private fun InputStream.upTo(limit: Int): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val n = read(buffer)
            if (n < 0) return out.toByteArray()
            out.write(buffer, 0, n)
            if (out.size() > limit) return null
        }
    }

    fun icon(p: Platform): Bitmap? {
        val found = mutableListOf<String>()
        get(p.url)?.let { (html, base) ->
            val links = Core.pageIcons(String(html), base) ?: return@let
            links.optString("manifest").takeIf { it.startsWith("http") }?.let(::get)?.let { (json, from) ->
                found += Core.manifestIcons(String(json), from)
            }
            found += links.getJSONArray("icons").strings()
        }
        found += URL(URL(p.url), "/favicon.ico").toString()
        return found.filter { it.startsWith("http") }.take(8).firstNotNullOfOrNull { url ->
            get(url)?.first?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
        }
    }

    // ---- Avviso di una nuova versione ----

    private fun prefs(context: Context) = context.getSharedPreferences("update", Context.MODE_PRIVATE)

    /** Controlla al massimo una volta al giorno. Da chiamare fuori dal thread principale. */
    fun newVersion(context: Context): String? {
        val prefs = prefs(context)
        val now = System.currentTimeMillis()
        if (kotlin.math.abs(now - prefs.getLong("checked", 0)) >= 24 * 60 * 60 * 1000L) {
            val location = runCatching {
                open(Core.latestRelease).run { instanceFollowRedirects = false; getHeaderField("location").also { disconnect() } }
            }.getOrNull()
            // Anche se GitHub non risponde si riprova domani, senza disturbare.
            prefs.edit().putLong("checked", now).apply { if (location != null) putString("latest", location) }.apply()
        }
        return prefs.getString("latest", null)?.let { Core.newVersion(it, BuildConfig.VERSION_NAME) }
    }

    /** Vero una volta sola per versione: nelle piattaforme l'avviso non si ripete. */
    fun firstNotice(context: Context, version: String): Boolean {
        val prefs = prefs(context)
        if (prefs.getString("told", null) == version) return false
        prefs.edit().putString("told", version).apply()
        return true
    }
}

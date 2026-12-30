package argos

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Cosa Argos tiene su questo telefono: una cartella per piattaforma. */
class Store(private val context: Context) {
    private val apps = File(context.filesDir, "apps")

    // L'id arriva anche dai collegamenti: non deve uscire dalla cartella.
    private fun dir(id: String) = File(apps, id.also { require(it.matches(Regex("[a-z0-9][a-z0-9-]{0,39}"))) })

    fun load(id: String): Platform? = runCatching { Platform(JSONObject(File(dir(id), "app.json").readText())) }.getOrNull()

    fun all(): List<Platform> = apps.list().orEmpty().mapNotNull(::load).sortedBy { it.name.lowercase() }

    fun save(p: Platform, icon: Bitmap?) {
        dir(p.id).mkdirs()
        File(dir(p.id), "app.json").writeText(p.json)
        if (icon != null) File(dir(p.id), "icon.png").outputStream().use { icon.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    fun icon(id: String): Bitmap? = BitmapFactory.decodeFile(File(dir(id), "icon.png").path)

    fun remove(id: String) {
        synchronized(lock) { files(id).forEach { release(it.uri) } }
        dir(id).deleteRecursively()
    }

    // ---- File scelti dall'utente ----

    class Known(val token: String, val uri: Uri)

    private fun list(id: String) = AtomicFile(File(dir(id), "files.json"))

    private fun files(id: String): List<Known> = runCatching {
        val all = JSONArray(String(list(id).readFully()))
        List(all.length()) { all.getJSONObject(it).run { Known(getString("token"), Uri.parse(getString("uri"))) } }
    }.getOrDefault(emptyList())

    /** Ricorda un file scelto e il permesso di riscriverlo, anche dopo un riavvio. */
    fun remember(id: String, uri: Uri): String = synchronized(lock) {
        runCatching { context.contentResolver.takePersistableUriPermission(uri, READ_WRITE) }
        val known = files(id)
        known.find { it.uri == uri }?.let { return it.token }
        val new = Known(UUID.randomUUID().toString(), uri)
        // Android limita i permessi conservati: si lasciano andare i più vecchi.
        val kept = (known + new).takeLast(MAX_FILES)
        (known - kept.toSet()).forEach { release(it.uri) }
        val json = JSONArray(kept.map { JSONObject().put("token", it.token).put("uri", it.uri.toString()) })
        list(id).run { startWrite().let { it.write(json.toString().toByteArray()); finishWrite(it) } }
        new.token
    }

    fun file(id: String, token: String): Uri? = synchronized(lock) { files(id).find { it.token == token }?.uri }

    private fun release(uri: Uri) {
        runCatching { context.contentResolver.releasePersistableUriPermission(uri, READ_WRITE) }
    }

    private companion object {
        val lock = Any()
        const val MAX_FILES = 60
        const val READ_WRITE = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    }
}

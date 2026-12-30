package argos

import android.annotation.SuppressLint
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import android.webkit.WebView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * La parte Android di `files.js`. Risponde solo alle pagine della piattaforma,
 * e solo sui file che l'utente ha scelto.
 */
class Bridge(private val activity: PlatformActivity, private val web: WebView, private val platform: Platform) {
    private val store = Store(activity)
    private val resolver = activity.contentResolver
    // Un lavoro alla volta: i pezzi di un file devono restare in ordine.
    private val worker = Executors.newSingleThreadExecutor()
    private val writers = HashMap<Int, Writer>()

    private class Writer(val file: File, val out: OutputStream)

    @SuppressLint("RequiresFeature") // Controllato da PlatformActivity.supported.
    fun attach() {
        val origins = Core.origins(platform)
        WebViewCompat.addWebMessageListener(web, "argosPort", origins) { _, message, source, _, reply ->
            if (!Core.owns(platform, source.toString())) return@addWebMessageListener
            if (message.type == WebMessageCompat.TYPE_ARRAY_BUFFER) chunk(message.arrayBuffer, reply)
            else message.data?.let { handle(JSONObject(it), reply) }
        }
        val script = activity.assets.open("files.js").bufferedReader().use { it.readText() }
        WebViewCompat.addDocumentStartJavaScript(web, script, origins)
        WebViewCompat.addDocumentStartJavaScript(web, Core.displayMode, origins)
    }

    fun close() {
        worker.execute { writers.values.forEach { it.out.close(); it.file.delete() }; writers.clear() }
        worker.shutdown()
    }

    private fun handle(ask: JSONObject, reply: JavaScriptReplyProxy) {
        val id = ask.getInt("id")
        val answer = Answer(id, reply)
        when (ask.getString("op")) {
            "open" -> activity.pickFiles(mimeTypes(ask.getJSONArray("accept").strings()), ask.getBoolean("multiple")) { uris ->
                if (uris.isEmpty()) answer.cancelled()
                else work(answer) {
                    JSONObject().put("files", JSONArray(uris.map {
                        JSONObject().put("token", store.remember(platform.id, it)).put("name", name(it))
                    }))
                }
            }
            "save" -> activity.pickTarget(ask.getString("name")) { uri ->
                if (uri == null) answer.cancelled()
                else work(answer) { JSONObject().put("token", store.remember(platform.id, uri)).put("name", name(uri)) }
            }
            "check" -> work(answer) {
                val uri = store.file(platform.id, ask.getString("token"))
                val writable = uri != null && resolver.persistedUriPermissions.any { it.uri == uri && it.isWritePermission }
                JSONObject().put("state", if (writable || (uri != null && fresh(uri))) "granted" else "denied")
            }
            "read" -> work(answer) { read(ask.getString("token"), id, reply) }
            "begin" -> work(answer) {
                val number = NEXT.getAndIncrement()
                val file = File(activity.cacheDir, "write-$number")
                writers[number] = Writer(file, file.outputStream().buffered())
                JSONObject().put("writer", number)
            }
            "commit" -> work(answer) {
                val file = finish(ask.getInt("writer"))
                try { write(target(ask.getString("token")), file) } finally { file.delete() }
                JSONObject()
            }
            "download" -> work(answer) {
                val file = finish(ask.getInt("writer"))
                val type = ask.optString("type").substringBefore(';')
                val name = ask.optString("name").ifBlank { "file" + extension(type) }
                activity.runOnUiThread { activity.downloads.deliver(file, name, type, ask.optBoolean("view")) }
                JSONObject()
            }
            "print" -> { activity.print(web); answer.ok(JSONObject()) }
            else -> answer.failed("NotSupportedError", "Funzione non disponibile.")
        }
    }

    /** Un pezzo: numero della richiesta, numero del file, contenuto. */
    private fun chunk(data: ByteArray, reply: JavaScriptReplyProxy) {
        if (data.size < 8) return
        val head = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        val (id, number) = head.int to head.int
        work(Answer(id, reply)) {
            (writers[number] ?: throw IOException("Scrittura non iniziata.")).out.write(data, 8, data.size - 8)
            JSONObject()
        }
    }

    private fun finish(number: Int): File =
        (writers.remove(number) ?: throw IOException("Scrittura non iniziata.")).run { out.close(); file }

    private fun target(token: String): Uri = store.file(platform.id, token) ?: throw java.io.FileNotFoundException()

    @SuppressLint("RequiresFeature")
    private fun read(token: String, id: Int, reply: JavaScriptReplyProxy): JSONObject {
        val uri = target(token)
        val buffer = ByteArray(CHUNK)
        (resolver.openInputStream(uri) ?: throw java.io.FileNotFoundException()).use { input ->
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                val frame = ByteBuffer.allocate(4 + n).order(ByteOrder.LITTLE_ENDIAN).putInt(id).put(buffer, 0, n).array()
                activity.runOnUiThread { reply.postMessage(frame) }
            }
        }
        val modified = column(uri, "last_modified")?.toLongOrNull() ?: System.currentTimeMillis()
        return JSONObject().put("name", name(uri)).put("type", resolver.getType(uri) ?: "").put("modified", modified)
    }

    /** Sostituisce il contenuto: «t» accorcia il file se il nuovo è più breve. */
    private fun write(uri: Uri, from: File) {
        val out = resolver.openOutputStream(uri, "rwt") ?: throw IOException("Il file non si può scrivere.")
        out.use { to -> from.inputStream().use { it.copyTo(to) } }
    }

    private fun name(uri: Uri) = column(uri, OpenableColumns.DISPLAY_NAME) ?: uri.lastPathSegment ?: "file"

    private fun column(uri: Uri, column: String): String? = runCatching {
        resolver.query(uri, arrayOf(column), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull()

    /** Scelto in questa sessione da un'app che non concede permessi duraturi. */
    private fun fresh(uri: Uri) = activity.checkCallingOrSelfUriPermission(uri, android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION) ==
        android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun work(answer: Answer, job: () -> JSONObject) {
        if (worker.isShutdown) return
        worker.execute {
            try {
                answer.ok(job())
            } catch (e: java.io.FileNotFoundException) {
                answer.failed("NotFoundError", "Il file non c'è più o non è raggiungibile.")
            } catch (e: SecurityException) {
                answer.failed("NotAllowedError", "Il permesso sul file è scaduto: sceglilo di nuovo.")
            } catch (e: Exception) {
                answer.failed("InvalidStateError", e.message ?: "Il file non è stato salvato.")
            }
        }
    }

    @SuppressLint("RequiresFeature")
    private inner class Answer(private val id: Int, private val reply: JavaScriptReplyProxy) {
        private fun send(json: JSONObject) = activity.runOnUiThread { reply.postMessage(json.put("id", id).toString()) }
        fun ok(value: JSONObject) = send(JSONObject().put("ok", value))
        fun cancelled() = failed("AbortError", "Scelta annullata.")
        fun failed(error: String, message: String) = send(JSONObject().put("error", error).put("message", message))
    }

    companion object {
        private const val CHUNK = 1024 * 1024
        private val NEXT = AtomicInteger(1)

        fun extension(type: String) = MimeTypeMap.getSingleton().getExtensionFromMimeType(type)?.let { ".$it" }.orEmpty()

        fun mimeOf(name: String): String =
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"

        /**
         * Da «.xlsx» e «image/&#42;» ai tipi di Android. Se un'estensione non è
         * nota si mostrano tutti i file, o quello giusto resterebbe grigio.
         */
        fun mimeTypes(accept: List<String>): Array<String> {
            val types = accept.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.map { if (it.startsWith(".")) mimeOf("x$it") else it }.distinct()
            return if (types.isEmpty() || "application/octet-stream" in types || types.any { '/' !in it }) arrayOf("*/*") else types.toTypedArray()
        }
    }
}

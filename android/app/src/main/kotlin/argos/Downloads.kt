package argos

import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.webkit.CookieManager
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import kotlin.concurrent.thread

/** I file scaricati: si aprono (PDF) o si salvano dove sceglie l'utente. */
class Downloads(private val activity: PlatformActivity, private val platform: Platform) {
    private val shared = File(activity.cacheDir, "shared")

    init {
        // Copie aperte con altre app nei giorni scorsi.
        thread {
            val old = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
            shared.walkBottomUp().filter { it.lastModified() < old }.forEach { it.delete() }
        }
    }

    /** Un indirizzo che la WebView non mostra: allegati e PDF. */
    fun start(url: String, disposition: String?, type: String?, cookies: CookieManager, agent: String?) {
        val attachment = disposition.orEmpty().trim().startsWith("attachment", ignoreCase = true)
        val view = !attachment && type == "application/pdf"
        when {
            url.startsWith("blob:") -> activity.askBlob(url, view)
            url.startsWith("http") -> {
                toast("Scarico il file…")
                thread {
                    try {
                        val (file, name, mime) = fetch(url, disposition, type, cookies, agent)
                        activity.runOnUiThread { deliver(file, name, mime, view) }
                    } catch (e: Exception) {
                        activity.runOnUiThread { toast("Il file non è stato scaricato. Riprova.") }
                    }
                }
            }
            url.startsWith("data:") -> data(url, view)
            else -> toast("Questo file non si può scaricare.")
        }
    }

    private fun fetch(url: String, disposition: String?, type: String?, cookies: CookieManager, agent: String?): Triple<File, String, String> {
        var at = URL(url)
        repeat(10) {
            val connection = Web.open(at.toString()).apply {
                readTimeout = 60_000
                // A ogni passaggio solo i cookie di quell'indirizzo.
                instanceFollowRedirects = false
                cookies.getCookie(at.toString())?.let { setRequestProperty("Cookie", it) }
                agent?.let { setRequestProperty("User-Agent", it) }
            }
            try {
                val code = connection.responseCode
                if (code in 300..399) {
                    at = URL(at, connection.getHeaderField("Location") ?: throw IOException("Rinvio senza indirizzo"))
                    if (at.protocol != "https" && !Core.owns(platform, at.toString())) throw IOException("Rinvio non sicuro")
                    return@repeat
                }
                if (code != HttpURLConnection.HTTP_OK) throw IOException("Risposta $code")
                val mime = connection.contentType?.substringBefore(';')?.trim() ?: type ?: ""
                val name = nameFrom(connection.getHeaderField("Content-Disposition") ?: disposition)
                    ?: Uri.parse(at.toString()).lastPathSegment?.takeIf { '.' in it }
                    ?: ("file" + Bridge.extension(mime))
                val file = File.createTempFile("download", null, activity.cacheDir)
                connection.inputStream.use { input -> file.outputStream().use { input.copyTo(it) } }
                return Triple(file, name, mime)
            } finally { connection.disconnect() }
        }
        throw IOException("Troppi rinvii")
    }

    private fun data(url: String, view: Boolean) {
        val head = url.removePrefix("data:").substringBefore(',')
        val body = url.substringAfter(',')
        val type = head.substringBefore(';')
        val file = File.createTempFile("download", null, activity.cacheDir)
        file.writeBytes(if (head.endsWith(";base64")) android.util.Base64.decode(Uri.decode(body), 0) else Uri.decode(body).toByteArray())
        deliver(file, "file" + Bridge.extension(type), type, view)
    }

    fun deliver(file: File, suggested: String, type: String, view: Boolean) {
        // Il nome arriva dal sito: solo il nome, senza cartelle.
        val name = suggested.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim('.', ' ').take(120).ifEmpty { "file" }
        if (view && show(file, name, type)) return
        activity.pickTarget(name) { uri ->
            if (uri == null) { file.delete(); return@pickTarget }
            thread {
                val saved = runCatching {
                    (activity.contentResolver.openOutputStream(uri, "wt") ?: throw IOException()).use { out -> file.inputStream().use { it.copyTo(out) } }
                }.isSuccess
                activity.runOnUiThread {
                    if (saved) confirm(file, name, type) else { file.delete(); toast("Il file non è stato salvato. Riprova.") }
                }
            }
        }
    }

    private fun confirm(file: File, name: String, type: String) {
        if (activity.isFinishing) return
        AlertDialog.Builder(activity)
            .setMessage("«$name» salvato.")
            .setPositiveButton("Apri") { _, _ -> if (!show(file, name, type)) toast("Nessuna app per aprire questo file.") }
            .setNegativeButton("Chiudi", null)
            .show()
    }

    /** Apre una copia con l'app adatta. Falso se non ce n'è una. */
    private fun show(file: File, name: String, type: String): Boolean {
        val copy = File(File(shared, System.nanoTime().toString()).apply { mkdirs() }, name)
        if (!file.renameTo(copy)) file.copyTo(copy, overwrite = true)
        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.files", copy)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, type.ifEmpty { Bridge.mimeOf(name) })
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return try { activity.startActivity(intent); true } catch (e: ActivityNotFoundException) {
            copy.renameTo(file)
            false
        }
    }

    private fun toast(text: String) = Toast.makeText(activity, text, Toast.LENGTH_SHORT).show()

    companion object {
        /** Il nome in `Content-Disposition`, anche con lettere accentate. */
        fun nameFrom(disposition: String?): String? {
            if (disposition == null) return null
            Regex("filename\\*\\s*=\\s*UTF-8''([^;]+)", RegexOption.IGNORE_CASE).find(disposition)?.let {
                return runCatching { URLDecoder.decode(it.groupValues[1].trim().replace("+", "%2B"), "UTF-8") }.getOrNull()
            }
            return Regex("filename\\s*=\\s*(\"([^\"]*)\"|[^;]+)", RegexOption.IGNORE_CASE).find(disposition)
                ?.let { it.groupValues[2].ifEmpty { it.groupValues[1].trim() } }?.takeIf { it.isNotBlank() }
        }
    }
}

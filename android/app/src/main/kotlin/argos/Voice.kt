package argos

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.webkit.WebView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewCompat
import org.json.JSONObject

/** La parte Android di `voice.js`: una dettatura alla volta per pagina. */
@SuppressLint("RequiresFeature") // Controllato da PlatformActivity.supported.
class Voice(private val activity: PlatformActivity, private val web: WebView, private val platform: Platform) {
    private var session: Session? = null

    fun attach() {
        val origins = Core.origins(platform)
        if (!SpeechRecognizer.isRecognitionAvailable(activity)) {
            // Così le pagine sanno che non c'è, e non mostrano un tasto inutile.
            WebViewCompat.addDocumentStartJavaScript(web, "delete window.webkitSpeechRecognition; delete window.SpeechRecognition;", origins)
            return
        }
        WebViewCompat.addWebMessageListener(web, "argosVoice", origins) { _, message, source, _, reply ->
            if (!Core.owns(platform, source.toString())) return@addWebMessageListener
            val ask = JSONObject(message.data ?: return@addWebMessageListener)
            val id = ask.getInt("id")
            when (ask.getString("op")) {
                "start" -> {
                    stop()
                    Session(id, ask, reply).also { session = it }.ask()
                }
                "stop" -> session?.takeIf { it.id == id }?.finish()
                "abort" -> session?.takeIf { it.id == id }?.end("aborted")
            }
        }
        val script = activity.assets.open("voice.js").bufferedReader().use { it.readText() }
        WebViewCompat.addDocumentStartJavaScript(web, script, origins)
    }

    /** Non si ascolta quando la piattaforma non è sullo schermo. */
    fun stop() = session?.end("aborted")

    private inner class Session(val id: Int, ask: JSONObject, private val reply: JavaScriptReplyProxy) : RecognitionListener {
        private val continuous = ask.getBoolean("continuous")
        private val interim = ask.getBoolean("interim")
        private val request = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, ask.getString("lang"))
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, interim)
            .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, activity.packageName)
        private var recognizer: SpeechRecognizer? = null
        private var started = false
        private var stopping = false
        private var ended = false
        private var heard = false

        fun ask() = activity.askPermissions(arrayOf(Manifest.permission.RECORD_AUDIO)) { granted ->
            when {
                ended -> Unit
                !granted -> end("not-allowed")
                stopping -> end()
                else -> {
                    recognizer = SpeechRecognizer.createSpeechRecognizer(activity).also { it.setRecognitionListener(this) }
                    recognizer?.startListening(request)
                }
            }
        }

        /** L'utente ha finito: si aspetta l'ultima frase, ma non per sempre. */
        fun finish() {
            if (stopping) return
            stopping = true
            recognizer?.stopListening()
            web.postDelayed({ end() }, 5000)
        }

        fun end(error: String? = null) {
            if (ended) return
            ended = true
            if (session === this) session = null
            recognizer?.destroy()
            send(JSONObject().put("event", "end").put("error", error))
        }

        private fun send(json: JSONObject) = reply.postMessage(json.put("id", id).toString())

        private fun said(results: Bundle?, final: Boolean) {
            val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim()
            if (ended || text.isNullOrEmpty()) return
            heard = heard || final
            send(JSONObject().put("event", "result").put("text", text).put("final", final))
        }

        override fun onReadyForSpeech(params: Bundle?) {
            if (ended || started) return
            started = true
            send(JSONObject().put("event", "start"))
        }

        override fun onPartialResults(results: Bundle?) { if (interim) said(results, false) }

        override fun onResults(results: Bundle?) {
            said(results, true)
            if (ended) return
            // Il telefono si ferma a ogni frase: si riprende finché serve.
            if (continuous && !stopping) recognizer?.startListening(request) else end()
        }

        override fun onError(code: Int) {
            val silence = code == SpeechRecognizer.ERROR_NO_MATCH || code == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
            end(when {
                stopping || silence && heard -> null
                silence -> "no-speech"
                code == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "not-allowed"
                code == SpeechRecognizer.ERROR_NETWORK || code == SpeechRecognizer.ERROR_NETWORK_TIMEOUT || code == SpeechRecognizer.ERROR_SERVER -> "network"
                code == SpeechRecognizer.ERROR_AUDIO -> "audio-capture"
                code == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED || code == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "language-not-supported"
                else -> "service-not-allowed"
            })
        }

        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rms: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onEvent(type: Int, params: Bundle?) = Unit
    }
}

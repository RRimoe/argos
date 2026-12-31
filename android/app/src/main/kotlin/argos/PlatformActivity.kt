package argos

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityManager
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Message
import android.print.PrintAttributes
import android.print.PrintManager
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.io.File
import kotlin.concurrent.thread

/** Una piattaforma a tutto schermo, senza interfaccia del browser. */
class PlatformActivity : Activity() {
    private lateinit var platform: Platform
    private lateinit var root: FrameLayout
    private lateinit var problem: View
    lateinit var downloads: Downloads
        private set

    /** La pagina principale e, sopra, le finestre che ha aperto. */
    private class Page(val web: WebView, val bridge: Bridge, val voice: Voice, val http: PlainHttp)
    private val pages = mutableListOf<Page>()
    val web: WebView get() = pages.first().web
    val windows: Int get() = pages.size

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val found = intent.data?.lastPathSegment?.let { runCatching { Store(this).load(it) }.getOrNull() }
        if (found == null) {
            toast("Questa app non è più installata in Argos.")
            return finish()
        }
        platform = found
        downloads = Downloads(this, platform)
        val icon = Store(this).icon(platform.id)
        @Suppress("DEPRECATION")
        setTaskDescription(ActivityManager.TaskDescription(platform.name, icon))

        root = FrameLayout(this)
        problem = problemView()
        setContentView(root)
        // Barre di sistema e tastiera non devono coprire la pagina.
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val night = resources.configuration.uiMode and 0x30 == 0x20
        WindowCompat.getInsetsController(window, root).apply {
            isAppearanceLightStatusBars = !night
            isAppearanceLightNavigationBars = !night
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val edges = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            if (custom == null) view.setPadding(edges.left, edges.top, edges.right, edges.bottom) else view.setPadding(0, 0, 0, 0)
            WindowInsetsCompat.CONSUMED
        }

        if (!supported()) {
            show(problem("Per usare Argos aggiorna «Android System WebView» dal Play Store, poi riprova."))
            return
        }
        val page = addPage()
        root.addView(page.web, MATCH_PARENT, MATCH_PARENT)
        if (state == null || page.web.restoreState(state) == null) page.web.loadUrl(platform.url)
        if (state == null) announceUpdate()
    }

    private fun supported() = WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) &&
        WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_ARRAY_BUFFER) &&
        WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)

    @SuppressLint("SetJavaScriptEnabled", "RequiresFeature")
    private fun addPage(): Page {
        val web = WebView(this)
        // Ogni piattaforma ha i suoi accessi, separati dalle altre.
        val cookies = if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            val name = profile(platform.id)
            val profile = ProfileStore.getInstance().getOrCreateProfile(name)
            WebViewCompat.setProfile(web, name)
            profile.cookieManager
        } else CookieManager.getInstance()
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(true)
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }
        web.webViewClient = Navigation()
        web.webChromeClient = Chrome()
        web.setDownloadListener { url, agent, disposition, type, _ ->
            downloads.start(url, disposition, type, cookies, agent)
            // Finestra nata solo per scaricare.
            if (web !== this.web && web.visibility != View.VISIBLE) closePage(web)
        }
        val page = Page(web, Bridge(this, web, platform).also { it.attach() }, Voice(this, web, platform).also { it.attach() }, PlainHttp(this, web, platform).also { it.attach() })
        pages += page
        return page
    }

    private fun closePage(web: WebView) {
        val page = pages.find { it.web === web } ?: return
        pages -= page
        root.removeView(web)
        page.voice.stop()
        page.http.clear()
        page.bridge.close()
        // Non dentro un suo stesso evento.
        root.post { web.destroy() }
    }

    // ---- Navigazione ----

    private inner class Navigation : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            if (!request.isForMainFrame) return false
            val url = request.url.toString()
            val destination = Core.destination(platform, url)
            if (destination == Core.Destination.INSIDE) return false
            when (destination) {
                Core.Destination.GOOGLE -> message("Google non permette l'accesso dalle app come Argos. Usa e-mail e password.")
                Core.Destination.SYSTEM -> external(request.url)
                else -> external(request.url, request.hasGesture())
            }
            // Una finestra nata solo per un link esterno resterebbe vuota.
            if (view !== web && view.visibility != View.VISIBLE) closePage(view)
            return true
        }

        override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
            if (view === web) hideProblem()
            // A chiedere la dettatura era la pagina di prima.
            pages.find { it.web === view }?.voice?.stop()
        }

        override fun onPageCommitVisible(view: WebView, url: String?) {
            view.visibility = View.VISIBLE
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (view === web && request.isForMainFrame) show(problem("Non riesco a raggiungere ${platform.name}. Controlla la connessione."))
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            // Android ha chiuso la pagina per liberare memoria: si riparte.
            recreate()
            return true
        }
    }

    /** Siti, e-mail, telefono. Per altri schemi (mappe, intent) serve un tocco. */
    private fun external(url: Uri, allowed: Boolean = true) {
        val scheme = url.scheme?.lowercase()
        if (!allowed || scheme in setOf("intent", "file", "content", "javascript", "data", "android-app", "argos")) return
        try {
            startActivity(Intent(Intent.ACTION_VIEW, url).addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: ActivityNotFoundException) {
            toast("Nessuna app per aprire questo collegamento.")
        }
    }

    private inner class Chrome : WebChromeClient() {
        override fun onCreateWindow(view: WebView, dialog: Boolean, gesture: Boolean, result: Message): Boolean {
            val page = addPage()
            // Si mostra quando ha qualcosa: un allegato o un sito esterno la
            // chiudono prima.
            page.web.visibility = View.INVISIBLE
            page.web.setBackgroundColor(getColor(R.color.background))
            root.addView(page.web, MATCH_PARENT, MATCH_PARENT)
            root.postDelayed({ if (page in pages) page.web.visibility = View.VISIBLE }, 1500)
            (result.obj as WebView.WebViewTransport).webView = page.web
            result.sendToTarget()
            return true
        }

        override fun onCloseWindow(window: WebView) {
            if (window !== web) closePage(window)
        }

        override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
            val types = Bridge.mimeTypes(params.acceptTypes.flatMap { it.split(',') })
            val multiple = params.mode == FileChooserParams.MODE_OPEN_MULTIPLE
            chooseUpload(types, multiple, params.isCaptureEnabled) { callback.onReceiveValue(it.toTypedArray().ifEmpty { null }) }
            return true
        }

        override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) {
            if (!Core.owns(platform, origin)) return callback.invoke(origin, false, false)
            val wanted = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            askPermissions(wanted) { callback.invoke(origin, it, false) }
        }

        override fun onShowCustomView(view: View, callback: CustomViewCallback) {
            custom?.let { root.removeView(it) }
            custom = view
            closeCustom = callback
            root.addView(view, MATCH_PARENT, MATCH_PARENT)
            WindowCompat.getInsetsController(window, root).hide(WindowInsetsCompat.Type.systemBars())
        }

        override fun onHideCustomView() {
            custom?.let { root.removeView(it) }
            custom = null
            closeCustom = null
            WindowCompat.getInsetsController(window, root).show(WindowInsetsCompat.Type.systemBars())
            ViewCompat.requestApplyInsets(root)
        }
    }

    private var custom: View? = null
    private var closeCustom: WebChromeClient.CustomViewCallback? = null

    @Deprecated("Il gesto Indietro resta quello classico")
    override fun onBackPressed() {
        val top = pages.lastOrNull()?.web
        when {
            custom != null -> closeCustom?.onCustomViewHidden()
            top == null -> finish()
            top.canGoBack() && problem.parent == null -> top.goBack()
            top !== web -> closePage(top)
            // Resta aperta sotto, con quello che si stava scrivendo.
            else -> moveTaskToBack(true)
        }
    }

    // ---- Scelta dei file ----

    private var next = 1
    private val results = HashMap<Int, (Boolean, Intent?) -> Unit>()
    private val permissions = HashMap<Int, (Boolean) -> Unit>()

    private fun launch(intent: Intent, done: (Boolean, Intent?) -> Unit) {
        val code = next++
        results[code] = done
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, code)
        } catch (e: ActivityNotFoundException) {
            results.remove(code)
            toast("Su questo telefono manca un'app per i file.")
            done(false, null)
        }
    }

    @Deprecated("Basta per una sola schermata")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        results.remove(code)?.invoke(result == RESULT_OK, data)
    }

    private fun uris(data: Intent?): List<Uri> {
        val many = data?.clipData
        return if (many != null) List(many.itemCount) { many.getItemAt(it).uri } else listOfNotNull(data?.data)
    }

    private fun openDocument(types: Array<String>, multiple: Boolean) = Intent(Intent.ACTION_OPEN_DOCUMENT)
        .addCategory(Intent.CATEGORY_OPENABLE)
        .setType(types.singleOrNull() ?: "*/*")
        .apply { if (types.size > 1) putExtra(Intent.EXTRA_MIME_TYPES, types) }
        .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, multiple)

    fun pickFiles(types: Array<String>, multiple: Boolean, done: (List<Uri>) -> Unit) =
        launch(openDocument(types, multiple)) { ok, data -> done(if (ok) uris(data) else emptyList()) }

    fun pickTarget(name: String, done: (Uri?) -> Unit) {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType(Bridge.mimeOf(name))
            .putExtra(Intent.EXTRA_TITLE, name)
        launch(intent) { ok, data -> done(data?.data?.takeIf { ok }) }
    }

    /** Il campo file delle pagine: un file, o una foto scattata adesso. */
    private fun chooseUpload(types: Array<String>, multiple: Boolean, capture: Boolean, done: (List<Uri>) -> Unit) {
        val photo = types.any { it.startsWith("image/") || it == "*/*" }
        val shot = File(File(cacheDir, "shared/foto").apply { mkdirs() }, "foto-${System.currentTimeMillis()}.jpg")
        val target = FileProvider.getUriForFile(this, "$packageName.files", shot)
        val camera = Intent(MediaStore.ACTION_IMAGE_CAPTURE)
            .putExtra(MediaStore.EXTRA_OUTPUT, target)
            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .apply { clipData = android.content.ClipData.newRawUri("", target) }
        val intent = when {
            photo && capture -> camera
            photo -> Intent.createChooser(openDocument(types, multiple), "Aggiungi")
                .putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(camera))
            else -> openDocument(types, multiple)
        }
        launch(intent) { ok, data ->
            val picked = uris(data)
            done(when {
                !ok -> emptyList()
                picked.isNotEmpty() -> picked
                shot.length() > 0 -> listOf(target)
                else -> emptyList()
            })
        }
    }

    fun askPermissions(wanted: Array<String>, done: (Boolean) -> Unit) {
        // Basta la posizione approssimativa, se è quella che l'utente concede.
        val granted = { wanted.any { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED } }
        if (granted()) return done(true)
        val code = next++
        permissions[code] = { done(granted()) }
        requestPermissions(wanted, code)
    }

    override fun onRequestPermissionsResult(code: Int, names: Array<String>, answers: IntArray) {
        permissions.remove(code)?.invoke(true)
    }

    /** Un blob: lo conosce solo la pagina che lo ha creato. */
    fun askBlob(url: String, view: Boolean) {
        val quoted = org.json.JSONObject.quote(url)
        for (page in pages.toList()) page.web.evaluateJavascript("window.argosBlob?.($quoted, $view)", null)
    }

    fun print(web: WebView) {
        val title = web.title?.ifBlank { null } ?: platform.name
        getSystemService(PrintManager::class.java).print(title, web.createPrintDocumentAdapter(title), PrintAttributes.Builder().build())
    }

    // ---- Avvisi ----

    private lateinit var problemText: TextView

    private fun problemView(): View {
        val dp = resources.displayMetrics.density
        problemText = TextView(this).apply { textSize = 16f; gravity = Gravity.CENTER; setTextColor(getColor(R.color.text)) }
        val again = Button(this).apply { text = "Riprova"; setOnClickListener { recreateOrReload() } }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding((32 * dp).toInt(), 0, (32 * dp).toInt(), 0)
            setBackgroundColor(getColor(R.color.background))
            isClickable = true
            addView(problemText)
            addView(again, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = (20 * dp).toInt() })
        }
    }

    private fun problem(text: String): View { problemText.text = text; return problem }

    private fun show(view: View) {
        if (view.parent == null) root.addView(view, MATCH_PARENT, MATCH_PARENT)
        failed = true
    }

    private var failed = false

    private fun hideProblem() {
        // La pagina d'errore della WebView inizia anche lei: si toglie solo
        // quando si riprova.
        if (!failed) root.removeView(problem)
    }

    private fun recreateOrReload() {
        failed = false
        if (pages.isEmpty()) recreate() else web.reload()
    }

    private fun announceUpdate() = thread {
        val version = Web.newVersion(this) ?: return@thread
        if (!Web.firstNotice(this, version)) return@thread
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            AlertDialog.Builder(this)
                .setMessage("È disponibile Argos $version.")
                .setPositiveButton("Scarica") { _, _ -> external(Uri.parse(Core.latestRelease)) }
                .setNegativeButton("Più tardi", null)
                .show()
        }
    }

    private fun message(text: String) = AlertDialog.Builder(this).setMessage(text).setPositiveButton("Ho capito", null).show()
    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    // ---- Vita della schermata ----

    override fun onSaveInstanceState(state: Bundle) {
        super.onSaveInstanceState(state)
        pages.firstOrNull()?.web?.saveState(state)
    }

    override fun onStart() {
        super.onStart()
        pages.forEach { it.http.resume() }
    }

    override fun onStop() {
        super.onStop()
        pages.forEach { it.voice.stop(); it.http.pause() }
        // Senza questo un accesso appena fatto può perdersi se Android chiude l'app.
        if (pages.isNotEmpty()) cookies().flush()
    }

    @SuppressLint("RequiresFeature")
    private fun cookies(): CookieManager =
        if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) WebViewCompat.getProfile(web).cookieManager
        else CookieManager.getInstance()

    override fun onDestroy() {
        super.onDestroy()
        for (page in pages) { page.voice.stop(); page.http.clear(); page.bridge.close(); page.web.destroy() }
        pages.clear()
    }

    companion object {
        fun profile(id: String) = "app-$id"

        /** Riapre la scheda della piattaforma, o ne apre un'altra. */
        fun intent(context: Context, id: String, another: Boolean = false): Intent {
            val uri = Uri.Builder().scheme("argos").authority("app").appendPath(id)
            if (another) uri.appendQueryParameter("finestra", System.currentTimeMillis().toString())
            return Intent(Intent.ACTION_VIEW, uri.build(), context, PlatformActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT)
                .apply { if (another) addFlags(Intent.FLAG_ACTIVITY_MULTIPLE_TASK) }
        }
    }
}

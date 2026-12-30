package argos

import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityManager
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewFeature
import kotlin.concurrent.thread

/** Carica il file di configurazione e tiene l'elenco delle piattaforme. */
class ManagerActivity : Activity() {
    private val store by lazy { Store(this) }
    private lateinit var list: LinearLayout
    private lateinit var update: TextView

    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(20), dp(20), dp(20)) }
        val title = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        title.addView(ImageView(this).apply { setImageResource(R.drawable.logo) }, dp(44), dp(44))
        title.addView(label("Argos", 26f, bold = true).apply { setPadding(dp(12), 0, 0, 0) })
        column.addView(title)
        update = label("", 15f, R.color.accent).apply { visibility = View.GONE; setPadding(0, dp(16), 0, 0) }
        column.addView(update)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(list, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(20); bottomMargin = dp(20) })
        column.addView(Button(this).apply {
            text = "Carica configurazione"
            isAllCaps = false
            textSize = 16f
            setTextColor(getColor(R.color.on_accent))
            setBackgroundResource(R.drawable.button)
            stateListAnimator = null
            setOnClickListener { pick() }
        }, LinearLayout.LayoutParams(MATCH_PARENT, dp(52)))
        val scroll = ScrollView(this).apply { addView(column); clipToPadding = false }
        setContentView(scroll)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val night = resources.configuration.uiMode and 0x30 == 0x20
        WindowCompat.getInsetsController(window, scroll).apply {
            isAppearanceLightStatusBars = !night
            isAppearanceLightNavigationBars = !night
        }
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { view, insets ->
            val e = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(e.left, e.top, e.right, e.bottom)
            WindowInsetsCompat.CONSUMED
        }
        refresh()
        if (state == null) received(intent)
        thread {
            val version = Web.newVersion(this) ?: return@thread
            runOnUiThread {
                update.text = "È disponibile Argos $version. Tocca per scaricarla."
                update.visibility = View.VISIBLE
                update.setOnClickListener { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Core.latestRelease))) }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        received(intent)
    }

    private fun label(text: String, size: Float, color: Int = R.color.text, bold: Boolean = false) = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(getColor(color))
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    // ---- File di configurazione ----

    private fun received(intent: Intent) {
        @Suppress("DEPRECATION")
        val uri = when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri
            else -> null
        }
        // Solo file di altre app: mai quelli interni di Argos.
        if (uri?.scheme == "content" && uri.authority != "$packageName.files") read(uri)
    }

    private fun pick() {
        // Molte app non riconoscono il tipo dei .json: si mostrano tutti i file.
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
        @Suppress("DEPRECATION")
        runCatching { startActivityForResult(intent, 1) }.onFailure { message("Su questo telefono manca un'app per i file.") }
    }

    @Deprecated("Basta per una sola schermata")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        if (code == 1 && result == RESULT_OK) data?.data?.let(::read)
    }

    private fun read(uri: Uri) {
        thread {
            val outcome = runCatching {
                val bytes = contentResolver.openInputStream(uri)!!.use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        if (out.size() > 256 * 1024) throw Problem("Il file è troppo grande per essere una configurazione di Argos.")
                    }
                    out.toByteArray()
                }
                Core.parse(String(bytes))
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                outcome.onSuccess(::review).onFailure { message(if (it is Problem) it.message!! else "Non riesco ad aprire il file.") }
            }
        }
    }

    private fun review(found: List<Platform>) {
        val lines = found.joinToString("\n\n") { p ->
            val state = if (store.load(p.id) != null) "\nGià installata, verrà aggiornata" else ""
            "${p.name}\n${(listOf(p.url) + p.extraHosts).joinToString(", ")}$state"
        }
        AlertDialog.Builder(this)
            .setTitle("Da installare")
            .setMessage("$lines\n\nInstalla solo indirizzi di cui ti fidi: queste app potranno scrivere sui file che scegli.")
            .setPositiveButton("Installa") { _, _ -> install(found) }
            .setNegativeButton("Annulla", null)
            .show()
    }

    private fun install(found: List<Platform>) {
        val busy = AlertDialog.Builder(this).setMessage("Installazione…").setCancelable(false).show()
        thread {
            val fresh = found.filter { store.load(it.id) == null }
            for (p in found) store.save(p, Web.icon(p) ?: store.icon(p.id))
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                busy.dismiss()
                refresh()
                offerPins(fresh)
            }
        }
    }

    // ---- Icone nella schermata Home ----

    private val shortcuts by lazy { getSystemService(ShortcutManager::class.java) }
    private val toPin = ArrayDeque<Platform>()

    private fun offerPins(fresh: List<Platform>) {
        if (fresh.isEmpty()) return toast("Fatto.")
        if (!shortcuts.isRequestPinShortcutSupported) {
            return message("Fatto. Questa schermata Home non accetta nuove icone: apri le piattaforme da Argos.")
        }
        AlertDialog.Builder(this)
            .setMessage("Fatto. Vuoi un'icona nella schermata Home per ogni piattaforma? Android chiede conferma per ognuna.")
            .setPositiveButton("Aggiungi") { _, _ -> toPin += fresh; pinNext() }
            .setNegativeButton("Non ora", null)
            .show()
    }

    private fun pinNext() {
        toPin.removeFirstOrNull()?.let { shortcuts.requestPinShortcut(shortcut(it), null) }
    }

    override fun onResume() {
        super.onResume()
        // La conferma di Android copre Argos: chiusa una, tocca alla prossima.
        if (toPin.isNotEmpty()) window.decorView.postDelayed({ pinNext() }, 300)
    }

    private fun shortcut(p: Platform) = ShortcutInfo.Builder(this, p.id)
        .setShortLabel(p.name)
        .setIcon(Icon.createWithAdaptiveBitmap(homeIcon(p)))
        .setIntent(PlatformActivity.intent(this, p.id))
        .build()

    /** L'icona del sito su fondo bianco, con il margine che chiede Android. */
    private fun homeIcon(p: Platform): Bitmap {
        val size = 432
        return Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also { out ->
            val canvas = Canvas(out)
            canvas.drawColor(Color.WHITE)
            val area = RectF(size * .26f, size * .26f, size * .74f, size * .74f)
            val icon = store.icon(p.id)
            if (icon != null) canvas.drawBitmap(icon, null, area, Paint(Paint.FILTER_BITMAP_FLAG))
            else {
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF1A62CF.toInt(); textSize = size * .4f; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
                canvas.drawText(p.name.take(1).uppercase(), size / 2f, size / 2f - (paint.ascent() + paint.descent()) / 2, paint)
            }
        }
    }

    // ---- Elenco ----

    private fun refresh() {
        val all = store.all()
        // Tenendo premuta l'icona di Argos compaiono le prime piattaforme.
        runCatching {
            shortcuts.dynamicShortcuts = all.take(minOf(4, shortcuts.maxShortcutCountPerActivity)).map(::shortcut)
            shortcuts.updateShortcuts(all.filter { p -> shortcuts.pinnedShortcuts.any { it.id == p.id } }.map(::shortcut))
            shortcuts.enableShortcuts(all.map { it.id })
        }
        list.removeAllViews()
        if (all.isEmpty()) list.addView(label("Nessuna piattaforma. Carica il file JSON con nomi e indirizzi, oppure aprilo da un'e-mail o da una chat scegliendo Argos.", 15f, R.color.dim))
        all.forEach { list.addView(row(it)) }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun row(p: Platform): View {
        val touch = android.util.TypedValue().also { theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true) }.resourceId
        val names = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), 0, dp(8), 0)
            addView(label(p.name, 17f))
            addView(label(Uri.parse(p.url).host.orEmpty(), 13f, R.color.dim))
        }
        val menu = label("⋮", 24f, R.color.dim).apply {
            gravity = Gravity.CENTER
            contentDescription = "Altro su ${p.name}"
            setBackgroundResource(touch)
            setOnClickListener { options(it, p) }
        }
        return LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(68)
            setBackgroundResource(touch)
            addView(ImageView(this@ManagerActivity).apply { setImageBitmap(store.icon(p.id) ?: homeIcon(p)) }, dp(40), dp(40))
            addView(names, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(menu, dp(48), dp(48))
            setOnClickListener { startActivity(PlatformActivity.intent(this@ManagerActivity, p.id)) }
        }
    }

    private fun options(anchor: View, p: Platform) = PopupMenu(this, anchor).run {
        menu.add("Nuova finestra").setOnMenuItemClickListener { startActivity(PlatformActivity.intent(this@ManagerActivity, p.id, another = true)); true }
        if (shortcuts.isRequestPinShortcutSupported) {
            menu.add("Aggiungi alla schermata Home").setOnMenuItemClickListener { shortcuts.requestPinShortcut(shortcut(p), null); true }
        }
        menu.add("Rimuovi").setOnMenuItemClickListener { confirmRemove(p); true }
        show()
    }

    private fun confirmRemove(p: Platform) {
        AlertDialog.Builder(this)
            .setMessage("Rimuovere ${p.name}? L'accesso salvato su questo telefono viene cancellato.")
            .setPositiveButton("Rimuovi") { _, _ -> remove(p) }
            .setNegativeButton("Annulla", null)
            .show()
    }

    @SuppressLint("RequiresFeature")
    private fun remove(p: Platform) {
        getSystemService(ActivityManager::class.java).appTasks
            .filter { runCatching { it.taskInfo.baseIntent.data?.lastPathSegment }.getOrNull() == p.id }
            .forEach { it.finishAndRemoveTask() }
        shortcuts.disableShortcuts(listOf(p.id), "${p.name} è stata rimossa da Argos.")
        store.remove(p.id)
        // Il profilo si può cancellare solo quando le sue pagine sono chiuse.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            window.decorView.postDelayed({ runCatching { ProfileStore.getInstance().deleteProfile(PlatformActivity.profile(p.id)) }.onFailure { clearProfile(p.id) } }, 1000)
        }
        refresh()
    }

    /** Già usato da quando Argos è aperta: si svuota, si cancella la prossima volta. */
    @SuppressLint("RequiresFeature")
    private fun clearProfile(id: String) {
        val profile = ProfileStore.getInstance().getProfile(PlatformActivity.profile(id)) ?: return
        profile.cookieManager.removeAllCookies(null)
        profile.webStorage.deleteAllData()
        profile.geolocationPermissions.clearAll()
    }

    private fun message(text: String) { AlertDialog.Builder(this).setMessage(text).setPositiveButton("Ho capito", null).show() }
    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()
}

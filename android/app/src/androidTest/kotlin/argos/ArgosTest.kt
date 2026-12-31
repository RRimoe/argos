package argos

import android.app.ActivityManager
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ShortcutManager
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern
import kotlin.concurrent.thread

/** L'app vera su un telefono simulato, passando dalle finestre di sistema. */
@RunWith(AndroidJUnit4::class)
class ArgosTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val resolver = context.contentResolver
    private var shots = 0

    private val page = """<!doctype html><meta name=viewport content="width=device-width"><title>Prova uno</title>
<h1>Piattaforma di prova</h1><a id=ext href="http://127.0.0.1:4599/esterno">Esterno</a>
<a id=att href=/file target=_blank>Allegato</a><input id=su type=file accept=".csv">
<p id=log></p><script>
document.cookie='sessione=uno;max-age=99999';
const log=document.getElementById('log'), su=document.getElementById('su'), att=document.getElementById('att'), ext=document.getElementById('ext');
const say=t=>log.textContent=t, fail=e=>say(e.name+': '+e.message);
const idb=(m,f)=>new Promise((ok,no)=>{const o=indexedDB.open('x',1);o.onupgradeneeded=()=>o.result.createObjectStore('s');
 o.onsuccess=()=>{const q=f(o.result.transaction('s',m).objectStore('s'));q.onsuccess=()=>ok(q.result);q.onerror=no}});
const put=async(h,t)=>{const w=await h.createWritable();await w.write(t);await w.close();say(t+'|'+await (await h.getFile()).text())};
const salva=()=>showSaveFilePicker({suggestedName:'documento.txt'}).then(async h=>{await idb('readwrite',s=>s.put(h,'h'));await put(h,'primo testo lungo')}).catch(fail);
const ancora=t=>idb('readonly',s=>s.get('h')).then(h=>put(h,t)).catch(fail);
const scarica=()=>{const a=document.createElement('a');a.href=URL.createObjectURL(new Blob(['a;b'],{type:'text/csv'}));a.download='rapporto.csv';a.click();URL.revokeObjectURL(a.href)};
const finestra=()=>{const w=open('','_blank');w.document.write('<title>Stampa</title><h1>pronta</h1>');w.document.close()};
const dove=()=>navigator.geolocation.getCurrentPosition(p=>say('posizione'),e=>say('posizione '+e.code),{timeout:15000,maximumAge:1e9});
const detta=()=>{const r=new webkitSpeechRecognition();let t='';r.lang='it-IT';r.continuous=true;r.onresult=e=>{for(let i=e.resultIndex;i<e.results.length;i++)if(e.results[i].isFinal)t+=e.results[i][0].transcript+','};
 r.onerror=e=>t+='errore '+e.error;r.onend=()=>say(t);r.start()};
const intranet=()=>navigator.geolocation.getCurrentPosition(p=>say('qui '+p.coords.latitude.toFixed(1)),e=>say('posizione '+e.code),{enableHighAccuracy:true,timeout:20000,maximumAge:1e9});
const copia=()=>navigator.clipboard.writeText('copiato').then(()=>say('copiato '+crypto.randomUUID().length+' '+isSecureContext)).catch(fail);
su.onchange=async()=>say('caricato '+su.files[0].name+' '+await su.files[0].text());
</script>"""

    private fun serve() = thread(isDaemon = true) {
        val server = ServerSocket(4599)
        while (true) {
            val socket = server.accept()
            thread {
                socket.use {
                    val head = generateSequence(it.getInputStream().bufferedReader()::readLine).takeWhile { l -> l.isNotEmpty() }.toList()
                    val path = head.firstOrNull()?.split(' ')?.getOrNull(1)
                    val signedIn = head.any { l -> l.startsWith("Cookie:", true) && "sessione=uno" in l }
                    val (type, body) = when (path) {
                        "/" -> "text/html; charset=utf-8" to page
                        "/file" -> "text/plain\r\nContent-Disposition: attachment; filename*=UTF-8''perch%C3%A9.txt" to if (signedIn) "allegato" else "senza accesso"
                        else -> "text/plain" to ""
                    }
                    val bytes = body.toByteArray()
                    it.getOutputStream().run {
                        write("HTTP/1.1 200 OK\r\nContent-Type: $type\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        write(bytes)
                        flush()
                    }
                }
            }
        }
    }

    private fun shot(name: String) {
        device.waitForIdle(2000)
        device.takeScreenshot(File(context.getExternalFilesDir(null), "%02d-%s.png".format(++shots, name)))
    }

    private fun step(name: String, run: () -> Unit) = try {
        run()
        println("ok $name")
    } catch (e: Throwable) {
        shot("errore")
        throw AssertionError("$name: ${e.message}\n${runCatching { js("log.textContent") }.getOrNull()}", e)
    }

    private fun tap(selector: BySelector, ms: Long = 15000) {
        val found = device.wait(Until.findObject(selector), ms)
        assertNotNull("manca $selector", found)
        found.click()
    }

    private fun text(pattern: String) = By.text(Pattern.compile(pattern, Pattern.CASE_INSENSITIVE))

    private fun activity(): PlatformActivity {
        var found: PlatformActivity? = null
        until("piattaforma aperta") {
            instrumentation.runOnMainSync {
                found = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .filterIsInstance<PlatformActivity>().firstOrNull()
            }
            found != null
        }
        return found!!
    }

    private fun js(code: String): String {
        val result = CompletableFuture<String>()
        val activity = activity()
        instrumentation.runOnMainSync { activity.web.evaluateJavascript(code) { result.complete(it) } }
        return result.get(10, TimeUnit.SECONDS).trim('"')
    }

    private fun until(what: String, ms: Long = 20000, test: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            if (test()) return
            Thread.sleep(250)
        }
        throw AssertionError("tempo scaduto: $what")
    }

    private fun log(expected: String) = until("log «$expected»") { js("log.textContent") == expected }
    private fun loaded() = until("pagina") { js("document.readyState+typeof salva") == "completefunction" }
    private fun saveInSystemDialog() = tap(text("save|salva"))
    private fun tasks() = context.getSystemService(ActivityManager::class.java).appTasks.count { it.taskInfo.baseIntent.data?.scheme == "argos" }
    private fun open(another: Boolean = false) =
        context.startActivity(PlatformActivity.intent(context, "prova-uno", another).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    @Test
    fun tutto() {
        serve()
        // Il file come arriva da un'e-mail o da una chat.
        val config = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "piattaforme.json")
            put(MediaStore.Downloads.MIME_TYPE, "application/json")
        })!!
        resolver.openOutputStream(config)!!.use {
            it.write("""{"piattaforme":[{"nome":"Prova uno","url":"http://localhost:4599"},{"nome":"","url":""}]}""".toByteArray())
        }

        step("configurazione") {
            context.startActivity(
                Intent(Intent.ACTION_VIEW).setDataAndType(config, "application/json").setPackage(context.packageName)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION),
            )
            assertNotNull(device.wait(Until.findObject(By.textContains("localhost:4599")), 20000))
            shot("configurazione")
            tap(text("installa"))
        }
        step("icona in home") {
            tap(text("aggiungi"), 40000)
            Thread.sleep(1500)
            shot("icona")
            tap(text("add to home screen|add automatically|add"))
            val shortcuts = context.getSystemService(ShortcutManager::class.java)
            until("icona aggiunta") { shortcuts.pinnedShortcuts.any { it.id == "prova-uno" } }
        }
        step("piattaforma") {
            shot("elenco")
            tap(By.text("Prova uno"))
            loaded()
            assertEquals("true", js("matchMedia('(display-mode: standalone)').matches"))
            shot("piattaforma")
        }
        step("salva con nome") {
            js("void salva()")
            saveInSystemDialog()
            log("primo testo lungo|primo testo lungo")
        }
        step("salva senza domande") {
            js("void ancora('secondo')")
            log("secondo|secondo")
            val uri = resolver.persistedUriPermissions.first { it.isWritePermission }.uri
            assertEquals("secondo", resolver.openInputStream(uri)!!.use { String(it.readBytes()) })
        }
        step("il file resta scrivibile dopo aver riaperto") {
            val activity = activity()
            instrumentation.runOnMainSync { activity.finishAndRemoveTask() }
            until("chiusa") { tasks() == 0 }
            open()
            loaded()
            js("void ancora('terzo')")
            log("terzo|terzo")
        }
        step("file creato dalla pagina") {
            js("scarica()")
            saveInSystemDialog()
            assertNotNull(device.wait(Until.findObject(By.textContains("salvato")), 15000))
            shot("salvato")
            tap(text("chiudi"))
        }
        step("allegato con accesso") {
            js("att.click()")
            assertNotNull(device.wait(Until.findObject(By.textContains("perché")), 15000))
            saveInSystemDialog()
            assertNotNull(device.wait(Until.findObject(By.textContains("salvato")), 15000))
            tap(text("chiudi"))
            until("finestra dell'allegato chiusa") { activity().windows == 1 }
        }
        step("carica un file") {
            tap(By.clazz("android.widget.Button").text(Pattern.compile("choose.*", Pattern.CASE_INSENSITIVE)))
            Thread.sleep(2000)
            shot("scelta")
            tap(By.textContains("rapporto"))
            log("caricato rapporto.csv a;b")
        }
        step("finestra aperta dalla pagina") {
            js("finestra()")
            until("due finestre") { activity().windows == 2 }
            assertNotNull(device.wait(Until.findObject(By.textContains("pronta")), 10000))
            device.pressBack()
            until("una finestra") { activity().windows == 1 }
        }
        step("posizione") {
            js("dove()")
            tap(text("while using the app|only this time"))
            until("risposta") { js("log.textContent").startsWith("posizione") }
            assertTrue(js("log.textContent"), js("log.textContent") != "posizione 1")
        }
        step("piattaforma interna in http") {
            // Con il suo indirizzo di rete il telefono non è più «localhost».
            val host = NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }
                .first { it is Inet4Address && !it.isLoopbackAddress }.hostAddress
            Store(context).save(Core.parse("""{"piattaforme":[{"nome":"Interna","url":"http://$host:4599"}]}""").first(), null)
            context.startActivity(PlatformActivity.intent(context, "interna").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            until("interna aperta") { js("location.hostname") == host }
            loaded()
            js("void salva()")
            saveInSystemDialog()
            log("primo testo lungo|primo testo lungo")
            js("intranet()")
            log("qui 45.5")
            js("void copia()")
            log("copiato 36 false")
            shot("interna")
            val activity = activity()
            instrumentation.runOnMainSync {
                assertEquals("copiato", context.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text.toString())
                activity.finishAndRemoveTask()
            }
            Store(context).remove("interna")
            open()
            until("prima piattaforma") { js("location.hostname") == "localhost" }
        }
        step("dettatura") {
            js("detta()")
            tap(text("while using the app|only this time"))
            log("frase 1 it-IT,frase 2 it-IT,")
        }
        step("sito esterno") {
            js("ext.click()")
            until("altra app") { device.currentPackageName != context.packageName }
            open()
            assertEquals("Prova uno", js("document.title"))
            assertEquals(1, tasks())
        }
        step("nuova finestra") {
            open(another = true)
            until("due schede") { tasks() == 2 }
            loaded()
            assertTrue(js("document.cookie").contains("sessione=uno"))
            device.pressRecentApps()
            Thread.sleep(1500)
            shot("recenti")
        }
        step("rimozione") {
            context.startActivity(Intent(context, ManagerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            tap(By.desc("Altro su Prova uno"))
            tap(text("rimuovi"))
            assertNotNull(device.wait(Until.findObject(By.textStartsWith("Rimuovere")), 5000))
            tap(text("rimuovi"))
            until("rimossa") { Store(context).all().isEmpty() && tasks() == 0 }
            assertTrue(resolver.persistedUriPermissions.isEmpty())
            assertNotNull(device.wait(Until.findObject(By.textStartsWith("Nessuna piattaforma")), 5000))
            shot("vuoto")
        }
    }
}

package argos

import org.json.JSONArray
import org.json.JSONObject

/** Le regole in Rust (`android/native`), uguali a quelle di Windows. */
object Core {
    init { System.loadLibrary("argos") }

    @JvmStatic private external fun call(op: String, a: String, b: String): String?

    val displayMode: String by lazy { call("display-mode", "", "")!! }
    val latestRelease: String by lazy { call("latest", "", "")!! }

    /** Le piattaforme del file, o un errore da mostrare. */
    fun parse(text: String): List<Platform> {
        val answer = JSONObject(call("parse", text, "")!!)
        val list = answer.optJSONArray("ok") ?: throw Problem(answer.getString("error"))
        return List(list.length()) { Platform(list.getJSONObject(it)) }
    }

    enum class Destination { INSIDE, SYSTEM, GOOGLE, BLOCKED }

    fun destination(p: Platform, url: String): Destination = when (call("destination", p.json, url)) {
        "inside" -> Destination.INSIDE
        "system" -> Destination.SYSTEM
        "google" -> Destination.GOOGLE
        else -> Destination.BLOCKED
    }

    fun owns(p: Platform, url: String) = call("owns", p.json, url) == "true"
    fun origins(p: Platform): Set<String> = JSONArray(call("origins", p.json, "")).strings().toSet()
    fun pageIcons(html: String, base: String) = call("page-icons", html, base)?.let(::JSONObject)
    fun manifestIcons(json: String, base: String) = call("manifest-icons", json, base)?.let { JSONArray(it).strings() }.orEmpty()
    fun newVersion(location: String, current: String) = call("new-version", location, current)
}

/** Un errore già scritto per chi usa Argos. */
class Problem(message: String) : Exception(message)

fun JSONArray.strings(): List<String> = List(length()) { getString(it) }

/** Una piattaforma, come la descrive `argos-core`. */
class Platform(data: JSONObject) {
    val json: String = data.toString()
    val id: String = data.getString("id")
    val name: String = data.getString("name")
    val url: String = data.getString("url")
    val extraHosts: List<String> = data.optJSONArray("extra_hosts")?.strings().orEmpty()
}

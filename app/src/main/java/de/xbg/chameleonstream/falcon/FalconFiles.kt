package de.xbg.chameleonstream.falcon

import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * SD card of the Falcon over its web server (nginx on port 80, root /sdcard/falcon/):
 *   GET /folderlist/<dir>/       JSON directory listing (name, type, mtime, size)
 *   GET /files/play/<path>.mp4   streamable MP4 (seekable)
 *   GET /files/download/<path>   download
 *   GET /files/delete/<path>     delete
 * Requires a card; without one /folderlist/ answers 404.
 */
class FalconFiles(private val host: String, private val network: android.net.Network? = null) {
    /** [time] = modification time in ms (0 if unknown), [mtime] as the Falcon reports it. */
    data class Entry(val path: String, val name: String, val dir: Boolean, val size: Long, val mtime: String, val time: Long = parseTime(mtime))

    fun url(kind: String, path: String) = "http://$host/files/$kind/" + path.split('/').joinToString("/") { enc(it) }

    /** Lists [dir] (relative, "" = card root); null when there is no card or no answer. */
    fun list(dir: String = ""): List<Entry>? {
        val u = "http://$host/folderlist/" + (if (dir.isEmpty()) "" else dir.split('/').joinToString("/") { enc(it) } + "/")
        val c = open(u)
        return try {
            if (c.responseCode != 200) return null
            val arr = JSONArray(c.inputStream.bufferedReader().readText())
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val name = o.optString("name")
                Entry(if (dir.isEmpty()) name else "$dir/$name", name, o.optString("type") == "directory", o.optLong("size"), o.optString("mtime"))
            }.filterNot { it.name.startsWith(".") }
        } catch (e: Exception) { null } finally { c.disconnect() }
    }

    /** All video and photo files below [dir], newest first (walks at most [depth] levels). */
    fun media(dir: String = "", depth: Int = 3): List<Entry>? {
        val top = list(dir) ?: return null
        val out = ArrayList<Entry>()
        for (e in top) {
            if (e.dir) { if (depth > 0) media(e.path, depth - 1)?.let(out::addAll) }
            else if (e.name.lowercase().let { it.endsWith(".mp4") || it.endsWith(".jpg") || it.endsWith(".jpeg") }) out.add(e)
        }
        return out.sortedByDescending { it.time }
    }

    fun delete(path: String): Boolean {
        val c = open(url("delete", path))
        return try { c.responseCode == 200 } catch (e: Exception) { false } finally { c.disconnect() }
    }

    /** HTTP over the network that reaches the Falcon (on its hotspot the default route is mobile data). */
    fun open(u: String, readTimeoutMs: Int = 8000): HttpURLConnection =
        ((network?.openConnection(URL(u)) ?: URL(u).openConnection()) as HttpURLConnection).apply {
            connectTimeout = 4000; readTimeout = readTimeoutMs
        }

    /** Any path on the Falcon's web server, e.g. the pitch scan photos under elecfence/. */
    fun openPath(path: String, readTimeoutMs: Int = 15000) = open("http://$host/$path", readTimeoutMs)

    companion object {
        /** nginx autoindex JSON gives RFC 1123 dates ("Wed, 02 Dec 2026 22:14:36 GMT"). */
        fun parseTime(mtime: String): Long = runCatching {
            java.text.SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", java.util.Locale.US).parse(mtime)?.time
        }.getOrNull() ?: 0L
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}

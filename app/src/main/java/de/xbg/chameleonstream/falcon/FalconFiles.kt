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
    data class Entry(val path: String, val name: String, val dir: Boolean, val size: Long, val mtime: String)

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
        return out.sortedByDescending { it.mtime }
    }

    fun delete(path: String): Boolean {
        val c = open(url("delete", path))
        return try { c.responseCode == 200 } catch (e: Exception) { false } finally { c.disconnect() }
    }

    private fun open(u: String): HttpURLConnection =
        ((network?.openConnection(URL(u)) ?: URL(u).openConnection()) as HttpURLConnection).apply {
            connectTimeout = 4000; readTimeout = 8000
        }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}

package de.xbg.chamelcon.falcon

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import org.json.JSONArray
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

/**
 * Highlights of the Falcon's SD recordings. A tap on "★ Mark" while the Falcon records (APR)
 * is written by the Falcon to `<day>/.data/<recording>.mark` on the card:
 *   [{"type":"start","time":0},{"type":"click","time":6},…]   (seconds into the recording)
 * A clip around each mark is copied out of the recording over Wi-Fi (only the bytes it needs,
 * by HTTP range requests; no re-encoding) and saved in the phone's gallery.
 */
object FalconHighlights {
    const val BEFORE_S = 10
    const val AFTER_S = 5

    /** Seconds of the marks in [recording] (path on the card, e.g. 20261204/VID_….mp4). Empty when none. */
    fun marks(files: FalconFiles, recording: String): List<Int> {
        val c = files.open(files.url("download", markPath(recording)))
        return try {
            if (c.responseCode != 200) emptyList() else parse(c.inputStream.bufferedReader().readText())
        } catch (e: Exception) { emptyList() } finally { c.disconnect() }
    }

    fun markPath(recording: String): String {
        val dir = recording.substringBeforeLast('/', "")
        val name = recording.substringAfterLast('/').substringBeforeLast('.')
        return (if (dir.isEmpty()) "" else "$dir/") + ".data/$name.mark"
    }

    fun parse(json: String): List<Int> = runCatching {
        val a = JSONArray(json)
        (0 until a.length()).map { a.getJSONObject(it) }.filter { it.optString("type") == "click" }.map { it.optInt("time") }.sorted()
    }.getOrDefault(emptyList())

    /**
     * Saves one clip per mark ([BEFORE_S] before to [AFTER_S] after) to the gallery; returns where.
     * [progress] gets "clip 2 of 3"-style texts. Blocking.
     */
    fun saveClips(ctx: Context, files: FalconFiles, recording: FalconFiles.Entry, marks: List<Int>, progress: (String) -> Unit): String {
        val url = files.url("download", recording.path)
        val base = recording.name.substringBeforeLast('.')
        marks.forEachIndexed { i, t ->
            progress("Saving highlight ${i + 1} of ${marks.size} …")
            val name = "Highlight_${base}_%02d-%02d.mp4".format(t / 60, t % 60)
            write(ctx, name) { muxer -> cut(RangeSource(files, url, recording.size), muxer, (t - BEFORE_S).coerceAtLeast(0) * 1_000_000L, (t + AFTER_S) * 1_000_000L) }
        }
        return if (Build.VERSION.SDK_INT >= 29) "gallery, album Chamelcon" else folder(ctx).path
    }

    /** Copies [startUs, endUs] of [src] into [muxer], from the key frame before [startUs], timestamps from 0. */
    private fun cut(src: MediaDataSource, muxer: MediaMuxer, startUs: Long, endUs: Long) {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(src)
            val tracks = HashMap<Int, Int>()
            var maxSize = 1 shl 20
            var videoTrack = -1
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (!mime.startsWith("video/") && !mime.startsWith("audio/")) continue
                if (mime.startsWith("video/") && videoTrack < 0) videoTrack = i
                ex.selectTrack(i)
                tracks[i] = muxer.addTrack(f)
                if (f.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) maxSize = maxOf(maxSize, f.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
            }
            if (videoTrack < 0) throw IOException("the recording has no video")
            ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val buf = ByteBuffer.allocateDirect(maxOf(maxSize, 8 shl 20))
            val info = MediaCodec.BufferInfo()
            muxer.start()
            var first = -1L
            while (true) {
                val track = ex.sampleTrackIndex
                if (track < 0) break
                val time = ex.sampleTime
                if (time > endUs) break
                val size = ex.readSampleData(buf, 0)
                if (size < 0) break
                // The clip starts at the video key frame; earlier audio would play over no picture.
                if (first < 0 && track == videoTrack && ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) first = time
                if (first >= 0 && time >= first) {
                    info.set(0, size, time - first, if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                    tracks[track]?.let { muxer.writeSampleData(it, buf, info) }
                }
                ex.advance()
            }
            if (first < 0) throw IOException("the mark lies after the end of the recording")
            muxer.stop()
        } finally { ex.release() }
    }

    /** A new MP4 in the gallery (album Chamelcon), shown only once complete. */
    private fun write(ctx: Context, name: String, fill: (MediaMuxer) -> Unit) {
        if (Build.VERSION.SDK_INT >= 29) {
            val resolver = ctx.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Chamelcon")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
                ?: throw IOException("the phone's video folder did not take a new file")
            try {
                (resolver.openFileDescriptor(uri, "rw") ?: throw IOException("the phone's video folder did not open the new file")).use { fd ->
                    val m = MediaMuxer(fd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                    try { fill(m) } finally { runCatching { m.release() } }
                }
                resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
            } catch (e: Exception) {
                runCatching { resolver.delete(uri, null, null) }
                throw e
            }
        } else {
            val f = File(folder(ctx).apply { mkdirs() }, name)
            try {
                val m = MediaMuxer(f.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                try { fill(m) } finally { runCatching { m.release() } }
            } catch (e: Exception) { f.delete(); throw e }
        }
    }

    private fun folder(ctx: Context) = File(ctx.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: ctx.filesDir, "Highlights")

    /**
     * The recording on the card as a random-access source: blocks of [BLOCK] bytes fetched with
     * HTTP range requests over the network that reaches the Falcon, a few kept in memory.
     */
    private class RangeSource(private val files: FalconFiles, private val url: String, private val length: Long) : MediaDataSource() {
        private val cache = object : LinkedHashMap<Long, ByteArray>(8, 0.75f, true) {
            override fun removeEldestEntry(e: MutableMap.MutableEntry<Long, ByteArray>?) = size > 12
        }

        override fun getSize() = length

        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (position >= length) return -1
            var done = 0
            while (done < size && position + done < length) {
                val p = position + done
                val block = p / BLOCK
                val data = cache[block] ?: fetch(block).also { cache[block] = it }
                val inBlock = (p - block * BLOCK).toInt()
                val n = minOf(size - done, data.size - inBlock)
                if (n <= 0) break
                System.arraycopy(data, inBlock, buffer, offset + done, n)
                done += n
            }
            return if (done == 0) -1 else done
        }

        private fun fetch(block: Long): ByteArray {
            val from = block * BLOCK
            val to = minOf(length, from + BLOCK) - 1
            var last: Exception? = null
            repeat(3) {  // Wi-Fi hiccups: try again before the clip fails
                val c = files.open(url, readTimeoutMs = 15000)
                try {
                    c.setRequestProperty("Range", "bytes=$from-$to")
                    if (c.responseCode != 206 && c.responseCode != 200) throw IOException("the Falcon answered ${c.responseCode}")
                    val bytes = c.inputStream.use { it.readBytes() }
                    // 200 = the whole file (no range support): take the part asked for
                    return if (c.responseCode == 200) bytes.copyOfRange(from.toInt(), (to + 1).toInt()) else bytes
                } catch (e: Exception) { last = e } finally { c.disconnect() }
            }
            throw IOException("reading the recording failed: ${last?.message}")
        }

        override fun close() { cache.clear() }

        companion object { const val BLOCK = 1L shl 20 }
    }
}

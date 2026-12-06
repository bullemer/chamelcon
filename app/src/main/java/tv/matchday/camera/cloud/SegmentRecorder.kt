package tv.matchday.camera.cloud

import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import java.nio.ByteBuffer
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Writes already encoded H.264/H.265 + AAC into MP4 pieces of [segmentMs] in [store]
 * (a session folder for the cloud, the phone's video folder). A new piece starts at the first
 * key frame after the time is up, when the piece gets too large for an MP4 file, or when the
 * video format changes (e.g. the Falcon stepped to another resolution), so every piece plays
 * on its own. [onPiece] is called for every finished piece (for the upload queue).
 *
 * Producers call from their own threads; writing happens on one background thread with a
 * bounded queue (if storage is too slow, frames are dropped up to the next key frame).
 */
class SegmentRecorder(
    private val store: PieceStore,
    private val segmentMs: Long,
    private val expectAudio: Boolean,
    private val onPiece: () -> Unit,
    private val onError: (String) -> Unit,
    /** After the last piece is closed (stop or error). */
    private val onFinished: () -> Unit = {},
) {
    private class Sample(val video: Boolean, val data: ByteArray, val ptsUs: Long, val key: Boolean)
    private sealed class Cmd {
        class S(val s: Sample) : Cmd()
        class VideoFormat(val f: MediaFormat) : Cmd()
        class AudioFormat(val f: MediaFormat) : Cmd()
        object Stop : Cmd()
    }

    private val queue = LinkedBlockingQueue<Cmd>(900)
    @Volatile private var dropUntilKey = false
    @Volatile var running = true; private set
    /** Bytes written to the current and finished pieces. */
    @Volatile var bytesWritten = 0L; private set
    @Volatile var pieces = 0; private set

    private var videoFormat: MediaFormat? = null
    private var audioFormat: MediaFormat? = null
    private var formatChanged = false
    private var muxer: MediaMuxer? = null
    private var piece: PieceStore.Piece? = null
    private var pieceBytes = 0L
    private var videoTrack = -1
    private var audioTrack = -1
    private var startUs = 0L
    private var lastVideoUs = -1L
    private var lastAudioUs = -1L
    private var index = 0
    private var videoFormatAtUs = 0L

    private val worker = Thread({ loop() }, "segment-recorder").apply { start() }

    fun setVideoFormat(f: MediaFormat) { offer(Cmd.VideoFormat(f)) }
    fun setAudioFormat(f: MediaFormat) { offer(Cmd.AudioFormat(f)) }

    fun writeVideo(data: ByteArray, ptsUs: Long, key: Boolean) {
        if (!running) return
        if (dropUntilKey) { if (!key) return; dropUntilKey = false }
        if (!queue.offer(Cmd.S(Sample(true, data, ptsUs, key)))) dropUntilKey = true
    }

    fun writeAudio(data: ByteArray, ptsUs: Long) {
        if (running) queue.offer(Cmd.S(Sample(false, data, ptsUs, false)))
    }

    /** Finishes the current piece; returns at once (the writer thread completes it). */
    fun stop() {
        if (!running) return
        running = false
        // Write what is queued, then close; if the writer is stuck, drop the backlog.
        if (!queue.offer(Cmd.Stop, 2, TimeUnit.SECONDS)) { queue.clear(); queue.offer(Cmd.Stop) }
    }

    /**
     * A format change must never be lost: frames after it would be written against the old
     * SPS/PPS and the piece would not play. If the writer is backed up, the queued samples
     * (old format, already late) are dropped instead and video restarts at the next key frame.
     */
    private fun offer(c: Cmd) {
        if (!running || queue.offer(c, 1, TimeUnit.SECONDS)) return
        val backlog = ArrayList<Cmd>()
        queue.drainTo(backlog)
        dropUntilKey = true
        backlog.filter { it !is Cmd.S }.forEach { queue.offer(it) }
        queue.offer(c)
    }

    private fun loop() {
        try { loopInner() } finally { onFinished() }
    }

    private fun loopInner() {
        try {
            while (true) {
                when (val c = queue.take()) {
                    is Cmd.Stop -> { close(); return }
                    is Cmd.VideoFormat -> {
                        if (videoFormat != null && !sameCsd(videoFormat!!, c.f)) formatChanged = true
                        videoFormat = c.f
                    }
                    is Cmd.AudioFormat -> audioFormat = c.f
                    is Cmd.S -> write(c.s)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "recorder stopped", e)
            runCatching { close() }
            running = false
            onError(e.message ?: e.javaClass.simpleName)
        }
    }

    private fun write(s: Sample) {
        if (s.video && s.key) {
            // A clock that jumped back (source restarted) also starts a new piece: frames
            // behind the piece's start could not be placed.
            val due = muxer != null && (formatChanged || s.ptsUs - startUs >= segmentMs * 1000 || s.ptsUs < startUs || pieceBytes >= MAX_PIECE_BYTES)
            if (due) close()
            if (muxer == null) open(s.ptsUs)
        }
        val m = muxer ?: return
        val info = MediaCodec.BufferInfo()
        if (s.video) {
            // MP4 needs strictly increasing timestamps per track.
            val pts = maxOf(s.ptsUs - startUs, lastVideoUs + 1)
            lastVideoUs = pts
            info.set(0, s.data.size, pts, if (s.key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
            m.writeSampleData(videoTrack, ByteBuffer.wrap(s.data), info)
        } else {
            if (audioTrack < 0 || s.ptsUs < startUs) return
            val pts = s.ptsUs - startUs
            if (pts <= lastAudioUs) return
            lastAudioUs = pts
            info.set(0, s.data.size, pts, 0)
            m.writeSampleData(audioTrack, ByteBuffer.wrap(s.data), info)
        }
        bytesWritten += s.data.size; pieceBytes += s.data.size
    }

    /** Opens the next piece at key frame [ptsUs], once the formats are known. */
    private fun open(ptsUs: Long) {
        val vf = videoFormat ?: return
        val af = audioFormat
        // Wait up to 3 s for the audio format, then record video only.
        if (expectAudio && af == null) {
            if (videoFormatAtUs == 0L) videoFormatAtUs = ptsUs
            if (ptsUs - videoFormatAtUs < 3_000_000) return
        }
        if (store.usableSpace < MIN_FREE_BYTES) throw IllegalStateException("phone storage almost full")
        val p = store.create(index + 1)
        val m = p.muxer
        try {
            videoTrack = m.addTrack(vf)
            audioTrack = if (af != null) m.addTrack(af) else -1
            m.start()
        } catch (e: Exception) {
            runCatching { m.release() }; p.finish(false)
            throw e
        }
        index++
        muxer = m; piece = p; pieceBytes = 0
        startUs = ptsUs; lastVideoUs = -1; lastAudioUs = -1
        formatChanged = false
    }

    private fun close() {
        val m = muxer ?: return
        val p = piece
        muxer = null; piece = null
        // stop() writes the index; without it the file does not play.
        val complete = try { m.stop(); true } catch (e: Exception) { Log.w(TAG, "muxer stop", e); false }
        runCatching { m.release() }
        if (p != null && p.finish(complete)) { pieces++; onPiece() }
    }

    private fun sameCsd(a: MediaFormat, b: MediaFormat) =
        listOf("csd-0", "csd-1").all { k -> a.getByteBuffer(k) == b.getByteBuffer(k) }

    companion object {
        private const val TAG = "SegmentRecorder"
        private const val MIN_FREE_BYTES = 500L * 1024 * 1024
        /** MP4 files written by Android stay under 4 GB; a piece is closed well before. */
        private const val MAX_PIECE_BYTES = 3_500L * 1024 * 1024
    }
}

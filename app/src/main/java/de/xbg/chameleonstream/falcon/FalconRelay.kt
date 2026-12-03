package de.xbg.chameleonstream.falcon

import android.media.MediaCodec
import android.os.Handler
import android.os.Looper
import com.pedro.common.ConnectChecker
import com.pedro.rtmp.rtmp.RtmpClient
import com.pedro.srt.srt.SrtClient
import java.nio.ByteBuffer

/**
 * Forwards the Falcon's H.264/AAC to SRT (broadcast-control) or RTMP without re-encoding.
 * Connects once the first SPS/PPS arrived, starts sending at the next key frame and keeps
 * timestamps relative to that frame. Reconnects after failures while [running].
 */
class FalconRelay(
    private val url: String,
    private val width: Int,
    private val height: Int,
    private val onStatus: (String) -> Unit,
) : FalconDepay.Sink, ConnectChecker {

    private val isSrt = url.startsWith("srt://", ignoreCase = true)
    private val srt = if (isSrt) SrtClient(this) else null
    private val rtmp = if (!isSrt) RtmpClient(this) else null
    private val main = Handler(Looper.getMainLooper())

    @Volatile var running = true; private set
    private var sentSps: ByteArray? = null
    private var sentPps: ByteArray? = null
    @Volatile private var connected = false
    @Volatile private var started = false
    private var baseMs = 0L
    var sentFrames = 0L; private set

    override fun onVideo(nals: List<ByteArray>, keyFrame: Boolean, ptsMs: Long, sps: ByteArray?, pps: ByteArray?) {
        if (!running) return
        // First SPS/PPS: configure and connect. A changed SPS/PPS (the Falcon stepped to another
        // level of its bitrate ladder, e.g. 1080p -> 720p) must reach the output too, or the
        // receiver decodes the new frames with the old parameters.
        if (keyFrame && sps != null && pps != null && !(sps.contentEquals(sentSps) && pps.contentEquals(sentPps))) {
            val first = sentSps == null
            sentSps = sps; sentPps = pps
            val s = ByteBuffer.wrap(START + sps); val p = ByteBuffer.wrap(START + pps)
            srt?.setVideoInfo(s, p, null); rtmp?.setVideoInfo(s, p, null)
            if (first) {
                srt?.setAudioInfo(48_000, true)
                rtmp?.apply { setAudioInfo(48_000, true); setVideoResolution(width, height); setFps(30) }
                onStatus("Connecting output …")
                connect()
            }
        }
        if (!connected) return
        if (!started) { if (!keyFrame) return; started = true; baseMs = ptsMs }
        val size = nals.sumOf { it.size + 4 }
        val buf = ByteBuffer.allocate(size)
        nals.forEach { buf.put(START); buf.put(it) }
        buf.flip()
        val info = MediaCodec.BufferInfo().apply {
            set(0, size, (ptsMs - baseMs) * 1000, if (keyFrame) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
        }
        srt?.sendVideo(buf, info); rtmp?.sendVideo(buf, info)
        sentFrames++
    }

    override fun onAudio(aac: ByteArray, ptsMs: Long, sampleRate: Int, channels: Int) {
        if (!running || !connected || !started || ptsMs < baseMs) return
        val info = MediaCodec.BufferInfo().apply { set(0, aac.size, (ptsMs - baseMs) * 1000, 0) }
        val b = ByteBuffer.wrap(aac)
        srt?.sendAudio(b, info); rtmp?.sendAudio(b, info)
    }

    private fun connect() {
        started = false
        srt?.connect(url); rtmp?.connect(url)
    }

    fun stop() {
        running = false; connected = false
        main.removeCallbacksAndMessages(null)
        srt?.disconnect(); rtmp?.disconnect()
    }

    override fun onConnectionStarted(url: String) {}
    override fun onConnectionSuccess() { connected = true; started = false; onStatus("Output connected") }
    override fun onConnectionFailed(reason: String) {
        connected = false
        if (!running) return
        onStatus("Output failed ($reason), retrying …")
        main.postDelayed({ if (running) { srt?.disconnect(); rtmp?.disconnect(); connect() } }, 2000)
    }
    override fun onNewBitrate(bitrate: Long) {}
    override fun onDisconnect() { connected = false; if (running) onStatus("Output disconnected") }
    override fun onAuthError() { onStatus("Output: authentication error"); stop() }
    override fun onAuthSuccess() {}

    companion object { private val START = byteArrayOf(0, 0, 0, 1) }
}

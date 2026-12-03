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
    @Volatile private var infoSet = false
    @Volatile private var connected = false
    @Volatile private var started = false
    private var baseMs = 0L
    var sentFrames = 0L; private set
    var sentBytes = 0L; private set

    override fun onVideo(nals: List<ByteArray>, keyFrame: Boolean, ptsMs: Long, sps: ByteArray?, pps: ByteArray?) {
        if (!running) return
        if (!infoSet && sps != null && pps != null) {
            infoSet = true
            val s = ByteBuffer.wrap(START + sps); val p = ByteBuffer.wrap(START + pps)
            srt?.apply { setVideoInfo(s, p, null); setAudioInfo(48_000, true); setReTries(1000) }
            rtmp?.apply { setVideoInfo(s, p, null); setAudioInfo(48_000, true); setVideoResolution(width, height); setFps(30); setReTries(1000) }
            onStatus("Connecting output …")
            connect()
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
        sentFrames++; sentBytes += size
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

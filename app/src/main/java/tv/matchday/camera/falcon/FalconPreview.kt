package tv.matchday.camera.falcon

import android.media.MediaCodec
import android.media.MediaFormat
import android.view.Surface
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Shows the Falcon's H.264 on a [Surface] with MediaCodec. Low latency over smoothness: frames
 * are rendered as soon as they are decoded; when the decoder falls behind, queued frames are
 * dropped and decoding restarts at the next key frame (the Falcon sends one per second).
 */
class FalconPreview(private val surface: Surface) : FalconDepay.Sink {
    private class Frame(val data: ByteArray, val key: Boolean, val ptsMs: Long, val sps: ByteArray?, val pps: ByteArray?)

    private val queue = ArrayBlockingQueue<Frame>(15)
    @Volatile private var running = true
    @Volatile private var needKey = true
    @Volatile var width = 0; private set
    @Volatile var height = 0; private set
    private val worker = Thread({ loop() }, "falcon-preview").apply { start() }

    override fun onVideo(nals: List<ByteArray>, keyFrame: Boolean, ptsMs: Long, sps: ByteArray?, pps: ByteArray?) {
        if (!running) return
        if (needKey) { if (!keyFrame) return; needKey = false }
        val size = nals.sumOf { it.size + 4 }
        val buf = ByteArray(size)
        var o = 0
        for (n in nals) { buf[o + 3] = 1; System.arraycopy(n, 0, buf, o + 4, n.size); o += n.size + 4 }
        if (!queue.offer(Frame(buf, keyFrame, ptsMs, sps, pps))) { queue.clear(); needKey = true }
    }

    override fun onAudio(aac: ByteArray, ptsMs: Long, sampleRate: Int, channels: Int) {}

    /** Stops decoding and waits briefly until the decoder has let go of the surface. */
    fun release() {
        running = false
        worker.interrupt()
        runCatching { worker.join(400) }
    }

    private fun loop() {
        var codec: MediaCodec? = null
        var codecSps: ByteArray? = null
        val info = MediaCodec.BufferInfo()
        var failures = 0
        fun drop() { codec?.let { c -> runCatching { c.stop() }; runCatching { c.release() } }; codec = null; codecSps = null }
        try {
            while (running) {
                val f = queue.poll(200, TimeUnit.MILLISECONDS) ?: continue
                try {
                    if (codec == null || (f.key && f.sps != null && !f.sps.contentEquals(codecSps))) {
                        if (!f.key || f.sps == null || f.pps == null) continue
                        drop()
                        codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).apply {
                            val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 1920, 1080).apply {
                                setByteBuffer("csd-0", ByteBuffer.wrap(START + f.sps))
                                setByteBuffer("csd-1", ByteBuffer.wrap(START + f.pps))
                                if (android.os.Build.VERSION.SDK_INT >= 30) setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                            }
                            configure(fmt, surface, null, 0)
                            start()
                        }
                        codecSps = f.sps
                    }
                    val c = codec ?: continue
                    val inIdx = c.dequeueInputBuffer(20_000)
                    if (inIdx >= 0) {
                        c.getInputBuffer(inIdx)!!.apply { clear(); put(f.data) }
                        c.queueInputBuffer(inIdx, 0, f.data.size, f.ptsMs * 1000, if (f.key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                    } else { queue.clear(); needKey = true }  // decoder stuck: skip to the next key frame
                    drain(c, info)
                    failures = 0
                } catch (e: InterruptedException) {
                    throw e
                } catch (e: Exception) {
                    // Decoder error (damaged frame, surface busy for a moment): start again at the
                    // next key frame. Give up only when it keeps failing (surface gone).
                    drop(); queue.clear(); needKey = true
                    if (++failures >= 5) break
                    Thread.sleep(200)
                }
            }
        } catch (_: InterruptedException) {
        } finally {
            drop()
        }
    }

    private fun drain(c: MediaCodec, info: MediaCodec.BufferInfo) {
        while (true) {
            val out = c.dequeueOutputBuffer(info, 0)
            when {
                out >= 0 -> c.releaseOutputBuffer(out, true)
                out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> c.outputFormat.let {
                    width = it.getInteger(MediaFormat.KEY_WIDTH); height = it.getInteger(MediaFormat.KEY_HEIGHT)
                }
                else -> return
            }
        }
    }

    companion object { private val START = byteArrayOf(0, 0, 0, 1) }
}

/**
 * Fans the pulled stream out to the live relay, the preview and the cloud recording; each may
 * come and go. Timestamps pass through one [FalconTimeline], so a restarted Falcon clock
 * (push stream started again after a stall) does not reach the outputs as a jump back.
 */
class FalconFanout : FalconDepay.Sink {
    private val timeline = FalconTimeline()
    @Volatile var relay: FalconRelay? = null
    @Volatile var preview: FalconPreview? = null
    /** Cloud recording of the same frames (no re-encode). */
    @Volatile var recorder: FalconDepay.Sink? = null
    /** Mute and the choice of microphone for what is sent and recorded. */
    @Volatile var sound: FalconSound? = null

    override fun onVideo(nals: List<ByteArray>, keyFrame: Boolean, ptsMs: Long, sps: ByteArray?, pps: ByteArray?) {
        val t = timeline.map(ptsMs)
        relay?.onVideo(nals, keyFrame, t, sps, pps)
        preview?.onVideo(nals, keyFrame, t, sps, pps)
        recorder?.onVideo(nals, keyFrame, t, sps, pps)
    }

    override fun onAudio(aac: ByteArray, ptsMs: Long, sampleRate: Int, channels: Int) {
        val t = timeline.map(ptsMs)
        val r = relay; val rec = recorder
        if (r == null && rec == null) return   // preview only: no sound, and no open microphone
        val frame = sound?.frame(aac, sampleRate, channels) ?: aac
        r?.onAudio(frame, t, sampleRate, channels)
        rec?.onAudio(frame, t, sampleRate, channels)
    }
}

package tv.matchday.camera.falcon

import android.content.Context
import android.media.MediaCodec
import android.media.MediaFormat
import com.pedro.encoder.audio.AudioEncoder
import com.pedro.encoder.audio.GetAudioData
import com.pedro.encoder.input.sources.audio.MicrophoneSource
import tv.matchday.camera.Mics
import java.nio.ByteBuffer

/**
 * The sound of what the Falcon screen sends and records: the Falcon's own microphone, a
 * microphone on this phone instead (commentary), or silence (mute).
 *
 * The Falcon's audio frames keep pacing the sound: each one is passed on, or replaced by a
 * frame of the same length from the phone's microphone or by a silent one. So timestamps,
 * frame rate and format of the outgoing audio never change, whatever is chosen, and the
 * choice can change in the middle of a stream.
 *
 * Sound from the phone runs ahead of the picture by the Falcon's delay (a few tenths of a
 * second): the picture is that old when it arrives, the phone's sound is from now.
 *
 * The recording on the Falcon's SD card is made by the Falcon itself and always has its sound.
 */
class FalconSound(private val open: (key: String, sampleRate: Int, channels: Int) -> MicFeed?, private val onProblem: (String) -> Unit) {
    /** With the microphones of this phone. */
    constructor(ctx: Context, onProblem: (String) -> Unit) :
        this({ key, rate, channels -> PhoneMic(ctx, key, rate, channels).takeIf { it.start() } }, onProblem)

    @Volatile var muted = false
    /** [FALCON] or a [Mics] key (microphone of this phone). */
    @Volatile var micKey: String = FALCON

    private var mic: MicFeed? = null
    private var failed: String? = null   // key whose microphone could not be opened; not retried per frame

    /** The frame to send in place of [aac], one of the Falcon's audio frames. */
    @Synchronized
    fun frame(aac: ByteArray, sampleRate: Int, channels: Int): ByteArray {
        val key = micKey
        if (key == FALCON) {
            closeMic()
            return if (muted) silence(channels) else aac
        }
        // Also while muted: the microphone stays open, so unmuting is heard at once.
        val m = mic?.takeIf { it.key == key && it.sampleRate == sampleRate && it.channels == channels } ?: openMic(key, sampleRate, channels)
        val own = m?.queue?.take()
        return when {
            muted -> silence(channels)
            m == null -> aac              // no microphone: the Falcon's sound rather than none
            else -> own ?: silence(channels)
        }
    }

    private fun openMic(key: String, sampleRate: Int, channels: Int): MicFeed? {
        closeMic()
        if (failed == key) return null
        val m = open(key, sampleRate, channels)
        if (m == null) {
            failed = key
            onProblem("The phone's microphone could not be opened: using the Falcon's sound")
            return null
        }
        failed = null
        mic = m
        return m
    }

    private fun closeMic() { mic?.stop(); mic = null }

    /** Nothing is being sent or recorded any more: let go of the microphone. */
    @Synchronized
    fun release() { closeMic(); failed = null }

    companion object {
        const val FALCON = "falcon"

        // One AAC-LC frame of digital silence (1024 samples), as an encoder writes it for
        // silent input. Checked with ffmpeg at 48 and 44.1 kHz: decodes without error to -91 dB.
        private val SILENCE_STEREO = byteArrayOf(0x21, 0x10, 0x04, 0x60, 0x8C.toByte(), 0x1C)
        private val SILENCE_MONO = byteArrayOf(0x01, 0x18, 0x20, 0x07)

        fun silence(channels: Int): ByteArray = if (channels == 1) SILENCE_MONO else SILENCE_STEREO
    }
}

/**
 * Encoded frames from the phone's microphone waiting for their turn. Both sides deliver in
 * bursts (the microphone in blocks, the Falcon two frames per packet), so a few frames are
 * collected before the first is handed out, again after running empty; a full queue drops the
 * oldest, which keeps the delay bounded when the two clocks drift apart.
 */
class MicQueue(private val prime: Int = 3, private val max: Int = 10) {
    private val frames = ArrayDeque<ByteArray>()
    private var primed = false
    var dropped = 0L; private set

    @Synchronized fun offer(frame: ByteArray) {
        if (frames.size >= max) { frames.removeFirst(); dropped++ }
        frames.addLast(frame)
    }

    /** The next frame, or null while collecting (send silence for that frame). */
    @Synchronized fun take(): ByteArray? {
        if (!primed) { if (frames.size < prime) return null; primed = true }
        if (frames.isEmpty()) { primed = false; return null }
        return frames.removeFirst()
    }

    @Synchronized fun size() = frames.size
}

/** A running microphone that delivers AAC frames in the Falcon's audio format into [queue]. */
interface MicFeed {
    val key: String
    val sampleRate: Int
    val channels: Int
    val queue: MicQueue
    fun stop()
}

/** A microphone of this phone, encoded to AAC frames in the Falcon's audio format. */
private class PhoneMic(private val ctx: Context, override val key: String, override val sampleRate: Int, override val channels: Int) : GetAudioData, MicFeed {
    override val queue = MicQueue()
    private val source = MicrophoneSource()
    private val encoder = AudioEncoder(this)

    fun start(): Boolean = try {
        val stereo = channels != 1
        if (encoder.prepareAudioEncoder(128_000, sampleRate, stereo) && source.init(sampleRate, stereo, false, false)) {
            Mics.device(ctx, key)?.let { runCatching { source.setPreferredDevice(it) } }
            encoder.start()
            source.start(encoder)
            true
        } else { stop(); false }
    } catch (e: Exception) {   // no permission, microphone in use by a call, …
        android.util.Log.w("MatchdayCamera", "phone microphone for the Falcon stream failed", e)
        stop(); false
    }

    override fun stop() {
        runCatching { source.stop() }
        runCatching { source.release() }
        runCatching { encoder.stop() }
    }

    override fun getAudioData(aacBuffer: ByteBuffer, info: MediaCodec.BufferInfo) {
        if (info.size <= 0 || info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) return
        val frame = ByteArray(info.size)
        aacBuffer.duplicate().apply { position(info.offset); limit(info.offset + info.size) }.get(frame)
        queue.offer(frame)
    }

    override fun onAudioFormat(mediaFormat: MediaFormat) {}
}

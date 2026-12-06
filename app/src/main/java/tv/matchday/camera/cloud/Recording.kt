package tv.matchday.camera.cloud

import android.content.Context
import android.media.MediaCodec
import android.media.MediaFormat
import com.pedro.common.AudioCodec
import com.pedro.common.VideoCodec
import com.pedro.library.base.recording.RecordController
import tv.matchday.camera.falcon.FalconDepay
import java.io.FileDescriptor
import java.nio.ByteBuffer

/**
 * One recording of what is being sent (or of the camera alone, "record only"): to the phone,
 * for the cloud, or both. Each target has its own writer, so one failing (bucket pieces need
 * room until they are uploaded, the phone runs full) does not stop the other.
 *
 *   phone   files in the phone's video folder ([PhoneRecording]), a new one every 30 minutes
 *   cloud   a session folder with pieces of the length from the cloud settings, uploaded by
 *           [CloudUploads]
 */
class Recording(ctx: Context, mode: String, expectAudio: Boolean, val targets: Targets, private val onStatus: (String) -> Unit) {
    /** Where a recording goes. */
    data class Targets(val cloud: Boolean, val phone: Boolean) {
        val any get() = cloud || phone
        fun label() = when {
            cloud && phone -> "the phone and the cloud"
            cloud -> "the cloud"
            else -> "the phone"
        }
    }

    private val app = ctx.applicationContext
    /** `20261204_153000_falcon`: names the cloud session folder and the phone's files. */
    val name: String = CloudUploads.sessionName(mode)

    private val cloud: SegmentRecorder? = if (!targets.cloud) null else CloudUploads.newSession(app, name).let { dir ->
        SegmentRecorder(FolderStore(dir) { "part-%03d.mp4".format(it) }, CloudConfig.load(app).segmentMinutes * 60_000L, expectAudio,
            onPiece = { CloudUploads.pieceDone(app) },
            onError = { onStatus("Cloud recording stopped: $it") },
            onFinished = { CloudUploads.finishSession(app, dir) })
    }
    private val phone: SegmentRecorder? = if (!targets.phone) null else
        SegmentRecorder(PhoneRecording.store(app, name), PhoneRecording.FILE_MS, expectAudio,
            onPiece = {},
            onError = { onStatus("Phone recording stopped: $it") })
    private val recorders = listOfNotNull(phone, cloud)

    /** "phone 1 file, 240 MB · cloud 2 pieces, 180 MB": finished files and what is written so far. */
    val summary get() = listOfNotNull(
        phone?.let { "phone " + count(it.pieces + if (it.running) 1 else 0, "file") + ", %.0f MB".format(it.bytesWritten / 1e6) },
        cloud?.let { "cloud " + count(it.pieces, "piece") + ", %.0f MB".format(it.bytesWritten / 1e6) },
    ).joinToString(" · ")

    private fun count(n: Int, what: String) = "$n $what" + if (n == 1) "" else "s"

    fun setVideoFormat(f: MediaFormat) = recorders.forEach { it.setVideoFormat(f) }
    fun setAudioFormat(f: MediaFormat) = recorders.forEach { it.setAudioFormat(f) }
    fun writeVideo(data: ByteArray, ptsUs: Long, key: Boolean) = recorders.forEach { it.writeVideo(data, ptsUs, key) }
    fun writeAudio(data: ByteArray, ptsUs: Long) = recorders.forEach { it.writeAudio(data, ptsUs) }

    /** Frames straight from an encoder: copied once, the writers share the copy. */
    fun writeVideo(buf: ByteBuffer, info: MediaCodec.BufferInfo) {
        if (info.size <= 0 || info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) return
        writeVideo(copy(buf, info), info.presentationTimeUs, info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0)
    }

    fun writeAudio(buf: ByteBuffer, info: MediaCodec.BufferInfo) {
        if (info.size <= 0 || info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) return
        writeAudio(copy(buf, info), info.presentationTimeUs)
    }

    private fun copy(buf: ByteBuffer, info: MediaCodec.BufferInfo): ByteArray {
        val d = buf.duplicate()
        d.position(info.offset); d.limit(info.offset + info.size)
        return ByteArray(info.size).also { d.get(it) }
    }

    fun stop() = recorders.forEach { it.stop() }

    companion object {
        /** What the switches and the settings ask for: [recordOnly] = nothing is sent live. */
        fun targets(ctx: Context, recordOnly: Boolean): Targets {
            val c = CloudConfig.load(ctx)
            return choose(recordOnly, cloudOn = c.ready, cloudSetUp = c.canUpload, phoneOn = PhoneRecording.wanted(ctx))
        }

        /**
         * Beside a live stream: what is ticked. Record only: what is ticked too, but it always
         * records somewhere: with nothing ticked to the cloud when a bucket is set up (as before
         * the phone could be chosen), otherwise to the phone.
         */
        fun choose(recordOnly: Boolean, cloudOn: Boolean, cloudSetUp: Boolean, phoneOn: Boolean): Targets = when {
            cloudOn || phoneOn || !recordOnly -> Targets(cloudOn, phoneOn)
            cloudSetUp -> Targets(cloud = true, phone = false)
            else -> Targets(cloud = false, phone = true)
        }
    }
}

/**
 * Plugs [Recording] into RootEncoder (phone camera / gimbal screen): the stream's encoded
 * frames are recorded as they are, no second encoder. Set with GenericStream.setRecordController.
 */
class RecordingController : RecordController {
    @Volatile var recording: Recording? = null
    private var listener: RecordController.Listener? = null
    private var status = RecordController.Status.STOPPED
    private var videoCodec = VideoCodec.H264
    private var audioCodec = AudioCodec.AAC
    private var requestKeyFrame: RecordController.RequestKeyFrame? = null
    private var videoFormat: MediaFormat? = null
    private var audioFormat: MediaFormat? = null

    /** [path] is ignored: where the files go is up to [recording], set before startRecord. */
    override fun startRecord(path: String, listener: RecordController.Listener?, tracks: RecordController.RecordTracks) {
        val r = recording ?: throw java.io.IOException("No recording set")
        this.listener = listener
        videoFormat?.let(r::setVideoFormat)
        audioFormat?.let(r::setAudioFormat)
        status = RecordController.Status.RECORDING
        listener?.onStatusChange(status)
        requestKeyFrame?.onRequestKeyFrame()
    }

    override fun startRecord(fd: FileDescriptor, listener: RecordController.Listener?, tracks: RecordController.RecordTracks) =
        throw UnsupportedOperationException("file descriptors not supported")

    override fun stopRecord() {
        recording?.stop(); recording = null
        status = RecordController.Status.STOPPED
        listener?.onStatusChange(status)
    }

    override fun recordVideo(videoBuffer: ByteBuffer, videoInfo: MediaCodec.BufferInfo) { recording?.writeVideo(videoBuffer, videoInfo) }
    override fun recordAudio(audioBuffer: ByteBuffer, audioInfo: MediaCodec.BufferInfo) { recording?.writeAudio(audioBuffer, audioInfo) }
    override fun setVideoFormat(videoFormat: MediaFormat) { this.videoFormat = videoFormat; recording?.setVideoFormat(videoFormat) }
    override fun setAudioFormat(audioFormat: MediaFormat) { this.audioFormat = audioFormat; recording?.setAudioFormat(audioFormat) }
    override fun resetFormats() { videoFormat = null; audioFormat = null }
    override fun isRunning() = status == RecordController.Status.RECORDING
    override fun isRecording() = status == RecordController.Status.RECORDING
    override fun setVideoCodec(videoCodec: VideoCodec) { this.videoCodec = videoCodec }
    override fun setAudioCodec(audioCodec: AudioCodec) { this.audioCodec = audioCodec }
    override fun pauseRecord() {}
    override fun resumeRecord() {}
    override fun updateInfo(videoCodec: VideoCodec, audioCodec: AudioCodec) { this.videoCodec = videoCodec; this.audioCodec = audioCodec }
    override fun getVideoCodec() = videoCodec
    override fun getAudioCodec() = audioCodec
    override fun setRequestKeyFrame(requestKeyFrame: RecordController.RequestKeyFrame?) { this.requestKeyFrame = requestKeyFrame }
    override fun getStatus() = status
}

/** Records the Falcon's stream (already H.264 + AAC) without re-encoding. */
class FalconRecordingSink(private val recording: Recording) : FalconDepay.Sink {
    private var sps: ByteArray? = null
    private var pps: ByteArray? = null
    private var audioSet = false

    override fun onVideo(nals: List<ByteArray>, keyFrame: Boolean, ptsMs: Long, sps: ByteArray?, pps: ByteArray?) {
        if (keyFrame && sps != null && pps != null && !(sps.contentEquals(this.sps) && pps.contentEquals(this.pps))) {
            this.sps = sps; this.pps = pps
            val (w, h) = H264Sps.size(sps) ?: (1920 to 1080)
            recording.setVideoFormat(MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
                setByteBuffer("csd-0", ByteBuffer.wrap(START + sps))
                setByteBuffer("csd-1", ByteBuffer.wrap(START + pps))
            })
        }
        if (this.sps == null) return
        val out = java.io.ByteArrayOutputStream(nals.sumOf { it.size + 4 })
        nals.forEach { out.write(START); out.write(it) }
        recording.writeVideo(out.toByteArray(), ptsMs * 1000, keyFrame)
    }

    override fun onAudio(aac: ByteArray, ptsMs: Long, sampleRate: Int, channels: Int) {
        if (!audioSet) {
            audioSet = true
            recording.setAudioFormat(MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels).apply {
                setByteBuffer("csd-0", ByteBuffer.wrap(audioSpecificConfig(sampleRate, channels)))
                setInteger(MediaFormat.KEY_AAC_PROFILE, 2)
            })
        }
        recording.writeAudio(aac, ptsMs * 1000)
    }

    companion object {
        private val START = byteArrayOf(0, 0, 0, 1)
        private val RATES = intArrayOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)

        /** AAC-LC AudioSpecificConfig (2 bytes). */
        fun audioSpecificConfig(rate: Int, channels: Int): ByteArray {
            val idx = RATES.indexOf(rate).takeIf { it >= 0 } ?: 3
            val v = (2 shl 11) or (idx shl 7) or (channels shl 3)
            return byteArrayOf((v shr 8).toByte(), v.toByte())
        }
    }
}

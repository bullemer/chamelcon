package de.xbg.chamelcon.cloud

import android.content.Context
import android.media.MediaCodec
import android.media.MediaFormat
import com.pedro.common.AudioCodec
import com.pedro.common.VideoCodec
import com.pedro.library.base.recording.RecordController
import de.xbg.chamelcon.falcon.FalconDepay
import java.io.File
import java.io.FileDescriptor
import java.nio.ByteBuffer

/**
 * One recording session for the cloud: a session folder, the piece writer and the upload
 * queue. Created when a live stream starts (if cloud recording is on), stopped with it.
 */
class CloudRecording(ctx: Context, mode: String, expectAudio: Boolean, private val onStatus: (String) -> Unit) {
    private val app = ctx.applicationContext
    private val cfg = CloudConfig.load(app)
    val dir: File = CloudUploads.newSession(app, mode)
    val recorder = SegmentRecorder(dir, cfg.segmentMinutes * 60_000L, expectAudio,
        onPiece = { CloudUploads.pieceDone(app) },
        onError = { onStatus("Cloud recording stopped: $it") },
        onFinished = { CloudUploads.finishSession(app, dir) })

    val summary get() = "${recorder.pieces} piece(s), %.0f MB".format(recorder.bytesWritten / 1e6)

    fun stop() = recorder.stop()

    companion object {
        /** True when the user switched cloud recording on and the bucket settings are complete. */
        fun wanted(ctx: Context) = CloudConfig.load(ctx).ready
        /** Record-only mode needs just the bucket settings; the "also record" switch does not matter. */
        fun possible(ctx: Context) = CloudConfig.load(ctx).canUpload
    }
}

/**
 * Plugs [CloudRecording] into RootEncoder (phone camera / gimbal screen): the stream's encoded
 * frames are recorded as they are, no second encoder. Set with GenericStream.setRecordController.
 */
class CloudRecordController : RecordController {
    @Volatile var recording: CloudRecording? = null
    private var listener: RecordController.Listener? = null
    private var status = RecordController.Status.STOPPED
    private var videoCodec = VideoCodec.H264
    private var audioCodec = AudioCodec.AAC
    private var requestKeyFrame: RecordController.RequestKeyFrame? = null
    private var videoFormat: MediaFormat? = null
    private var audioFormat: MediaFormat? = null

    /** [path] is ignored: the session folder comes from [recording], set before startRecord. */
    override fun startRecord(path: String, listener: RecordController.Listener?, tracks: RecordController.RecordTracks) {
        val r = recording ?: throw java.io.IOException("No cloud recording set")
        this.listener = listener
        videoFormat?.let(r.recorder::setVideoFormat)
        audioFormat?.let(r.recorder::setAudioFormat)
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

    override fun recordVideo(videoBuffer: ByteBuffer, videoInfo: MediaCodec.BufferInfo) { recording?.recorder?.writeVideo(videoBuffer, videoInfo) }
    override fun recordAudio(audioBuffer: ByteBuffer, audioInfo: MediaCodec.BufferInfo) { recording?.recorder?.writeAudio(audioBuffer, audioInfo) }
    override fun setVideoFormat(videoFormat: MediaFormat) { this.videoFormat = videoFormat; recording?.recorder?.setVideoFormat(videoFormat) }
    override fun setAudioFormat(audioFormat: MediaFormat) { this.audioFormat = audioFormat; recording?.recorder?.setAudioFormat(audioFormat) }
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
class FalconCloudSink(private val recording: CloudRecording) : FalconDepay.Sink {
    private var sps: ByteArray? = null
    private var pps: ByteArray? = null
    private var audioSet = false

    override fun onVideo(nals: List<ByteArray>, keyFrame: Boolean, ptsMs: Long, sps: ByteArray?, pps: ByteArray?) {
        if (keyFrame && sps != null && pps != null && !(sps.contentEquals(this.sps) && pps.contentEquals(this.pps))) {
            this.sps = sps; this.pps = pps
            val (w, h) = H264Sps.size(sps) ?: (1920 to 1080)
            recording.recorder.setVideoFormat(MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
                setByteBuffer("csd-0", ByteBuffer.wrap(START + sps))
                setByteBuffer("csd-1", ByteBuffer.wrap(START + pps))
            })
        }
        if (this.sps == null) return
        val out = java.io.ByteArrayOutputStream(nals.sumOf { it.size + 4 })
        nals.forEach { out.write(START); out.write(it) }
        recording.recorder.writeVideo(out.toByteArray(), ptsMs * 1000, keyFrame)
    }

    override fun onAudio(aac: ByteArray, ptsMs: Long, sampleRate: Int, channels: Int) {
        if (!audioSet) {
            audioSet = true
            recording.recorder.setAudioFormat(MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels).apply {
                setByteBuffer("csd-0", ByteBuffer.wrap(audioSpecificConfig(sampleRate, channels)))
                setInteger(MediaFormat.KEY_AAC_PROFILE, 2)
            })
        }
        recording.recorder.writeAudio(aac, ptsMs * 1000)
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

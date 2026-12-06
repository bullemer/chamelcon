package tv.matchday.camera.falcon

/**
 * Keeps the timestamps handed to the outputs increasing. The Falcon restarts its clock at 0
 * whenever the push stream is started again (stalled stream, Wi-Fi dropout: [FalconSession]
 * restarts it inside one session). Without this the relay would send timestamps that jump
 * back, and a recording would get stuck behind its own start.
 *
 * Audio and video share one clock, so one offset serves both. A jump of more than
 * [maxGapMs] forward or [maxBackMs] back counts as a restart; the stream then continues
 * [resumeGapMs] after the last timestamp seen.
 */
class FalconTimeline(private val maxBackMs: Long = 500, private val maxGapMs: Long = 5_000, private val resumeGapMs: Long = 40) {
    private var offset = 0L
    private var last = Long.MIN_VALUE
    /** Number of restarts bridged so far. */
    var restarts = 0; private set

    @Synchronized fun map(ptsMs: Long): Long {
        var out = ptsMs + offset
        if (last != Long.MIN_VALUE && (out < last - maxBackMs || out > last + maxGapMs)) {
            offset = last + resumeGapMs - ptsMs
            out = ptsMs + offset
            restarts++
        }
        if (out > last) last = out
        return out
    }
}

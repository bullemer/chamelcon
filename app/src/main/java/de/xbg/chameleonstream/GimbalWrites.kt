package de.xbg.chameleonstream

import java.util.ArrayDeque

/** Main-thread GATT queue. A submitted write stays at the head until its callback. */
internal class GimbalWrites {
    enum class Result { ACCEPTED, BUSY, FAILED }
    enum class Action { WAIT, RETRY, CLOSE, FAILED }

    private val frames = ArrayDeque<ByteArray>()
    private var inFlight = false
    private var retries = 0
    var closing = false
        private set

    fun add(frame: ByteArray) {
        if (!closing) frames.addLast(frame)
    }

    fun stopAfterCurrent() {
        if (closing) return
        closing = true
        val active = if (inFlight) frames.peekFirst() else null
        frames.clear()
        if (active != null) frames.addLast(active) else retries = 0
        frames.addLast(Protocol.tracking(false))
    }

    fun pump(write: (ByteArray) -> Result): Action {
        if (inFlight) return Action.WAIT
        val frame = frames.peekFirst() ?: return if (closing) Action.CLOSE else Action.WAIT
        return when (write(frame)) {
            Result.ACCEPTED -> { inFlight = true; Action.WAIT }
            Result.BUSY -> if (++retries <= 5) Action.RETRY else Action.FAILED
            Result.FAILED -> Action.FAILED
        }
    }

    fun completed(success: Boolean): Action {
        if (!inFlight) return Action.WAIT
        inFlight = false
        frames.removeFirst()
        retries = 0
        // Even if an earlier write failed, try the queued stop before disconnecting.
        return if (!success && !(closing && frames.isNotEmpty())) Action.FAILED else Action.WAIT
    }
}

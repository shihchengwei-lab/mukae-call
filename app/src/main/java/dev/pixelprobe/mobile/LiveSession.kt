package dev.pixelprobe.mobile

/**
 * Where a GPT-Live session stands. Opening -> Live, and either of them -> Failed or Closed.
 * Failed and Closed are final: nothing leaves them, and a failure keeps its first reason.
 */
internal sealed interface LiveSession {
    /** Not ended yet. Only these can fail or close. */
    sealed interface Healthy : LiveSession {
        fun fail(reason: String): Failed = Failed(this, reason)

        /**
         * The socket's read thread has stopped, however it stopped. The answer is always an
         * ended state: no healthy state can come out of here.
         */
        fun readEnded(end: ReadEnd, closeRequested: Boolean): Ended = when (end) {
            is ReadEnd.Threw -> Failed(this, "GPT-Live connection failed")
            ReadEnd.Returned -> if (closeRequested) Closed(this) else Failed(this, "GPT-Live connection ended")
        }
    }

    /** Connecting, or waiting for the server to start the session. */
    data object Opening : Healthy {
        fun start(): Live = Live(this)
    }

    /** Started on the expected model. Audio may be sent only here. */
    class Live(from: Opening) : Healthy

    /** The final states. */
    sealed interface Ended : LiveSession

    class Failed(from: Healthy, val reason: String) : Ended

    /** Ended because the app asked to close it. */
    class Closed(from: Healthy) : Ended
}

/** How the socket's read thread stopped: its loop returned, or something was thrown out of it. */
internal sealed interface ReadEnd {
    data object Returned : ReadEnd

    class Threw(val error: Throwable) : ReadEnd
}

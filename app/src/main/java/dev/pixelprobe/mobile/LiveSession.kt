package dev.pixelprobe.mobile

/**
 * Where a GPT-Live session stands. Opening -> Live, and either of them -> Failed.
 * A failure is final and keeps its first reason; nothing leaves Failed.
 */
internal sealed interface LiveSession {
    /** Not failed yet. Only these can fail. */
    sealed interface Healthy : LiveSession {
        fun fail(reason: String): Failed = Failed(this, reason)
    }

    /** Connecting, or waiting for the server to start the session. */
    data object Opening : Healthy {
        fun start(): Live = Live(this)
    }

    /** Started on the expected model. Audio may be sent only here. */
    class Live(from: Opening) : Healthy

    class Failed(from: Healthy, val reason: String) : LiveSession
}

package dev.pixelprobe.mobile

/**
 * The audio service's one worker thread.
 *
 * Idle -> Running -> Stopping, back to Idle when the worker returns.
 * Running or Stopping -> Closing, after which the process exits when the worker returns.
 * Only Idle can start a worker; Closing can never return to Idle.
 */
internal sealed interface ProbeWorker {
    /** What snapshot() reports. */
    val label: String

    /** The worker's stop signal. Idle keeps the last worker's value. */
    val cancelled: Boolean

    /** No worker. [label] says how the last one ended, or READY before the first. */
    class Idle private constructor(override val label: String, override val cancelled: Boolean) : ProbeWorker {
        fun begin(): Running = Running(this)

        companion object {
            @JvmField val READY = Idle("READY", false)

            /** Only a worker that has not been told to close can come back to Idle. */
            internal fun after(worker: Open, exit: Int) = Idle(when {
                exit != 0 -> "ERROR"
                worker is Running -> "DONE"
                else -> "STOPPED"
            }, worker.cancelled)
        }
    }

    /** A worker is running. */
    sealed interface Working : ProbeWorker

    /** Running and not closing. The worker's return brings the service back to Idle. */
    sealed interface Open : Working {
        fun close(): Closing = Closing(this)
        fun finish(exit: Int): Idle = Idle.after(this, exit)
    }

    class Running(from: Idle) : Open {
        override val label get() = "RUNNING"
        override val cancelled get() = false
        fun cancel(): Stopping = Stopping(this)
    }

    class Stopping(from: Running) : Open {
        override val label get() = "STOPPING"
        override val cancelled get() = true
    }

    /** Told to close: cancelled, and the process exits when the worker returns. */
    class Closing(from: Open) : Working {
        override val label get() = "STOPPING"
        override val cancelled get() = true
    }
}

/**
 * How far the live call worker has got, published to the app as a [LiveProgress] code.
 *
 * Agent -> Released -> Finished is the one way to finish. Agent or Released -> Failed.
 * A run starts at Agent from wherever the last one stopped.
 */
internal sealed interface LiveStage {
    val code: Int

    data object Idle : LiveStage {
        override val code get() = LiveProgress.IDLE
    }

    /** A run that has not finished. Only these can fail. */
    sealed interface Unfinished : LiveStage {
        fun fail(): Failed = Failed(this)
    }

    /** The agent is on the call. */
    class Agent(from: LiveStage) : Unfinished {
        override val code get() = LiveProgress.AGENT
        fun release(): Released = Released(this)
    }

    /** The call audio ended normally. The report is not confirmed saved. */
    class Released(from: Agent) : Unfinished {
        override val code get() = LiveProgress.AUDIO_RELEASED
        fun finish(): Finished = Finished(this)
    }

    /** Audio ended normally and the report was saved. */
    class Finished(from: Released) : LiveStage {
        override val code get() = LiveProgress.FINISHED
    }

    class Failed(from: Unfinished) : LiveStage {
        override val code get() = LiveProgress.AUDIO_FAILED
    }
}

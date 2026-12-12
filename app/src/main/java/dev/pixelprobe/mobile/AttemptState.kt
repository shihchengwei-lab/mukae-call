package dev.pixelprobe.mobile

/**
 * The agent of one pickup attempt, from first audio to its saved report.
 *
 * Each state is built from the state before it, so only these moves exist:
 * Active -> Stopping, Active or Stopping -> Ending, Ending -> Settled.
 */
internal sealed interface AgentState {
    /** No report is chosen yet. */
    sealed interface Running : AgentState {
        fun end(): Ending = Ending(this)
    }

    /** Running, and nobody asked it to stop. Only here may the agent start. */
    data object Active : Running {
        fun stop(deadline: StopDeadline): Stopping = Stopping(this, deadline)
    }

    /**
     * Asked to stop. It can still end with a report, but only until [deadline]:
     * a Stopping cannot be built without one, and a deadline cannot exist without its timer.
     */
    class Stopping(from: Active, val deadline: StopDeadline) : Running

    /** The report is chosen and is being written. */
    class Ending(from: Running) : AgentState {
        fun settle(): Settled = Settled(this)
    }

    /** The report is written. */
    class Settled(from: Ending) : AgentState
}

/**
 * The time limit on Stopping. The only way to get one is [arm], which hands the timer to the
 * caller's scheduler first, so every Stopping has a timer set that ends it when time is up.
 */
internal class StopDeadline private constructor(val afterMs: Long) {
    companion object {
        /**
         * How long the audio service may take to finish after it is told to stop. Its normal
         * finish takes well under a second; 10 seconds matches the app's other waits on the service.
         */
        const val STOP_LIMIT_MS = 10_000L

        fun arm(schedule: (Long, Runnable) -> Unit, expire: Runnable): StopDeadline {
            schedule(STOP_LIMIT_MS, expire)
            return StopDeadline(STOP_LIMIT_MS)
        }
    }
}

/**
 * The attempt's hold on the audio service: bound once, then unbound once.
 * Unbound -> Bound -> Unbinding -> Released, with no way back.
 */
internal sealed interface AudioBinding {
    /** Never bound. A simulated attempt stays here. */
    data object Unbound : AudioBinding {
        fun bind(): Bound = Bound(this)
    }

    class Bound(from: Unbound) : AudioBinding {
        fun unbind(): Unbinding = Unbinding(this)
    }

    /** Unbinding on the cleanup thread. The attempt cannot settle until it finishes. */
    class Unbinding(from: Bound) : AudioBinding {
        fun done(): Released = Released(this)
    }

    class Released(from: Unbinding) : AudioBinding
}

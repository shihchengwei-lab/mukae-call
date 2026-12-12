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
        fun stop(): Stopping = Stopping(this)
    }

    /** Asked to stop. It can still end with a report. */
    class Stopping(from: Active) : Running

    /** The report is chosen and is being written. */
    class Ending(from: Running) : AgentState {
        fun settle(): Settled = Settled(this)
    }

    /** The report is written. */
    class Settled(from: Ending) : AgentState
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

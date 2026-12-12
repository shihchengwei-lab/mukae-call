package dev.pixelprobe.mobile

import dev.pixelprobe.mobile.PickupConversation.PendingReason

/**
 * All events belong to one authorized attempt. Confirms dialing and connection separately.
 *
 * Each [State] type offers only the transitions that are legal from it, and each
 * transition returns the exact next state type. A state's constructor takes the
 * state it is reached from, so a value such as [State.Connected] can only be built
 * from a state that was waiting for the connection. An illegal transition, or an
 * illegal state, does not compile.
 *
 * Carrier events still arrive in any order at run time, and an event may belong to
 * another attempt. Each event handler below decides every state in a `when` with no
 * `else` branch, so a new state does not compile until every event has an answer.
 */
internal class PickupCallFlow(private val id: String, private val port: Port) {
    interface Port {
        fun dial(id: String, number: String)
        fun startAgent(id: String)
        fun stopAgent(id: String)
        fun status(text: String)
        fun result(text: String)
    }

    sealed interface State {
        /** Nothing has been dialed for this attempt. */
        data object Ready : State {
            fun dial(): Dialing = Dialing(this)
        }

        /** Dialed and not yet answered. No agent runs while the call waits here. */
        sealed interface AwaitingConnection : State {
            fun connect(): Connected = Connected(this)
            fun unobserve(pending: String): Unobserved = Unobserved(this, pending)
            fun expire(): ConnectionTimeout = ConnectionTimeout(this)
            fun drop(): Ended.NoConnection = Ended.NoConnection(this)
        }

        /** The dial was issued and the carrier has not reported ringing. */
        class Dialing(from: Ready) : AwaitingConnection {
            fun ring(): Ringing = Ringing(this)
        }

        /** The hotel's phone is ringing. */
        class Ringing(from: Dialing) : AwaitingConnection

        /** The hotel answered and the agent was started. Only this state can stop the agent. */
        class Connected(from: AwaitingConnection) : State {
            fun hangUp(): Ended.AfterAgent = Ended.AfterAgent(this)
        }

        /** The wait for an answer ran out. Only Telecom can establish that the call ended. */
        class ConnectionTimeout(from: AwaitingConnection) : State {
            fun drop(): Ended.TimedOut = Ended.TimedOut(this)
        }

        /** The dial could not be confirmed. Terminal: no later event gains authority. */
        class Unobserved(from: AwaitingConnection, val pending: String) : State

        /** Telecom reported the end of the call. Terminal. */
        sealed interface Ended : State {
            class AfterAgent(from: Connected) : Ended

            /** The call ended before the agent started, with the reason for the traveller. */
            sealed interface WithoutAgent : Ended {
                val reason: PendingReason
            }

            class NoConnection(from: AwaitingConnection) : WithoutAgent {
                override val reason get() = PendingReason.NO_CONNECTION
            }

            class TimedOut(from: ConnectionTimeout) : WithoutAgent {
                override val reason get() = PendingReason.CONNECTION_TIMEOUT
            }
        }
    }

    private var current: State = State.Ready

    fun state(): State = current

    /** Assigns the next state before its effect, so an event raised by the effect sees it. */
    private inline fun enter(next: State, effect: Port.() -> Unit) {
        current = next
        port.effect()
    }

    fun start(number: String) {
        when (val state = current) {
            is State.Ready -> enter(state.dial()) {
                status("我正在打給旅館。")
                dial(id, number)
            }
            is State.AwaitingConnection, is State.Connected, is State.ConnectionTimeout,
            is State.Unobserved, is State.Ended -> Unit
        }
    }

    fun ringing(attempt: String?) {
        if (attempt != id) return
        when (val state = current) {
            is State.Dialing -> enter(state.ring()) { status("我在等旅館接電話。") }
            is State.Ready, is State.Ringing, is State.Connected, is State.ConnectionTimeout,
            is State.Unobserved, is State.Ended -> Unit
        }
    }

    fun connected(attempt: String?) {
        if (attempt != id) return
        when (val state = current) {
            is State.AwaitingConnection -> enter(state.connect()) {
                status("接通了，正在聽櫃檯問候。")
                startAgent(id)
            }
            is State.Ready, is State.Connected, is State.ConnectionTimeout,
            is State.Unobserved, is State.Ended -> Unit
        }
    }

    fun unobserved(attempt: String?, pending: String) {
        if (attempt != id) return
        when (val state = current) {
            is State.AwaitingConnection -> enter(state.unobserve(pending)) {
                status(pending)
                result(pending)
            }
            is State.Ready, is State.Connected, is State.ConnectionTimeout,
            is State.Unobserved, is State.Ended -> Unit
        }
    }

    /** Expiring the wait stops the handoff. Only Telecom can establish that the call ended. */
    fun expireConnectionWait(): Boolean = when (val state = current) {
        is State.AwaitingConnection -> {
            current = state.expire()
            true
        }
        is State.Ready, is State.Connected, is State.ConnectionTimeout,
        is State.Unobserved, is State.Ended -> false
    }

    fun ended(attempt: String?) {
        if (attempt != id) return
        when (val state = current) {
            is State.Connected -> enter(state.hangUp()) {
                status("通話結束了，我正在整理回報。")
                stopAgent(id)
            }
            is State.AwaitingConnection -> endWithoutAgent(state.drop())
            is State.ConnectionTimeout -> endWithoutAgent(state.drop())
            is State.Ready, is State.Unobserved, is State.Ended -> Unit
        }
    }

    private fun endWithoutAgent(next: State.Ended.WithoutAgent) = enter(next) {
        status("電話已斷線")
        result(next.reason.report())
    }

    companion object {
        @JvmStatic
        fun supportedNumber(number: String): Boolean =
            number.matches(Regex("\\+81[1-9][0-9]{8,9}"))
                || (BuildConfig.DEBUG && number.matches(Regex("\\+8869[0-9]{8}")))
    }
}

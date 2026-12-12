package dev.pixelprobe.mobile

import java.text.Normalizer

/**
 * Keys that a hotel's automated phone menu asks for. Only 0-9, * and # fit, and at most
 * [MAX_KEYS] of them: enough for a menu choice or an extension, too few for a card number.
 * The only way to get one is [parse].
 */
internal class DialKeys private constructor(val text: String) {
    companion object {
        const val MAX_KEYS = 4

        /** The keys in [requested], or null when it holds anything else. Full-width digits count. */
        @JvmStatic fun parse(requested: String?): DialKeys? {
            if (requested == null) return null
            val keys = Normalizer.normalize(requested, Normalizer.Form.NFKC).filterNot { it == ' ' }
            return if (keys.length in 1..MAX_KEYS && keys.all { it in "0123456789*#" }) DialKeys(keys) else null
        }
    }
}

/**
 * The phone's keypad during one pickup call, on the main thread.
 *
 * Keys can only be pressed from [Idle], and [Idle.press] takes the [PickupCallFlow.State.Connected]
 * state, so nothing can be pressed before the hotel answers. [Pressing] has no press of its own, so
 * a second request cannot start while keys are still sounding. Every way out of [Pressing], the
 * last key or a close, answers the request that started it. [Closed] is final.
 */
internal sealed interface KeyPad {
    sealed interface Open : KeyPad {
        fun close(): Closed
    }

    /** Nothing is being pressed. */
    data object Idle : Open {
        fun press(line: PickupCallFlow.State.Connected, keys: DialKeys, done: (String) -> Unit): Pressing =
            Pressing(this, line, keys, done)

        override fun close(): Closed = Closed(this)
    }

    /** Sounding [key], the key at [at] in [keys], while the call is in [line]. */
    class Pressing private constructor(
        val line: PickupCallFlow.State.Connected,
        val keys: DialKeys,
        private val done: (String) -> Unit,
        val at: Int,
    ) : Open {
        constructor(from: Idle, line: PickupCallFlow.State.Connected, keys: DialKeys, done: (String) -> Unit) :
            this(line, keys, done, 0)

        val key: Char get() = keys.text[at]

        /** The next key, or [Idle] after the last one, once the request has its answer. */
        fun next(): Open {
            if (at + 1 < keys.text.length) return Pressing(line, keys, done, at + 1)
            done(KeyOutcome.pressed(keys))
            return Idle
        }

        override fun close(): Closed {
            done(KeyOutcome.stopped(at, keys))
            return Closed(this)
        }
    }

    /** The call is over, or was never ours to press keys in. */
    class Closed(from: Open) : KeyPad

    companion object {
        /** How long each key sounds, and the quiet before the next one. */
        const val TONE_MS = 250L
        const val GAP_MS = 150L
    }
}

/** What the agent is told about a request to press keys. */
internal object KeyOutcome {
    @JvmField val NOT_CONNECTED = "Nothing was pressed: the call is not connected."
    @JvmField val BUSY = "Nothing was pressed: the earlier keys are still being pressed."
    @JvmField val REFUSED = "Nothing was pressed: only 0-9, * and # can be pressed, at most ${DialKeys.MAX_KEYS} keys."
    @JvmField val NO_PHONE = "Nothing was pressed: the phone did not answer."

    @JvmStatic fun pressed(keys: DialKeys): String = "Pressed ${keys.text}."

    @JvmStatic fun stopped(at: Int, keys: DialKeys): String =
        "Stopped after $at of ${keys.text.length} keys: the call ended."
}

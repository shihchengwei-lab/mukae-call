package dev.pixelprobe.mobile

import android.util.Base64
import dev.pixelprobe.MuLaw
import org.java_websocket.WebSocketImpl
import org.java_websocket.client.WebSocketClient
import org.java_websocket.drafts.Draft_6455
import org.java_websocket.handshake.ServerHandshake
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.util.concurrent.atomic.AtomicReference

/** GPT-Live wire protocol and its 8 kHz call audio format. */
internal abstract class LiveSocket(private val model: String, key: String, private val startup: JSONObject) :
    WebSocketClient(ENDPOINT, Draft_6455(emptyList(), 131072), mapOf("Authorization" to "Bearer $key"), 8000) {

    /** Moved by the socket's callbacks. Read by the audio thread. */
    private val session = AtomicReference<LiveSession>(LiveSession.Opening)

    /**
     * Set once by [shutdown] on the caller's thread. It is not part of [session]:
     * a close can be asked for in any session state, and a second writer there could
     * overwrite a failure the socket thread just recorded.
     */
    @Volatile private var requestedClose = false

    override fun onOpen(handshake: ServerHandshake?) {
        if (requestedClose) close()
        else send(startup.toString())
    }

    override fun onMessage(message: String?) {
        try {
            val event = JSONObject(message)
            when (val type = event.getString("type")) {
                "session.started" -> {
                    if (model != event.getJSONObject("session").getString("model")) {
                        fail("Unexpected GPT-Live model")
                        return
                    }
                    onSessionStarted()
                    session.updateAndGet { state ->
                        when (state) {
                            is LiveSession.Opening -> state.start()
                            is LiveSession.Live, is LiveSession.Failed -> state
                        }
                    }
                }
                "session.closed" -> if (!requestedClose) fail("GPT-Live ended before the call finished")
                "error" -> fail("GPT-Live reported an error")
                else -> onEvent(type, event)
            }
        } catch (error: Exception) {
            fail(if (error is IOException) error.message else "Invalid GPT-Live response")
        } catch (tooDeep: StackOverflowError) {
            // Android's org.json parses nesting by recursion. An Error here would end the
            // socket's read thread without onClose or onError, so the call would go on with a silent AI.
            fail("Invalid GPT-Live response")
        }
    }

    @Throws(Exception::class)
    open fun onSessionStarted() {}
    open fun onSessionFailure() {}

    @Throws(Exception::class)
    abstract fun onEvent(type: String, event: JSONObject)

    @Throws(Exception::class)
    fun append(pcm: ByteArray, length: Int) {
        requireReady()
        val connection = getConnection() as WebSocketImpl
        if (connection.outQueue.size >= 50) throw IOException("Audio upload is delayed")
        val encoded = Base64.encodeToString(MuLaw.encode(pcm, length), Base64.NO_WRAP)
        send(JSONObject().put("type", "session.input_audio.append").put("audio", encoded).toString())
    }

    fun ready(): Boolean = session.get() is LiveSession.Live && isOpen

    fun failure(): String? = (session.get() as? LiveSession.Failed)?.reason

    @Throws(IOException::class)
    private fun requireReady() {
        if (!ready()) throw IOException(failure() ?: "GPT-Live is not ready")
    }

    override fun onClose(code: Int, reason: String?, remote: Boolean) {
        if (!requestedClose) fail("GPT-Live connection ended")
    }

    override fun onError(error: Exception?) {
        fail("GPT-Live connection failed")
    }

    /** A null reason, from an IOException without a message, reports the failure but records none. */
    private fun fail(reason: String?) {
        onSessionFailure()
        if (reason == null) return
        session.updateAndGet { state ->
            when (state) {
                is LiveSession.Healthy -> state.fail(reason)
                is LiveSession.Failed -> state
            }
        }
    }

    @Throws(IOException::class)
    fun shutdown() {
        requestedClose = true
        close()
        socket?.close()
    }

    companion object {
        private val ENDPOINT: URI = URI.create("wss://api.openai.com/v1/live/sessions")

        @JvmStatic fun speechEnergy(pcm: ByteArray, length: Int): Boolean {
            var energy = 0L
            var i = 0
            while (i + 1 < length) {
                val sample = ((pcm[i].toInt() and 255) or (pcm[i + 1].toInt() shl 8)).toShort().toLong()
                energy += sample * sample
                i += 2
            }
            return length >= 2 && energy >= (length / 2).toLong() * 180 * 180
        }

        @JvmStatic @Throws(Exception::class)
        fun audio(event: JSONObject): ByteArray {
            val waveform = Base64.decode(event.getString("delta"), Base64.DEFAULT)
            if (waveform.size > 48000) throw IOException("Voice frame too large")
            return MuLaw.decode(waveform)
        }
    }
}

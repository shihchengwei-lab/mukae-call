package dev.pixelprobe.mobile

import org.json.JSONException
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One function call from the agent's Responses backend, read from a GPT-Live `response.event`.
 * [keys] is null unless it asks for [TOOL] with keys that [DialKeys] accepts.
 *
 * It is answered once: the first [answer] builds the function output, every later one gets null,
 * so a late or repeated reply from the phone cannot answer the same call twice.
 */
internal class KeyCall private constructor(private val callId: String, val keys: DialKeys?) {
    private val answered = AtomicBoolean(false)

    fun answer(outcome: String): JSONObject? {
        if (!answered.compareAndSet(false, true)) return null
        return JSONObject().put("type", "response.item.create").put("item", JSONObject()
            .put("type", "function_call_output").put("call_id", callId).put("output", outcome))
    }

    companion object {
        const val TOOL = "press_phone_keys"

        /** Arguments are one flat object; anything deeper is not this tool's call. */
        private const val ARGUMENT_NESTING = 2

        /** After the output, the backend is asked to carry on. */
        @JvmStatic fun carryOn(): JSONObject = JSONObject().put("type", "response.create")

        /** The function call in [envelope], or null when it holds no function call. */
        @JvmStatic fun parse(envelope: JSONObject): KeyCall? {
            val event = envelope.optJSONObject("event") ?: return null
            if (event.optString("type") != "response.output_item.done") return null
            val item = event.optJSONObject("item") ?: return null
            if (item.optString("type") != "function_call") return null
            val callId = item.optString("call_id")
            if (callId.isEmpty() || callId.length > 200) return null
            return KeyCall(callId, if (item.optString("name") == TOOL) keysIn(item.optString("arguments")) else null)
        }

        private fun keysIn(arguments: String): DialKeys? {
            if (!LiveSocket.jsonNestingWithin(arguments, ARGUMENT_NESTING)) return null
            return try {
                DialKeys.parse(JSONObject(arguments).optString("keys", ""))
            } catch (malformed: JSONException) {
                null
            }
        }
    }
}

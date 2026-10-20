package dev.local.aichangereviewer.external

import com.google.gson.JsonElement
import com.google.gson.JsonParser
import com.google.gson.JsonSyntaxException

/**
 * One external-turn signal.
 *
 * [cwd] is the working directory the tool reported, still in the form the
 * caller sent. [sessionId] and [turnId] are optional. [source] names the tool
 * (`codex`, `cursor`, …). [summary] is optional assistant text. [wslDistro]
 * is only used when [cwd] is a Linux path that must be rewritten for a
 * Windows IDE.
 */
internal data class TurnPayload(
    val cwd: String,
    val sessionId: String?,
    val turnId: String?,
    val source: String,
    val summary: String?,
    val wslDistro: String?,
)

internal sealed class PayloadParse {
    data class Ok(val payload: TurnPayload) : PayloadParse()
    data class Rejected(val reason: String) : PayloadParse()
}

/**
 * Reads a turn JSON object.
 *
 * Unknown fields are ignored. A body that is not a JSON object, or whose
 * `cwd` is missing or not a non-empty string, is rejected. Both hyphen and
 * underscore names are accepted so a Codex `agent-turn-complete` object can
 * be forwarded as-is.
 */
internal object TurnPayloads {
    const val MAX_CHARS: Int = 1_000_000

    fun parse(text: String): PayloadParse {
        if (text.length > MAX_CHARS) {
            return PayloadParse.Rejected("payload too large")
        }
        val root = try {
            JsonParser.parseString(text)
        } catch (failure: JsonSyntaxException) {
            return PayloadParse.Rejected("malformed json")
        } catch (failure: IllegalStateException) {
            return PayloadParse.Rejected("malformed json")
        }
        if (root == null || !root.isJsonObject) {
            return PayloadParse.Rejected("payload must be a json object")
        }
        val objectFields = root.asJsonObject
        val cwd = stringField(objectFields, "cwd")
        if (cwd == null) {
            return PayloadParse.Rejected("cwd is required")
        }
        if (cwd.isBlank()) {
            return PayloadParse.Rejected("cwd is empty")
        }
        val type = stringField(objectFields, "type")
        val source = stringField(objectFields, "source")?.takeIf { it.isNotBlank() }
            ?: if (type == null || type == "agent-turn-complete") "codex" else type
        return PayloadParse.Ok(
            TurnPayload(
                cwd = cwd.trim(),
                sessionId = firstString(objectFields, "session_id", "session-id", "thread_id", "thread-id"),
                turnId = firstString(objectFields, "turn_id", "turn-id"),
                source = source,
                summary = firstString(objectFields, "summary", "last-assistant-message", "last_assistant_message"),
                wslDistro = firstString(objectFields, "wsl_distro", "wsl-distro"),
            ),
        )
    }

    private fun firstString(objectFields: com.google.gson.JsonObject, vararg names: String): String? {
        for (name in names) {
            val value = stringField(objectFields, name)
            if (!value.isNullOrBlank()) {
                return value.trim()
            }
        }
        return null
    }

    private fun stringField(objectFields: com.google.gson.JsonObject, name: String): String? {
        if (!objectFields.has(name)) {
            return null
        }
        val value: JsonElement = objectFields.get(name) ?: return null
        if (value.isJsonNull) {
            return null
        }
        if (!value.isJsonPrimitive || !value.asJsonPrimitive.isString) {
            return null
        }
        return value.asString
    }
}

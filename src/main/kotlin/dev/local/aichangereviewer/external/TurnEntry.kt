package dev.local.aichangereviewer.external

import java.net.InetAddress

/**
 * The vendor-neutral turn entry, without a socket.
 *
 * The HTTP handler is a thin wrapper around [handle]. Callers outside the
 * IDE (a notify script, a test) send JSON. This object checks the peer and
 * the token, then parses the body. It does not open a capture session.
 */
internal object TurnEntry {
    const val TOKEN_HEADER: String = "X-AI-Change-Reviewer-Token"
    const val PATH: String = "/ai-change-reviewer/turn"

    fun handle(
        remote: InetAddress?,
        presentedToken: String?,
        rawBody: String,
        expectedToken: String,
    ): TurnHttpResult {
        when (TurnRequestGate.allow(remote, presentedToken, expectedToken)) {
            GateDecision.NON_LOOPBACK -> {
                return TurnHttpResult(403, "loopback only", null)
            }
            GateDecision.BAD_TOKEN -> {
                return TurnHttpResult(401, "bad token", null)
            }
            GateDecision.ALLOW -> Unit
        }
        return when (val parsed = TurnPayloads.parse(rawBody)) {
            is PayloadParse.Rejected -> TurnHttpResult(400, parsed.reason, null)
            is PayloadParse.Ok -> TurnHttpResult(200, "ok", parsed.payload)
        }
    }
}

internal data class TurnHttpResult(
    val status: Int,
    val body: String,
    val payload: TurnPayload?,
)

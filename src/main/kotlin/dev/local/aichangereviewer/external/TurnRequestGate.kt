package dev.local.aichangereviewer.external

import java.net.InetAddress
import java.security.MessageDigest

/**
 * Accepts a turn request only from a loopback socket and only with the
 * expected token. A missing address is rejected. The token comparison does
 * not stop at the first differing byte.
 */
internal object TurnRequestGate {
    fun allow(remote: InetAddress?, presentedToken: String?, expectedToken: String): GateDecision {
        if (!isLoopback(remote)) {
            return GateDecision.NON_LOOPBACK
        }
        if (expectedToken.isEmpty() || !tokensMatch(presentedToken, expectedToken)) {
            return GateDecision.BAD_TOKEN
        }
        return GateDecision.ALLOW
    }

    fun isLoopback(remote: InetAddress?): Boolean {
        if (remote == null) {
            return false
        }
        if (remote.isLoopbackAddress) {
            return true
        }
        val host = remote.hostAddress ?: return false
        return host == "127.0.0.1" || host == "::1" || host == "0:0:0:0:0:0:0:1"
    }

    private fun tokensMatch(presented: String?, expected: String): Boolean {
        if (presented == null) {
            return false
        }
        return MessageDigest.isEqual(
            presented.toByteArray(Charsets.UTF_8),
            expected.toByteArray(Charsets.UTF_8),
        )
    }
}

internal enum class GateDecision {
    ALLOW,
    BAD_TOKEN,
    NON_LOOPBACK,
}

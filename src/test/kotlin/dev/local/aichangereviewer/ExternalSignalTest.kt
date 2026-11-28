package dev.local.aichangereviewer

import dev.local.aichangereviewer.external.GateDecision
import dev.local.aichangereviewer.external.PayloadParse
import dev.local.aichangereviewer.external.ProjectAssociation
import dev.local.aichangereviewer.external.TurnEntry
import dev.local.aichangereviewer.external.TurnPayloads
import dev.local.aichangereviewer.external.TurnRequestGate
import dev.local.aichangereviewer.external.WslPaths
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class ExternalSignalTest {
    @Test
    fun testPayloadAcceptsCodexShapeAndIgnoresUnknownFields() {
        val raw = """
            {
              "type": "agent-turn-complete",
              "thread-id": "thread-1",
              "turn-id": "turn-9",
              "cwd": "/mnt/c/Work/app",
              "input-messages": ["fix the bug"],
              "last-assistant-message": "Done.",
              "extra": {"ignored": true}
            }
        """.trimIndent()

        val parsed = TurnPayloads.parse(raw)

        assertTrue(parsed is PayloadParse.Ok)
        val payload = (parsed as PayloadParse.Ok).payload
        assertEquals("/mnt/c/Work/app", payload.cwd)
        assertEquals("thread-1", payload.sessionId)
        assertEquals("turn-9", payload.turnId)
        assertEquals("codex", payload.source)
        assertEquals("Done.", payload.summary)
    }

    @Test
    fun testPayloadRejectsMalformedAndMissingCwd() {
        assertTrue(TurnPayloads.parse("[").reason() == "malformed json")
        assertTrue(TurnPayloads.parse("[]") is PayloadParse.Rejected)
        assertTrue(TurnPayloads.parse("{}") is PayloadParse.Rejected)
        assertTrue(TurnPayloads.parse("""{"cwd": 3}""") is PayloadParse.Rejected)
        assertTrue(TurnPayloads.parse("""{"cwd": "  "}""") is PayloadParse.Rejected)
        val tooBig = """{"cwd":"${"x".repeat(TurnPayloads.MAX_CHARS)}"}"""
        assertTrue(TurnPayloads.parse(tooBig) is PayloadParse.Rejected)
    }

    @Test
    fun testPayloadKeepsExplicitSource() {
        val parsed = TurnPayloads.parse("""{"cwd":"/tmp/app","source":"cursor","summary":"note"}""")
        val payload = (parsed as PayloadParse.Ok).payload
        assertEquals("cursor", payload.source)
        assertEquals("note", payload.summary)
        assertNull(payload.sessionId)
        assertNull(payload.turnId)
    }

    @Test
    fun testWslMountAndLinuxPaths() {
        assertEquals("C:\\Users\\me\\proj", WslPaths.toWindows("/mnt/c/Users/me/proj", null))
        assertEquals("D:\\", WslPaths.toWindows("/mnt/d", "Ubuntu"))
        assertEquals("C:\\Work\\App", WslPaths.toWindows("C:/Work/App", null))
        assertEquals(
            "\\\\wsl$\\Ubuntu\\home\\me\\proj",
            WslPaths.toWindows("/home/me/proj", "Ubuntu"),
        )
        assertEquals("/tmp/app", WslPaths.toWindows("/tmp/app", null))
        assertEquals("\\\\wsl$\\Ubuntu\\home\\me", WslPaths.toWindows("//wsl$/Ubuntu/home/me", null))
    }

    @Test
    fun testCwdMatchingIsCaseInsensitiveOnWindowsAndKeepsSeparators() {
        assertTrue(
            ProjectAssociation.matches(
                "c:\\Work\\App\\src",
                "C:/Work/App",
                emptyList(),
                caseInsensitive = true,
            ),
        )
        assertTrue(
            ProjectAssociation.matches(
                "C:/Work/App",
                null,
                listOf("C:\\Work\\App"),
                caseInsensitive = true,
            ),
        )
        assertTrue(
            !ProjectAssociation.matches(
                "C:/Work/App2",
                "C:/Work/App",
                emptyList(),
                caseInsensitive = true,
            ),
        )
        assertTrue(
            !ProjectAssociation.matches(
                "/Tmp/App",
                "/tmp/app",
                emptyList(),
                caseInsensitive = false,
            ),
        )
        assertTrue(
            ProjectAssociation.matches(
                "/tmp/app/module",
                "/tmp/app",
                emptyList(),
                caseInsensitive = false,
            ),
        )
        val parentLen = ProjectAssociation.bestMatchLength(
            "/work/app/src",
            "/work",
            listOf("/work/very/long/unrelated/subproject"),
            caseInsensitive = false,
        )
        val nestedLen = ProjectAssociation.bestMatchLength(
            "/work/app/src",
            "/work/app",
            emptyList(),
            caseInsensitive = false,
        )
        assertTrue("Expected nested project match ($nestedLen) > parent match ($parentLen)", nestedLen > parentLen)
    }

    @Test
    fun testEntryRejectsBadTokenAndNonLoopbackBeforeParsing() {
        val token = "abc123"
        val body = """{"cwd":"/tmp/app","source":"codex"}"""
        val loopback = InetAddress.getByName("127.0.0.1")
        val other = InetAddress.getByName("203.0.113.8")

        val forbidden = TurnEntry.handle(other, token, body, token)
        assertEquals(403, forbidden.status)
        assertNull(forbidden.payload)

        val unauthorized = TurnEntry.handle(loopback, "nope", body, token)
        assertEquals(401, unauthorized.status)
        assertNull(unauthorized.payload)

        val missingAddress = TurnEntry.handle(null, token, body, token)
        assertEquals(403, missingAddress.status)

        val malformed = TurnEntry.handle(loopback, token, "{", token)
        assertEquals(400, malformed.status)

        val ok = TurnEntry.handle(InetAddress.getByName("::1"), token, body, token)
        assertEquals(200, ok.status)
        assertEquals("/tmp/app", ok.payload?.cwd)
        assertEquals(GateDecision.ALLOW, TurnRequestGate.allow(loopback, token, token))
        assertEquals(GateDecision.NON_LOOPBACK, TurnRequestGate.allow(other, token, token))
        assertEquals(GateDecision.BAD_TOKEN, TurnRequestGate.allow(loopback, "nope", token))
    }

    private fun PayloadParse.reason(): String {
        return (this as PayloadParse.Rejected).reason
    }
}

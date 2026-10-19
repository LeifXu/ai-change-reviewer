package dev.local.aichangereviewer.external

import com.intellij.openapi.application.PathManager
import com.intellij.openapi.diagnostic.logger
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermission
import java.security.SecureRandom
import kotlin.io.path.exists
import kotlin.io.path.readText

/**
 * Writes the loopback port and a random token under the IDE system directory.
 *
 * The token is created once and reused, so a notify script keeps working
 * across restarts. The file is owner-read/write on POSIX. The token is not
 * logged.
 */
internal object TurnEndpointFile {
    private val log = logger<TurnEndpointFile>()
    private val random = SecureRandom()

    fun location(): Path {
        return PathManager.getSystemDir().resolve("ai-change-reviewer").resolve("endpoint.json")
    }

    fun publish(port: Int): Path {
        val file = location()
        Files.createDirectories(file.parent)
        val token = readToken(file) ?: newToken()
        val body = buildString {
            append("{\n")
            append("  \"port\": ").append(port).append(",\n")
            append("  \"token\": \"").append(token).append("\",\n")
            append("  \"path\": \"").append(TurnEntry.PATH).append("\"\n")
            append("}\n")
        }
        Files.writeString(
            file,
            body,
            StandardOpenOption.CREATE,
            StandardOpenOption.TRUNCATE_EXISTING,
            StandardOpenOption.WRITE,
        )
        restrict(file)
        log.info("Turn endpoint file updated for port $port at ${file.parent}")
        return file
    }

    fun token(): String {
        return readToken(location()).orEmpty()
    }

    private fun readToken(file: Path): String? {
        if (!file.exists()) {
            return null
        }
        val text = try {
            file.readText()
        } catch (failure: java.io.IOException) {
            log.warn("Could not read the turn endpoint file")
            return null
        }
        val marker = "\"token\""
        val key = text.indexOf(marker)
        if (key < 0) {
            return null
        }
        val colon = text.indexOf(':', key + marker.length)
        if (colon < 0) {
            return null
        }
        val first = text.indexOf('"', colon + 1)
        val second = if (first >= 0) text.indexOf('"', first + 1) else -1
        if (first < 0 || second <= first) {
            return null
        }
        val token = text.substring(first + 1, second)
        return token.takeIf { it.isNotBlank() }
    }

    private fun newToken(): String {
        val bytes = ByteArray(32)
        random.nextBytes(bytes)
        return bytes.joinToString("") { byte -> "%02x".format(byte) }
    }

    private fun restrict(file: Path) {
        try {
            val ownerOnly = setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE)
            Files.setPosixFilePermissions(file, ownerOnly)
        } catch (failure: UnsupportedOperationException) {
            log.debug("POSIX permissions are not available for the turn endpoint file")
        } catch (failure: java.io.IOException) {
            log.debug("Could not restrict the turn endpoint file")
        }
    }
}

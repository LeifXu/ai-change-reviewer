package dev.local.aichangereviewer.session

/**
 * Text the review session stores and diffs.
 *
 * Documents in the IDE use `\n` and do not keep a leading byte-order mark.
 * Disk reads on Windows often still contain `\r\n` or a BOM, and
 * [com.intellij.openapi.vfs.VfsUtilCore.loadText] on 2026.3 can leave the `\r`
 * in place. Comparing those forms turns an otherwise unchanged file into one
 * whole-file hunk, and writing a slice that still contains `\r` back into a
 * Document throws `Wrong line separators`.
 */
internal object ReviewText {
    fun normalize(raw: String): String {
        if (raw.isEmpty()) {
            return raw
        }
        val body = if (raw[0] == '\uFEFF') raw.substring(1) else raw
        if (body.indexOf('\r') < 0) {
            return body
        }
        val out = StringBuilder(body.length)
        var index = 0
        while (index < body.length) {
            val char = body[index]
            if (char == '\r') {
                out.append('\n')
                if (index + 1 < body.length && body[index + 1] == '\n') {
                    index += 1
                }
            } else {
                out.append(char)
            }
            index += 1
        }
        return out.toString()
    }
}

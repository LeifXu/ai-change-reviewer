package dev.local.aichangereviewer.session

import com.intellij.openapi.util.SystemInfo

/**
 * Compares session paths the way Windows does.
 *
 * Virtual files report `/` separators. A notify payload or a script may hand
 * over `\` and a different drive-letter case. [equivalent] folds those before
 * a lookup. Case folding follows [SystemInfo.isWindows] unless a test passes
 * [caseInsensitive] explicitly.
 */
internal object PathKeys {
    fun normalize(path: String): String {
        var text = path.trim().replace('\\', '/')
        if (text.startsWith("//")) {
            val body = text.removePrefix("//").replace(Regex("/+"), "/")
            return "//$body".trimEnd('/')
        }
        text = text.replace(Regex("/+"), "/")
        if (text.length >= 2 && text[1] == ':') {
            text = text[0].uppercaseChar() + text.substring(1)
        }
        return text.trimEnd('/')
    }

    fun equivalent(
        left: String,
        right: String,
        caseInsensitive: Boolean = SystemInfo.isWindows,
    ): Boolean {
        val a = normalize(left)
        val b = normalize(right)
        return if (caseInsensitive) a.equals(b, ignoreCase = true) else a == b
    }
}

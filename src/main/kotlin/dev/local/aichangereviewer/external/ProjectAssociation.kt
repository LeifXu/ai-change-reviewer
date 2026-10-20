package dev.local.aichangereviewer.external

/**
 * Decides whether a turn's working directory belongs to an open project.
 *
 * A match is the project base path or a content root, or a directory inside
 * one of those. Comparison is case-insensitive only when [caseInsensitive] is
 * set (Windows). Separators are normalized before the comparison.
 */
internal object ProjectAssociation {
    fun matches(cwd: String, basePath: String?, contentRoots: List<String>, caseInsensitive: Boolean): Boolean {
        val candidates = candidatePaths(cwd, distro = null)
        val roots = buildList {
            if (!basePath.isNullOrBlank()) {
                add(basePath)
            }
            addAll(contentRoots)
        }
        return candidates.any { candidate ->
            roots.any { root -> sameTree(candidate, root, caseInsensitive) }
        }
    }

    fun candidatePaths(cwd: String, distro: String?): List<String> {
        val windows = WslPaths.toWindows(cwd, distro)
        return if (windows == cwd) listOf(cwd) else listOf(cwd, windows)
    }

    fun sameTree(cwd: String, root: String, caseInsensitive: Boolean): Boolean {
        val left = normalize(cwd)
        val right = normalize(root)
        if (left.isEmpty() || right.isEmpty()) {
            return false
        }
        val a = if (caseInsensitive) left.lowercase() else left
        val b = if (caseInsensitive) right.lowercase() else right
        return a == b || a.startsWith("$b/")
    }

    fun normalize(path: String): String {
        var text = path.trim().replace('\\', '/')
        if (text.startsWith("//")) {
            val body = text.removePrefix("//").replace(Regex("/+"), "/")
            return "//$body".trimEnd('/')
        }
        text = text.replace(Regex("/+"), "/")
        if (text.length >= 2 && text[1] == ':') {
            text = text[0].uppercase() + text.substring(1)
        }
        return text.trimEnd('/')
    }
}

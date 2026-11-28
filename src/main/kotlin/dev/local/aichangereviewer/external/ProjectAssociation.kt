package dev.local.aichangereviewer.external

import dev.local.aichangereviewer.session.PathKeys

/**
 * Decides whether a turn's working directory belongs to an open project.
 *
 * A match is the project base path or a content root, or a directory inside
 * one of those. Comparison is case-insensitive only when [caseInsensitive] is
 * set (Windows). Separators are normalized before the comparison.
 */
internal object ProjectAssociation {
    fun matches(cwd: String, basePath: String?, contentRoots: List<String>, caseInsensitive: Boolean): Boolean {
        return bestMatchLength(cwd, basePath, contentRoots, caseInsensitive) >= 0
    }

    /**
     * Length of the most specific normalized root (project base path or content root)
     * that matches [cwd], or `-1` when none matches.
     */
    fun bestMatchLength(cwd: String, basePath: String?, contentRoots: List<String>, caseInsensitive: Boolean): Int {
        val candidates = candidatePaths(cwd, distro = null)
        val roots = buildList {
            if (!basePath.isNullOrBlank()) {
                add(basePath)
            }
            addAll(contentRoots)
        }
        var best = -1
        for (candidate in candidates) {
            for (root in roots) {
                if (sameTree(candidate, root, caseInsensitive)) {
                    val length = normalize(root).length
                    if (length > best) {
                        best = length
                    }
                }
            }
        }
        return best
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

    fun normalize(path: String): String = PathKeys.normalize(path)
}

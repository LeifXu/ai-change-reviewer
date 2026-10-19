package dev.local.aichangereviewer.external

/**
 * Converts paths a WSL notify script might see into the form a Windows IDE
 * uses for the same files.
 *
 * `/mnt/<drive>/...` becomes `<DRIVE>:\...`. Any other absolute Linux path
 * becomes `\\wsl$\<distro>\...` when [distro] is known. Windows paths and
 * paths without a distro are returned with separators normalized only when
 * they are already Windows paths. This function does not touch the network
 * and does not look at the local machine.
 */
internal object WslPaths {
    private val mount = Regex("^/mnt/([A-Za-z])(?:/(.*))?$")
    private val windowsDrive = Regex("^[A-Za-z]:(?:[\\\\/].*)?$")

    fun toWindows(path: String, distro: String?): String {
        val trimmed = path.trim()
        if (trimmed.isEmpty()) {
            return trimmed
        }
        val slashed = trimmed.replace('\\', '/')
        if (slashed.startsWith("//")) {
            return "\\\\" + slashed.removePrefix("//").replace('/', '\\')
        }
        if (windowsDrive.matches(trimmed) || windowsDrive.matches(slashed)) {
            return windowsSeparators(slashed)
        }
        val mounted = mount.matchEntire(slashed)
        if (mounted != null) {
            val drive = mounted.groupValues[1].uppercase()
            val rest = mounted.groupValues[2]
            return if (rest.isEmpty()) "$drive:\\" else "$drive:\\" + rest.replace('/', '\\')
        }
        if (slashed.startsWith("/") && !distro.isNullOrBlank()) {
            val rest = slashed.trimStart('/').replace('/', '\\')
            return "\\\\wsl$\\${distro.trim()}\\$rest"
        }
        return trimmed
    }

    private fun windowsSeparators(slashed: String): String {
        val drive = slashed.substring(0, 1).uppercase()
        val rest = slashed.substring(2).trimStart('/').replace('/', '\\')
        return if (rest.isEmpty()) "$drive:\\" else "$drive:\\$rest"
    }
}

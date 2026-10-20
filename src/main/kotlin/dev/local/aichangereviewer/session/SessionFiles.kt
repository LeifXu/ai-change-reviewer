package dev.local.aichangereviewer.session

import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager

/**
 * Resolves a session path back to a [VirtualFile].
 *
 * Capture records [VirtualFile.getPath], which for a local file is the filesystem path
 * and for a light test file is the path inside the `temp://` filesystem. Review has to
 * find both.
 */
internal object SessionFiles {
    fun find(path: String): VirtualFile? {
        val normalized = PathKeys.normalize(path)
        findExact(normalized)?.let { return it }
        if (normalized != path) {
            findExact(path)?.let { return it }
        }
        if (com.intellij.openapi.util.SystemInfo.isWindows) {
            findCaseInsensitive(normalized)?.let { return it }
        }
        return null
    }

    private fun findExact(path: String): VirtualFile? {
        LocalFileSystem.getInstance().findFileByPath(path)?.let { return it }
        val manager = VirtualFileManager.getInstance()
        if (path.contains("://")) {
            manager.findFileByUrl(path)?.let { return it }
        }
        manager.findFileByUrl("temp://$path")?.let { return it }
        manager.findFileByUrl("file://$path")?.let { return it }
        return null
    }

    private fun findCaseInsensitive(path: String): VirtualFile? {
        val fileSystem = LocalFileSystem.getInstance()
        val direct = fileSystem.findFileByPath(path)
        if (direct != null) {
            return direct
        }
        val parentPath = path.substringBeforeLast('/', "")
        val name = path.substringAfterLast('/')
        if (parentPath.isEmpty() || name.isEmpty()) {
            return null
        }
        val parent = fileSystem.findFileByPath(parentPath) ?: findCaseInsensitive(parentPath) ?: return null
        return parent.children.firstOrNull { PathKeys.equivalent(it.name, name, caseInsensitive = true) }
    }
}

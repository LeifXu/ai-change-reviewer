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
        LocalFileSystem.getInstance().findFileByPath(path)?.let { return it }
        val manager = VirtualFileManager.getInstance()
        if (path.contains("://")) {
            manager.findFileByUrl(path)?.let { return it }
        }
        manager.findFileByUrl("temp://$path")?.let { return it }
        manager.findFileByUrl("file://$path")?.let { return it }
        return null
    }
}

package dev.local.aichangereviewer.session

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.fileTypes.FileTypeRegistry
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.vcs.changes.ChangeListManager
import com.intellij.openapi.vfs.VirtualFile
import java.util.concurrent.ConcurrentHashMap

/**
 * Single place for "should this file be part of the capture session?".
 *
 * A file is kept only when it lives under a project content root and is not excluded,
 * VCS-ignored, IDE-ignored, binary, inside a generated or tooling directory, or larger
 * than [maxBytes]. The directory names are matched inside the project, so a `build`
 * segment in the sandbox path outside the project does not hide real sources.
 */
internal class ChangeFilter(
    private val project: Project,
    private val maxBytes: () -> Long,
) {
    private val structural = ConcurrentHashMap<String, Boolean>()

    fun accepts(file: VirtualFile): Boolean {
        if (!file.isValid || file.isDirectory) {
            return false
        }
        return inRead {
            if (!file.isValid || file.isDirectory) {
                return@inRead false
            }
            if (file.length > maxBytes()) {
                return@inRead false
            }
            structural.computeIfAbsent(file.path) { computeStructural(file) }
        }
    }

    /**
     * A create/copy event fires before the child is in the index. The parent has to be
     * acceptable content, and the child name has to look like a text file.
     */
    fun acceptsNewChild(parent: VirtualFile, childName: String): Boolean {
        if (childName.isBlank()) {
            return false
        }
        if (FileTypeRegistry.getInstance().getFileTypeByFileName(childName).isBinary) {
            return false
        }
        if (FileTypeManager.getInstance().isFileIgnored(childName)) {
            return false
        }
        return inRead {
            if (!parent.isValid || !parent.isDirectory) {
                return@inRead false
            }
            if (isInsideExcludedDirectory(parent)) {
                return@inRead false
            }
            val index = ProjectFileIndex.getInstance(project)
            index.isInContent(parent) && !index.isExcluded(parent) && !index.isUnderIgnored(parent)
        }
    }

    fun clearCache() {
        structural.clear()
    }

    /**
     * A delete event can arrive after the VFS node is already invalid. The path is
     * still enough to decide whether the file would have been tracked.
     */
    fun acceptsUnreadable(path: String): Boolean {
        val name = path.substringAfterLast('/')
        if (name.isBlank()) {
            return false
        }
        if (FileTypeRegistry.getInstance().getFileTypeByFileName(name).isBinary) {
            return false
        }
        if (FileTypeManager.getInstance().isFileIgnored(name)) {
            return false
        }
        val normalized = path.trimEnd('/')
        val io = java.io.File(path)
        if (io.isFile && io.length() > maxBytes()) {
            return false
        }
        return inRead {
            val roots = ProjectRootManager.getInstance(project).contentRoots.map { it.path.trimEnd('/') }
            val root = roots.firstOrNull { candidate -> normalized.startsWith("$candidate/") } ?: return@inRead false
            val directories = normalized.removePrefix("$root/").split('/').dropLast(1)
            directories.none { dir -> EXCLUDED_DIR_NAMES.any { it.equals(dir, ignoreCase = true) } }
        }
    }

    private fun computeStructural(file: VirtualFile): Boolean {
        if (isInsideExcludedDirectory(file)) {
            return false
        }
        if (file.fileType.isBinary) {
            return false
        }
        val index = ProjectFileIndex.getInstance(project)
        if (!index.isInContent(file) || index.isExcluded(file) || index.isUnderIgnored(file)) {
            return false
        }
        if (FileTypeRegistry.getInstance().isFileIgnored(file)) {
            return false
        }
        return !isVcsIgnored(file)
    }

    private fun isVcsIgnored(file: VirtualFile): Boolean {
        return try {
            ChangeListManager.getInstance(project).isIgnoredFile(file)
        } catch (cancelled: ProcessCanceledException) {
            throw cancelled
        } catch (failure: Exception) {
            log.debug("Ignored-file check failed for ${file.path}", failure)
            false
        }
    }

    private fun isInsideExcludedDirectory(fileOrDir: VirtualFile): Boolean {
        val roots = ProjectRootManager.getInstance(project).contentRoots.map { it.path.trimEnd('/') }
        if (roots.isEmpty()) {
            return false
        }
        var current: VirtualFile? = if (fileOrDir.isDirectory) fileOrDir else fileOrDir.parent
        while (current != null) {
            val node = current
            val path = node.path.trimEnd('/')
            val containing = roots.filter { root -> path == root || path.startsWith("$root/") }
            if (containing.isEmpty()) {
                return false
            }
            val isRoot = containing.any { it == path }
            if (!isRoot && EXCLUDED_DIR_NAMES.any { it.equals(node.name, ignoreCase = true) }) {
                return true
            }
            if (isRoot) {
                return false
            }
            current = node.parent
        }
        return false
    }

    private fun <T> inRead(block: () -> T): T {
        val application = ApplicationManager.getApplication()
        if (application.isReadAccessAllowed) {
            return block()
        }
        return ReadAction.computeBlocking<T, RuntimeException> { block() }
    }

    companion object {
        const val DEFAULT_MAX_FILE_BYTES: Long = 1024L * 1024L

        val EXCLUDED_DIR_NAMES: Set<String> = setOf(
            ".git",
            ".idea",
            ".gradle",
            "build",
            "out",
            "node_modules",
            "vendor",
        )

        private val log = logger<ChangeFilter>()
    }
}

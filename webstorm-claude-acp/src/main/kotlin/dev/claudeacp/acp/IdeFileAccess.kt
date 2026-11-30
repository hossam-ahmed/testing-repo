package dev.claudeacp.acp

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import java.io.File

/**
 * Serves ACP file-system requests (read/write text file) through the IDE so the agent sees unsaved editor
 * buffers, and its edits land in the editor (undoable) instead of bypassing it.
 */
class IdeFileAccess(private val project: Project) {

    fun read(path: String, line: Int?, limit: Int?): String {
        val vf = findFile(path) ?: throw AcpException(-32002, "File not found: $path")
        val text = ReadAction.compute<String, RuntimeException> {
            FileDocumentManager.getInstance().getDocument(vf)?.text
                ?: String(vf.contentsToByteArray(), vf.charset)
        }
        if (line == null && limit == null) return text
        val lines = text.split("\n")
        val from = ((line ?: 1) - 1).coerceIn(0, lines.size)
        val to = if (limit != null) (from + limit).coerceAtMost(lines.size) else lines.size
        return lines.subList(from, to).joinToString("\n")
    }

    fun write(path: String, content: String) {
        val file = File(path).absoluteFile.normalize()
        val base = project.basePath?.let { File(it).absoluteFile.normalize() }
        if (base == null || !file.toPath().startsWith(base.toPath())) {
            throw AcpException(-32602, "Refusing to write outside the project: $path")
        }
        var failure: Throwable? = null
        ApplicationManager.getApplication().invokeAndWait {
            try {
                WriteCommandAction.runWriteCommandAction(project, "Claude Code: write ${file.name}", null, {
                    val parent = VfsUtil.createDirectories(file.parentFile.path)
                    val vf = parent.findChild(file.name) ?: parent.createChildData(this, file.name)
                    val doc = FileDocumentManager.getInstance().getDocument(vf)
                    if (doc != null) {
                        doc.setText(content)
                        FileDocumentManager.getInstance().saveDocument(doc)
                    } else {
                        vf.setBinaryContent(content.toByteArray(Charsets.UTF_8))
                    }
                })
            } catch (t: Throwable) {
                failure = t
            }
        }
        failure?.let { throw AcpException(-32603, "Write failed: ${it.message}") }
    }

    private fun findFile(path: String): VirtualFile? {
        val fs = LocalFileSystem.getInstance()
        return fs.findFileByPath(path) ?: fs.refreshAndFindFileByPath(path)
    }
}

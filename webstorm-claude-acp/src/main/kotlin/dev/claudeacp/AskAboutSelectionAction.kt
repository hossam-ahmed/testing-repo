package dev.claudeacp

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.wm.ToolWindowManager
import dev.claudeacp.acp.AcpSessionService

/** Opens the Claude tool window with the selected code (and its location) pre-filled as the draft. */
class AskAboutSelectionAction : AnAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible =
            e.project != null && e.getData(CommonDataKeys.EDITOR)?.selectionModel?.hasSelection() == true
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val editor = e.getData(CommonDataKeys.EDITOR) ?: return
        val file = e.getData(CommonDataKeys.VIRTUAL_FILE)
        val sel = editor.selectionModel
        val doc = editor.document
        val startLine = doc.getLineNumber(sel.selectionStart) + 1
        val endLine = doc.getLineNumber(sel.selectionEnd) + 1
        val base = project.basePath
        val where = file?.let { f ->
            val rel = base?.let { VfsUtilCore.getRelativePath(f, com.intellij.openapi.vfs.LocalFileSystem.getInstance().findFileByPath(it) ?: f) }
            "${rel ?: f.path}:$startLine-$endLine"
        } ?: "selection"
        val draft = "About $where:\n```\n${sel.selectedText}\n```\n\n"
        val service = AcpSessionService.getInstance(project)
        ToolWindowManager.getInstance(project).getToolWindow("Claude Code")?.activate { service.listener?.onDraft(draft) }
    }
}

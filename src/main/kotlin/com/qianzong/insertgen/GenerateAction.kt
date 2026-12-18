package com.qianzong.insertgen

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.ui.Messages
import java.awt.datatransfer.StringSelection

class GenerateAction : AnAction() {

    override fun getActionUpdateThread(): ActionUpdateThread =
        ActionUpdateThread.BGT

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val editor = e.getData(CommonDataKeys.EDITOR) ?: return
        val selectionModel = editor.selectionModel
        val sql = selectionModel.selectedText?.trim()?.takeIf { it.isNotEmpty() }
            ?: editor.document.text.trim()

        val parsed = try {
            InsertGenerator.parse(sql)
        } catch (ex: Exception) {
            Messages.showErrorDialog(
                project,
                ex.message ?: "解析失败",
                "Insert Script Generator"
            )
            return
        }

        val dialog = DedupDialog(project, parsed)
        if (!dialog.showAndGet()) return

        val generated = try {
            InsertGenerator.generateByType(
                dialog.generateType,
                parsed,
                dialog.selectedKeys,
                dialog.outerWhere,
                dialog.options
            )
        } catch (ex: Exception) {
            Messages.showErrorDialog(
                project,
                ex.message ?: "生成失败",
                "Insert Script Generator"
            )
            return
        }

        // 原始 INSERT 保留，生成脚本追加到选区/文档末尾，并复制到剪贴板
        val insertOffset = if (selectionModel.hasSelection()) {
            selectionModel.selectionEnd
        } else {
            editor.document.textLength
        }
        WriteCommandAction.runWriteCommandAction(project) {
            editor.document.insertString(insertOffset, "\n\n$generated\n")
        }
        CopyPasteManager.getInstance().setContents(StringSelection(generated))
        Messages.showInfoMessage(
            project,
            "已生成并复制到剪贴板，脚本已追加到编辑器末尾。",
            "Insert Script Generator"
        )
    }
}

package com.qianzong.insertgen

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.Messages
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import java.awt.BorderLayout
import java.awt.datatransfer.StringSelection
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * 弹窗入口：点按钮弹出窗口，粘贴 INSERT 后走同样的勾选/生成流程，
 * 生成结果在弹窗里显示并复制到剪贴板。不依赖编辑器选区。
 */
class PasteGenerateAction : AnAction() {

    override fun getActionUpdateThread(): ActionUpdateThread =
        ActionUpdateThread.BGT

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        runPasteGenerateFlow(project)
    }
}

internal fun runPasteGenerateFlow(project: Project) {
        val inputDialog = PasteInsertDialog(project)
        if (!inputDialog.showAndGet()) return
        val sql = inputDialog.sqlText.trim()
        if (sql.isEmpty()) return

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

        CopyPasteManager.getInstance().setContents(StringSelection(generated))
        ResultDialog(project, generated).show()
}

private class PasteInsertDialog(project: Project) : DialogWrapper(project) {

    private val textArea = JBTextArea(14, 90).apply {
        lineWrap = true
        wrapStyleWord = false
    }

    val sqlText: String get() = textArea.text

    init {
        title = "粘贴 INSERT 语句"
        setOKButtonText("下一步：勾选防重复键")
        init()
    }

    override fun createCenterPanel(): JComponent {
        val panel = JPanel(BorderLayout(0, 6))
        panel.add(
            JBLabel("把一条完整的 INSERT INTO ... VALUES (...) 粘贴到下面（只支持单行 VALUES）："),
            BorderLayout.NORTH
        )
        panel.add(JBScrollPane(textArea), BorderLayout.CENTER)
        return panel
    }

    override fun getPreferredFocusedComponent(): JComponent = textArea
}

private class ResultDialog(project: Project, generated: String) : DialogWrapper(project) {

    private val textArea = JBTextArea(generated, 24, 100).apply {
        isEditable = false
        lineWrap = false
        caretPosition = 0
    }

    init {
        title = "生成结果（已复制到剪贴板）"
        setOKButtonText("关闭")
        setCancelButtonText("关闭")
        init()
    }

    override fun createCenterPanel(): JComponent {
        val panel = JPanel(BorderLayout(0, 6))
        panel.add(
            JBLabel("脚本已复制到剪贴板。在源库执行它，得到幂等 INSERT / UPDATE，再到目标库执行。"),
            BorderLayout.NORTH
        )
        panel.add(JBScrollPane(textArea), BorderLayout.CENTER)
        return panel
    }
}

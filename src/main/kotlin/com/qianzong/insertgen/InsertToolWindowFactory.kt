package com.qianzong.insertgen

import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.content.ContentFactory
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.datatransfer.StringSelection
import javax.swing.BorderFactory
import javax.swing.BoxLayout
import javax.swing.ButtonGroup
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JPanel
import javax.swing.JRadioButton

/**
 * 左边栏工具窗口：打开就能直接操作——粘贴 INSERT、勾防重复键、
 * 选生成类型、生成结果，全部在面板里完成，不弹窗口。
 */
class InsertToolWindowFactory : ToolWindowFactory {

    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val panel = InsertGeneratorPanel(project)
        val content = ContentFactory.getInstance()
            .createContent(panel, "", false)
        toolWindow.contentManager.addContent(content)
    }
}

private class InsertGeneratorPanel(private val project: Project) : JPanel(BorderLayout()) {

    private val insertArea = JBTextArea(8, 40).apply { lineWrap = true }
    private val statusLabel = JBLabel("粘贴一条 INSERT，点「解析」")
    private val keysPanel = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
    }
    private val outerWhereArea = JBTextArea(3, 40).apply { lineWrap = true }
    private val resultArea = JBTextArea(14, 40).apply {
        isEditable = false
        lineWrap = false
    }

    private val excludeIdBox = JBCheckBox("排除 id 字段", true)
    private val resetAuditBox = JBCheckBox("审计字段重置（-1 / NOW()）", true)
    private val preserveSchemaBox = JBCheckBox("保留库名", true)

    private val insertRadio = JRadioButton("INSERT", true)
    private val updateRadio = JRadioButton("UPDATE")
    private val bothRadio = JRadioButton("都生成")

    private var parsed: ParsedInsert? = null
    private var checkBoxes: List<JBCheckBox> = emptyList()
    private var typeBoxes: List<JComboBox<String>> = emptyList()

    init {
        val parseButton = JButton("解析").apply {
            addActionListener { parseInsert() }
        }
        val generateButton = JButton("生成脚本").apply {
            addActionListener { generate() }
        }
        val copyButton = JButton("复制结果").apply {
            addActionListener {
                if (resultArea.text.isNotBlank()) {
                    CopyPasteManager.getInstance()
                        .setContents(StringSelection(resultArea.text))
                    statusLabel.text = "已复制到剪贴板"
                }
            }
        }
        ButtonGroup().apply { add(insertRadio); add(updateRadio); add(bothRadio) }

        val body = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            border = BorderFactory.createEmptyBorder(10, 10, 10, 10)

            add(JBLabel("1. 粘贴 INSERT 语句（单行 VALUES）："))
            add(JBScrollPane(insertArea).apply {
                preferredSize = Dimension(360, 150)
                alignmentX = LEFT_ALIGNMENT
            })
            add(JPanel(FlowLayout(FlowLayout.LEFT, 6, 4)).apply {
                alignmentX = LEFT_ALIGNMENT
                add(parseButton)
                add(statusLabel)
            })

            add(JBLabel("2. 勾选防重复键（右侧可改类型）："))
            add(JBScrollPane(keysPanel).apply {
                preferredSize = Dimension(360, 220)
                alignmentX = LEFT_ALIGNMENT
            })

            add(JPanel(FlowLayout(FlowLayout.LEFT, 6, 2)).apply {
                alignmentX = LEFT_ALIGNMENT
                add(JBLabel("生成类型："))
                add(insertRadio); add(updateRadio); add(bothRadio)
            })
            add(JPanel(FlowLayout(FlowLayout.LEFT, 6, 2)).apply {
                alignmentX = LEFT_ALIGNMENT
                add(excludeIdBox); add(resetAuditBox); add(preserveSchemaBox)
            })

            add(JBLabel("3. 外层筛选条件（可改成 IN 等实际条件）："))
            add(JBScrollPane(outerWhereArea).apply {
                preferredSize = Dimension(360, 60)
                alignmentX = LEFT_ALIGNMENT
            })

            add(JPanel(FlowLayout(FlowLayout.LEFT, 6, 4)).apply {
                alignmentX = LEFT_ALIGNMENT
                add(generateButton)
                add(copyButton)
            })

            add(JBLabel("4. 生成结果（生成后自动复制）："))
            add(JBScrollPane(resultArea).apply {
                preferredSize = Dimension(360, 260)
                alignmentX = LEFT_ALIGNMENT
            })
        }

        add(JBScrollPane(body), BorderLayout.CENTER)
    }

    private fun parseInsert() {
        val sql = insertArea.text.trim()
        if (sql.isEmpty()) {
            statusLabel.text = "先粘贴一条 INSERT"
            return
        }
        val p = try {
            InsertGenerator.parse(sql)
        } catch (ex: Exception) {
            statusLabel.text = ex.message ?: "解析失败"
            return
        }
        parsed = p

        // 记住上次这张表勾过的键，自动勾上
        val remembered = PropertiesComponent.getInstance(project)
            .getValue("insertgen.keys.${p.qualifiedTable}")
            ?.split(",")?.map { it.trim() }?.toSet()
            ?: emptySet()

        checkBoxes = p.columns.map { col ->
            JBCheckBox(col, col in remembered).apply {
                addActionListener { refreshOuterWhere() }
            }
        }
        typeBoxes = p.columns.zip(p.values).map { (col, value) ->
            JComboBox(arrayOf("string", "number")).apply {
                selectedItem = InsertGenerator.inferType(col, value)
            }
        }

        keysPanel.removeAll()
        p.columns.indices.forEach { i ->
            keysPanel.add(JPanel(FlowLayout(FlowLayout.LEFT, 6, 1)).apply {
                alignmentX = LEFT_ALIGNMENT
                add(checkBoxes[i])
                add(typeBoxes[i])
                val value = p.values[i]
                add(JBLabel(if (value.length > 30) value.take(30) + "…" else value))
            })
        }
        keysPanel.revalidate()
        keysPanel.repaint()
        refreshOuterWhere()
        statusLabel.text = "已解析 ${p.qualifiedTable}，共 ${p.columns.size} 个字段"
    }

    private fun selectedKeys(): List<String> =
        checkBoxes.filter { it.isSelected }.map { it.text }

    private fun refreshOuterWhere() {
        val p = parsed ?: return
        val keys = selectedKeys()
        outerWhereArea.text = if (keys.isEmpty()) "" else
            InsertGenerator.defaultOuterWhere(p, keys)
    }

    private fun generate() {
        val p = parsed
        if (p == null) {
            statusLabel.text = "先粘贴 INSERT 并点「解析」"
            return
        }
        val keys = selectedKeys()
        if (keys.isEmpty()) {
            statusLabel.text = "至少勾选一个防重复键"
            return
        }
        val nullKey = keys.firstOrNull {
            p.valueMap[it].equals("null", ignoreCase = true)
        }
        if (nullKey != null) {
            statusLabel.text = "防重复键 $nullKey 的值为空，不能用作防重复判断"
            return
        }
        if (outerWhereArea.text.isBlank()) {
            statusLabel.text = "外层筛选条件不能为空"
            return
        }

        val type = when {
            updateRadio.isSelected -> InsertGenerator.GenerateType.UPDATE
            bothRadio.isSelected -> InsertGenerator.GenerateType.BOTH
            else -> InsertGenerator.GenerateType.INSERT
        }
        val options = GenerateOptions(
            excludeId = excludeIdBox.isSelected,
            resetAudit = resetAuditBox.isSelected,
            preserveSchema = preserveSchemaBox.isSelected,
            typeOverrides = p.columns.zip(typeBoxes)
                .associate { (col, box) -> col to box.selectedItem as String }
        )

        val generated = try {
            InsertGenerator.generateByType(
                type, p, keys, outerWhereArea.text.trim(), options
            )
        } catch (ex: Exception) {
            statusLabel.text = ex.message ?: "生成失败"
            return
        }

        resultArea.text = generated
        resultArea.caretPosition = 0
        CopyPasteManager.getInstance().setContents(StringSelection(generated))
        PropertiesComponent.getInstance(project)
            .setValue("insertgen.keys.${p.qualifiedTable}", keys.joinToString(","))
        statusLabel.text = "已生成并复制到剪贴板"
    }
}

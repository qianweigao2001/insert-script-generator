package com.qianzong.insertgen

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import javax.swing.BoxLayout
import javax.swing.ButtonGroup
import javax.swing.JComboBox
import javax.swing.JRadioButton
import javax.swing.JComponent
import javax.swing.JPanel

class DedupDialog(
    project: Project?,
    private val parsed: ParsedInsert
) : DialogWrapper(project) {

    private val checkBoxes: List<JBCheckBox> =
        parsed.columns.map { JBCheckBox(it) }

    private val typeBoxes: List<JComboBox<String>> =
        parsed.columns.zip(parsed.values).map { (col, value) ->
            JComboBox(arrayOf("string", "number")).apply {
                selectedItem = InsertGenerator.inferType(col, value)
            }
        }

    private val excludeIdBox = JBCheckBox("排除 id 字段", true)
    private val resetAuditBox = JBCheckBox("审计字段重置（create/update 用 -1 与 NOW()）", true)
    private val preserveSchemaBox = JBCheckBox("保留库名（schema）", true)

    private val insertRadio = JRadioButton("生成 INSERT", true)
    private val updateRadio = JRadioButton("生成 UPDATE")
    private val bothRadio = JRadioButton("INSERT + UPDATE 都生成")

    val generateType: InsertGenerator.GenerateType
        get() = when {
            updateRadio.isSelected -> InsertGenerator.GenerateType.UPDATE
            bothRadio.isSelected -> InsertGenerator.GenerateType.BOTH
            else -> InsertGenerator.GenerateType.INSERT
        }

    private val outerWhereArea = JBTextArea(3, 60)

    val selectedKeys: List<String>
        get() = checkBoxes.filter { it.isSelected }.map { it.text }

    val outerWhere: String
        get() = outerWhereArea.text.trim()

    val options: GenerateOptions
        get() = GenerateOptions(
            excludeId = excludeIdBox.isSelected,
            resetAudit = resetAuditBox.isSelected,
            preserveSchema = preserveSchemaBox.isSelected,
            typeOverrides = parsed.columns.zip(typeBoxes)
                .associate { (col, box) -> col to box.selectedItem as String }
        )

    init {
        title = "勾选防重复键 - ${parsed.qualifiedTable}"
        checkBoxes.forEach { box ->
            box.addActionListener { refreshOuterWhere() }
        }
        init()
    }

    private fun refreshOuterWhere() {
        val keys = selectedKeys
        outerWhereArea.text = if (keys.isEmpty()) "" else
            InsertGenerator.defaultOuterWhere(parsed, keys)
    }

    override fun createCenterPanel(): JComponent {
        val listPanel = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            parsed.columns.indices.forEach { i ->
                add(JPanel(FlowLayout(FlowLayout.LEFT, 8, 2)).apply {
                    add(checkBoxes[i])
                    add(typeBoxes[i])
                    val value = parsed.values[i]
                    add(JBLabel(if (value.length > 40) value.take(40) + "…" else value))
                })
            }
        }
        val scroll = JBScrollPane(listPanel).apply {
            preferredSize = Dimension(640, 320)
        }
        ButtonGroup().apply { add(insertRadio); add(updateRadio); add(bothRadio) }
        val typePanel = JPanel(FlowLayout(FlowLayout.LEFT, 12, 2)).apply {
            add(JBLabel("生成类型："))
            add(insertRadio); add(updateRadio); add(bothRadio)
        }
        val optionsPanel = JPanel(FlowLayout(FlowLayout.LEFT, 12, 2)).apply {
            add(excludeIdBox)
            add(resetAuditBox)
            add(preserveSchemaBox)
        }
        val bottom = JPanel(BorderLayout()).apply {
            add(JPanel(BorderLayout()).apply {
                add(typePanel, BorderLayout.NORTH)
                add(optionsPanel, BorderLayout.SOUTH)
            }, BorderLayout.NORTH)
            add(JBLabel("外层筛选条件（按实际 SQL 条件修改）："), BorderLayout.CENTER)
            add(JBScrollPane(outerWhereArea), BorderLayout.SOUTH)
        }
        return JPanel(BorderLayout(0, 8)).apply {
            add(JBLabel("勾选用于 NOT EXISTS 防重复的字段，右侧可改字段类型（null 字段靠猜）："), BorderLayout.NORTH)
            add(scroll, BorderLayout.CENTER)
            add(bottom, BorderLayout.SOUTH)
        }
    }

    override fun doValidate(): ValidationInfo? {
        if (selectedKeys.isEmpty()) {
            return ValidationInfo("至少勾选一个防重复键")
        }
        val nullKey = selectedKeys.firstOrNull {
            parsed.valueMap[it].equals("null", ignoreCase = true)
        }
        if (nullKey != null) {
            return ValidationInfo("防重复键 $nullKey 的实际值为空，不能用作防重复判断")
        }
        if (outerWhere.isEmpty()) {
            return ValidationInfo("外层筛选条件不能为空")
        }
        return null
    }
}

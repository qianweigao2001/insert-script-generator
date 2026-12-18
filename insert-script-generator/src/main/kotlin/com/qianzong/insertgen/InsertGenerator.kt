package com.qianzong.insertgen

data class ParsedInsert(
    val qualifiedTable: String,
    val columns: List<String>,
    val values: List<String>
) {
    val table: String get() = qualifiedTable.substringAfterLast('.')
    val valueMap: Map<String, String> get() = columns.zip(values).toMap()
}

data class GenerateOptions(
    val excludeId: Boolean = true,
    val resetAudit: Boolean = true,
    val preserveSchema: Boolean = true,
    val typeOverrides: Map<String, String> = emptyMap()
)

object InsertGenerator {
    private val auditDefaults = mapOf(
        "create_user" to "-1",
        "create_dept" to "-1",
        "update_user" to "-1"
    )
    private val timeFields = setOf("create_time", "update_time")

    fun parse(sql: String): ParsedInsert {
        val regex = Regex(
            """INSERT\s+INTO\s+((?:`?[\w]+`?\.)?`?[\w]+`?)\s*\((.*?)\)\s*VALUES\s*\((.*)\)\s*;?\s*$""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        val match = regex.find(sql.trim())
            ?: throw IllegalArgumentException("只支持 INSERT INTO 表 (字段...) VALUES (值...) 格式")
        val columns = splitTopLevel(match.groupValues[2]).map { it.trim().trim('`') }
        val values = splitTopLevel(match.groupValues[3])
        require(columns.size == values.size) {
            if (Regex("""\)\s*,\s*\(""").containsMatchIn(match.groupValues[3]))
                "只支持单行 VALUES，请只选中一行数据的 INSERT"
            else
                "字段数 ${columns.size} 与值数 ${values.size} 不一致"
        }
        return ParsedInsert(match.groupValues[1].replace("`", ""), columns, values)
    }

    /** 按实际值推断类型；值为 null 时按字段名猜，弹窗里可手动改。 */
    fun inferType(column: String, value: String): String {
        val v = value.trim()
        return when {
            v.startsWith("'") && v.endsWith("'") -> "string"
            v.matches(Regex("""-?\d+(\.\d+)?""")) -> "number"
            v.equals("NULL", ignoreCase = true) -> guessTypeByName(column)
            else -> "string"
        }
    }

    private fun guessTypeByName(column: String): String {
        val c = column.lowercase()
        val numericHints = listOf(
            "_id", "_type", "_state", "_flag", "_count", "_amount",
            "_rate", "_phase", "_method", "_level", "_status"
        )
        return if (c == "id" || c == "status" || c.startsWith("is_") ||
            numericHints.any { c.endsWith(it) }
        ) "number" else "string"
    }

    fun defaultOuterWhere(parsed: ParsedInsert, dedupKeys: List<String>): String {
        val parts = dedupKeys.map { key ->
            val v = parsed.valueMap[key]
            if (v.equals("null", ignoreCase = true)) "$key IS NULL" else "$key = $v"
        }.toMutableList()
        if ("is_deleted" in parsed.columns && "is_deleted" !in dedupKeys) {
            parts += "is_deleted = 0"
        }
        return parts.joinToString(" AND ")
    }

    fun generate(
        parsed: ParsedInsert,
        dedupKeys: List<String>,
        outerWhere: String,
        options: GenerateOptions = GenerateOptions()
    ): String {
        require(dedupKeys.isNotEmpty()) { "至少勾选一个防重复键" }
        dedupKeys.forEach { key ->
            require(!parsed.valueMap[key].equals("null", ignoreCase = true)) {
                "防重复键 $key 的实际值为空，不能用作防重复判断，请换一个字段"
            }
        }
        val tableName = if (options.preserveSchema) parsed.qualifiedTable else parsed.table
        val columns = parsed.columns.filterNot { options.excludeId && it.equals("id", true) }
        val types = parsed.columns.zip(parsed.values).associate { (c, v) ->
            c to (options.typeOverrides[c] ?: inferType(c, v))
        }

        val lines = mutableListOf<String>()
        lines += "# ${parsed.table}"
        lines += "SELECT CONCAT("
        val colList = columns.joinToString(", ") { "`$it`" }
        lines += "               'INSERT INTO $tableName ($colList)',"

        val segments = mutableListOf<String>()
        columns.forEachIndexed { idx, col ->
            val suffix = if (idx == columns.lastIndex) "" else ","
            val head = if (idx == 0) "               \" select \",\n" else ""
            val segment = when {
                options.resetAudit && col in timeFields ->
                    "               ' NOW() as $col$suffix'"
                options.resetAudit && col in auditDefaults ->
                    "               IFNULL($col, ${auditDefaults[col]}),\n               \" as $col$suffix\""
                types[col] == "number" ->
                    "               IF($col IS NULL, 'NULL', $col),\n               \" as $col$suffix\""
                else ->
                    "               IF($col IS NULL, 'NULL', CONCAT('''', REPLACE($col, '''', ''''''), '''')),\n" +
                        "               \" as $col$suffix\""
            }
            segments += head + segment
        }
        lines += segments.joinToString(",\n") + ","

        val conds = dedupKeys.joinToString(" AND ") { key ->
            if (types[key] == "number") {
                "$key = \",\n               $key,\n               \""
            } else {
                "$key = '\",\n               REPLACE($key, '''', ''''''),\n               \"'"
            }
        }
        val quotedTable = tableName.split('.').joinToString(".") { "`$it`" }
        val hasDeleted = "is_deleted" in parsed.columns
        val deletedHead = if (hasDeleted) "is_deleted = 0 AND " else ""
        val deletedTail = if (hasDeleted) " AND is_deleted = 0" else ""
        lines += "               \" from $tableName WHERE ${deletedHead}NOT EXISTS " +
            "( SELECT id FROM $quotedTable WHERE $conds$deletedTail ) LIMIT 1;\""
        lines += "       )"
        lines += "FROM $tableName"
        lines += "WHERE $outerWhere;"
        return lines.joinToString("\n")
    }

    enum class GenerateType { INSERT, UPDATE, BOTH }

    fun generateByType(
        type: GenerateType,
        parsed: ParsedInsert,
        keys: List<String>,
        outerWhere: String,
        options: GenerateOptions = GenerateOptions()
    ): String = when (type) {
        GenerateType.INSERT -> generate(parsed, keys, outerWhere, options)
        GenerateType.UPDATE -> generateUpdate(parsed, keys, outerWhere, options)
        GenerateType.BOTH ->
            generate(parsed, keys, outerWhere, options) + "\n\n" +
                generateUpdate(parsed, keys, outerWhere, options)
    }

    /**
     * 生成 UPDATE 的 SELECT CONCAT 脚本：
     * 勾选字段作 WHERE 定位键，其余字段作 SET；
     * 不更新 id 和 create_*，update_time 用 NOW()。
     */
    fun generateUpdate(
        parsed: ParsedInsert,
        keys: List<String>,
        outerWhere: String,
        options: GenerateOptions = GenerateOptions()
    ): String {
        require(keys.isNotEmpty()) { "至少勾选一个定位键" }
        val tableName = if (options.preserveSchema) parsed.qualifiedTable else parsed.table
        val types = parsed.columns.zip(parsed.values).associate { (c, v) ->
            c to (options.typeOverrides[c] ?: inferType(c, v))
        }
        val createFields = setOf("create_user", "create_dept", "create_time")
        val setCols = parsed.columns.filterNot {
            it.equals("id", true) || it in createFields || it in keys || it == "is_deleted"
        }
        val lines = mutableListOf<String>()
        lines += "# ${parsed.table} UPDATE"
        lines += "SELECT CONCAT("
        lines += "               'UPDATE $tableName SET ',"
        val segments = setCols.mapIndexed { idx, col ->
            val suffix = if (idx == setCols.lastIndex) "" else ", "
            when {
                col == "update_time" ->
                    "               '$col = NOW()$suffix'"
                col == "update_user" ->
                    "               '$col = ',\n               IFNULL($col, -1),\n               '$suffix'"
                types[col] == "number" ->
                    "               '$col = ',\n               IF($col IS NULL, 'NULL', $col),\n               '$suffix'"
                else ->
                    "               '$col = ',\n" +
                        "               IF($col IS NULL, 'NULL', CONCAT('''', REPLACE($col, '''', ''''''), '''')),\n" +
                        "               '$suffix'"
            }
        }
        lines += segments.joinToString(",\n") + ","
        val conds = keys.joinToString(" AND ") { key ->
            if (types[key] == "number") {
                "$key = \",\n               $key,\n               \""
            } else {
                "$key = '\",\n               REPLACE($key, '''', ''''''),\n               \"'"
            }
        }
        val tail = if ("is_deleted" in parsed.columns) " AND is_deleted = 0" else ""
        lines += "               \" WHERE $conds$tail;\""
        lines += "       )"
        lines += "FROM $tableName"
        lines += "WHERE $outerWhere;"
        return lines.joinToString("\n")
    }

    private fun splitTopLevel(s: String): List<String> {
        val parts = mutableListOf<String>()
        val buf = StringBuilder()
        var depth = 0
        var inQuote = false
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                inQuote -> {
                    buf.append(c)
                    if (c == '\\' && i + 1 < s.length) {
                        buf.append(s[i + 1]); i++
                    } else if (c == '\'') {
                        if (i + 1 < s.length && s[i + 1] == '\'') {
                            buf.append(s[i + 1]); i++
                        } else {
                            inQuote = false
                        }
                    }
                }
                c == '\'' -> { inQuote = true; buf.append(c) }
                c == '(' -> { depth++; buf.append(c) }
                c == ')' -> { depth--; buf.append(c) }
                c == ',' && depth == 0 -> {
                    parts += buf.toString().trim(); buf.clear()
                }
                else -> buf.append(c)
            }
            i++
        }
        if (buf.isNotEmpty()) parts += buf.toString().trim()
        return parts
    }
}

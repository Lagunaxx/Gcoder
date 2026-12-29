package com.example.core

import com.example.model.Command
import com.example.model.FunctionDef
import com.example.model.FunctionParam
import com.squareup.moshi.JsonReader
import com.squareup.moshi.JsonWriter
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import java.util.regex.Pattern

object FunctionIo {

    fun commandToJson(c: Command): JSONObject {
        val o = JSONObject()
        o.put("mnemonic", c.mnemonic)
        o.put("raw", c.raw)
        val paramsObj = JSONObject()
        c.params.forEach { (k, v) -> paramsObj.put(k, v) }
        o.put("params", paramsObj)
        return o
    }

    fun jsonToCommand(o: JSONObject): Command {
        val m = o.getString("mnemonic")
        val raw = o.optString("raw", "")
        val pObj = o.optJSONObject("params")
        val pMap = LinkedHashMap<String, Any>()
        if (pObj != null) {
            for (key in pObj.keys()) {
                pMap[key] = pObj.get(key)
            }
        }
        return Command(m, pMap, raw)
    }

    fun functionToJson(fn: FunctionDef): JSONObject {
        val pArr = JSONArray()
        fn.params.forEach { prm ->
            pArr.put(JSONObject().apply {
                put("name", prm.name)
                // Use "default" for full compatibility with Python desktop JSON files
                put("default", prm.defaultVal)
                put("description", prm.description)
            })
        }
        val bArr = JSONArray()
        fn.body.forEach { bArr.put(commandToJson(it)) }
        return JSONObject().apply {
            put("name", fn.name)
            put("title", fn.title)
            put("description", fn.description)
            put("params", pArr)
            put("body", bArr)
        }
    }

    fun jsonToFunction(o: JSONObject): FunctionDef {
        val name = o.getString("name").trim()
        require(name.isNotEmpty()) { "У функции отсутствует имя (name)" }
        val params = mutableListOf<FunctionParam>()
        o.optJSONArray("params")?.let { pArr ->
            for (j in 0 until pArr.length()) {
                val po = pArr.getJSONObject(j)
                val pName = po.getString("name").trim()
                if (pName.isEmpty()) continue
                val defVal = when {
                    po.has("default") && !po.isNull("default") -> po.get("default").toString()
                    po.has("defaultVal") && !po.isNull("defaultVal") -> po.get("defaultVal").toString()
                    else -> "0"
                }
                params.add(
                    FunctionParam(
                        name = pName,
                        defaultVal = defVal,
                        description = po.optString("description", "")
                    )
                )
            }
        }
        val body = mutableListOf<Command>()
        o.optJSONArray("body")?.let { bArr ->
            for (j in 0 until bArr.length()) {
                body.add(jsonToCommand(bArr.getJSONObject(j)))
            }
        }
        return FunctionDef(
            name = name,
            title = o.optString("title", ""),
            description = o.optString("description", ""),
            params = params,
            body = body
        )
    }

    private fun writeAny(writer: JsonWriter, value: Any?) {
        when (value) {
            null -> writer.nullValue()
            is Boolean -> writer.value(value)
            is Int -> writer.value(value.toLong())
            is Long -> writer.value(value)
            is Double -> writer.value(value)
            is Float -> writer.value(value.toDouble())
            is Number -> writer.value(value)
            is String -> writer.value(value)
            is Map<*, *> -> {
                writer.beginObject()
                value.forEach { (k, v) ->
                    writer.name(k.toString())
                    writeAny(writer, v)
                }
                writer.endObject()
            }
            is List<*> -> {
                writer.beginArray()
                value.forEach { writeAny(writer, it) }
                writer.endArray()
            }
            else -> writer.value(value.toString())
        }
    }

    private fun readAny(reader: JsonReader): Any? {
        return when (reader.peek()) {
            JsonReader.Token.BEGIN_OBJECT -> {
                val map = LinkedHashMap<String, Any?>()
                reader.beginObject()
                while (reader.hasNext()) {
                    val key = reader.nextName()
                    map[key] = readAny(reader)
                }
                reader.endObject()
                map
            }
            JsonReader.Token.BEGIN_ARRAY -> {
                val list = mutableListOf<Any?>()
                reader.beginArray()
                while (reader.hasNext()) {
                    list.add(readAny(reader))
                }
                reader.endArray()
                list
            }
            JsonReader.Token.STRING -> reader.nextString()
            JsonReader.Token.NUMBER -> {
                val raw = reader.nextString()
                if (raw.contains('.') || raw.contains('e') || raw.contains('E')) {
                    raw.toDoubleOrNull() ?: raw
                } else {
                    val l = raw.toLongOrNull()
                    if (l != null && l in Int.MIN_VALUE..Int.MAX_VALUE) l.toInt() else l ?: raw.toDoubleOrNull() ?: raw
                }
            }
            JsonReader.Token.BOOLEAN -> reader.nextBoolean()
            JsonReader.Token.NULL -> {
                reader.nextNull<Any>()
                null
            }
            else -> {
                reader.skipValue()
                null
            }
        }
    }

    private fun functionToMap(fn: FunctionDef): Map<String, Any> {
        return linkedMapOf(
            "name" to fn.name,
            "title" to fn.title,
            "description" to fn.description,
            "params" to fn.params.map { prm ->
                linkedMapOf(
                    "name" to prm.name,
                    "default" to prm.defaultVal,
                    "description" to prm.description
                )
            },
            "body" to fn.body.map { cmd ->
                linkedMapOf(
                    "mnemonic" to cmd.mnemonic,
                    "params" to LinkedHashMap(cmd.params),
                    "raw" to cmd.raw
                )
            }
        )
    }

    private fun mapToFunction(map: Map<*, *>): FunctionDef {
        val name = map["name"]?.toString()?.trim().orEmpty()
        require(name.isNotEmpty()) { "У функции отсутствует имя (name)" }
        val params = mutableListOf<FunctionParam>()
        (map["params"] as? List<*>)?.forEach { item ->
            val po = item as? Map<*, *> ?: return@forEach
            val pName = po["name"]?.toString()?.trim().orEmpty()
            if (pName.isEmpty()) return@forEach
            val defVal = (po["default"] ?: po["defaultVal"])?.toString() ?: "0"
            params.add(
                FunctionParam(
                    name = pName,
                    defaultVal = defVal,
                    description = po["description"]?.toString().orEmpty()
                )
            )
        }
        val body = mutableListOf<Command>()
        (map["body"] as? List<*>)?.forEach { item ->
            val co = item as? Map<*, *> ?: return@forEach
            val m = co["mnemonic"]?.toString()?.trim().orEmpty()
            if (m.isEmpty()) return@forEach
            val raw = co["raw"]?.toString().orEmpty()
            val pMap = LinkedHashMap<String, Any>()
            (co["params"] as? Map<*, *>)?.forEach { (k, v) ->
                if (k != null && v != null) pMap[k.toString()] = v
            }
            body.add(Command(m, pMap, raw))
        }
        return FunctionDef(
            name = name,
            title = map["title"]?.toString().orEmpty(),
            description = map["description"]?.toString().orEmpty(),
            params = params,
            body = body
        )
    }

    private fun toPrettyJson(root: Any): String {
        val buffer = Buffer()
        JsonWriter.of(buffer).use { writer ->
            writer.indent = "  "
            writeAny(writer, root)
        }
        return buffer.readUtf8()
    }

    /**
     * Exports a single function in the exact format compatible with the desktop Python app:
     * `{"version": 1, "function": {...}}`
     */
    fun exportSingleFunctionJson(fn: FunctionDef): String {
        return toPrettyJson(
            linkedMapOf(
                "version" to 1,
                "function" to functionToMap(fn)
            )
        )
    }

    /**
     * Exports the full function library (or selected functions):
     * `{"version": 1, "functions": [...]}`
     */
    fun exportLibraryJson(functions: List<FunctionDef>): String {
        return toPrettyJson(
            linkedMapOf(
                "version" to 1,
                "functions" to functions.map { functionToMap(it) }
            )
        )
    }

    /**
     * Imports one or more functions from JSON text.
     * Supports:
     * - `{"version": 1, "function": {...}}` (Python single-function file)
     * - `{"version": 1, "functions": [...]}` (library file or `.gcp` project)
     * - `{"name": "...", "params": [...], "body": [...]}` (bare function object)
     * - `[ {...}, {...} ]` (bare JSON array of functions)
     */
    fun importFunctionsJson(text: String): Result<List<FunctionDef>> {
        return runCatching {
            val trimmed = text.trim()
            require(trimmed.isNotEmpty()) { "Файл функции пуст" }
            val parsed = JsonReader.of(Buffer().writeUtf8(trimmed)).use { reader ->
                readAny(reader)
            }
            val result = mutableListOf<FunctionDef>()
            when (parsed) {
                is List<*> -> {
                    parsed.forEach { item ->
                        (item as? Map<*, *>)?.let { result.add(mapToFunction(it)) }
                    }
                }
                is Map<*, *> -> {
                    when {
                        parsed["function"] is Map<*, *> -> {
                            result.add(mapToFunction(parsed["function"] as Map<*, *>))
                        }
                        parsed["functions"] is List<*> -> {
                            (parsed["functions"] as List<*>).forEach { item ->
                                (item as? Map<*, *>)?.let { result.add(mapToFunction(it)) }
                            }
                        }
                        parsed.containsKey("name") -> {
                            result.add(mapToFunction(parsed))
                        }
                        else -> {
                            throw IllegalArgumentException("Неизвестный формат JSON-файла функции")
                        }
                    }
                }
                else -> throw IllegalArgumentException("Неизвестный формат JSON-файла функции")
            }
            require(result.isNotEmpty()) { "В файле не найдено ни одной функции" }
            result
        }
    }

    private val RESERVED_WORDS = setOf(
        "sin", "cos", "tan", "asin", "acos", "atan", "atan2", "sqrt", "abs",
        "fix", "fup", "round", "floor", "ceil", "ln", "log", "exp", "pow",
        "min", "max", "hypot", "pi", "tau", "e", "mod",
        "eq", "ne", "gt", "lt", "ge", "le", "and", "or", "xor",
        "inline", "m98", "true", "false"
    )

    private val IDENT_PATTERN: Pattern = Pattern.compile("[A-Za-z_]\\w*")
    private val BRACE_PATTERN: Pattern = Pattern.compile("\\{([^}]+)\\}")

    /**
     * Scans a block of pseudocode commands and detects named variables used inside formulas,
     * IF/VAR/VAR_ADD/CALL_FUNC arguments, preserving first-seen order.
     */
    fun detectVariablesInCommands(
        commands: List<Command>,
        knownProjectVars: Collection<String> = emptyList()
    ): List<String> {
        val knownSet = knownProjectVars.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        val found = LinkedHashSet<String>()

        fun extractIdentifiersFromExpr(expr: String) {
            val m = IDENT_PATTERN.matcher(expr)
            while (m.find()) {
                val tok = m.group()
                val low = tok.lowercase()
                if (low in RESERVED_WORDS) continue
                found.add(tok)
            }
        }

        fun scanValue(raw: String, isNumericSlot: Boolean) {
            val s = raw.trim()
            if (s.isEmpty()) return
            // Extract identifiers inside { ... }
            val bm = BRACE_PATTERN.matcher(s)
            var foundBraces = false
            while (bm.find()) {
                foundBraces = true
                bm.group(1)?.let { extractIdentifiersFromExpr(it) }
            }
            if (!foundBraces && isNumericSlot) {
                // Skip plain numbers or explicit #nnn
                if (s.matches(Regex("^-?\\d+([.,]\\d+)?$"))) return
                if (s.matches(Regex("^#\\d+$"))) return
                if (s in knownSet || s.matches(Regex("^[A-Za-z_]\\w*$"))) {
                    extractIdentifiersFromExpr(s)
                }
            }
        }

        for (cmd in commands) {
            if (cmd.mnemonic == "#" || cmd.mnemonic == "LABEL" || cmd.mnemonic == "GOTO") continue
            when (cmd.mnemonic) {
                "VAR" -> {
                    val nm = cmd.params["name"]?.toString()?.trim().orEmpty()
                    if (nm.isNotEmpty() && !nm.startsWith("#") && nm.lowercase() !in RESERVED_WORDS) {
                        found.add(nm)
                    }
                    scanValue(cmd.params["value"]?.toString().orEmpty(), true)
                }
                "VAR_ADD" -> {
                    val nm = cmd.params["name"]?.toString()?.trim().orEmpty()
                    if (nm.isNotEmpty() && !nm.startsWith("#") && nm.lowercase() !in RESERVED_WORDS) {
                        found.add(nm)
                    }
                    scanValue(cmd.params["delta"]?.toString().orEmpty(), true)
                }
                "IF" -> {
                    scanValue(cmd.params["lhs"]?.toString().orEmpty(), true)
                    scanValue(cmd.params["rhs"]?.toString().orEmpty(), true)
                }
                "CALL_FUNC" -> {
                    cmd.params.forEach { (k, v) ->
                        if (k.startsWith("p_")) scanValue(v.toString(), true)
                    }
                }
                else -> {
                    val def = CommandsDef.DEFINITIONS[cmd.mnemonic]
                    cmd.params.forEach { (k, v) ->
                        val pType = def?.params?.find { it.name == k }?.type ?: "float"
                        val isNum = pType == "float" || pType == "int"
                        scanValue(v.toString(), isNum)
                    }
                }
            }
        }
        return found.toList()
    }

    /**
     * Returns the exact ordered list of `(paramName, passedValue)` for a `CALL_FUNC` command.
     * Honors explicit `"arg_order"` if present, otherwise uses `fn.params` order, then remaining `p_*` keys.
     */
    fun orderedCallArgs(cmd: Command, fn: FunctionDef?): List<Pair<String, String>> {
        val explicitOrder = cmd.params["arg_order"]?.toString()
            ?.split(",")
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            .orEmpty()

        val result = mutableListOf<Pair<String, String>>()
        val seen = mutableSetOf<String>()

        if (explicitOrder.isNotEmpty()) {
            for (name in explicitOrder) {
                if (name !in seen) {
                    val defVal = fn?.params?.find { it.name == name }?.defaultVal ?: "0"
                    val v = cmd.params["p_$name"]?.toString() ?: defVal
                    result.add(name to v)
                    seen.add(name)
                }
            }
        }
        if (fn != null) {
            for (prm in fn.params) {
                if (prm.name !in seen) {
                    val v = cmd.params["p_${prm.name}"]?.toString() ?: prm.defaultVal
                    result.add(prm.name to v)
                    seen.add(prm.name)
                }
            }
        }
        for ((k, v) in cmd.params) {
            if (k.startsWith("p_")) {
                val pName = k.removePrefix("p_")
                if (pName.isNotEmpty() && pName !in seen) {
                    result.add(pName to v.toString())
                    seen.add(pName)
                }
            }
        }
        return result
    }

    /**
     * Builds a `CALL_FUNC` command storing exact parameter passing order in `arg_order`
     * and preserving `p_<name>` bindings for generator and interpreter compatibility.
     */
    fun buildCallCommand(
        fn: FunctionDef,
        argValuesByParam: Map<String, String>,
        mode: String = "inline",
        paramOrder: List<String> = fn.params.map { it.name }
    ): Command {
        val cleanMode = if (mode.lowercase() == "m98") "m98" else "inline"
        val cleanOrder = paramOrder.filter { it.isNotBlank() }.distinct()
        val finalParams = LinkedHashMap<String, Any>()
        finalParams["name"] = fn.name
        finalParams["mode"] = cleanMode
        if (cleanOrder.isNotEmpty()) {
            finalParams["arg_order"] = cleanOrder.joinToString(",")
        }
        for (pName in cleanOrder) {
            val defVal = fn.params.find { it.name == pName }?.defaultVal ?: "0"
            val raw = argValuesByParam[pName]?.trim()
            finalParams["p_$pName"] = if (raw.isNullOrEmpty()) defVal else raw
        }
        // Include any extra params declared on the function that were not listed in cleanOrder
        for (prm in fn.params) {
            if ("p_${prm.name}" !in finalParams) {
                val raw = argValuesByParam[prm.name]?.trim()
                finalParams["p_${prm.name}"] = if (raw.isNullOrEmpty()) prm.defaultVal else raw
            }
        }
        return Command("CALL_FUNC", finalParams)
    }

    /**
     * Formats a human-readable call signature for display in the pseudocode list and G-code comments:
     * e.g. `DRILL_GRID(W, L, 3, 3, STEP, DEPTH, 80) [m98]`
     */
    fun formatCallSignature(cmd: Command, fn: FunctionDef?, includeMode: Boolean = true): String {
        val name = cmd.params["name"]?.toString()?.trim().orEmpty()
        val mode = cmd.params["mode"]?.toString()?.lowercase() ?: "inline"
        val args = orderedCallArgs(cmd, fn).joinToString(", ") { it.second }
        return if (includeMode) "$name($args) [$mode]" else "$name($args)"
    }

    /**
     * Atomically writes the full function library JSON to [file] (temp file + rename).
     */
    fun saveLibraryToFile(file: java.io.File, functions: List<FunctionDef>): Boolean {
        return try {
            file.parentFile?.mkdirs()
            val tmp = java.io.File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(exportLibraryJson(functions), Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
                tmp.delete()
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Reads a persisted function library from [file].
     * Returns `null` when the file does not exist or is unreadable/corrupt;
     * returns an empty list if the file explicitly contains `"functions": []`.
     */
    fun loadLibraryFromFile(file: java.io.File): List<FunctionDef>? {
        if (!file.exists()) return null
        return try {
            val text = file.readText(Charsets.UTF_8).trim()
            if (text.isEmpty()) return null
            val parsed = JsonReader.of(Buffer().writeUtf8(text)).use { reader ->
                readAny(reader)
            } as? Map<*, *> ?: return null
            val arr = parsed["functions"] as? List<*> ?: return null
            val result = mutableListOf<FunctionDef>()
            for (item in arr) {
                (item as? Map<*, *>)?.let { result.add(mapToFunction(it)) }
            }
            result
        } catch (_: Exception) {
            null
        }
    }
}

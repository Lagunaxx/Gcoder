package com.example.core

import com.example.model.Command
import com.example.model.FunctionDef
import com.example.model.UserVar
import java.util.Locale
import java.util.regex.Pattern
import kotlin.math.*

class FormulaEval(
    var vars: Map<String, Double> = emptyMap(),
    private val useDegreesForTrig: Boolean = false
) {

    var lastError: String? = null

    fun resolveNumber(value: Any?): Double {
        lastError = null
        if (value == null) return 0.0
        if (value is Number) return value.toDouble()
        val s = value.toString().trim()
        if (s.isEmpty()) return 0.0

        val normalized = normalizeStandaloneDecimal(s)
        normalized.toDoubleOrNull()?.let { return it }

        var expr = normalized
        if (expr.startsWith("{") && expr.endsWith("}")) {
            expr = expr.substring(1, expr.length - 1).trim()
        } else if (expr.startsWith("[") && expr.endsWith("]") && isMatchingOuterPair(expr, '[', ']')) {
            expr = expr.substring(1, expr.length - 1).trim()
        }
        val innerNorm = normalizeStandaloneDecimal(expr)
        innerNorm.toDoubleOrNull()?.let { return it }

        return try {
            eval(expr)
        } catch (e: Exception) {
            lastError = e.message
            0.0
        }
    }

    private fun isMatchingOuterPair(s: String, open: Char, close: Char): Boolean {
        if (s.length < 2 || s.first() != open || s.last() != close) return false
        var depth = 0
        for (i in s.indices) {
            when (s[i]) {
                open -> depth++
                close -> {
                    depth--
                    if (depth == 0 && i < s.length - 1) return false
                }
            }
        }
        return depth == 0
    }

    private fun eval(expr: String): Double {
        var processed = substituteBraces(expr)
        processed = resolveIndirectHashes(processed)
        processed = substituteHashes(processed)
        val parser = ExpressionParser(processed, vars, useDegreesForTrig)
        val res = parser.parse()
        if (res.isNaN() || res.isInfinite()) {
            lastError = "Некорректный числовой результат в выражении: $expr"
            return 0.0
        }
        return res
    }

    private fun substituteBraces(expr: String): String {
        var cur = expr
        for (i in 0 until 16) {
            val start = cur.indexOf('{')
            if (start < 0) break
            val end = cur.indexOf('}', start)
            if (end < 0) break
            val inner = cur.substring(start + 1, end).trim()
            val innerVal = ExpressionParser(
                substituteHashes(resolveIndirectHashes(inner)),
                vars,
                useDegreesForTrig
            ).parse()
            cur = cur.substring(0, start) + innerVal.toString() + cur.substring(end + 1)
        }
        return cur
    }

    /** Resolves Mach3 indirect parameter syntax: #[expr] -> #<rounded int> */
    private fun resolveIndirectHashes(expr: String): String {
        var cur = expr
        for (iter in 0 until 16) {
            val idx = cur.indexOf("#[")
            if (idx < 0) break
            var depth = 0
            var end = -1
            for (j in idx + 1 until cur.length) {
                if (cur[j] == '[') depth++
                else if (cur[j] == ']') {
                    depth--
                    if (depth == 0) {
                        end = j
                        break
                    }
                }
            }
            if (end < 0) break
            val inner = cur.substring(idx + 2, end)
            val resolvedIdx = Math.round(
                ExpressionParser(substituteHashes(inner), vars, useDegreesForTrig).parse()
            ).toInt()
            val v = vars["#$resolvedIdx"] ?: 0.0
            cur = cur.substring(0, idx) + "(${v})" + cur.substring(end + 1)
        }
        return cur
    }

    private fun substituteHashes(expr: String): String {
        val hashNum = Pattern.compile("#(\\d+)")
        val hashName = Pattern.compile("#<([A-Za-z_]\\w*)>")

        var res = expr
        val m1 = hashName.matcher(res)
        val sb1 = StringBuffer()
        while (m1.find()) {
            val name = m1.group(1) ?: ""
            val key = "#<$name>"
            val simple = "#$name"
            val v = vars[key] ?: vars[simple] ?: vars[name] ?: 0.0
            m1.appendReplacement(sb1, "($v)")
        }
        m1.appendTail(sb1)
        res = sb1.toString()

        val m2 = hashNum.matcher(res)
        val sb2 = StringBuffer()
        while (m2.find()) {
            val key = "#" + m2.group(1)
            val v = vars[key] ?: 0.0
            m2.appendReplacement(sb2, "($v)")
        }
        m2.appendTail(sb2)
        return sb2.toString()
    }

    private class ExpressionParser(
        private val text: String,
        private val vars: Map<String, Double>,
        private val useDegrees: Boolean
    ) {
        private var pos = -1
        private var ch = 0

        private fun nextChar() {
            ch = if (++pos < text.length) text[pos].code else -1
        }

        private fun eat(charToEat: Int): Boolean {
            while (ch == ' '.code || ch == '\t'.code) nextChar()
            if (ch == charToEat) {
                nextChar()
                return true
            }
            return false
        }

        private fun eatKeyword(kw: String): Boolean {
            while (ch == ' '.code || ch == '\t'.code) nextChar()
            val startPos = pos
            val startCh = ch
            for (c in kw) {
                if (ch.toChar().uppercaseChar() == c.uppercaseChar()) {
                    nextChar()
                } else {
                    pos = startPos
                    ch = startCh
                    return false
                }
            }
            // Ensure keyword is not a prefix of a longer identifier
            if ((ch in 'a'.code..'z'.code) || (ch in 'A'.code..'Z'.code) ||
                (ch in '0'.code..'9'.code) || ch == '_'.code
            ) {
                pos = startPos
                ch = startCh
                return false
            }
            return true
        }

        fun parse(): Double {
            nextChar()
            val x = parseExpression()
            while (ch == ' '.code || ch == '\t'.code) nextChar()
            return x
        }

        private fun parseExpression(): Double {
            var x = parseTerm()
            while (true) {
                when {
                    eat('+'.code) -> x += parseTerm()
                    eat('-'.code) -> x -= parseTerm()
                    else -> return x
                }
            }
        }

        private fun parseTerm(): Double {
            var x = parsePower()
            while (true) {
                when {
                    eat('*'.code) -> x *= parsePower()
                    eat('/'.code) -> {
                        if (eat('/'.code)) {
                            val d = parsePower()
                            x = if (d != 0.0) floor(x / d) else 0.0
                        } else {
                            val d = parsePower()
                            x = if (d != 0.0) x / d else 0.0
                        }
                    }
                    eat('%'.code) -> {
                        val d = parsePower()
                        x = if (d != 0.0) x % d else 0.0
                    }
                    eatKeyword("MOD") -> {
                        val d = parsePower()
                        x = if (d != 0.0) x % d else 0.0
                    }
                    else -> return x
                }
            }
        }

        private fun parsePower(): Double {
            val base = parseFactor()
            while (ch == ' '.code || ch == '\t'.code) nextChar()
            val savedPos = pos
            val savedCh = ch
            if (eat('*'.code) && eat('*'.code)) {
                return base.pow(parsePower())
            }
            pos = savedPos
            ch = savedCh
            return base
        }

        private fun parseFactor(): Double {
            while (ch == ' '.code || ch == '\t'.code) nextChar()
            if (eat('+'.code)) return +parseFactor()
            if (eat('-'.code)) return -parseFactor()

            var x: Double
            val startPos = pos
            if (eat('('.code)) {
                x = parseExpression()
                eat(')'.code)
            } else if (eat('['.code)) {
                x = parseExpression()
                eat(']'.code)
            } else if ((ch in '0'.code..'9'.code) || ch == '.'.code) {
                while ((ch in '0'.code..'9'.code) || ch == '.'.code || ch == 'e'.code || ch == 'E'.code) nextChar()
                val numStr = text.substring(startPos, pos)
                x = numStr.toDoubleOrNull() ?: 0.0
            } else if ((ch in 'a'.code..'z'.code) || (ch in 'A'.code..'Z'.code) || ch == '_'.code) {
                while ((ch in 'a'.code..'z'.code) || (ch in 'A'.code..'Z'.code) || (ch in '0'.code..'9'.code) || ch == '_'.code) nextChar()
                val id = text.substring(startPos, pos)
                val lower = id.lowercase(Locale.ROOT)
                if (eat('('.code)) {
                    val args = mutableListOf<Double>()
                    if (!eat(')'.code)) {
                        do {
                            args.add(parseExpression())
                        } while (eat(','.code))
                        eat(')'.code)
                    }
                    x = evalFunction(lower, args)
                } else if (eat('['.code)) {
                    // Mach3 / RS274NGC function call syntax: SIN[30], FIX[a/b], ATAN[y]/[x]
                    val a0 = parseExpression()
                    eat(']'.code)
                    if (lower == "atan" && eat('/'.code) && eat('['.code)) {
                        val a1 = parseExpression()
                        eat(']'.code)
                        val rad = atan2(a0, a1)
                        x = if (useDegrees) Math.toDegrees(rad) else rad
                    } else {
                        x = evalFunction(lower, listOf(a0))
                    }
                } else {
                    x = when (lower) {
                        "pi" -> Math.PI
                        "e" -> Math.E
                        "tau" -> Math.PI * 2.0
                        else -> vars[id] ?: vars["#$id"] ?: 0.0
                    }
                }
            } else {
                x = 0.0
                if (ch != -1) nextChar()
            }
            return x
        }

        private fun evalFunction(name: String, args: List<Double>): Double {
            val a0 = args.getOrNull(0) ?: 0.0
            val a1 = args.getOrNull(1) ?: 0.0
            return when (name) {
                "min" -> if (args.size >= 2) min(a0, a1) else a0
                "max" -> if (args.size >= 2) max(a0, a1) else a0
                "abs" -> abs(a0)
                "round" -> round(a0)
                "floor", "fix", "int" -> floor(a0)
                "ceil", "fup" -> ceil(a0)
                "sqrt" -> if (a0 >= 0) sqrt(a0) else 0.0
                "sin" -> sin(if (useDegrees) Math.toRadians(a0) else a0)
                "cos" -> cos(if (useDegrees) Math.toRadians(a0) else a0)
                "tan" -> tan(if (useDegrees) Math.toRadians(a0) else a0)
                "asin" -> {
                    val r = asin(a0.coerceIn(-1.0, 1.0))
                    if (useDegrees) Math.toDegrees(r) else r
                }
                "acos" -> {
                    val r = acos(a0.coerceIn(-1.0, 1.0))
                    if (useDegrees) Math.toDegrees(r) else r
                }
                "atan" -> {
                    val r = if (args.size >= 2) atan2(a0, a1) else atan(a0)
                    if (useDegrees) Math.toDegrees(r) else r
                }
                "atan2" -> {
                    val r = atan2(a0, a1)
                    if (useDegrees) Math.toDegrees(r) else r
                }
                "exp" -> exp(a0)
                "ln" -> if (a0 > 0) ln(a0) else 0.0
                "hypot" -> hypot(a0, a1)
                "float" -> a0
                else -> 0.0
            }
        }
    }

    companion object {
        private val HASH_NUM_RE = Regex("#(\\d+)")
        private val WORD_RE = Regex("[A-Za-z_]\\w*")
        private val COMMA_DECIMAL_RE = Regex("^[+-]?\\d+,\\d+$")
        private val PLAIN_NUMBER_RE = Regex("^[+-]?\\d+(?:[.,]\\d+)?$")

        fun normalizeStandaloneDecimal(raw: String): String {
            val t = raw.trim()
            return if (COMMA_DECIMAL_RE.matches(t)) t.replace(',', '.') else t
        }

        fun isPlainNumberLiteral(raw: String): Boolean {
            val t = raw.trim()
            return t.isNotEmpty() && PLAIN_NUMBER_RE.matches(t)
        }

        fun hasVariableOrHash(raw: String): Boolean {
            val t = raw.trim()
            return t.contains('#') || WORD_RE.containsMatchIn(t)
        }

        /**
         * Evaluates any expression fields (*Expr) on tools using [env] and returns
         * resolved tools plus any evaluation warnings.
         */
        fun resolveTools(
            toolsList: List<com.example.model.Tool>,
            env: Map<String, Double>
        ): Pair<List<com.example.model.Tool>, List<String>> {
            val warnings = mutableListOf<String>()
            val resolved = toolsList.map { tool ->
                val num = if (tool.numberExpr.isNotBlank()) {
                    val fe = FormulaEval(env)
                    val v = fe.resolveNumber(tool.numberExpr)
                    if (fe.lastError != null) warnings.add("Инструмент '${tool.name}' (T): ${fe.lastError}")
                    val rounded = Math.round(v).toInt()
                    if (rounded > 0) rounded else tool.number
                } else tool.number

                val dia = if (tool.diameterExpr.isNotBlank()) {
                    val fe = FormulaEval(env)
                    val v = fe.resolveNumber(tool.diameterExpr)
                    if (fe.lastError != null) warnings.add("Инструмент T$num (D): ${fe.lastError}")
                    if (v > 0.0) v else tool.diameter
                } else tool.diameter

                val feed = if (tool.feedExpr.isNotBlank()) {
                    val fe = FormulaEval(env)
                    val v = fe.resolveNumber(tool.feedExpr)
                    if (fe.lastError != null) warnings.add("Инструмент T$num (F): ${fe.lastError}")
                    if (v > 0.0) v else tool.feed
                } else tool.feed

                val rpm = if (tool.rpmExpr.isNotBlank()) {
                    val fe = FormulaEval(env)
                    val v = fe.resolveNumber(tool.rpmExpr)
                    if (fe.lastError != null) warnings.add("Инструмент T$num (RPM): ${fe.lastError}")
                    val rounded = Math.round(v).toInt()
                    if (rounded >= 0) rounded else tool.rpm
                } else tool.rpm

                tool.copy(number = num, diameter = dia, feed = feed, rpm = rpm)
            }
            return Pair(resolved, warnings)
        }

        fun formatCleanNumber(v: Double, maxDecimals: Int = 4): String {
            if (v == 0.0) return "0"
            if (abs(v - round(v)) < 1e-9 && abs(v) < 1e12) {
                return round(v).toLong().toString()
            }
            val fmt = "%.${maxDecimals}f".format(Locale.US, v)
            return fmt.trimEnd('0').trimEnd('.')
        }

        fun buildEnv(varsList: List<UserVar>): Pair<Map<String, Double>, List<String>> {
            val raw = varsList.filter { it.name.isNotBlank() }.associate { it.name to it.value }
            val result = mutableMapOf<String, Double>()
            val errors = mutableListOf<String>()

            for (iter in 0 until 32) {
                var progress = false
                for ((name, expr) in raw) {
                    if (name in result) continue
                    try {
                        val fe = FormulaEval(result)
                        val num = fe.resolveNumber(expr)
                        if (fe.lastError == null) {
                            result[name] = num
                            progress = true
                        }
                    } catch (_: Exception) { }
                }
                if (!progress) break
            }

            for ((name, expr) in raw) {
                if (name !in result) {
                    val fe = FormulaEval(result)
                    val num = fe.resolveNumber(expr)
                    if (fe.lastError != null) {
                        errors.add("$name: ${fe.lastError}")
                    }
                    result[name] = num
                }
            }
            return Pair(result, errors)
        }

        /**
         * Allocates unique Mach3 numeric parameters (#100..#199, skipping to #500+ if needed)
         * for every named variable, avoiding collisions with any explicit #nnn in commands.
         */
        fun allocateMach3VarMap(
            userVars: List<UserVar>,
            commands: List<Command>,
            functions: List<FunctionDef> = emptyList(),
            extraNames: Collection<String> = emptyList()
        ): LinkedHashMap<String, Int> {
            val reserved = mutableSetOf<Int>()
            val hashRe = Pattern.compile("#(\\d+)")
            fun scanText(s: String) {
                val m = hashRe.matcher(s)
                while (m.find()) {
                    m.group(1)?.toIntOrNull()?.let { reserved.add(it) }
                }
            }
            fun scanCmd(c: Command) {
                c.params.values.forEach { scanText(it.toString()) }
                scanText(c.raw)
            }
            userVars.forEach {
                scanText(it.name)
                scanText(it.value)
            }
            commands.forEach(::scanCmd)
            functions.forEach { fn -> fn.body.forEach(::scanCmd) }

            val mapping = LinkedHashMap<String, Int>()
            var nextAddr = 100

            fun nextFree(): Int {
                while (nextAddr in reserved) {
                    nextAddr++
                    // Keep user vars in #100..#199 or #500..#999 (avoiding Mach3 system params)
                    if (nextAddr in 200..499) nextAddr = 500
                }
                val chosen = nextAddr
                reserved.add(chosen)
                nextAddr++
                if (nextAddr in 200..499) nextAddr = 500
                return chosen
            }

            // Explicit #123 variables map to themselves
            userVars.forEach { uv ->
                val name = uv.name.trim()
                if (name.isEmpty()) return@forEach
                val numMatch = Regex("^#(\\d+)$").matchEntire(name)
                if (numMatch != null) {
                    mapping[name] = numMatch.groupValues[1].toInt()
                } else {
                    if (name !in mapping) {
                        mapping[name] = nextFree()
                    }
                }
            }

            extraNames.forEach { rawName ->
                val name = rawName.trim()
                if (name.isNotEmpty() && !name.matches(Regex("^#\\d+$")) && name !in mapping) {
                    mapping[name] = nextFree()
                }
            }
            return mapping
        }

        /**
         * Translates a pseudocode value or formula (e.g. "5", "{W}", "{#200*STEP}", "{W//STEP + 1}")
         * into a valid Mach3 G-code numeric literal, parameter (#100), or bracketed expression ([...]).
         */
        fun toMach3Expr(
            raw: Any?,
            varMap: Map<String, Int>,
            env: Map<String, Double> = emptyMap(),
            numericAxisFormat: String? = null,
            localAliases: Map<String, String> = emptyMap()
        ): String {
            if (raw == null) return "0"
            if (raw is Number) {
                val d = raw.toDouble()
                return if (numericAxisFormat != null) {
                    numericAxisFormat.format(Locale.US, d)
                } else {
                    formatCleanNumber(d)
                }
            }
            var s = raw.toString().trim()
            if (s.isEmpty()) return "0"

            // Plain numeric literal
            s.toDoubleOrNull()?.let { d ->
                return if (numericAxisFormat != null) {
                    numericAxisFormat.format(Locale.US, d)
                } else {
                    formatCleanNumber(d)
                }
            }

            // Strip outer { ... }
            if (s.startsWith("{") && s.endsWith("}")) {
                var depth = 0
                var wrapsAll = true
                for (i in s.indices) {
                    when (s[i]) {
                        '{' -> depth++
                        '}' -> {
                            depth--
                            if (depth == 0 && i < s.length - 1) {
                                wrapsAll = false
                                break
                            }
                        }
                    }
                }
                if (wrapsAll) s = s.substring(1, s.length - 1).trim()
            }

            // Strip outer [ ... ] temporarily so we re-wrap cleanly
            while (s.startsWith("[") && s.endsWith("]")) {
                var depth = 0
                var wrapsAll = true
                for (i in s.indices) {
                    when (s[i]) {
                        '[' -> depth++
                        ']' -> {
                            depth--
                            if (depth == 0 && i < s.length - 1) {
                                wrapsAll = false
                                break
                            }
                        }
                    }
                }
                if (wrapsAll) s = s.substring(1, s.length - 1).trim() else break
            }

            // Plain numeric literal after stripping braces/brackets
            s.toDoubleOrNull()?.let { d ->
                return if (numericAxisFormat != null) {
                    numericAxisFormat.format(Locale.US, d)
                } else {
                    formatCleanNumber(d)
                }
            }

            // Direct #nnn reference
            if (s.matches(Regex("^#\\d+$"))) {
                return s
            }

            // Direct local alias (function param) or named variable
            localAliases[s]?.let { return it }
            varMap[s]?.let { return "#$it" }
            val strippedHashName = Regex("^#<([A-Za-z_]\\w*)>$").matchEntire(s)?.groupValues?.get(1)
            if (strippedHashName != null) {
                localAliases[strippedHashName]?.let { return it }
                varMap[strippedHashName]?.let { return "#$it" }
            }

            // Full AST conversion from expression -> Mach3 expression string
            val converter = Mach3ExprConverter(s, varMap, env, localAliases)
            return try {
                val inner = converter.convert()
                if (inner.matches(Regex("^-?\\d+(\\.\\d+)?$"))) {
                    val d = inner.toDouble()
                    if (numericAxisFormat != null) numericAxisFormat.format(Locale.US, d) else formatCleanNumber(d)
                } else if (inner.matches(Regex("^#\\d+$"))) {
                    inner
                } else if (inner.startsWith("[") && inner.endsWith("]") && isWrapped(inner)) {
                    inner
                } else {
                    "[$inner]"
                }
            } catch (_: Exception) {
                val fallback = FormulaEval(env).resolveNumber(raw)
                if (numericAxisFormat != null) numericAxisFormat.format(Locale.US, fallback) else formatCleanNumber(fallback)
            }
        }

        private fun isWrapped(s: String): Boolean {
            if (s.length < 2 || s.first() != '[' || s.last() != ']') return false
            var depth = 0
            for (i in s.indices) {
                when (s[i]) {
                    '[' -> depth++
                    ']' -> {
                        depth--
                        if (depth == 0 && i < s.length - 1) return false
                    }
                }
            }
            return depth == 0
        }
    }

    /**
     * Converts an infix formula expression into Mach3 G-code expression syntax:
     * - Replaces named variables with #100, #101, ...
     * - Converts floor division `a // b` to `FIX[a / b]`
     * - Converts modulo `a % b` to `a MOD b`
     * - Converts functions to Mach3 uppercase bracketed form: `SIN[...]`, `COS[...]`, `FIX[...]`, `FUP[...]`, `ROUND[...]`, `ABS[...]`, `SQRT[...]`, `LN[...]`, `EXP[...]`
     * - Evaluates Mach3-unsupported helpers (`min`, `max`, `hypot`, `pi`, `e`, `tau`) when possible
     */
    private class Mach3ExprConverter(
        private val text: String,
        private val varMap: Map<String, Int>,
        private val env: Map<String, Double>,
        private val localAliases: Map<String, String>
    ) {
        private var pos = -1
        private var ch = 0

        private fun nextChar() {
            ch = if (++pos < text.length) text[pos].code else -1
        }

        private fun eat(charToEat: Int): Boolean {
            while (ch == ' '.code || ch == '\t'.code) nextChar()
            if (ch == charToEat) {
                nextChar()
                return true
            }
            return false
        }

        private fun eatKeyword(kw: String): Boolean {
            while (ch == ' '.code || ch == '\t'.code) nextChar()
            val savedPos = pos
            val savedCh = ch
            for (c in kw) {
                if (ch.toChar().uppercaseChar() == c.uppercaseChar()) nextChar()
                else { pos = savedPos; ch = savedCh; return false }
            }
            if ((ch in 'a'.code..'z'.code) || (ch in 'A'.code..'Z'.code) ||
                (ch in '0'.code..'9'.code) || ch == '_'.code
            ) {
                pos = savedPos; ch = savedCh; return false
            }
            return true
        }

        fun convert(): String {
            nextChar()
            return parseAddSub()
        }

        private fun parseAddSub(): String {
            var left = parseMulDiv()
            while (true) {
                when {
                    eat('+'.code) -> left = "$left + ${parseMulDiv()}"
                    eat('-'.code) -> left = "$left - ${parseMulDiv()}"
                    else -> return left
                }
            }
        }

        private fun parseMulDiv(): String {
            var left = parsePower()
            while (true) {
                when {
                    eat('*'.code) -> left = "$left * ${parsePower()}"
                    eat('/'.code) -> {
                        if (eat('/'.code)) {
                            val right = parsePower()
                            left = "FIX[$left / $right]"
                        } else {
                            val right = parsePower()
                            left = "$left / $right"
                        }
                    }
                    eat('%'.code) -> left = "$left MOD ${parsePower()}"
                    eatKeyword("MOD") -> left = "$left MOD ${parsePower()}"
                    else -> return left
                }
            }
        }

        private fun parsePower(): String {
            val base = parseUnary()
            while (ch == ' '.code || ch == '\t'.code) nextChar()
            val savedPos = pos
            val savedCh = ch
            if (eat('*'.code) && eat('*'.code)) {
                return "$base ** ${parsePower()}"
            }
            pos = savedPos; ch = savedCh
            return base
        }

        private fun parseUnary(): String {
            while (ch == ' '.code || ch == '\t'.code) nextChar()
            if (eat('+'.code)) return parseUnary()
            if (eat('-'.code)) return "-${parseUnary()}"
            return parsePrimary()
        }

        private fun parsePrimary(): String {
            while (ch == ' '.code || ch == '\t'.code) nextChar()
            val startPos = pos
            return when {
                eat('('.code) -> {
                    val inner = parseAddSub()
                    eat(')'.code)
                    "[$inner]"
                }
                eat('['.code) -> {
                    val inner = parseAddSub()
                    eat(']'.code)
                    "[$inner]"
                }
                eat('{'.code) -> {
                    val inner = parseAddSub()
                    eat('}'.code)
                    "[$inner]"
                }
                ch == '#'.code -> {
                    nextChar()
                    if (eat('<'.code)) {
                        val nameStart = pos
                        while (ch != '>'.code && ch != -1) nextChar()
                        val name = text.substring(nameStart, pos)
                        eat('>'.code)
                        localAliases[name] ?: varMap[name]?.let { "#$it" }
                            ?: varMap["#<$name>"]?.let { "#$it" }
                            ?: formatCleanNumber(env[name] ?: 0.0)
                    } else if (eat('['.code)) {
                        val inner = parseAddSub()
                        eat(']'.code)
                        "#[$inner]"
                    } else {
                        val numStart = pos
                        while (ch in '0'.code..'9'.code) nextChar()
                        val digits = text.substring(numStart, pos)
                        "#$digits"
                    }
                }
                (ch in '0'.code..'9'.code) || ch == '.'.code -> {
                    while ((ch in '0'.code..'9'.code) || ch == '.'.code) nextChar()
                    text.substring(startPos, pos)
                }
                (ch in 'a'.code..'z'.code) || (ch in 'A'.code..'Z'.code) || ch == '_'.code -> {
                    while ((ch in 'a'.code..'z'.code) || (ch in 'A'.code..'Z'.code) ||
                        (ch in '0'.code..'9'.code) || ch == '_'.code
                    ) nextChar()
                    val id = text.substring(startPos, pos)
                    val lower = id.lowercase(Locale.ROOT)
                    if (eat('('.code)) {
                        val args = mutableListOf<String>()
                        if (!eat(')'.code)) {
                            do { args.add(parseAddSub()) } while (eat(','.code))
                            eat(')'.code)
                        }
                        mapFunctionCall(lower, args)
                    } else if (eat('['.code)) {
                        val a0 = parseAddSub()
                        eat(']'.code)
                        if (lower == "atan" && eat('/'.code) && eat('['.code)) {
                            val a1 = parseAddSub()
                            eat(']'.code)
                            "ATAN[$a0]/[$a1]"
                        } else {
                            mapFunctionCall(lower, listOf(a0))
                        }
                    } else {
                        when (lower) {
                            "pi" -> "3.14159265"
                            "e" -> "2.71828183"
                            "tau" -> "6.28318531"
                            else -> localAliases[id]
                                ?: varMap[id]?.let { "#$it" }
                                ?: env[id]?.let { formatCleanNumber(it) }
                                ?: "0"
                        }
                    }
                }
                else -> {
                    if (ch != -1) nextChar()
                    "0"
                }
            }
        }

        private fun mapFunctionCall(lower: String, args: List<String>): String {
            val a0 = args.getOrNull(0) ?: "0"
            val a1 = args.getOrNull(1) ?: "0"
            return when (lower) {
                "abs" -> "ABS[$a0]"
                "round" -> "ROUND[$a0]"
                "floor", "fix", "int" -> "FIX[$a0]"
                "ceil", "fup" -> "FUP[$a0]"
                "sqrt" -> "SQRT[$a0]"
                "sin" -> "SIN[$a0]"
                "cos" -> "COS[$a0]"
                "tan" -> "TAN[$a0]"
                "asin" -> "ASIN[$a0]"
                "acos" -> "ACOS[$a0]"
                "atan" -> if (args.size >= 2) "ATAN[$a0]/[$a1]" else "ATAN[$a0]"
                "atan2" -> "ATAN[$a0]/[$a1]"
                "exp" -> "EXP[$a0]"
                "ln" -> "LN[$a0]"
                "float" -> a0
                "min", "max", "hypot" -> {
                    // Evaluate helper statically since Mach3 lacks MIN/MAX/HYPOT
                    val fe = FormulaEval(env)
                    val v0 = fe.resolveNumber(resolveExprWithVarMap(a0))
                    val v1 = fe.resolveNumber(resolveExprWithVarMap(a1))
                    val res = when (lower) {
                        "min" -> min(v0, v1)
                        "max" -> max(v0, v1)
                        else -> hypot(v0, v1)
                    }
                    formatCleanNumber(res)
                }
                else -> a0
            }
        }

        private fun resolveExprWithVarMap(expr: String): String {
            var s = expr
            for ((name, num) in varMap) {
                val valNum = env[name] ?: continue
                s = s.replace("#$num", valNum.toString())
            }
            return s
        }
    }
}

package com.example.core

import com.example.model.Command
import com.example.model.FunctionDef
import com.example.model.Tool
import com.example.model.UserVar
import java.util.Locale

class GCodeGenerator(
    toolsList: List<Tool>,
    val variables: Map<String, Double>,
    val unrollLoops: Boolean = false,
    functionsList: List<FunctionDef> = emptyList(),
    val preamble: List<Command> = emptyList(),
    val postamble: List<Command> = emptyList(),
    val userVarDefs: List<UserVar> = emptyList()
) {
    val tools = toolsList.associateBy { it.number }
    var currentTool: Tool? = null
    val functions = functionsList.associateBy { it.name }
    val warnings = mutableListOf<String>()
    val glineToCmd = mutableMapOf<Int, Int>()
    val cmdToGLines = mutableMapOf<Int, MutableList<Int>>()
    val varMap = LinkedHashMap<String, Int>()
    val labelToN = LinkedHashMap<String, Int>()

    private var fml = FormulaEval(variables)
    private var curVarMap: Map<String, Int> = emptyMap()
    private var curLocalAliases: Map<String, String> = emptyMap()
    private var curLiveVars: MutableMap<String, Double> = mutableMapOf()
    private var hasIfOrGoto = false

    private fun n(v: Any?): Double = fml.resolveNumber(v)
    private fun i(v: Any?): Int = Math.round(n(v)).toInt()

    private fun hasParam(p: Map<String, Any>, key: String): Boolean {
        val v = p[key] ?: return false
        return v.toString().trim().isNotEmpty()
    }

    /** Formats a numeric or formula value for G-code respecting parametric vs unrolled mode. */
    private fun fmtVal(raw: Any?, numericFormat: String = "%.3f"): String {
        return if (unrollLoops) {
            numericFormat.format(Locale.US, n(raw))
        } else {
            FormulaEval.toMach3Expr(
                raw = raw,
                varMap = curVarMap,
                env = curLiveVars,
                numericAxisFormat = numericFormat,
                localAliases = curLocalAliases
            )
        }
    }

    /** Formats a variable/expression value (without trailing .000 zeros for literals). */
    private fun fmtExpr(raw: Any?): String {
        return if (unrollLoops) {
            FormulaEval.formatCleanNumber(n(raw))
        } else {
            FormulaEval.toMach3Expr(
                raw = raw,
                varMap = curVarMap,
                env = curLiveVars,
                numericAxisFormat = null,
                localAliases = curLocalAliases
            )
        }
    }

    private fun resolveVarAddress(rawName: String): String {
        val t = rawName.trim()
        if (t.matches(Regex("^#\\d+$"))) return t
        curLocalAliases[t]?.let { return it }
        curVarMap[t]?.let { return "#$it" }
        val hashName = Regex("^#<([A-Za-z_]\\w*)>$").matchEntire(t)?.groupValues?.get(1)
        if (hashName != null) {
            curLocalAliases[hashName]?.let { return it }
            curVarMap[hashName]?.let { return "#$it" }
        }
        return t
    }

    private fun emitLine(out: MutableList<String>, ref: IntArray, text: String, cmdIndex: Int): Int {
        val seq = ref[0]
        out.add("N%04d %s".format(Locale.US, seq, text))
        if (cmdIndex >= 0) {
            val lineIdx = out.size - 1
            cmdToGLines.getOrPut(cmdIndex) { mutableListOf() }.add(lineIdx)
        }
        ref[0] += 10
        return seq
    }

    private fun resolveLabelPlaceholders(
        lines: MutableList<String>,
        scopeLabels: Map<String, Int>,
        scopeName: String,
        labelPrefix: String,
        fromIndex: Int = 0,
        deferSubRef: Boolean = false
    ) {
        val tokenRe = Regex("@@LABEL:${Regex.escape(labelPrefix)}::([^@]+)@@")
        val start = fromIndex.coerceIn(0, lines.size)
        for (idx in start until lines.size) {
            val line = lines[idx]
            if (!line.contains("@@LABEL:${labelPrefix}::")) continue
            val replaced = tokenRe.replace(line) { m ->
                val targetName = m.groupValues[1]
                val resolvedN = scopeLabels[targetName]
                if (resolvedN != null) {
                    if (deferSubRef) "@@SUBREF:$resolvedN@@" else resolvedN.toString()
                } else {
                    val msg = if (scopeName.isEmpty()) {
                        "Метка '$targetName' не найдена"
                    } else {
                        "В функции $scopeName метка '$targetName' не найдена"
                    }
                    if (msg !in warnings) warnings.add(msg)
                    "0 (ERROR: $targetName NOT FOUND)"
                }
            }
            lines[idx] = replaced
        }
    }

    fun generate(commands: List<Command>): List<String> {
        currentTool = null
        warnings.clear()
        glineToCmd.clear()
        cmdToGLines.clear()
        varMap.clear()
        labelToN.clear()
        hasIfOrGoto = false

        for (idx in commands.indices) {
            cmdToGLines[idx] = mutableListOf()
        }

        // Build complete named UserVar list
        val effectiveUserVars = if (userVarDefs.isNotEmpty()) {
            userVarDefs
        } else {
            variables.map { (k, v) -> UserVar(k, FormulaEval.formatCleanNumber(v)) }
        }

        // Collect all named vars referenced in VAR / VAR_ADD / IF as well
        val extraNames = mutableSetOf<String>()
        fun collectNamed(c: Command) {
            if (c.mnemonic == "VAR" || c.mnemonic == "VAR_ADD") {
                val nm = c.params["name"]?.toString()?.trim().orEmpty()
                if (nm.isNotEmpty() && !nm.startsWith("#")) extraNames.add(nm)
            }
        }
        preamble.forEach(::collectNamed)
        commands.forEach(::collectNamed)
        postamble.forEach(::collectNamed)

        val allocated = FormulaEval.allocateMach3VarMap(
            userVars = effectiveUserVars,
            commands = preamble + commands + postamble,
            functions = functions.values.toList(),
            extraNames = extraNames
        )
        varMap.putAll(allocated)
        curVarMap = varMap

        curLiveVars = variables.toMutableMap()
        // Seed #nnn keys for named vars into live env as well
        for ((name, num) in varMap) {
            variables[name]?.let { curLiveVars["#$num"] = it }
        }
        fml = FormulaEval(curLiveVars)

        val out = mutableListOf(
            "%",
            "(generated by Mach3 G-Code Editor for Android)"
        )

        // Document variable mapping in header comment
        val namedMappings = varMap.entries.filter { !it.key.startsWith("#") }
        if (!unrollLoops && namedMappings.isNotEmpty()) {
            val mapStr = namedMappings.joinToString(", ") { "#${it.value}=${it.key}" }
            out.add("(Var map: $mapStr)")
        }

        val ref = intArrayOf(10)
        val state = doubleArrayOf(0.0, 0.0, 0.0) // modal x, y, z
        data class PendingSubprogram(
            val header: String,
            val bodyLines: MutableList<String>,
            val scopeLabels: Map<String, Int>,
            val scopeName: String,
            val labelPrefix: String
        )
        val pendingSubPrograms = mutableMapOf<Int, PendingSubprogram>()
        var nextSubNum = 9000
        var curCmdIdx = -1
        var callCounter = 0

        val mainLabels = LinkedHashMap<String, Int>()
        var postSpindleOff = false
        var postCoolantOff = false
        var postRetracted = false
        var inPostamble = false

        fun emitCommand(
            cmd: Command,
            targetOut: MutableList<String>,
            targetRef: IntArray,
            scopeLabels: MutableMap<String, Int>,
            labelPrefix: String,
            cmdIdx: Int,
            allowSubprograms: Boolean,
            deferSubRef: Boolean = false
        ) {
            val m = cmd.mnemonic
            val p = cmd.params

            when (m) {
                "#" -> {
                    val txt = (p["text"]?.toString()?.takeIf { it.isNotEmpty() } ?: cmd.raw).trim()
                    targetOut.add("($txt)")
                    if (cmdIdx >= 0) {
                        cmdToGLines.getOrPut(cmdIdx) { mutableListOf() }.add(targetOut.size - 1)
                    }
                    return
                }
                "LABEL" -> {
                    val lname = p["name"]?.toString()?.trim().orEmpty()
                    if (lname.isEmpty()) return
                    val seq = emitLine(targetOut, targetRef, "(LABEL $labelPrefix$lname)", cmdIdx)
                    if (scopeLabels.containsKey(lname)) {
                        warnings.add("Повторяющаяся метка '$lname' (переопределена на N%04d)".format(Locale.US, seq))
                    }
                    scopeLabels[lname] = seq
                    if (labelPrefix.isEmpty()) {
                        labelToN[lname] = seq
                    }
                    return
                }
                "IF" -> {
                    hasIfOrGoto = true
                    val tgt = p["target"]?.toString()?.trim().orEmpty()
                    val opRaw = p["op"]?.toString()?.uppercase(Locale.ROOT)?.trim() ?: "EQ"
                    val op = if (opRaw in setOf("EQ", "NE", "GT", "LT", "GE", "LE")) opRaw else "EQ"
                    val lhsRaw = p["lhs"]?.toString()?.trim() ?: "#100"
                    val rhsRaw = p["rhs"] ?: "0"
                    val lhsStr = fmtExpr(lhsRaw)
                    val rhsStr = fmtExpr(rhsRaw)
                    emitLine(targetOut, targetRef, "IF [$lhsStr $op $rhsStr] GOTO @@LABEL:$labelPrefix::$tgt@@", cmdIdx)
                    return
                }
                "GOTO" -> {
                    hasIfOrGoto = true
                    val tgt = p["target"]?.toString()?.trim().orEmpty()
                    emitLine(targetOut, targetRef, "GOTO @@LABEL:$labelPrefix::$tgt@@", cmdIdx)
                    return
                }
                "VAR" -> {
                    val rawName = p["name"]?.toString()?.trim() ?: "#100"
                    val addr = resolveVarAddress(rawName)
                    val rhsRaw = p["value"] ?: "0"
                    val rhsExpr = fmtExpr(rhsRaw)
                    if (!unrollLoops) {
                        val comment = if (rawName != addr) " ($rawName)" else ""
                        emitLine(targetOut, targetRef, "$addr = $rhsExpr$comment", cmdIdx)
                    }
                    val v = n(rhsRaw)
                    curLiveVars[rawName] = v
                    curLiveVars[addr] = v
                    fml.vars = curLiveVars
                    return
                }
                "VAR_ADD" -> {
                    val rawName = p["name"]?.toString()?.trim() ?: "#100"
                    val addr = resolveVarAddress(rawName)
                    val deltaRaw = p["delta"] ?: "1"
                    val deltaExpr = fmtExpr(deltaRaw)
                    if (!unrollLoops) {
                        emitLine(targetOut, targetRef, "$addr = [$addr + $deltaExpr]", cmdIdx)
                    }
                    val d = n(deltaRaw)
                    val updated = (curLiveVars[addr] ?: curLiveVars[rawName] ?: 0.0) + d
                    curLiveVars[rawName] = updated
                    curLiveVars[addr] = updated
                    fml.vars = curLiveVars
                    return
                }
                "CALL_FUNC" -> {
                    val fnName = p["name"]?.toString()?.trim().orEmpty()
                    val mode = if (allowSubprograms) {
                        p["mode"]?.toString()?.lowercase(Locale.ROOT) ?: "inline"
                    } else {
                        "inline"
                    }
                    val fn = functions[fnName]
                    if (fn == null) {
                        targetOut.add("(CALL_FUNC $fnName: NOT FOUND)")
                        if (cmdIdx >= 0) cmdToGLines.getOrPut(cmdIdx) { mutableListOf() }.add(targetOut.size - 1)
                        warnings.add("CALL_FUNC: функция $fnName не найдена")
                        return
                    }

                    callCounter++
                    val callId = callCounter
                    val orderedArgs = FunctionIo.orderedCallArgs(cmd, fn)
                    val callSig = FunctionIo.formatCallSignature(cmd, fn, includeMode = false)

                    // Save caller scope so ALL arguments are evaluated strictly in caller scope
                    // (fixes swapping bugs like f(a=b, b=a) and nested local address collisions).
                    val savedAliases = curLocalAliases
                    val savedVars = curLiveVars.toMap()
                    val usedAddrs = mutableSetOf<Int>()
                    usedAddrs.addAll(varMap.values)
                    savedAliases.values.forEach { a ->
                        a.removePrefix("#").toIntOrNull()?.let { usedAddrs.add(it) }
                    }
                    var localAddr = 1
                    fun nextLocalAddr(): String {
                        while (localAddr in usedAddrs || localAddr in 34..499) {
                            localAddr = if (localAddr in 34..499) 500 else localAddr + 1
                        }
                        val s = "#$localAddr"
                        usedAddrs.add(localAddr)
                        localAddr++
                        return s
                    }

                    val newAliases = savedAliases.toMutableMap()
                    val calleeVars = savedVars.toMutableMap()
                    data class BoundArg(val paramName: String, val rawArg: String, val addr: String, val expr: String, val value: Double)
                    val boundArgs = mutableListOf<BoundArg>()
                    val allocatedInThisFrame = mutableSetOf<String>()

                    for ((paramName, rawArg) in orderedArgs) {
                        val addr = nextLocalAddr()
                        val expr = fmtExpr(rawArg)
                        val v = n(rawArg)
                        boundArgs.add(BoundArg(paramName, rawArg, addr, expr, v))
                        allocatedInThisFrame.add(paramName)
                        newAliases[paramName] = addr
                        newAliases["#$paramName"] = addr
                        calleeVars[addr] = v
                        calleeVars[paramName] = v
                        calleeVars["#$paramName"] = v
                    }

                    // Allocate isolated local #addresses for VAR/VAR_ADD variables created inside fn.body
                    // so parametric G-code never leaves raw names or hardcodes initial values into IF/GOTO loops.
                    for (bc in fn.body) {
                        if (bc.mnemonic == "VAR" || bc.mnemonic == "VAR_ADD") {
                            val localName = bc.params["name"]?.toString()?.trim().orEmpty()
                            if (localName.isNotEmpty() && !localName.startsWith("#") && localName !in allocatedInThisFrame) {
                                val addr = nextLocalAddr()
                                allocatedInThisFrame.add(localName)
                                newAliases[localName] = addr
                                newAliases["#$localName"] = addr
                                calleeVars.remove(localName)
                                calleeVars.remove("#$localName")
                                calleeVars.remove(addr)
                            }
                        }
                    }

                    if (mode == "m98") {
                        val subNum = nextSubNum++
                        val subHeader = "O%04d (function: %s(%s))".format(
                            Locale.US,
                            subNum,
                            fnName,
                            fn.params.joinToString(", ") { it.name }
                        )
                        val subLines = mutableListOf<String>()
                        val subRef = intArrayOf(10)
                        val subLabels = LinkedHashMap<String, Int>()
                        val subPrefix = "${fnName}_"

                        targetOut.add("(CALL $callSig)")
                        if (cmdIdx >= 0) cmdToGLines.getOrPut(cmdIdx) { mutableListOf() }.add(targetOut.size - 1)
                        // Pass arguments in exact declared order right before M98 call
                        for (b in boundArgs) {
                            emitLine(targetOut, targetRef, "${b.addr} = ${b.expr} (${fnName}.${b.paramName} = ${b.rawArg})", cmdIdx)
                        }
                        emitLine(targetOut, targetRef, "M98 P%04d".format(Locale.US, subNum), cmdIdx)

                        curLocalAliases = newAliases
                        curLiveVars = calleeVars
                        fml.vars = curLiveVars
                        for (bc in fn.body) {
                            emitCommand(bc, subLines, subRef, subLabels, subPrefix, -1, allowSubprograms = false, deferSubRef = true)
                        }
                        emitLine(subLines, subRef, "M99", -1)
                        resolveLabelPlaceholders(subLines, subLabels, fnName, subPrefix, fromIndex = 0, deferSubRef = true)
                        pendingSubPrograms[subNum] = PendingSubprogram(subHeader, subLines, subLabels, fnName, subPrefix)
                    } else {
                        targetOut.add("(CALL_FUNC $callSig inline begin)")
                        if (cmdIdx >= 0) cmdToGLines.getOrPut(cmdIdx) { mutableListOf() }.add(targetOut.size - 1)
                        if (!unrollLoops) {
                            for (b in boundArgs) {
                                emitLine(targetOut, targetRef, "${b.addr} = ${b.expr} (${fnName}.${b.paramName} = ${b.rawArg})", cmdIdx)
                            }
                        }
                        val fnLabels = LinkedHashMap<String, Int>()
                        val fnPrefix = "F${callId}_${fnName}_"
                        val fnStartIdx = targetOut.size
                        curLocalAliases = newAliases
                        curLiveVars = calleeVars
                        fml.vars = curLiveVars
                        for (bc in fn.body) {
                            emitCommand(bc, targetOut, targetRef, fnLabels, fnPrefix, cmdIdx, allowSubprograms = false, deferSubRef = deferSubRef)
                        }
                        resolveLabelPlaceholders(targetOut, fnLabels, fnName, fnPrefix, fromIndex = fnStartIdx, deferSubRef = deferSubRef)
                        targetOut.add("(CALL_FUNC $fnName inline end)")
                        if (cmdIdx >= 0) cmdToGLines.getOrPut(cmdIdx) { mutableListOf() }.add(targetOut.size - 1)
                    }

                    curLocalAliases = savedAliases
                    curLiveVars = savedVars.toMutableMap()
                    fml.vars = curLiveVars
                    return
                }
                "TOOL" -> {
                    val tNum = i(p["tool"] ?: 1)
                    val t = tools[tNum]
                    if (t == null) {
                        targetOut.add("(TOOL $tNum NOT DEFINED)")
                        if (cmdIdx >= 0) cmdToGLines.getOrPut(cmdIdx) { mutableListOf() }.add(targetOut.size - 1)
                        warnings.add("Инструмент T$tNum не найден в списке")
                    } else {
                        currentTool = t
                        emitLine(targetOut, targetRef, "T${t.number} M6 (tool: ${t.name})", cmdIdx)
                        val rpmOut = if (!unrollLoops && t.rpmExpr.isNotBlank() && FormulaEval.hasVariableOrHash(t.rpmExpr)) {
                            fmtExpr(t.rpmExpr)
                        } else {
                            t.rpm.toString()
                        }
                        emitLine(targetOut, targetRef, "S$rpmOut M3", cmdIdx)
                    }
                    return
                }
                "SPIN" -> {
                    if (i(p["on"] ?: 1) != 0) {
                        val ccw = if (hasParam(p, "ccw")) i(p["ccw"]) != 0 else false
                        val rpmOut = if (hasParam(p, "rpm")) {
                            fmtExpr(p["rpm"])
                        } else {
                            val t = currentTool
                            if (!unrollLoops && t != null && t.rpmExpr.isNotBlank() && FormulaEval.hasVariableOrHash(t.rpmExpr)) {
                                fmtExpr(t.rpmExpr)
                            } else {
                                (t?.rpm ?: 8000).toString()
                            }
                        }
                        emitLine(targetOut, targetRef, "S$rpmOut M${if (ccw) "4" else "3"}", cmdIdx)
                    } else {
                        emitLine(targetOut, targetRef, "M5", cmdIdx)
                    }
                    return
                }
                "COOL" -> {
                    val on = i(p["on"] ?: 1) != 0
                    val mist = i(p["mist"] ?: 0) != 0
                    val code = if (on) (if (mist) "M7" else "M8") else "M9"
                    emitLine(targetOut, targetRef, code, cmdIdx)
                    return
                }
                "CLAMP" -> {
                    val on = i(p["on"] ?: 1) != 0
                    emitLine(targetOut, targetRef, if (on) "M10" else "M11", cmdIdx)
                    return
                }
                "RAPID" -> {
                    val sb = StringBuilder("G0")
                    var anyAxis = false
                    for ((axis, stateIdx) in listOf("x" to 0, "y" to 1, "z" to 2)) {
                        if (hasParam(p, axis)) {
                            sb.append(" ${axis.uppercase(Locale.US)}${fmtVal(p[axis])}")
                            state[stateIdx] = n(p[axis])
                            anyAxis = true
                        }
                    }
                    for (axis in listOf("a", "b", "c")) {
                        if (hasParam(p, axis)) {
                            sb.append(" ${axis.uppercase(Locale.US)}${fmtVal(p[axis])}")
                            anyAxis = true
                        }
                    }
                    if (!anyAxis) {
                        warnings.add("RAPID (G0): не указана ни одна ось")
                        targetOut.add("(RAPID без осей пропущен)")
                        if (cmdIdx >= 0) cmdToGLines.getOrPut(cmdIdx) { mutableListOf() }.add(targetOut.size - 1)
                        return
                    }
                    emitLine(targetOut, targetRef, sb.toString(), cmdIdx)
                    return
                }
                "FEED" -> {
                    val sb = StringBuilder("G1")
                    var anyWord = false
                    for ((axis, stateIdx) in listOf("x" to 0, "y" to 1, "z" to 2)) {
                        if (hasParam(p, axis)) {
                            sb.append(" ${axis.uppercase(Locale.US)}${fmtVal(p[axis])}")
                            state[stateIdx] = n(p[axis])
                            anyWord = true
                        }
                    }
                    for (axis in listOf("a", "b", "c")) {
                        if (hasParam(p, axis)) {
                            sb.append(" ${axis.uppercase(Locale.US)}${fmtVal(p[axis])}")
                            anyWord = true
                        }
                    }
                    if (hasParam(p, "f")) {
                        sb.append(" F${fmtVal(p["f"], "%.1f")}")
                        anyWord = true
                    }
                    if (!anyWord) {
                        warnings.add("FEED (G1): не указана ни одна ось или подача")
                        targetOut.add("(FEED без осей пропущен)")
                        if (cmdIdx >= 0) cmdToGLines.getOrPut(cmdIdx) { mutableListOf() }.add(targetOut.size - 1)
                        return
                    }
                    emitLine(targetOut, targetRef, sb.toString(), cmdIdx)
                    return
                }
                "ARC_CW", "ARC_CCW" -> {
                    val g = if (m == "ARC_CW") "G2" else "G3"
                    val sb = StringBuilder(g)
                    val curX = state[0]
                    val curY = state[1]
                    for ((axis, stateIdx) in listOf("x" to 0, "y" to 1, "z" to 2)) {
                        if (hasParam(p, axis)) {
                            sb.append(" ${axis.uppercase(Locale.US)}${fmtVal(p[axis])}")
                            state[stateIdx] = n(p[axis])
                        }
                    }
                    if (hasParam(p, "cx") || hasParam(p, "cy")) {
                        val iVal = if (hasParam(p, "cx")) {
                            if (unrollLoops) "%.3f".format(Locale.US, n(p["cx"]) - curX)
                            else "[${fmtExpr(p["cx"])} - ${FormulaEval.formatCleanNumber(curX)}]"
                        } else "0.000"
                        val jVal = if (hasParam(p, "cy")) {
                            if (unrollLoops) "%.3f".format(Locale.US, n(p["cy"]) - curY)
                            else "[${fmtExpr(p["cy"])} - ${FormulaEval.formatCleanNumber(curY)}]"
                        } else "0.000"
                        sb.append(" I$iVal J$jVal")
                    }
                    if (hasParam(p, "i")) sb.append(" I${fmtVal(p["i"])}")
                    if (hasParam(p, "j")) sb.append(" J${fmtVal(p["j"])}")
                    if (hasParam(p, "f")) {
                        sb.append(" F${fmtVal(p["f"], "%.1f")}")
                    }
                    emitLine(targetOut, targetRef, sb.toString(), cmdIdx)
                    return
                }
                "DWELL" -> {
                    emitLine(targetOut, targetRef, "G4 P${fmtVal(p["sec"] ?: 1.0)}", cmdIdx)
                    return
                }
                "DRILL", "PECK", "CHIP", "BORE", "THREAD_R", "BORE_STD", "BORE_SPINDLE", "BORE_BACK", "BORE_MANUAL", "BORE_FINE" -> {
                    val g = when (m) {
                        "DRILL" -> "G81"
                        "PECK" -> "G83"
                        "CHIP" -> "G73"
                        "BORE" -> "G82"
                        "THREAD_R" -> "G84"
                        "BORE_STD" -> "G85"
                        "BORE_SPINDLE" -> "G86"
                        "BORE_BACK" -> "G87"
                        "BORE_MANUAL" -> "G88"
                        "BORE_FINE" -> "G89"
                        else -> "G81"
                    }
                    val posSb = StringBuilder("G0")
                    var hasXY = false
                    if (hasParam(p, "x")) {
                        posSb.append(" X${fmtVal(p["x"])}")
                        state[0] = n(p["x"])
                        hasXY = true
                    }
                    if (hasParam(p, "y")) {
                        posSb.append(" Y${fmtVal(p["y"])}")
                        state[1] = n(p["y"])
                        hasXY = true
                    }
                    if (hasXY) {
                        emitLine(targetOut, targetRef, posSb.toString(), cmdIdx)
                    }
                    val rVal = if (hasParam(p, "r")) p["r"] else 1.0
                    emitLine(targetOut, targetRef, "G0 Z${fmtVal(rVal)}", cmdIdx)

                    val cycleSb = StringBuilder("$g Z${fmtVal(p["z"] ?: -5.0)} R${fmtVal(rVal)}")
                    if (m in listOf("PECK", "CHIP") && hasParam(p, "q")) {
                        cycleSb.append(" Q${fmtVal(p["q"])}")
                    }
                    if (m in listOf("BORE", "THREAD_R", "BORE_MANUAL", "BORE_FINE") && hasParam(p, "p")) {
                        cycleSb.append(" P${fmtVal(p["p"])}")
                    }
                    if (hasParam(p, "f")) {
                        cycleSb.append(" F${fmtVal(p["f"], "%.1f")}")
                    }
                    emitLine(targetOut, targetRef, cycleSb.toString(), cmdIdx)
                    emitLine(targetOut, targetRef, "G80", cmdIdx)
                    emitLine(targetOut, targetRef, "G0 Z5.000", cmdIdx)
                    state[2] = 5.0
                    return
                }
                "CANCEL" -> {
                    emitLine(targetOut, targetRef, "G80", cmdIdx)
                    return
                }
                "POCKET_CW", "POCKET_CCW" -> {
                    val g = if (m == "POCKET_CW") "G12" else "G13"
                    val sb = StringBuilder("$g I${fmtVal(p["i"] ?: 10.0)} J${fmtVal(p["j"] ?: 10.0)} Z${fmtVal(p["z"] ?: -2.0)}")
                    if (hasParam(p, "f")) sb.append(" F${fmtVal(p["f"], "%.1f")}")
                    emitLine(targetOut, targetRef, sb.toString(), cmdIdx)
                    return
                }
                "PROBE" -> {
                    val sb = StringBuilder("G31")
                    for ((axis, stateIdx) in listOf("x" to 0, "y" to 1, "z" to 2)) {
                        if (hasParam(p, axis)) {
                            sb.append(" ${axis.uppercase(Locale.US)}${fmtVal(p[axis])}")
                            state[stateIdx] = n(p[axis])
                        }
                    }
                    if (hasParam(p, "f")) sb.append(" F${fmtVal(p["f"], "%.1f")}")
                    emitLine(targetOut, targetRef, sb.toString(), cmdIdx)
                    return
                }
                "WCS" -> {
                    val num = i(p["num"] ?: 54)
                    if (num in 54..59) {
                        emitLine(targetOut, targetRef, "G$num", cmdIdx)
                    }
                    return
                }
                "G10" -> {
                    val sb = StringBuilder("G10 L${i(p["l"] ?: 2)} P${i(p["p"] ?: 1)}")
                    for (axis in listOf("x", "y", "z")) {
                        if (hasParam(p, axis)) sb.append(" ${axis.uppercase(Locale.US)}${fmtVal(p[axis])}")
                    }
                    emitLine(targetOut, targetRef, sb.toString(), cmdIdx)
                    return
                }
                "MACHINE" -> {
                    val sb = StringBuilder("G53 G0")
                    for ((axis, stateIdx) in listOf("x" to 0, "y" to 1, "z" to 2)) {
                        if (hasParam(p, axis)) {
                            sb.append(" ${axis.uppercase(Locale.US)}${fmtVal(p[axis])}")
                            state[stateIdx] = n(p[axis])
                        }
                    }
                    emitLine(targetOut, targetRef, sb.toString(), cmdIdx)
                    return
                }
                "G92SET" -> {
                    val sb = StringBuilder("G92")
                    for (axis in listOf("x", "y", "z")) {
                        if (hasParam(p, axis)) sb.append(" ${axis.uppercase(Locale.US)}${fmtVal(p[axis])}")
                    }
                    emitLine(targetOut, targetRef, sb.toString(), cmdIdx)
                    return
                }
                "SCALE_ON" -> {
                    val sb = StringBuilder("G51")
                    for (axis in listOf("x", "y", "z")) {
                        if (hasParam(p, axis)) sb.append(" ${axis.uppercase(Locale.US)}${fmtVal(p[axis], "%.4f")}")
                    }
                    emitLine(targetOut, targetRef, sb.toString(), cmdIdx)
                    return
                }
                "LOCAL_OFF" -> {
                    val sb = StringBuilder("G52")
                    for (axis in listOf("x", "y", "z")) {
                        if (hasParam(p, axis)) sb.append(" ${axis.uppercase(Locale.US)}${fmtVal(p[axis])}")
                    }
                    emitLine(targetOut, targetRef, sb.toString(), cmdIdx)
                    return
                }
                "ROT_ON" -> {
                    val sb = StringBuilder("G68")
                    if (hasParam(p, "x")) sb.append(" X${fmtVal(p["x"])}")
                    if (hasParam(p, "y")) sb.append(" Y${fmtVal(p["y"])}")
                    sb.append(" R${fmtVal(p["angle"] ?: 0.0)}")
                    emitLine(targetOut, targetRef, sb.toString(), cmdIdx)
                    return
                }
                "CUTCOMP_L" -> { emitLine(targetOut, targetRef, "G41 D${i(p["d"] ?: 1)}", cmdIdx); return }
                "CUTCOMP_R" -> { emitLine(targetOut, targetRef, "G42 D${i(p["d"] ?: 1)}", cmdIdx); return }
                "TOOLCOMP_P" -> {
                    val sb = StringBuilder("G43 H${i(p["h"] ?: 1)}")
                    if (hasParam(p, "z")) sb.append(" Z${fmtVal(p["z"])}")
                    emitLine(targetOut, targetRef, sb.toString(), cmdIdx)
                    return
                }
                "TOOLCOMP_M" -> { emitLine(targetOut, targetRef, "G44 H${i(p["h"] ?: 1)}", cmdIdx); return }
                "STOP" -> { emitLine(targetOut, targetRef, "M${if (i(p["optional"] ?: 0) != 0) "1" else "0"}", cmdIdx); return }
                "END" -> {
                    if (!inPostamble || !postSpindleOff) emitLine(targetOut, targetRef, "M5", cmdIdx)
                    if (!inPostamble || !postCoolantOff) emitLine(targetOut, targetRef, "M9", cmdIdx)
                    if (!inPostamble || !postRetracted) {
                        emitLine(targetOut, targetRef, "G0 Z%.3f".format(Locale.US, maxOf(state[2], 5.0)), cmdIdx)
                    }
                    emitLine(targetOut, targetRef, "M30", cmdIdx)
                    return
                }
                "SUB_CALL" -> {
                    val subName = i(p["name"] ?: 1000)
                    val repeat = i(p["repeat"] ?: 1)
                    emitLine(targetOut, targetRef, "M98 P$subName L$repeat", cmdIdx)
                    return
                }
            }

            val simpleMap = mapOf(
                "PLANE_XY" to "G17", "PLANE_XZ" to "G18", "PLANE_YZ" to "G19",
                "UNITS_IN" to "G20", "UNITS_MM" to "G21",
                "ABS" to "G90", "INC" to "G91",
                "ARC_ABS" to "G90.1", "ARC_INC" to "G91.1",
                "FEED_INV" to "G93", "FEED_IPM" to "G94", "FEED_IPR" to "G95",
                "EXACT" to "G61", "SMOOTH" to "G64", "RET_INIT" to "G98", "RET_R" to "G99",
                "HOME" to "G28", "HOME2" to "G30", "HOME_BASE" to "G28.1",
                "POLAR_OFF" to "G15", "POLAR_ON" to "G16",
                "SCALE_OFF" to "G50", "ROT_OFF" to "G69", "CUTCOMP_OFF" to "G40",
                "TOOLCOMP_OFF" to "G49", "G92CLR" to "G92.1",
                "G92SUSP" to "G92.2", "G92RES" to "G92.3",
                "SUB_RET" to "M99", "REWIND" to "M47", "OVR_ON" to "M48", "OVR_OFF" to "M49"
            )
            simpleMap[m]?.let { code ->
                emitLine(targetOut, targetRef, code, cmdIdx)
                return
            }

            targetOut.add("(unknown $m)")
            if (cmdIdx >= 0) cmdToGLines.getOrPut(cmdIdx) { mutableListOf() }.add(targetOut.size - 1)
        }

        // 1. Preamble
        for (c in preamble) {
            curCmdIdx = -1
            emitCommand(c, out, ref, mainLabels, "", -1, allowSubprograms = true)
        }

        // 2. Emit Mach3 initialization assignments for named variables (in parametric mode)
        if (!unrollLoops && effectiveUserVars.isNotEmpty()) {
            val savedVars = curLiveVars.toMap()
            for (uv in effectiveUserVars) {
                val name = uv.name.trim()
                if (name.isEmpty()) continue
                val addrNum = varMap[name] ?: continue
                val addr = "#$addrNum"
                val expr = FormulaEval.toMach3Expr(uv.value, varMap, savedVars)
                val comment = if (name != addr) " ($name)" else ""
                emitLine(out, ref, "$addr = $expr$comment", -1)
            }
        }

        // 3. Main commands
        if (!unrollLoops) {
            for ((idx, c) in commands.withIndex()) {
                curCmdIdx = idx
                try {
                    emitCommand(c, out, ref, mainLabels, "", idx, allowSubprograms = true)
                } catch (e: Exception) {
                    warnings.add("${c.mnemonic}: ${e.message}")
                }
            }
        } else {
            val interp = ProgramInterp(commands, curLiveVars, maxSteps = 100000, functions = functions)
            interp.run { c, realIdx ->
                curCmdIdx = realIdx
                fml.vars = interp.vars
                curLiveVars = interp.vars
                try {
                    emitCommand(c, out, ref, mainLabels, "", realIdx, allowSubprograms = true)
                } catch (e: Exception) {
                    warnings.add("${c.mnemonic}: ${e.message}")
                }
            }
        }

        // 4. Postamble (skip redundant END/M30/M5/M9/retract)
        val mainEnded = commands.lastOrNull()?.mnemonic == "END"
        inPostamble = true
        for (c in postamble) {
            if (mainEnded && (c.mnemonic == "END" || c.mnemonic == "SPIN" || c.mnemonic == "COOL" || c.mnemonic == "RAPID")) {
                continue
            }
            curCmdIdx = -1
            emitCommand(c, out, ref, mainLabels, "", -1, allowSubprograms = true)
            when (c.mnemonic) {
                "SPIN" -> if (i(c.params["on"] ?: 1) == 0) postSpindleOff = true
                "COOL" -> if (i(c.params["on"] ?: 1) == 0) postCoolantOff = true
                "RAPID" -> if (hasParam(c.params, "z") && n(c.params["z"]) >= 5.0) postRetracted = true
            }
        }
        inPostamble = false

        // 5. Pass 2: resolve ALL main-scope label references to exact N sequence numbers
        resolveLabelPlaceholders(out, mainLabels, "", "", fromIndex = 0)

        if (hasIfOrGoto && !unrollLoops) {
            warnings.add("Примечание Mach3: стандартный Mach3 не поддерживает циклы IF/GOTO напрямую — включите «Развернуть IF/GOTO» перед запуском на станке.")
        }

        // 6. Subprograms (shifted strictly above main program's highest N sequence number)
        if (pendingSubPrograms.isNotEmpty()) {
            out.add("(----- subprograms -----)")
            var nextSubN = ((ref[0] + 99) / 100) * 100 + 100
            val leadingNRe = Regex("^N(\\d+)(\\s.*)?$")
            val subRefRe = Regex("@@SUBREF:(\\d+)@@")
            for (key in pendingSubPrograms.keys.sorted()) {
                val sub = pendingSubPrograms[key]!!
                val shift = nextSubN - 10
                var maxLocalN = nextSubN
                val shiftedLines = sub.bodyLines.map { rawLine ->
                    val nm = leadingNRe.matchEntire(rawLine)
                    val withShiftedN = if (nm != null) {
                        val nVal = nm.groupValues[1].toInt() + shift
                        if (nVal > maxLocalN) maxLocalN = nVal
                        "N%04d%s".format(Locale.US, nVal, nm.groupValues[2])
                    } else {
                        rawLine
                    }
                    subRefRe.replace(withShiftedN) { rm ->
                        (rm.groupValues[1].toInt() + shift).toString()
                    }
                }
                out.add(sub.header)
                out.addAll(shiftedLines)
                nextSubN = ((maxLocalN + 10 + 99) / 100) * 100 + 100
            }
        }

        out.add("%")

        // Build reverse map G-code line -> pseudocode command index
        glineToCmd.clear()
        for ((cidx, lines) in cmdToGLines) {
            for (li in lines) {
                glineToCmd[li] = cidx
            }
        }
        return out
    }
}

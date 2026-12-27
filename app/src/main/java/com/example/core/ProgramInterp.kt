package com.example.core

import com.example.model.Command
import com.example.model.FunctionDef
import kotlin.math.abs

class ProgramInterp(
    val commands: List<Command>,
    initialVars: Map<String, Double> = emptyMap(),
    val maxSteps: Int = 100000,
    val functions: Map<String, FunctionDef> = emptyMap(),
    val useDegreesForTrig: Boolean = false,
    val stopOnEnd: Boolean = false
) {
    val vars = initialVars.toMutableMap()
    private val fml = FormulaEval(vars, useDegreesForTrig = useDegreesForTrig)
    private val labels = mutableMapOf<String, Int>()
    private var callDepth = 0

    init {
        for ((i, c) in commands.withIndex()) {
            if (c.mnemonic == "LABEL") {
                val name = c.params["name"]?.toString()?.trim().orEmpty()
                if (name.isNotEmpty()) {
                    labels[name] = i
                    // Also register normalized numeric alias for O0900 / O900 / L0160 / L160
                    val numMatch = Regex("^([OL])0*(\\d+)$", RegexOption.IGNORE_CASE).matchEntire(name)
                    if (numMatch != null) {
                        val prefix = numMatch.groupValues[1].uppercase()
                        val num = numMatch.groupValues[2]
                        labels["$prefix$num"] = i
                    }
                }
            }
        }
    }

    fun num(v: Any?): Double {
        fml.vars = vars
        return fml.resolveNumber(v)
    }

    private fun resolveTargetVarName(rawName: String): String {
        val t = rawName.trim()
        if (t.startsWith("#[") && t.endsWith("]")) {
            val inner = t.substring(2, t.length - 1)
            val idx = Math.round(num(inner)).toInt()
            return "#$idx"
        }
        return t
    }

    private fun cmp(a: Double, op: String, b: Double): Boolean {
        return when (op.uppercase()) {
            "EQ" -> abs(a - b) < 1e-7
            "NE" -> abs(a - b) >= 1e-7
            "GT" -> a > b + 1e-9
            "LT" -> a < b - 1e-9
            "GE" -> a >= b - 1e-9
            "LE" -> a <= b + 1e-9
            else -> false
        }
    }

    private fun runFunction(fnName: String, params: Map<String, Any>, callback: (Command, Int) -> Unit) {
        if (callDepth >= 16) return
        val fn = functions[fnName] ?: return
        if (fn.body.isEmpty()) return

        val saved = vars.toMap()
        val local = vars.toMutableMap()
        val callerEval = FormulaEval(saved, useDegreesForTrig = useDegreesForTrig)
        val orderedArgs = FunctionIo.orderedCallArgs(Command("CALL_FUNC", params), fn)

        for ((paramName, rawVal) in orderedArgs) {
            val v = callerEval.resolveNumber(rawVal)
            val full = "#FN_${fn.name}_${paramName}"
            local[full] = v
            local["#$paramName"] = v
            local[paramName] = v
        }

        val subLabels = mutableMapOf<String, Int>()
        for ((i, c) in fn.body.withIndex()) {
            if (c.mnemonic == "LABEL") {
                val lName = c.params["name"]?.toString()?.trim().orEmpty()
                if (lName.isNotEmpty()) subLabels[lName] = i
            }
        }

        callDepth++
        vars.clear()
        vars.putAll(local)
        fml.vars = vars

        try {
            var i = 0
            var subSteps = 0
            while (i < fn.body.size && subSteps <= maxSteps) {
                subSteps++
                val cmd = fn.body[i]
                val m = cmd.mnemonic
                val p = cmd.params
                when (m) {
                    "VAR" -> {
                        val name = resolveTargetVarName(p["name"]?.toString() ?: "#100")
                        vars[name] = num(p["value"])
                        i++
                    }
                    "VAR_ADD" -> {
                        val name = resolveTargetVarName(p["name"]?.toString() ?: "#100")
                        val d = num(p["delta"] ?: 1)
                        vars[name] = (vars[name] ?: 0.0) + d
                        i++
                    }
                    "LABEL" -> i++
                    "IF" -> {
                        val lhs = num(p["lhs"] ?: 0)
                        val rhs = num(p["rhs"] ?: 0)
                        val op = p["op"]?.toString() ?: "EQ"
                        if (cmp(lhs, op, rhs)) {
                            val target = p["target"]?.toString()?.trim().orEmpty()
                            val dest = subLabels[target]
                            if (dest != null) {
                                i = dest
                                continue
                            }
                        }
                        i++
                    }
                    "GOTO" -> {
                        val target = p["target"]?.toString()?.trim().orEmpty()
                        val dest = subLabels[target]
                        if (dest != null) {
                            i = dest
                            continue
                        }
                        i++
                    }
                    "CALL_FUNC" -> {
                        val subName = p["name"]?.toString()?.trim().orEmpty()
                        runFunction(subName, p, callback)
                        i++
                    }
                    else -> {
                        callback(cmd, -1)
                        i++
                    }
                }
            }
        } finally {
            callDepth--
            vars.clear()
            vars.putAll(saved)
            fml.vars = vars
        }
    }

    fun run(startIndex: Int = 0, endIndex: Int? = null, stepLimit: Int? = null, callback: (Command, Int) -> Unit): Int {
        var i = startIndex
        var steps = 0
        val limit = stepLimit ?: maxSteps
        val end = endIndex ?: commands.size
        val callStack = mutableListOf<Int>()

        while (i < end && steps < limit) {
            val cmd = commands[i]
            steps++
            val m = cmd.mnemonic
            val p = cmd.params

            when (m) {
                "VAR" -> {
                    val name = resolveTargetVarName(p["name"]?.toString() ?: "#100")
                    vars[name] = num(p["value"])
                    i++
                }
                "VAR_ADD" -> {
                    val name = resolveTargetVarName(p["name"]?.toString() ?: "#100")
                    val d = num(p["delta"] ?: 1)
                    vars[name] = (vars[name] ?: 0.0) + d
                    i++
                }
                "LABEL" -> i++
                "IF" -> {
                    val lhs = num(p["lhs"] ?: 0)
                    val rhs = num(p["rhs"] ?: 0)
                    val op = p["op"]?.toString() ?: "EQ"
                    if (cmp(lhs, op, rhs)) {
                        val target = p["target"]?.toString()?.trim().orEmpty()
                        val dest = labels[target]
                            ?: target.removePrefix("L").removePrefix("N").toIntOrNull()?.let { labels["L$it"] }
                        if (dest != null) {
                            i = dest
                            continue
                        }
                    }
                    i++
                }
                "GOTO" -> {
                    val target = p["target"]?.toString()?.trim().orEmpty()
                    val dest = labels[target]
                        ?: target.removePrefix("L").removePrefix("N").toIntOrNull()?.let { labels["L$it"] }
                    if (dest != null) {
                        i = dest
                        continue
                    }
                    i++
                }
                "CALL_FUNC" -> {
                    val fnName = p["name"]?.toString()?.trim().orEmpty()
                    runFunction(fnName, p, callback)
                    i++
                }
                "SUB_CALL" -> {
                    val rawName = p["name"]?.toString()?.trim() ?: "1000"
                    val cleanNum = rawName.toIntOrNull()?.toString() ?: rawName
                    val repeat = ((p["repeat"] as? Number)?.toInt() ?: p["repeat"]?.toString()?.trim()?.toIntOrNull() ?: 1).coerceAtLeast(1)
                    var target: Int? = null
                    for (cand in listOf("O$cleanNum", "O$rawName", "L$cleanNum", "L$rawName", "SUB_$rawName", rawName)) {
                        if (cand in labels) {
                            target = labels[cand]
                            break
                        }
                    }
                    if (target != null && callStack.size < 32) {
                        repeat(repeat) { callStack.add(i + 1) }
                        i = target
                        continue
                    }
                    i++
                }
                "SUB_RET" -> {
                    if (callStack.isNotEmpty()) {
                        i = callStack.removeAt(callStack.size - 1)
                    } else {
                        i++
                    }
                }
                "END" -> {
                    callback(cmd, i)
                    if (stopOnEnd && callStack.isEmpty()) {
                        break
                    }
                    i++
                }
                else -> {
                    callback(cmd, i)
                    i++
                }
            }
        }
        return steps
    }
}

package com.example.core

import com.example.model.Command
import java.util.Locale
import java.util.regex.Pattern

class GCodeParser {

    private val gMap = mapOf(
        "0" to "RAPID", "00" to "RAPID", "1" to "FEED", "01" to "FEED",
        "2" to "ARC_CW", "02" to "ARC_CW", "3" to "ARC_CCW", "03" to "ARC_CCW",
        "4" to "DWELL", "04" to "DWELL", "12" to "POCKET_CW", "13" to "POCKET_CCW",
        "31" to "PROBE", "73" to "CHIP", "80" to "CANCEL", "81" to "DRILL",
        "82" to "BORE", "83" to "PECK", "84" to "THREAD_R", "85" to "BORE_STD",
        "86" to "BORE_SPINDLE", "87" to "BORE_BACK", "88" to "BORE_MANUAL", "89" to "BORE_FINE",
        "17" to "PLANE_XY", "18" to "PLANE_XZ", "19" to "PLANE_YZ",
        "20" to "UNITS_IN", "21" to "UNITS_MM", "40" to "CUTCOMP_OFF",
        "41" to "CUTCOMP_L", "42" to "CUTCOMP_R", "43" to "TOOLCOMP_P",
        "44" to "TOOLCOMP_M", "49" to "TOOLCOMP_OFF", "10" to "G10",
        "50" to "SCALE_OFF", "51" to "SCALE_ON", "52" to "LOCAL_OFF", "53" to "MACHINE",
        "54" to "WCS", "55" to "WCS", "56" to "WCS", "57" to "WCS", "58" to "WCS", "59" to "WCS",
        "68" to "ROT_ON", "69" to "ROT_OFF", "90" to "ABS", "91" to "INC",
        "90.1" to "ARC_ABS", "91.1" to "ARC_INC", "93" to "FEED_INV", "94" to "FEED_IPM",
        "95" to "FEED_IPR", "96" to "CSS", "97" to "RPM_FIX", "61" to "EXACT", "64" to "SMOOTH",
        "28" to "HOME", "28.1" to "HOME_BASE", "30" to "HOME2", "98" to "RET_INIT", "99" to "RET_R",
        "15" to "POLAR_OFF", "16" to "POLAR_ON", "92" to "G92SET", "92.1" to "G92CLR",
        "92.2" to "G92SUSP", "92.3" to "G92RES"
    )

    private val mMap = mapOf(
        0 to "STOP", 1 to "STOP", 2 to "END", 30 to "END",
        3 to "SPIN", 4 to "SPIN", 5 to "SPIN", 6 to "TOOL",
        7 to "COOL", 8 to "COOL", 9 to "COOL", 10 to "CLAMP", 11 to "CLAMP",
        47 to "REWIND", 48 to "OVR_ON", 49 to "OVR_OFF", 98 to "SUB_CALL", 99 to "SUB_RET"
    )

    private val motionMnemonics = setOf("RAPID", "FEED", "ARC_CW", "ARC_CCW")

    data class ParseResult(
        val commands: List<Command>,
        val warnings: List<String>,
        /** For each returned Command index, the 0-based line index in the original G-code text. */
        val cmdToSourceLine: List<Int>,
        /** Maps numeric N-label -> label name ("L160") */
        val nLabels: Map<Int, String>
    )

    fun parse(text: String): Pair<List<Command>, List<String>> {
        val res = parseDetailed(text)
        return Pair(res.commands, res.warnings)
    }

    fun parseDetailed(text: String): ParseResult {
        val commands = mutableListOf<Command>()
        val warnings = mutableListOf<String>()
        val cmdToSourceLine = mutableListOf<Int>()
        val nLabels = LinkedHashMap<Int, String>()

        fun emit(cmd: Command, lineIdx: Int) {
            commands.add(cmd)
            cmdToSourceLine.add(lineIdx)
        }

        val commentP = Pattern.compile("\\(([^)]*)\\)")
        val leadingNP = Pattern.compile("^N\\s*(\\d+)\\s*(.*)$", Pattern.CASE_INSENSITIVE)
        val leadingOP = Pattern.compile("^O\\s*(\\d+)\\s*(.*)$", Pattern.CASE_INSENSITIVE)
        val varP = Pattern.compile("^(#\\d+|#<[A-Za-z_]\\w*>|#\\[[^\\]]+\\])\\s*=\\s*(.+)$")
        val addP = Pattern.compile("^\\[\\s*(#\\d+|#<[A-Za-z_]\\w*>)\\s*\\+\\s*(.+?)\\s*\\]$")
        val ifP = Pattern.compile("^IF\\s*\\[(.*)\\]\\s*GOTO\\s*N?\\s*(\\d+)\\s*$", Pattern.CASE_INSENSITIVE)
        val gotoP = Pattern.compile("^GOTO\\s*N?\\s*(\\d+)\\s*$", Pattern.CASE_INSENSITIVE)

        val lines = text.lines()

        // First pass: collect all N-numbers present anywhere in the file
        for (rawLine in lines) {
            var line = rawLine.trim()
            val semiIdx = line.indexOf(';')
            if (semiIdx >= 0) line = line.substring(0, semiIdx).trim()
            line = commentP.matcher(line).replaceAll("").trim()
            val nm = leadingNP.matcher(line)
            if (nm.matches()) {
                val num = nm.group(1)?.toIntOrNull() ?: continue
                nLabels[num] = "L$num"
            }
        }

        var modalMotion: String? = null
        var insideSubprogram = false
        var sawMainEnd = false

        for ((lineIdx, rawLine) in lines.withIndex()) {
            var line = rawLine.trim()
            if (line.isEmpty() || line == "%") continue
            if (line.startsWith("%")) {
                line = line.removePrefix("%").trim()
                if (line.isEmpty()) continue
            }

            // Strip trailing ; comment
            var trailingComment: String? = null
            val semiIdx = line.indexOf(';')
            if (semiIdx >= 0) {
                trailingComment = line.substring(semiIdx + 1).trim()
                line = line.substring(0, semiIdx).trim()
            }

            // Extract inline (...) comments
            val inlineComments = mutableListOf<String>()
            val cm = commentP.matcher(line)
            while (cm.find()) {
                val cText = cm.group(1)?.trim().orEmpty()
                if (cText.isNotEmpty()) inlineComments.add(cText)
            }
            line = commentP.matcher(line).replaceAll(" ").trim()
            if (!trailingComment.isNullOrEmpty()) inlineComments.add(trailingComment)

            // Handle subprogram header Oxxxx
            val om = leadingOP.matcher(line)
            if (om.matches()) {
                val oNum = om.group(1)?.toIntOrNull() ?: 0
                if (!sawMainEnd) {
                    // Add implicit END guard before standalone subprograms if omitted
                }
                insideSubprogram = true
                emit(Command("LABEL", mapOf("name" to "O$oNum")), lineIdx)
                line = om.group(2)?.trim().orEmpty()
                if (line.isEmpty()) continue
            }

            // Strip leading Nxxxx BEFORE checking VAR / IF / GOTO / G / M!
            val nm = leadingNP.matcher(line)
            if (nm.matches()) {
                val nNum = nm.group(1)?.toIntOrNull()
                if (nNum != null) {
                    emit(Command("LABEL", mapOf("name" to "L$nNum")), lineIdx)
                }
                line = nm.group(2)?.trim().orEmpty()
                if (line.isEmpty()) {
                    // Label-only line such as N0160 (LABEL LOOP)
                    inlineComments.forEach { emit(Command("#", mapOf("text" to it), it), lineIdx) }
                    continue
                }
            }

            // Pure comment line
            if (line.isEmpty()) {
                inlineComments.forEach { emit(Command("#", mapOf("text" to it), it), lineIdx) }
                continue
            }

            // Variable assignment: #100 = [expr] or #200 = [#200 + 1]
            val vm = varP.matcher(line)
            if (vm.matches()) {
                val vName = vm.group(1)?.trim() ?: "#100"
                val rhs = vm.group(2)?.trim() ?: "0"
                val addM = addP.matcher(rhs)
                if (addM.matches() && addM.group(1)?.trim() == vName) {
                    emit(Command("VAR_ADD", mapOf("name" to vName, "delta" to (addM.group(2)?.trim() ?: "1"))), lineIdx)
                } else {
                    emit(Command("VAR", mapOf("name" to vName, "value" to rhs)), lineIdx)
                }
                continue
            }

            // Conditional jump: IF [lhs OP rhs] GOTO 160
            val im = ifP.matcher(line)
            if (im.matches()) {
                val condStr = im.group(1)?.trim().orEmpty()
                val targetNum = im.group(2)?.toIntOrNull() ?: 0
                val (lhs, op, rhs) = splitCondition(condStr)
                emit(Command("IF", mapOf("lhs" to lhs, "op" to op, "rhs" to rhs, "target" to "L$targetNum")), lineIdx)
                continue
            }

            // Unconditional jump: GOTO 160
            val gm = gotoP.matcher(line)
            if (gm.matches()) {
                val targetNum = gm.group(1)?.toIntOrNull() ?: 0
                emit(Command("GOTO", mapOf("target" to "L$targetNum")), lineIdx)
                continue
            }

            // Tokenize G-code words preserving [ ... ] expressions with spaces
            val tokens = tokenizeGCodeWords(line)
            val gcodes = mutableListOf<String>()
            val mcodes = mutableListOf<Int>()
            var tool: Int? = null
            val words = LinkedHashMap<Char, Any>()

            for ((letter, rawVal) in tokens) {
                val v = rawVal.trim()
                if (v.isEmpty()) continue
                val numVal = v.toDoubleOrNull()
                when (letter) {
                    'G' -> gcodes.add(v)
                    'M' -> if (numVal != null) mcodes.add(numVal.toInt())
                    'T' -> if (numVal != null) tool = numVal.toInt() else words['t'] = v
                    'N' -> if (numVal != null) emit(Command("LABEL", mapOf("name" to "L${numVal.toInt()}")), lineIdx)
                    else -> words[letter.lowercaseChar()] = numVal ?: v
                }
            }

            // Handle M-codes (tool change, spindle, coolant, subprogram, program end)
            for (mcode in mcodes) {
                val mnem = mMap[mcode]
                when (mnem) {
                    "TOOL" -> {
                        val tVal = tool ?: words['t'] ?: 1
                        emit(Command("TOOL", mapOf("tool" to tVal)), lineIdx)
                    }
                    "SPIN" -> {
                        if (mcode == 5) {
                            emit(Command("SPIN", mapOf("on" to 0, "rpm" to 0, "ccw" to 0)), lineIdx)
                        } else {
                            val params = mutableMapOf<String, Any>("on" to 1, "ccw" to if (mcode == 4) 1 else 0)
                            words['s']?.let { params["rpm"] = it }
                            emit(Command("SPIN", params), lineIdx)
                        }
                    }
                    "COOL" -> {
                        if (mcode == 9) {
                            emit(Command("COOL", mapOf("on" to 0, "mist" to 0)), lineIdx)
                        } else {
                            emit(Command("COOL", mapOf("on" to 1, "mist" to if (mcode == 7) 1 else 0)), lineIdx)
                        }
                    }
                    "CLAMP" -> emit(Command("CLAMP", mapOf("on" to if (mcode == 10) 1 else 0)), lineIdx)
                    "STOP" -> emit(Command("STOP", mapOf("optional" to if (mcode == 1) 1 else 0)), lineIdx)
                    "END" -> {
                        if (!insideSubprogram) sawMainEnd = true
                        emit(Command("END"), lineIdx)
                    }
                    "SUB_CALL" -> {
                        val pVal = (words['p'] as? Number)?.toInt() ?: 1000
                        val lVal = (words['l'] as? Number)?.toInt() ?: 1
                        emit(Command("SUB_CALL", mapOf("name" to pVal.toString(), "repeat" to lVal)), lineIdx)
                    }
                    "SUB_RET" -> emit(Command("SUB_RET"), lineIdx)
                    else -> if (mnem != null) emit(Command(mnem), lineIdx) else warnings.add("Строка ${lineIdx + 1}: M$mcode не поддержан")
                }
            }

            // Standalone T without M6
            if (tool != null && 6 !in mcodes) {
                emit(Command("TOOL", mapOf("tool" to tool)), lineIdx)
            }

            // Check for G53 machine coordinate override paired with G0
            val hasG53 = gcodes.any { it == "53" || it == "53.0" }
            val filteredG = if (hasG53) gcodes.filterNot { it == "0" || it == "00" || it == "0.0" } else gcodes

            // Handle explicit G-codes
            var emittedMotion = false
            for (g in filteredG) {
                val key = if (g in gMap) g else g.toDoubleOrNull()?.toInt()?.toString()
                if (key == null || key !in gMap) {
                    warnings.add("Строка ${lineIdx + 1}: G$g не поддержан")
                    continue
                }
                val mnem = gMap[key] ?: continue
                if (mnem in motionMnemonics) {
                    modalMotion = mnem
                    emittedMotion = true
                }
                when (mnem) {
                    "RAPID", "FEED" -> {
                        val params = LinkedHashMap<String, Any>()
                        for (axis in listOf('x', 'y', 'z', 'a', 'b', 'c')) {
                            words[axis]?.let { params[axis.toString()] = it }
                        }
                        if (mnem == "FEED") words['f']?.let { params["f"] = it }
                        if (params.isNotEmpty()) emit(Command(mnem, params), lineIdx)
                    }
                    "ARC_CW", "ARC_CCW" -> {
                        val params = LinkedHashMap<String, Any>()
                        for (axis in listOf('x', 'y', 'z', 'i', 'j', 'k', 'r', 'f')) {
                            words[axis]?.let { params[axis.toString()] = it }
                        }
                        emit(Command(mnem, params), lineIdx)
                    }
                    "DWELL" -> {
                        // Mach3 default G4 P is in seconds
                        val pSec = words['p'] ?: 0.0
                        emit(Command("DWELL", mapOf("sec" to pSec)), lineIdx)
                    }
                    "WCS" -> {
                        emit(Command("WCS", mapOf("num" to key.toInt())), lineIdx)
                    }
                    "MACHINE", "G92SET", "LOCAL_OFF", "SCALE_ON" -> {
                        val params = LinkedHashMap<String, Any>()
                        for (axis in listOf('x', 'y', 'z')) {
                            words[axis]?.let { params[axis.toString()] = it }
                        }
                        emit(Command(mnem, params), lineIdx)
                    }
                    "G10" -> {
                        val params = LinkedHashMap<String, Any>()
                        words['l']?.let { params["l"] = it }
                        words['p']?.let { params["p"] = it }
                        for (axis in listOf('x', 'y', 'z')) {
                            words[axis]?.let { params[axis.toString()] = it }
                        }
                        emit(Command("G10", params), lineIdx)
                    }
                    "ROT_ON" -> {
                        val params = LinkedHashMap<String, Any>()
                        words['x']?.let { params["x"] = it }
                        words['y']?.let { params["y"] = it }
                        words['r']?.let { params["angle"] = it }
                        emit(Command("ROT_ON", params), lineIdx)
                    }
                    "CUTCOMP_L", "CUTCOMP_R" -> {
                        val params = LinkedHashMap<String, Any>()
                        words['d']?.let { params["d"] = it }
                        emit(Command(mnem, params), lineIdx)
                    }
                    "TOOLCOMP_P", "TOOLCOMP_M" -> {
                        val params = LinkedHashMap<String, Any>()
                        words['h']?.let { params["h"] = it }
                        words['z']?.let { params["z"] = it }
                        emit(Command(mnem, params), lineIdx)
                    }
                    "DRILL", "PECK", "CHIP", "BORE", "THREAD_R", "BORE_STD", "BORE_SPINDLE", "BORE_BACK", "BORE_MANUAL", "BORE_FINE" -> {
                        val params = LinkedHashMap<String, Any>()
                        for (k in listOf('x', 'y', 'z', 'r', 'f', 'q', 'p')) {
                            words[k]?.let { params[k.toString()] = it }
                        }
                        emit(Command(mnem, params), lineIdx)
                    }
                    "POCKET_CW", "POCKET_CCW" -> {
                        val params = LinkedHashMap<String, Any>()
                        for (k in listOf('i', 'j', 'z', 'f')) {
                            words[k]?.let { params[k.toString()] = it }
                        }
                        emit(Command(mnem, params), lineIdx)
                    }
                    "PROBE" -> {
                        val params = LinkedHashMap<String, Any>()
                        for (k in listOf('x', 'y', 'z', 'f')) {
                            words[k]?.let { params[k.toString()] = it }
                        }
                        emit(Command("PROBE", params), lineIdx)
                    }
                    else -> emit(Command(mnem), lineIdx)
                }
            }

            // Modal motion continuation (e.g., line with only "X20.0" or "Y[#200*#102]" after G1)
            if (!emittedMotion && gcodes.isEmpty() && mcodes.isEmpty() && modalMotion != null) {
                val hasAxis = words.keys.any { it in setOf('x', 'y', 'z', 'a', 'b', 'c', 'i', 'j', 'k', 'r', 'f') }
                if (hasAxis) {
                    val params = LinkedHashMap<String, Any>()
                    val keys = if (modalMotion == "ARC_CW" || modalMotion == "ARC_CCW") {
                        listOf('x', 'y', 'z', 'i', 'j', 'k', 'r', 'f')
                    } else {
                        listOf('x', 'y', 'z', 'a', 'b', 'c', 'f')
                    }
                    for (k in keys) {
                        words[k]?.let { params[k.toString()] = it }
                    }
                    if (params.isNotEmpty()) emit(Command(modalMotion, params), lineIdx)
                }
            }
        }

        return ParseResult(commands, warnings, cmdToSourceLine, nLabels)
    }

    /**
     * Splits a Mach3 condition like `#200 LT #103` or `[#200 * #102] LE #101`
     * into (lhs, op, rhs) without breaking on spaces inside brackets.
     */
    private fun splitCondition(cond: String): Triple<String, String, String> {
        var depth = 0
        val upper = cond.uppercase(Locale.ROOT)
        val ops = listOf("EQ", "NE", "GT", "LT", "GE", "LE")
        var i = 0
        while (i < cond.length) {
            when (cond[i]) {
                '[' -> depth++
                ']' -> depth = (depth - 1).coerceAtLeast(0)
                else -> if (depth == 0) {
                    for (op in ops) {
                        if (i + op.length <= cond.length && upper.substring(i, i + op.length) == op) {
                            val beforeOk = i == 0 || !cond[i - 1].isLetterOrDigit()
                            val afterOk = i + op.length == cond.length || !cond[i + op.length].isLetterOrDigit()
                            if (beforeOk && afterOk) {
                                val lhs = cond.substring(0, i).trim()
                                val rhs = cond.substring(i + op.length).trim()
                                return Triple(lhs, op, rhs)
                            }
                        }
                    }
                }
            }
            i++
        }
        return Triple(cond.trim(), "NE", "0")
    }

    /**
     * Tokenizes a G-code line into (LETTER, VALUE) pairs while keeping bracketed
     * Mach3 expressions intact (e.g. `Y[#200 * #102]` -> Pair('Y', "[#200 * #102]")).
     */
    private fun tokenizeGCodeWords(line: String): List<Pair<Char, String>> {
        val out = mutableListOf<Pair<Char, String>>()
        var i = 0
        val len = line.length
        while (i < len) {
            while (i < len && line[i].isWhitespace()) i++
            if (i >= len) break
            val letter = line[i].uppercaseChar()
            if (letter !in 'A'..'Z') {
                i++
                continue
            }
            i++
            while (i < len && line[i].isWhitespace()) i++
            val valStart = i
            var depth = 0
            while (i < len) {
                val c = line[i]
                when {
                    c == '[' -> { depth++; i++ }
                    c == ']' -> { depth = (depth - 1).coerceAtLeast(0); i++ }
                    depth == 0 && (c.isWhitespace() || c.uppercaseChar() in 'A'..'Z') -> break
                    else -> i++
                }
            }
            val rawVal = line.substring(valStart, i).trim()
            if (rawVal.isNotEmpty()) {
                out.add(Pair(letter, rawVal))
            }
        }
        return out
    }
}

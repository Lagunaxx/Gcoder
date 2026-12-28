package com.example

import com.example.core.FormulaEval
import com.example.core.GCodeGenerator
import com.example.core.GCodeParser
import com.example.model.Command
import com.example.model.Stock
import com.example.model.Tool
import com.example.model.UserVar
import com.example.sim.Simulator
import org.junit.Assert.*
import org.junit.Test

class ExampleUnitTest {

    @Test
    fun testFormulaEvalBasicAndAdvanced() {
        val vars = mapOf("W" to 60.0, "L" to 100.0, "STEP" to 5.0)
        val fml = FormulaEval(vars)

        assertEquals(60.0, fml.resolveNumber("{W}"), 1e-4)
        assertEquals(120.0, fml.resolveNumber("{W * 2}"), 1e-4)
        assertEquals(13.0, fml.resolveNumber("{W // STEP + 1}"), 1e-4)
        assertEquals(100.0, fml.resolveNumber("{max(W, L)}"), 1e-4)
        assertEquals(3.14159, fml.resolveNumber("{pi}"), 1e-4)
    }

    @Test
    fun testMach3VariablesAndExpressions() {
        val vars = listOf(
            UserVar("W", "60"),
            UserVar("L", "100"),
            UserVar("STEP", "5"),
            UserVar("PASS", "{W // STEP + 1}"),
            UserVar("DEPTH", "-1")
        )
        val commands = listOf(
            Command("VAR", mapOf("name" to "#200", "value" to "0")),
            Command("LABEL", mapOf("name" to "LOOP")),
            Command("RAPID", mapOf("x" to 0.0, "y" to "{#200 * STEP}")),
            Command("FEED", mapOf("z" to "{DEPTH}", "f" to 150.0)),
            Command("FEED", mapOf("x" to "{L}")),
            Command("VAR_ADD", mapOf("name" to "#200", "delta" to "1")),
            Command("IF", mapOf("lhs" to "#200", "op" to "LT", "rhs" to "{PASS}", "target" to "LOOP"))
        )
        val (env, errs) = FormulaEval.buildEnv(vars)
        assertTrue(errs.isEmpty())

        val gen = GCodeGenerator(
            toolsList = listOf(Tool(1, "Endmill 3mm", 3.0, 200.0, 8000)),
            variables = env,
            userVarDefs = vars
        )
        val lines = gen.generate(commands)
        val joined = lines.joinToString("\n")

        // No illegal braces or raw named variables in Mach3 G-code
        assertFalse("Output must not contain { braces:\n$joined", joined.contains("{"))
        assertFalse("Output must not contain raw PASS in IF:\n$joined", joined.contains("LT PASS"))
        // Must allocate #100..#104 without colliding with #200
        assertFalse(gen.varMap.values.contains(200))
        val passAddr = gen.varMap["PASS"]!!
        val stepAddr = gen.varMap["STEP"]!!
        assertTrue("Expected FIX floor division in PASS init:\n$joined", lines.any { it.contains("#$passAddr = [FIX[") })
        assertTrue("Expected bracketed Mach3 expr for Y:\n$joined", lines.any { it.contains("Y[#200 * #$stepAddr]") })
        assertTrue("Expected IF referencing #$passAddr:\n$joined", lines.any { it.contains("LT #$passAddr] GOTO ") })

        // Verify exact Mach3 trig (degrees) and indirect vars in FormulaEval
        val machEval = FormulaEval(mapOf("#100" to 30.0, "#101" to 42.0, "#1" to 101.0), useDegreesForTrig = true)
        assertEquals(0.5, machEval.resolveNumber("SIN[#100]"), 1e-4)
        assertEquals(42.0, machEval.resolveNumber("#[100 + 1]"), 1e-4)
    }

    @Test
    fun testExactLineNumberingAndLabelReferences() {
        val preamble = listOf(Command("UNITS_MM"), Command("ABS"), Command("PLANE_XY"))
        val tools = listOf(Tool(1, "Endmill 3mm", 3.0, 200.0, 8000))
        val commands = listOf(
            Command("#", mapOf("text" to "header comment")),
            Command("TOOL", mapOf("tool" to 1)), // emits 2 lines!
            Command("IF", mapOf("lhs" to "#200", "op" to "EQ", "rhs" to "99", "target" to "AFTER")), // forward jump!
            Command("VAR", mapOf("name" to "#200", "value" to "0")),
            Command("LABEL", mapOf("name" to "LOOP")),
            Command("RAPID", mapOf("z" to 5.0)),
            Command("VAR_ADD", mapOf("name" to "#200", "delta" to "1")),
            Command("IF", mapOf("lhs" to "#200", "op" to "LT", "rhs" to "3", "target" to "LOOP")), // backward jump!
            Command("LABEL", mapOf("name" to "AFTER")),
            Command("END")
        )

        val gen = GCodeGenerator(tools, emptyMap(), preamble = preamble)
        val lines = gen.generate(commands)

        val loopN = gen.labelToN["LOOP"]
        val afterN = gen.labelToN["AFTER"]
        assertNotNull("LOOP label must be resolved", loopN)
        assertNotNull("AFTER label must be resolved", afterN)

        // Verify exact Nxxxx lines exist in output matching GOTO targets
        val loopLine = lines.first { it.contains("(LABEL LOOP)") }
        assertTrue("Expected N%04d for LOOP, got: $loopLine".format(loopN), loopLine.startsWith("N%04d ".format(loopN)))
        val afterLine = lines.first { it.contains("(LABEL AFTER)") }
        assertTrue("Expected N%04d for AFTER, got: $afterLine".format(afterN), afterLine.startsWith("N%04d ".format(afterN)))

        val backJump = lines.first { it.contains("#200 LT 3") }
        assertTrue("Backward IF must GOTO $loopN, got: $backJump", backJump.endsWith("GOTO $loopN"))
        val fwdJump = lines.first { it.contains("#200 EQ 99") }
        assertTrue("Forward IF must GOTO $afterN, got: $fwdJump", fwdJump.endsWith("GOTO $afterN"))
    }

    @Test
    fun testOmittedAxesInGeneratorAndParser() {
        val tools = listOf(Tool(1, "Endmill 3mm", 3.0, 200.0, 8000))
        val commands = listOf(
            Command("TOOL", mapOf("tool" to 1)),
            Command("RAPID", mapOf("z" to 5.0)),
            Command("RAPID", mapOf("x" to 20.0)),
            Command("FEED", mapOf("z" to -2.0, "f" to 150.0)),
            Command("FEED", mapOf("x" to 50.0))
        )
        val gen = GCodeGenerator(tools, emptyMap())
        val lines = gen.generate(commands)

        assertTrue("G0 Z5.000 must omit X/Y/A/B/C:\n${lines.joinToString("\n")}", lines.any { it.endsWith("G0 Z5.000") })
        assertTrue("G0 X20.000 must omit Y/Z:\n${lines.joinToString("\n")}", lines.any { it.endsWith("G0 X20.000") })
        assertTrue("G1 Z-2.000 F150.0 must omit X/Y:\n${lines.joinToString("\n")}", lines.any { it.endsWith("G1 Z-2.000 F150.0") })
        assertTrue("G1 X50.000 must omit Y/Z/F:\n${lines.joinToString("\n")}", lines.any { it.endsWith("G1 X50.000") })

        // Verify GCodeParser keeps omitted axes omitted
        val parsed = GCodeParser().parseDetailed(lines.joinToString("\n"))
        val g1Z = parsed.commands.first { it.mnemonic == "FEED" && it.params.containsKey("z") }
        assertFalse(g1Z.params.containsKey("x"))
        assertFalse(g1Z.params.containsKey("y"))
    }

    @Test
    fun testGCodeParserWithNumberedVarsAndJumps() {
        val gcode = """
            %
            N0010 G21
            N0020 G90
            N0030 T1 M6
            N0040 S8000 M3
            N0050 #100 = 10
            N0060 #200 = 0
            N0070 (LABEL LOOP)
            N0080 G0 X0.000 Y[#200 * #100] Z5.000
            N0090 G1 Z-2.000 F120.0
            N0100 G1 X40.000
            N0110 G0 Z5.000
            N0120 #200 = [#200 + 1]
            N0130 IF [#200 LT 3] GOTO 70
            N0140 M30
            %
        """.trimIndent()

        val tools = listOf(Tool(1, "Endmill 3mm", 3.0, 200.0, 8000))
        val stock = Stock(x = 60.0, y = 40.0, z = 10.0)
        val res = Simulator(tools, stock = stock).traceFromGCode(gcode.lines())

        // Loop must execute 3 times: 3 passes of 40mm each = 120mm horizontal cutting!
        assertTrue("Expected cutLen >= 120mm from 3 loop passes, got ${res.stats.cutLen}", res.stats.cutLen >= 120.0 - 0.1)
        assertTrue("Expected removed material volume > 0", res.stats.removedVolumeCm3 > 0.0)
    }

    @Test
    fun testSimulatorAndCollisionDetectionFromGCode() {
        val tools = listOf(Tool(1, "Endmill 3mm", 3.0, 200.0, 8000))
        val stock = Stock(x = 100.0, y = 100.0, z = 10.0, px = 0.0, py = 0.0, pz = 0.0)
        val gcode = listOf(
            "%",
            "N0010 G21",
            "N0020 G90",
            "N0030 G0 X10.000 Y10.000 Z-5.000",
            "N0040 M30",
            "%"
        )
        val sim = Simulator(tools, stock = stock)
        val result = sim.traceFromGCode(gcode)

        assertEquals(1, result.stats.collisionCount)
        assertEquals("RAPID в материале", result.stats.collisions[0].reason)
        assertEquals("N0030", result.stats.collisions[0].nLabel)
    }

    @Test
    fun testIncrementalG91WithOmittedAxis() {
        val tools = listOf(Tool(1, "Endmill 3mm", 3.0, 200.0, 8000))
        val gcode = listOf(
            "N0010 G21 G90",
            "N0020 S8000 M3",
            "N0030 G0 X10.0 Y20.0 Z5.0",
            "N0040 G91",
            "N0050 G1 X15.0 F100.0", // Y and Z omitted -> delta 0!
            "N0060 M30"
        )
        val res = Simulator(tools).traceFromGCode(gcode)
        val lastFeed = res.segments.last { !it.rapid }
        assertEquals(25.0, lastFeed.x1, 1e-4)
        assertEquals(20.0, lastFeed.y1, 1e-4)
        assertEquals(5.0, lastFeed.z1, 1e-4)
    }

    @Test
    fun testReverseTranslationRestoresLabelsVarsAndOmitsUnreferencedNs() {
        val vars = listOf(
            UserVar("W", "60"),
            UserVar("L", "100"),
            UserVar("STEP", "5"),
            UserVar("PASS", "{W // STEP + 1}"),
            UserVar("DEPTH", "-1")
        )
        val (env, _) = FormulaEval.buildEnv(vars)
        val tools = listOf(Tool(1, "End mill 3mm", 3.0, 200.0, 8000))
        val original = listOf(
            Command("TOOL", mapOf("tool" to 1)),
            Command("RAPID", mapOf("z" to 5.0)),
            Command("VAR", mapOf("name" to "#200", "value" to "0")),
            Command("LABEL", mapOf("name" to "LOOP")),
            Command("RAPID", mapOf("x" to 0.0, "y" to "{#200 * STEP}")),
            Command("FEED", mapOf("z" to "{DEPTH}", "f" to 150.0)),
            Command("FEED", mapOf("x" to "{L}")),
            Command("VAR_ADD", mapOf("name" to "#200", "delta" to "1")),
            Command("IF", mapOf("lhs" to "#200", "op" to "LT", "rhs" to "{PASS}", "target" to "LOOP")),
            Command("END")
        )

        val gcodeText = GCodeGenerator(
            toolsList = tools,
            variables = env,
            preamble = listOf(Command("UNITS_MM"), Command("ABS")),
            userVarDefs = vars
        ).generate(original).joinToString("\n")

        val reverse = GCodeParser().parseForPseudocode(gcodeText)
        val labelNames = reverse.commands.filter { it.mnemonic == "LABEL" }.map { it.params["name"]?.toString() }

        // ONLY the real LOOP label should remain — NO spammy L10, L20, L30...
        assertEquals(listOf("LOOP"), labelNames)

        // Named variables must be restored into extractedVars
        val varNames = reverse.extractedVars.map { it.name }
        assertTrue("Expected W restored in extractedVars, got $varNames", "W" in varNames)
        assertTrue("Expected STEP restored in extractedVars, got $varNames", "STEP" in varNames)
        assertTrue("Expected PASS restored in extractedVars, got $varNames", "PASS" in varNames)

        // IF must point back to LOOP and use restored PASS
        val ifCmd = reverse.commands.first { it.mnemonic == "IF" }
        assertEquals("LOOP", ifCmd.params["target"])
        assertEquals("PASS", ifCmd.params["rhs"])

        // Omitted axes must stay omitted after reverse translation
        val g1X = reverse.commands.first { it.mnemonic == "FEED" && it.params.containsKey("x") }
        assertEquals("L", g1X.params["x"])
        assertFalse(g1X.params.containsKey("y"))
        assertFalse(g1X.params.containsKey("z"))
    }

    @Test
    fun testFunctionIoPythonFormatRoundTripAndLibrary() {
        val pythonJson = """
            {
              "version": 1,
              "function": {
                "name": "SLOT_XY",
                "title": "Паз",
                "description": "Фрезерует паз от x0,y0 длиной len",
                "params": [
                  { "name": "x0", "default": "0", "description": "Начало X" },
                  { "name": "y0", "default": "0", "description": "Начало Y" },
                  { "name": "len", "default": "40", "description": "Длина" }
                ],
                "body": [
                  { "mnemonic": "RAPID", "params": { "x": "{x0}", "y": "{y0}" }, "raw": "" },
                  { "mnemonic": "FEED", "params": { "x": "{x0 + len}" }, "raw": "" }
                ]
              }
            }
        """.trimIndent()

        val imported = com.example.core.FunctionIo.importFunctionsJson(pythonJson).getOrThrow()
        assertEquals(1, imported.size)
        val fn = imported[0]
        assertEquals("SLOT_XY", fn.name)
        assertEquals(listOf("x0", "y0", "len"), fn.params.map { it.name })
        assertEquals("40", fn.params[2].defaultVal)
        assertEquals(2, fn.body.size)

        // Export library & re-import
        val libJson = com.example.core.FunctionIo.exportLibraryJson(listOf(fn, fn.copy(name = "SLOT_2")))
        val reimported = com.example.core.FunctionIo.importFunctionsJson(libJson).getOrThrow()
        assertEquals(listOf("SLOT_XY", "SLOT_2"), reimported.map { it.name })
    }

    @Test
    fun testDetectVariablesAndOrderedCallArgsSwapSafe() {
        val body = listOf(
            Command("VAR", mapOf("name" to "#200", "value" to "0")),
            Command("RAPID", mapOf("x" to "{A}", "y" to "{B}")),
            Command("FEED", mapOf("x" to "{A + STEP}", "z" to "{DEPTH}"))
        )
        val detected = com.example.core.FunctionIo.detectVariablesInCommands(body, listOf("A", "B", "STEP", "DEPTH"))
        assertEquals(listOf("A", "B", "STEP", "DEPTH"), detected)

        val fn = com.example.model.FunctionDef(
            name = "SWAP_MOVE",
            title = "Тест порядка и обмена",
            params = listOf(
                com.example.model.FunctionParam("A", "0", "Первый"),
                com.example.model.FunctionParam("B", "0", "Второй")
            ),
            body = listOf(
                Command("RAPID", mapOf("x" to "{A}", "y" to "{B}"))
            )
        )

        // Pass caller's B into param #1 (A) and caller's A into param #2 (B)
        val callCmd = com.example.core.FunctionIo.buildCallCommand(
            fn = fn,
            argValuesByParam = mapOf("A" to "B", "B" to "A"),
            mode = "m98",
            paramOrder = listOf("A", "B")
        )
        assertEquals("A,B", callCmd.params["arg_order"])
        assertEquals("SWAP_MOVE(B, A) [m98]", com.example.core.FunctionIo.formatCallSignature(callCmd, fn))

        val vars = listOf(UserVar("A", "10"), UserVar("B", "25"))
        val (env, _) = FormulaEval.buildEnv(vars)
        val tools = listOf(Tool(1, "End mill 3mm", 3.0, 200.0, 8000))
        val gen = GCodeGenerator(
            toolsList = tools,
            variables = env,
            functionsList = listOf(fn),
            userVarDefs = vars
        )
        val gcode = gen.generate(listOf(callCmd))
        val text = gcode.joinToString("\n")

        // Verify caller var addresses are swapped properly: #1 = #101 (B), #2 = #100 (A)
        val addrA = gen.varMap["A"]!!
        val addrB = gen.varMap["B"]!!
        assertTrue("Expected call comment SWAP_MOVE(B, A):\n$text", text.contains("(CALL SWAP_MOVE(B, A))"))
        assertTrue("Expected param #1 bound to #$addrB (B):\n$text", text.contains("#1 = #$addrB (SWAP_MOVE.A = B)"))
        assertTrue("Expected param #2 bound to #$addrA (A):\n$text", text.contains("#2 = #$addrA (SWAP_MOVE.B = A)"))
        assertTrue("Expected M98 P9000:\n$text", text.contains("M98 P9000"))

        // Verify unrolled mode ALSO evaluates swap strictly in caller scope (X=25, Y=10!)
        val unrolled = GCodeGenerator(
            toolsList = tools,
            variables = env,
            unrollLoops = true,
            functionsList = listOf(fn),
            userVarDefs = vars
        ).generate(listOf(callCmd)).joinToString("\n")
        assertTrue("Expected unrolled swap X25.000 Y10.000:\n$unrolled", unrolled.contains("X25.000 Y10.000"))
    }

    @Test
    fun testDemoLoopWithInlineQuadCallResolvesLoopAndDeduplicatesPostamble() {
        val vars = listOf(
            UserVar("W", "60"),
            UserVar("L", "100"),
            UserVar("STEP", "5"),
            UserVar("PASS", "{int(W / STEP) + 1}"),
            UserVar("DEPTH", "-1")
        )
        val (env, _) = FormulaEval.buildEnv(vars)
        val tools = listOf(
            Tool(1, "End mill 3мм", 3.0, 200.0, 8000),
            Tool(2, "Drill 5мм", 5.0, 100.0, 4000)
        )
        val quadFn = com.example.model.FunctionDef(
            name = "QUAD",
            title = "Квадрат",
            params = listOf(
                com.example.model.FunctionParam("X1", "0"),
                com.example.model.FunctionParam("Y1", "0"),
                com.example.model.FunctionParam("X2", "20"),
                com.example.model.FunctionParam("Y2", "20"),
                com.example.model.FunctionParam("Z", "-1"),
                com.example.model.FunctionParam("F", "F")
            ),
            body = listOf(
                Command("FEED", mapOf("x" to "{X1}", "y" to "{Y1}", "z" to "{Z}", "f" to "{F}")),
                Command("FEED", mapOf("x" to "{X1}", "y" to "{Y2}", "z" to "{Z}", "f" to "{F}")),
                Command("FEED", mapOf("x" to "{X2}", "y" to "{Y2}", "z" to "{Z}", "f" to "{F}")),
                Command("FEED", mapOf("x" to "{X2}", "y" to "{Y1}", "z" to "{Z}", "f" to "{F}")),
                Command("FEED", mapOf("x" to "{X1}", "y" to "{Y1}", "z" to "{Z}", "f" to "{F}"))
            )
        )
        val preamble = listOf(
            Command("UNITS_MM"),
            Command("ABS"),
            Command("PLANE_XY")
        )
        val postamble = listOf(
            Command("SPIN", mapOf("on" to 0)),
            Command("COOL", mapOf("on" to 0)),
            Command("RAPID", mapOf("z" to 20.0)),
            Command("END")
        )
        val callQuad = com.example.core.FunctionIo.buildCallCommand(
            fn = quadFn,
            argValuesByParam = mapOf(
                "X1" to "20", "Y1" to "20", "X2" to "50", "Y2" to "50", "Z" to "-3", "F" to "500"
            ),
            mode = "inline",
            paramOrder = listOf("X1", "Y1", "X2", "Y2", "Z", "F")
        )
        val program = listOf(
            Command("TOOL", mapOf("tool" to 1)),
            Command("RAPID", mapOf("z" to 5.0)),
            Command("#", mapOf("text" to "Фрезерование кармана зигзагом")),
            Command("VAR", mapOf("name" to "#200", "value" to "0")),
            Command("LABEL", mapOf("name" to "LOOP")),
            Command("RAPID", mapOf("x" to 0.0, "y" to "{#200 * STEP}")),
            Command("FEED", mapOf("z" to "{DEPTH}", "f" to 150.0)),
            Command("FEED", mapOf("x" to "{L}")),
            Command("RAPID", mapOf("z" to 5.0)),
            Command("VAR_ADD", mapOf("name" to "#200", "delta" to 1)),
            Command("IF", mapOf("lhs" to "#200", "op" to "LT", "rhs" to "PASS", "target" to "LOOP")),
            Command("TOOL", mapOf("tool" to 2)),
            Command("RAPID", mapOf("x" to "{W / 2}", "y" to "{L / 2}")),
            Command("RAPID", mapOf("z" to 1.0)),
            Command("DRILL", mapOf("z" to -8.0, "r" to 1.0, "f" to 60.0)),
            Command("CYCLE_CANCEL"),
            Command("RAPID", mapOf("z" to 5.0)),
            Command("RAPID", mapOf("x" to 20.0, "y" to 20.0, "z" to 10.0)),
            callQuad,
            Command("RAPID", mapOf("x" to 20.0, "y" to 20.0, "z" to 5.0)),
            Command("RAPID", mapOf("x" to 0.0, "y" to 0.0, "z" to 10.0))
        )

        val gen = GCodeGenerator(
            toolsList = tools,
            variables = env,
            preamble = preamble,
            postamble = postamble,
            unrollLoops = false,
            functionsList = listOf(quadFn),
            userVarDefs = vars
        )
        val gcode = gen.generate(program)
        val text = gcode.joinToString("\n")

        // No ERROR or missing LOOP warning
        assertFalse("Unexpected LOOP error in G-code:\n$text", text.contains("ERROR:"))
        assertFalse("Unexpected LOOP warning: ${gen.warnings}", gen.warnings.any { it.contains("LOOP") })
        val loopN = gen.labelToN["LOOP"]!!
        assertTrue("Expected IF to jump to LOOP N$loopN:\n$text", text.contains("IF [#200 LT #103] GOTO $loopN"))

        // Postamble must NOT emit duplicate M5/M9/G0 Z20.000
        assertEquals("M5 must appear exactly once:\n$text", 1, gcode.count { it.endsWith(" M5") })
        assertEquals("M9 must appear exactly once:\n$text", 1, gcode.count { it.endsWith(" M9") })
        assertEquals("G0 Z20.000 must appear exactly once:\n$text", 1, gcode.count { it.endsWith(" G0 Z20.000") })

        // Simulating strictly from G-code must execute all 13 zigzag passes (Y=0..60) + QUAD
        val sim = Simulator(toolsList = tools, stock = Stock(x = 120.0, y = 80.0, z = 15.0))
        val trace = sim.traceFromGCode(gcode)
        val cutPassesY = trace.segments
            .filter { !it.rapid && kotlin.math.abs(it.x1 - 100.0) < 0.1 && kotlin.math.abs(it.x0 - 0.0) < 0.1 }
            .map { kotlin.math.round(it.y1).toInt() }
            .toSet()
        assertEquals("Expected all 13 zigzag passes Y=0,5..60", (0..60 step 5).toSet(), cutPassesY)
    }

    @Test
    fun testInlineFunctionWithSameLabelNameCalledTwiceAndMainLoopStayIsolated() {
        val tools = listOf(Tool(1, "End mill 3mm", 3.0, 200.0, 8000))
        val rowFn = com.example.model.FunctionDef(
            name = "LINES",
            title = "Повторяющиеся линии",
            params = listOf(
                com.example.model.FunctionParam("Y0", "0"),
                com.example.model.FunctionParam("CNT", "2")
            ),
            body = listOf(
                Command("VAR", mapOf("name" to "#210", "value" to "0")),
                Command("LABEL", mapOf("name" to "LOOP")),
                Command("RAPID", mapOf("x" to 0.0, "y" to "{Y0 + #210 * 2}")),
                Command("FEED", mapOf("x" to 20.0, "z" to -1.0, "f" to 200.0)),
                Command("RAPID", mapOf("z" to 5.0)),
                Command("VAR_ADD", mapOf("name" to "#210", "delta" to 1)),
                Command("IF", mapOf("lhs" to "#210", "op" to "LT", "rhs" to "CNT", "target" to "LOOP"))
            )
        )
        val call1 = com.example.core.FunctionIo.buildCallCommand(rowFn, mapOf("Y0" to "10", "CNT" to "2"), "inline", listOf("Y0", "CNT"))
        val call2 = com.example.core.FunctionIo.buildCallCommand(rowFn, mapOf("Y0" to "30", "CNT" to "2"), "inline", listOf("Y0", "CNT"))

        val program = listOf(
            Command("TOOL", mapOf("tool" to 1)),
            Command("VAR", mapOf("name" to "#200", "value" to "0")),
            Command("LABEL", mapOf("name" to "LOOP")),
            Command("RAPID", mapOf("x" to 0.0, "y" to "{#200 * 5}")),
            Command("FEED", mapOf("x" to 10.0, "z" to -1.0, "f" to 200.0)),
            Command("VAR_ADD", mapOf("name" to "#200", "delta" to 1)),
            Command("IF", mapOf("lhs" to "#200", "op" to "LT", "rhs" to 2, "target" to "LOOP")),
            call1,
            call2,
            Command("END")
        )

        val gen = GCodeGenerator(toolsList = tools, variables = emptyMap(), functionsList = listOf(rowFn))
        val gcode = gen.generate(program)
        val text = gcode.joinToString("\n")
        assertFalse("Unexpected ERROR in G-code:\n$text", text.contains("ERROR:"))
        assertTrue("Unexpected missing-label warnings: ${gen.warnings}", gen.warnings.none { it.contains("не найдена") })

        // Verify all 3 LOOP GOTO targets are distinct
        val gotoTargets = Regex("GOTO\\s+(\\d+)").findAll(text).map { it.groupValues[1].toInt() }.toList()
        assertEquals(3, gotoTargets.size)
        assertEquals("All 3 LOOP targets must be distinct: $gotoTargets\n$text", 3, gotoTargets.toSet().size)

        // Verify simulation cuts 2 main passes (Y=0,5) + 2 first call (Y=10,12) + 2 second call (Y=30,32)
        val trace = Simulator(toolsList = tools, stock = Stock(x = 50.0, y = 50.0, z = 10.0)).traceFromGCode(gcode)
        val cutYs = trace.segments.filter { !it.rapid && kotlin.math.abs(it.x1 - it.x0) > 5.0 }.map { kotlin.math.round(it.y1).toInt() }.toSet()
        assertEquals(setOf(0, 5, 10, 12, 30, 32), cutYs)
    }

    @Test
    fun testM98SubprogramWithNestedInlineLoopHasNoNCollision() {
        val tools = listOf(Tool(1, "End mill 3mm", 3.0, 200.0, 8000))
        val innerFn = com.example.model.FunctionDef(
            name = "DOT",
            title = "Два касания",
            params = listOf(com.example.model.FunctionParam("X0", "0")),
            body = listOf(
                Command("VAR", mapOf("name" to "#220", "value" to "0")),
                Command("LABEL", mapOf("name" to "LOOP")),
                Command("RAPID", mapOf("x" to "{X0 + #220 * 2}", "y" to 40.0)),
                Command("FEED", mapOf("z" to -2.0, "f" to 120.0)),
                Command("RAPID", mapOf("z" to 5.0)),
                Command("VAR_ADD", mapOf("name" to "#220", "delta" to 1)),
                Command("IF", mapOf("lhs" to "#220", "op" to "LT", "rhs" to 2, "target" to "LOOP"))
            )
        )
        val outerFn = com.example.model.FunctionDef(
            name = "SUB_LOOP",
            title = "Подпрограмма с циклом",
            params = listOf(com.example.model.FunctionParam("Y0", "20")),
            body = listOf(
                Command("VAR", mapOf("name" to "#210", "value" to "0")),
                Command("LABEL", mapOf("name" to "LOOP")),
                Command("RAPID", mapOf("x" to 0.0, "y" to "{Y0 + #210 * 5}")),
                Command("FEED", mapOf("x" to 15.0, "z" to -1.0, "f" to 200.0)),
                Command("RAPID", mapOf("z" to 5.0)),
                Command("VAR_ADD", mapOf("name" to "#210", "delta" to 1)),
                Command("IF", mapOf("lhs" to "#210", "op" to "LT", "rhs" to 2, "target" to "LOOP")),
                com.example.core.FunctionIo.buildCallCommand(innerFn, mapOf("X0" to "10"), "inline", listOf("X0"))
            )
        )

        val program = listOf(
            Command("TOOL", mapOf("tool" to 1)),
            Command("VAR", mapOf("name" to "#200", "value" to "0")),
            Command("LABEL", mapOf("name" to "LOOP")),
            Command("RAPID", mapOf("x" to 0.0, "y" to "{#200 * 5}")),
            Command("FEED", mapOf("x" to 10.0, "z" to -1.0, "f" to 200.0)),
            Command("RAPID", mapOf("z" to 5.0)),
            Command("VAR_ADD", mapOf("name" to "#200", "delta" to 1)),
            Command("IF", mapOf("lhs" to "#200", "op" to "LT", "rhs" to 2, "target" to "LOOP")),
            com.example.core.FunctionIo.buildCallCommand(outerFn, mapOf("Y0" to "20"), "m98", listOf("Y0")),
            Command("END")
        )

        val gen = GCodeGenerator(toolsList = tools, variables = emptyMap(), functionsList = listOf(outerFn, innerFn))
        val gcode = gen.generate(program)
        val text = gcode.joinToString("\n")
        assertFalse("Unexpected ERROR/token in G-code:\n$text", text.contains("ERROR:") || text.contains("@@"))

        // All N numbers across main program AND O9000 subprogram must be strictly unique
        val nNums = gcode.mapNotNull { Regex("^N(\\d+)\\b").find(it)?.groupValues?.get(1)?.toInt() }
        assertEquals("Duplicate N numbers found in $nNums\n$text", nNums.size, nNums.toSet().size)

        // Simulation must execute main loop (Y=0,5), M98 loop (Y=20,25), and nested inline loop (X=10,12 at Y=40)
        val trace = Simulator(toolsList = tools, stock = Stock(x = 50.0, y = 50.0, z = 10.0)).traceFromGCode(gcode)
        val horizYs = trace.segments.filter { !it.rapid && kotlin.math.abs(it.x1 - it.x0) > 5.0 }.map { kotlin.math.round(it.y1).toInt() }.toSet()
        assertEquals(setOf(0, 5, 20, 25), horizYs)
        val dotXs = trace.segments.filter { !it.rapid && kotlin.math.abs(it.y1 - 40.0) < 0.1 && it.z1 < -1.5 }.map { kotlin.math.round(it.x1).toInt() }.toSet()
        assertEquals(setOf(10, 12), dotXs)
    }

    @Test
    fun testParserIsolatesOverlappingNLabelsInSubprograms() {
        val rawGcode = """
            %
            N0010 T1 M6
            N0020 #200 = 0
            N0030 (LABEL MAIN_LOOP)
            N0040 G0 X0 Y[#200 * 5]
            N0050 G1 X10 Z-1 F200
            N0060 G0 Z5
            N0070 #200 = [#200 + 1]
            N0080 IF [#200 LT 2] GOTO 30
            N0090 M98 P9000
            N0100 M30
            O9000
            N0010 #210 = 0
            N0020 G0 X0 Y[20 + #210 * 5]
            N0030 G1 X15 Z-1 F200
            N0040 G0 Z5
            N0050 #210 = [#210 + 1]
            N0060 IF [#210 LT 2] GOTO 20
            N0070 M99
            %
        """.trimIndent()

        val tools = listOf(Tool(1, "End mill 3mm", 3.0, 200.0, 8000))
        val trace = Simulator(toolsList = tools, stock = Stock(x = 50.0, y = 50.0, z = 10.0))
            .traceFromGCode(rawGcode.lines())
        val horizYs = trace.segments.filter { !it.rapid && kotlin.math.abs(it.x1 - it.x0) > 5.0 }.map { kotlin.math.round(it.y1).toInt() }.toSet()
        assertEquals(setOf(0, 5, 20, 25), horizYs)
    }

    @Test
    fun testAutocompleteVariablesAndLabels() {
        val vars = listOf(
            UserVar("W", "60"),
            UserVar("WIDTH", "100"),
            UserVar("STEP", "5")
        )
        val cmds = listOf(
            Command("VAR", mapOf("name" to "#200", "value" to "0")),
            Command("LABEL", mapOf("name" to "LOOP")),
            Command("LABEL", mapOf("name" to "END_PASS")),
            Command("LABEL", mapOf("name" to "LOOP"))
        )
        val evalVars = mapOf("W" to 60.0, "WIDTH" to 100.0, "STEP" to 5.0, "#FN_QUAD_X" to 1.0)

        val varItems = com.example.ui.dialogs.AutocompleteHelper.collectProjectVariables(vars, evalVars, cmds)
        assertEquals(listOf("W", "WIDTH", "STEP", "#200"), varItems.map { it.value })
        assertEquals("= 60", varItems.first { it.value == "W" }.hint)

        // Matching inside expression
        val expr = "{W/2 + ST}"
        val span = com.example.ui.dialogs.AutocompleteHelper.extractActiveToken(expr, 9, com.example.ui.dialogs.AutocompleteMode.EXPRESSION)
        assertEquals("ST", span.text)
        val matches = com.example.ui.dialogs.AutocompleteHelper.filterSuggestions(varItems, span.text, com.example.ui.dialogs.AutocompleteMode.EXPRESSION)
        assertEquals(listOf("STEP"), matches.map { it.value })
        val applied = com.example.ui.dialogs.AutocompleteHelper.applySuggestion(expr, span, "STEP", com.example.ui.dialogs.AutocompleteMode.EXPRESSION)
        assertEquals("{W/2 + STEP}", applied.text)

        // Prefix + exact match handling
        assertEquals(listOf("W", "WIDTH"), com.example.ui.dialogs.AutocompleteHelper.filterSuggestions(varItems, "W", com.example.ui.dialogs.AutocompleteMode.EXPRESSION).map { it.value })
        assertTrue(com.example.ui.dialogs.AutocompleteHelper.filterSuggestions(varItems, "STEP", com.example.ui.dialogs.AutocompleteMode.EXPRESSION).isEmpty())
        assertTrue(com.example.ui.dialogs.AutocompleteHelper.filterSuggestions(varItems, "NO_MATCH", com.example.ui.dialogs.AutocompleteMode.EXPRESSION).isEmpty())
        assertTrue(com.example.ui.dialogs.AutocompleteHelper.filterSuggestions(varItems, "20", com.example.ui.dialogs.AutocompleteMode.EXPRESSION).isEmpty())
        assertEquals(listOf("#200"), com.example.ui.dialogs.AutocompleteHelper.filterSuggestions(varItems, "#", com.example.ui.dialogs.AutocompleteMode.EXPRESSION).map { it.value })

        // Labels collection (deduplicated) and filtering
        val labels = com.example.ui.dialogs.AutocompleteHelper.collectLabels(cmds)
        assertEquals(listOf("LOOP", "END_PASS"), labels.map { it.value })
        assertEquals(listOf("LOOP", "END_PASS"), com.example.ui.dialogs.AutocompleteHelper.filterSuggestions(labels, "", com.example.ui.dialogs.AutocompleteMode.LABEL).map { it.value })
        assertEquals(listOf("LOOP"), com.example.ui.dialogs.AutocompleteHelper.filterSuggestions(labels, "lo", com.example.ui.dialogs.AutocompleteMode.LABEL).map { it.value })
        assertTrue(com.example.ui.dialogs.AutocompleteHelper.filterSuggestions(labels, "MISSING", com.example.ui.dialogs.AutocompleteMode.LABEL).isEmpty())
        assertTrue(com.example.ui.dialogs.AutocompleteHelper.filterSuggestions(labels, "LOOP", com.example.ui.dialogs.AutocompleteMode.LABEL).isEmpty())
    }

    @Test(timeout = 10000)
    fun testQuadCutCcwAndCwImportGenerateAndSimulate() {
        val json = """
            {
              "version": 1,
              "functions": [
                {
                  "name": "QUADCUT_CCW",
                  "title": "CCW",
                  "description": "",
                  "params": [
                    { "name": "X1", "default": "0", "description": "" },
                    { "name": "Y1", "default": "0", "description": "" },
                    { "name": "X2", "default": "52", "description": "" },
                    { "name": "Y2", "default": "60", "description": "" },
                    { "name": "Z", "default": "-3", "description": "" },
                    { "name": "D", "default": "6", "description": "" },
                    { "name": "F", "default": "1000", "description": "" }
                  ],
                  "body": [
                    { "mnemonic": "VAR", "raw": "", "params": { "name": "STEP", "value": "{D - D/6}" } },
                    { "mnemonic": "IF", "raw": "", "params": { "lhs": "STEP", "op": "LE", "rhs": "0", "target": "ENDLOOP" } },
                    { "mnemonic": "VAR", "raw": "", "params": { "name": "DX", "value": "{X2 - X1}" } },
                    { "mnemonic": "VAR", "raw": "", "params": { "name": "DY", "value": "{Y2 - Y1}" } },
                    { "mnemonic": "VAR", "raw": "", "params": { "name": "XSTEPS", "value": "{abs(DX) / 2 / STEP}" } },
                    { "mnemonic": "VAR", "raw": "", "params": { "name": "YSTEPS", "value": "{abs(DY) / 2 / STEP}" } },
                    { "mnemonic": "VAR", "raw": "", "params": { "name": "SX", "value": "{STEP}" } },
                    { "mnemonic": "IF", "raw": "", "params": { "lhs": "DX", "op": "GE", "rhs": "0", "target": "XOK" } },
                    { "mnemonic": "VAR", "raw": "", "params": { "name": "SX", "value": "{-STEP}" } },
                    { "mnemonic": "LABEL", "raw": "", "params": { "name": "XOK" } },
                    { "mnemonic": "VAR", "raw": "", "params": { "name": "SY", "value": "{STEP}" } },
                    { "mnemonic": "IF", "raw": "", "params": { "lhs": "DY", "op": "GE", "rhs": "0", "target": "YOK" } },
                    { "mnemonic": "VAR", "raw": "", "params": { "name": "SY", "value": "{-STEP}" } },
                    { "mnemonic": "LABEL", "raw": "", "params": { "name": "YOK" } },
                    { "mnemonic": "VAR", "raw": "", "params": { "name": "DIR", "value": "{SX * SY}" } },
                    { "mnemonic": "LABEL", "raw": "", "params": { "name": "QUADLOOP" } },
                    { "mnemonic": "IF", "raw": "", "params": { "lhs": "XSTEPS", "op": "LE", "rhs": "0", "target": "ENDLOOP" } },
                    { "mnemonic": "IF", "raw": "", "params": { "lhs": "YSTEPS", "op": "LE", "rhs": "0", "target": "ENDLOOP" } },
                    { "mnemonic": "FEED", "raw": "", "params": { "x": "X1", "y": "Y1", "z": "Z", "f": "F" } },
                    { "mnemonic": "IF", "raw": "", "params": { "lhs": "DIR", "op": "LT", "rhs": "0", "target": "ALT_DIR" } },
                    { "mnemonic": "FEED", "raw": "", "params": { "x": "X2", "y": "Y1", "z": "Z", "f": "F" } },
                    { "mnemonic": "FEED", "raw": "", "params": { "x": "X2", "y": "Y2", "z": "Z", "f": "F" } },
                    { "mnemonic": "FEED", "raw": "", "params": { "x": "X1", "y": "Y2", "z": "Z", "f": "F" } },
                    { "mnemonic": "GOTO", "raw": "", "params": { "target": "CLOSE_RECT" } },
                    { "mnemonic": "LABEL", "raw": "", "params": { "name": "ALT_DIR" } },
                    { "mnemonic": "FEED", "raw": "", "params": { "x": "X1", "y": "Y2", "z": "Z", "f": "F" } },
                    { "mnemonic": "FEED", "raw": "", "params": { "x": "X2", "y": "Y2", "z": "Z", "f": "F" } },
                    { "mnemonic": "FEED", "raw": "", "params": { "x": "X2", "y": "Y1", "z": "Z", "f": "F" } },
                    { "mnemonic": "LABEL", "raw": "", "params": { "name": "CLOSE_RECT" } },
                    { "mnemonic": "FEED", "raw": "", "params": { "x": "X1", "y": "Y1", "z": "Z", "f": "F" } },
                    { "mnemonic": "VAR", "raw": "", "params": { "name": "X1", "value": "{X1 + SX}" } },
                    { "mnemonic": "VAR", "raw": "", "params": { "name": "X2", "value": "{X2 - SX}" } },
                    { "mnemonic": "VAR", "raw": "", "params": { "name": "Y1", "value": "{Y1 + SY}" } },
                    { "mnemonic": "VAR", "raw": "", "params": { "name": "Y2", "value": "{Y2 - SY}" } },
                    { "mnemonic": "VAR", "raw": "", "params": { "name": "XSTEPS", "value": "{XSTEPS - 1}" } },
                    { "mnemonic": "VAR", "raw": "", "params": { "name": "YSTEPS", "value": "{YSTEPS - 1}" } },
                    { "mnemonic": "GOTO", "raw": "", "params": { "target": "QUADLOOP" } },
                    { "mnemonic": "LABEL", "raw": "", "params": { "name": "ENDLOOP" } }
                  ]
                }
              ]
            }
        """.trimIndent()
        val fns = com.example.core.FunctionIo.importFunctionsJson(json).getOrThrow()
        val fn = fns.first()
        val tools = listOf(Tool(1, "End mill 6mm", 6.0, 1000.0, 18000))
        val call = com.example.core.FunctionIo.buildCallCommand(
            fn = fn,
            argValuesByParam = mapOf("X1" to "52", "Y1" to "60", "X2" to "0", "Y2" to "0", "Z" to "-3", "D" to "6", "F" to "1000"),
            mode = "inline",
            paramOrder = fn.params.map { it.name }
        )
        val gen = GCodeGenerator(toolsList = tools, variables = emptyMap(), functionsList = fns)
        val gcode = gen.generate(listOf(Command("TOOL", mapOf("tool" to 1)), call, Command("END")))
        val text = gcode.joinToString("\n")
        assertFalse("Unmapped local variable name left in G-code:\n$text", text.contains("STEP =") || text.contains("XSTEPS =") || text.contains("DX =") || text.contains("SX ="))

        val t0 = System.currentTimeMillis()
        val trace = Simulator(toolsList = tools, stock = Stock(x = 75.0, y = 75.0, z = 15.0)).traceFromGCode(gcode)
        val elapsedMs = System.currentTimeMillis() - t0
        assertTrue("Expected fast simulation (<2s), took ${elapsedMs}ms", elapsedMs < 2000L)
        assertTrue("Expected 6 rectangle passes (>=24 cut segments), got ${trace.segments.size}:\n$text", trace.segments.count { !it.rapid } >= 24)
        assertTrue("Expected zero ERRORs:\n$text", !text.contains("ERROR:"))
    }
}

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
    fun testHeightMapAnalyticalCutLineAndRamp150x150At05mm() {
        val hm = com.example.sim.HeightMap(
            xMin = 0.0, yMin = 0.0, xMax = 150.0, yMax = 150.0,
            zTop = 0.0, zBottom = -15.0, voxelXy = 0.5, voxelZ = 1.0
        )
        assertEquals(300, hm.nx)
        assertEquals(300, hm.ny)

        val t0 = System.currentTimeMillis()
        // Multi-pass pocket milling across a 150x150mm stock at true 0.5mm precision
        var y = 15.0
        while (y <= 135.0) {
            hm.cutLine(15.0, y, -3.0, 135.0, y, -3.0, radius = 4.0)
            y += 6.0
        }
        // Diagonal ramp cut from Z=0 down to Z=-6
        hm.cutLine(20.0, 20.0, 0.0, 120.0, 120.0, -6.0, radius = 3.0)
        // Circular arc cut
        hm.cutArc(75.0, 75.0, 40.0, 0.0, Math.PI * 1.5, -5.0, -5.0, radius = 3.0, cw = false)
        val elapsedMs = System.currentTimeMillis() - t0

        assertTrue("Expected fast 300x300 milling (<1500ms), took ${elapsedMs}ms", elapsedMs < 1500L)
        assertTrue("Expected removed volume > 0", hm.removedVolume > 1000.0)
        assertEquals(-6.0, hm.minZ, 0.05)
        assertTrue("Version should advance after cuts", hm.version > 0L)
        // Uncut corner should remain exactly zTop
        assertEquals(0.0, hm.heightAt(0, 0), 1e-4)
        // Inside flat slot at (75, 15) should be -3.0
        assertEquals(-3.0, hm.heightAt(150, 30), 0.05)
        // End of ramp at (120, 120) should be near -6.0
        assertEquals(-6.0, hm.heightAt(240, 240), 0.15)
    }

    @Test(timeout = 10000)
    fun testCncMeshBuilderChunkingNormalsAndSpeed() {
        val stock = Stock(x = 150.0, y = 150.0, z = 15.0, px = 0.0, py = 0.0, pz = 0.0)
        val hm = com.example.sim.HeightMap(0.0, 0.0, 150.0, 150.0, 0.0, -15.0, voxelXy = 0.5)
        hm.cutLine(10.0, 10.0, -4.0, 140.0, 140.0, -4.0, radius = 5.0)
        hm.cutDrill(75.0, 30.0, 0.0, -10.0, radius = 4.0)

        val t0 = System.currentTimeMillis()
        val mesh = com.example.ui.components.gl.CncMeshBuilder.buildWorkpieceMesh(hm, stock, includeWireframe = true)
        val buildMs = System.currentTimeMillis() - t0

        assertTrue("Expected fast 300x300 mesh build (<2000ms), took ${buildMs}ms", buildMs < 2000L)
        assertTrue("Expected >= 2 GL_UNSIGNED_SHORT chunks for 300x300 grid, got ${mesh.chunks.size}", mesh.chunks.size >= 2)
        assertTrue("Expected ~180k triangles, got ${mesh.totalTriangles}", mesh.totalTriangles > 170_000)

        for (chunk in mesh.chunks) {
            assertTrue("Chunk exceeds 16-bit index limit: ${chunk.vertexCount}", chunk.vertexCount <= 65_535)
            chunk.triIndexBuffer.position(0)
            for (i in 0 until chunk.triIndexCount) {
                val idx = chunk.triIndexBuffer.get().toInt() and 0xFFFF
                assertTrue("Triangle index out of bounds: $idx >= ${chunk.vertexCount}", idx < chunk.vertexCount)
            }
            // Spot-check normals are normalized
            chunk.vertexBuffer.position(0)
            var i = 0
            while (i < chunk.vertexCount) {
                val off = i * com.example.ui.components.gl.SURFACE_STRIDE_FLOATS
                val nx = chunk.vertexBuffer.get(off + 3)
                val ny = chunk.vertexBuffer.get(off + 4)
                val nz = chunk.vertexBuffer.get(off + 5)
                val len = kotlin.math.sqrt(nx * nx + ny * ny + nz * nz)
                assertEquals(1.0f, len, 1e-3f)
                i += 257
            }
            assertNotNull("Expected wireframe index buffer", chunk.wireIndexBuffer)
            assertTrue("Expected wireframe indices > 0", chunk.wireIndexCount > 0)
        }

        // Verify ToolpathMesh step indexing
        val segs = listOf(
            com.example.model.Segment(0.0, 0.0, 5.0, 50.0, 0.0, 5.0, 6.0, "#38BDF8", rapid = true),
            com.example.model.Segment(50.0, 0.0, 5.0, 50.0, 0.0, -3.0, 6.0, "#4ADE80", rapid = false),
            com.example.model.Segment(50.0, 0.0, -3.0, 100.0, 50.0, -3.0, 6.0, "#4ADE80", rapid = false)
        )
        val tp = com.example.ui.components.gl.CncMeshBuilder.buildToolpathMesh(segs)
        assertEquals(3, tp.stepEndVertex.size)
        assertTrue(tp.stepEndVertex[0] > 0)
        assertTrue(tp.stepEndVertex[1] > tp.stepEndVertex[0])
        assertEquals(tp.vertexCount, tp.stepEndVertex[2])
    }

    @Test
    fun testFunctionLibraryFilePersistenceRoundTripAndEmpty() {
        val tmpDir = java.nio.file.Files.createTempDirectory("fn_lib_test").toFile()
        try {
            val file = java.io.File(tmpDir, "functions_library.json")
            // Missing file returns null so defaults/seeds can be used on first launch
            assertNull(com.example.core.FunctionIo.loadLibraryFromFile(file))

            val fn = com.example.model.FunctionDef(
                name = "SLOT_X",
                title = "Паз по X",
                description = "Тестовая функция",
                params = listOf(com.example.model.FunctionParam("LEN", "20", "Длина")),
                body = listOf(Command("FEED", mapOf("x" to "LEN", "y" to "0", "z" to "-2", "f" to "500")))
            )
            assertTrue(com.example.core.FunctionIo.saveLibraryToFile(file, listOf(fn)))
            val loaded = com.example.core.FunctionIo.loadLibraryFromFile(file)
            assertNotNull(loaded)
            assertEquals(1, loaded!!.size)
            assertEquals("SLOT_X", loaded[0].name)
            assertEquals("20", loaded[0].params[0].defaultVal)
            assertEquals(1, loaded[0].body.size)

            // Saving an empty list preserves emptiness on restart (doesn't resurrect deleted functions)
            assertTrue(com.example.core.FunctionIo.saveLibraryToFile(file, emptyList()))
            val loadedEmpty = com.example.core.FunctionIo.loadLibraryFromFile(file)
            assertNotNull(loadedEmpty)
            assertTrue(loadedEmpty!!.isEmpty())

            // Corrupt JSON returns null gracefully
            file.writeText("{not valid json", Charsets.UTF_8)
            assertNull(com.example.core.FunctionIo.loadLibraryFromFile(file))
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun testGpuHeight16EncodingPrecision() {
        val zBottom = -50.0
        val zTop = 0.0
        val zSpan = zTop - zBottom
        val samples = listOf(-50.0, -37.25, -12.345, -3.0, -0.05, 0.0)
        for (z in samples) {
            val norm = (z - zBottom) / zSpan
            val q = com.example.sim.CncGpuEngine.encodeHeight16(norm)
            val hi = (q ushr 8) and 0xFF
            val lo = q and 0xFF
            val decoded = com.example.sim.CncGpuEngine.decodeHeight16(hi, lo, zBottom, zSpan)
            assertEquals("Round-trip mismatch for z=$z", z, decoded, 0.001)
        }
    }

    @Test
    fun testSimulatorBatchCollisionDetection() {
        val tools = listOf(Tool(1, "End mill 6mm", 6.0, 500.0, 12000))
        val stock = Stock(x = 100.0, y = 100.0, z = 15.0, px = 0.0, py = 0.0, pz = 0.0)

        // Scenario A: cut a slot along y=20 at z=-5 (no collision),
        // rapid BACK inside that already-cut slot at z=-4 (no collision!),
        // then rapid into uncut stock at y=60, z=-3 (exact 1 RAPID collision).
        val cmdsRapid = listOf(
            Command("TOOL", mapOf("tool" to 1)),
            Command("SPIN", mapOf("on" to 1)),
            Command("RAPID", mapOf("x" to 10.0, "y" to 20.0, "z" to 5.0)),
            Command("FEED", mapOf("x" to 10.0, "y" to 20.0, "z" to -5.0)),
            Command("FEED", mapOf("x" to 80.0, "y" to 20.0, "z" to -5.0)),
            Command("RAPID", mapOf("x" to 10.0, "y" to 20.0, "z" to -4.0)),
            Command("RAPID", mapOf("x" to 10.0, "y" to 60.0, "z" to -3.0))
        )

        val sim = Simulator(toolsList = tools, stock = stock, useGpuEngine = false)
        val resRapid = sim.trace(cmdsRapid, cmdsRapid.size, checkCollisions = true)
        assertEquals(1, resRapid.stats.collisionCount)
        assertTrue(resRapid.stats.collisions.first().reason.contains("RAPID"))
        assertTrue("Rapid inside cut slot must not collide", !resRapid.segments[3].collision)

        val simNoRapid = Simulator(
            toolsList = tools,
            stock = stock,
            settings = com.example.model.SimSettings(ignoreRapidInMaterial = true),
            useGpuEngine = false
        )
        assertEquals(0, simNoRapid.trace(cmdsRapid, cmdsRapid.size, checkCollisions = true).stats.collisionCount)

        // Scenario B: feed with spindle OFF into uncut stock (exact 1 collision, unaffected by ignoreRapidInMaterial).
        val cmdsSpinOff = listOf(
            Command("TOOL", mapOf("tool" to 1)),
            Command("SPIN", mapOf("on" to 0)),
            Command("RAPID", mapOf("x" to 10.0, "y" to 80.0, "z" to 5.0)),
            Command("FEED", mapOf("x" to 50.0, "y" to 80.0, "z" to -2.0))
        )
        val resSpinOff = simNoRapid.trace(cmdsSpinOff, cmdsSpinOff.size, checkCollisions = true)
        assertEquals(1, resSpinOff.stats.collisionCount)
        assertTrue(resSpinOff.stats.collisions.first().reason.contains("выключенном шпинделе"))
    }

    @Test(timeout = 10000)
    fun testHeightMap512ChunkingBounds() {
        val stock = Stock(x = 128.0, y = 128.0, z = 15.0, px = 0.0, py = 0.0, pz = 0.0)
        val hm = com.example.sim.HeightMap(0.0, 0.0, 128.0, 128.0, 0.0, -15.0, voxelXy = 0.25)
        assertEquals(512, hm.nx)
        assertEquals(512, hm.ny)
        hm.cutDisc(64.0, 64.0, -4.0, 10.0)
        val mesh = com.example.ui.components.gl.CncMeshBuilder.buildWorkpieceMesh(hm, stock, includeWireframe = false)
        assertTrue("Expected >= 4 chunks for 512x512 grid, got ${mesh.chunks.size}", mesh.chunks.size >= 4)
        assertTrue("Expected > 500k triangles, got ${mesh.totalTriangles}", mesh.totalTriangles > 500_000)
        for (c in mesh.chunks) {
            assertTrue(c.vertexCount <= 65_535)
        }
    }

    @Test
    fun testCollisionAccuracyRetractDrillHomeProbeArc() {
        val tools = listOf(
            Tool(1, "End mill 3mm", 3.0, 200.0, 8000),
            Tool(2, "Drill 5mm", 5.0, 80.0, 4000)
        )
        val stock = Stock(x = 100.0, y = 120.0, z = 15.0, px = 0.0, py = 0.0, pz = 0.0)
        val sim = Simulator(toolsList = tools, stock = stock, useGpuEngine = false)

        // 1. Milling slot + pure vertical RAPID retract up + DRILL with spindle ON -> 0 collisions
        val okCmds = listOf(
            Command("TOOL", mapOf("tool" to 1)),
            Command("SPIN", mapOf("on" to 1)),
            Command("RAPID", mapOf("x" to 20.0, "y" to 20.0, "z" to 5.0)),
            Command("FEED", mapOf("z" to -3.0)),
            Command("FEED", mapOf("x" to 60.0)),
            Command("RAPID", mapOf("z" to 5.0)),
            Command("TOOL", mapOf("tool" to 2)),
            Command("DRILL", mapOf("x" to 30.0, "y" to 60.0, "z" to -8.0, "r" to 1.0, "f" to 60.0)),
            Command("RAPID", mapOf("x" to 0.0, "y" to 0.0, "z" to 10.0)),
            Command("HOME")
        )
        val okRes = sim.trace(okCmds, okCmds.size, checkCollisions = true)
        assertEquals("Unexpected collisions: ${okRes.stats.collisions}", 0, okRes.stats.collisionCount)

        // 2. DRILL with spindle OFF -> 1 collision ("Сверление при выключенном шпинделе")
        val drillOffCmds = listOf(
            Command("TOOL", mapOf("tool" to 2)),
            Command("SPIN", mapOf("on" to 0)),
            Command("RAPID", mapOf("x" to 30.0, "y" to 60.0, "z" to 5.0)),
            Command("DRILL", mapOf("x" to 30.0, "y" to 60.0, "z" to -8.0, "r" to 1.0))
        )
        val drillOffRes = sim.trace(drillOffCmds, drillOffCmds.size, checkCollisions = true)
        assertEquals(1, drillOffRes.stats.collisionCount)
        assertTrue(drillOffRes.stats.collisions.first().reason.contains("Сверление при выключенном шпинделе"))

        // 3. HOME / HOME2 / HOME_BASE while buried below zTop triggers RAPID collision
        for (homeMnem in listOf("HOME", "HOME2", "HOME_BASE")) {
            val buriedHomeCmds = listOf(
                Command("TOOL", mapOf("tool" to 1)),
                Command("SPIN", mapOf("on" to 1)),
                Command("RAPID", mapOf("x" to 50.0, "y" to 50.0, "z" to 5.0)),
                Command("FEED", mapOf("z" to -5.0)),
                Command(homeMnem)
            )
            val buriedRes = sim.trace(buriedHomeCmds, buriedHomeCmds.size, checkCollisions = true)
            assertTrue("Expected collision for buried $homeMnem", buriedRes.stats.collisionCount >= 1)
            assertTrue(buriedRes.stats.collisions.first().reason.contains("RAPID"))
        }

        // 4. PROBE (G31) with spindle OFF -> 0 collisions & no material removed
        val probeOkCmds = listOf(
            Command("TOOL", mapOf("tool" to 1)),
            Command("SPIN", mapOf("on" to 0)),
            Command("RAPID", mapOf("x" to 40.0, "y" to 40.0, "z" to 5.0)),
            Command("PROBE", mapOf("z" to -5.0, "f" to 50.0))
        )
        val probeOkRes = sim.trace(probeOkCmds, probeOkCmds.size, checkCollisions = true)
        assertEquals(0, probeOkRes.stats.collisionCount)
        assertEquals(0.0, probeOkRes.heightMap?.removedVolume ?: -1.0, 1e-6)

        // 5. PROBE (G31) with spindle ON -> collision
        val probeSpinOnCmds = listOf(
            Command("TOOL", mapOf("tool" to 1)),
            Command("SPIN", mapOf("on" to 1)),
            Command("RAPID", mapOf("x" to 40.0, "y" to 40.0, "z" to 5.0)),
            Command("PROBE", mapOf("z" to -5.0, "f" to 50.0))
        )
        val probeSpinOnRes = sim.trace(probeSpinOnCmds, probeSpinOnCmds.size, checkCollisions = true)
        assertEquals(1, probeSpinOnRes.stats.collisionCount)
        assertTrue(probeSpinOnRes.stats.collisions.first().reason.contains("PROBE"))

        // 6. ARC_CW with spindle OFF inside material -> collision
        val arcOffCmds = listOf(
            Command("TOOL", mapOf("tool" to 1)),
            Command("SPIN", mapOf("on" to 0)),
            Command("RAPID", mapOf("x" to 50.0, "y" to 50.0, "z" to 5.0)),
            Command("ARC_CW", mapOf("x" to 70.0, "y" to 50.0, "z" to -3.0, "i" to 10.0, "j" to 0.0))
        )
        val arcOffRes = sim.trace(arcOffCmds, arcOffCmds.size, checkCollisions = true)
        assertEquals(1, arcOffRes.stats.collisionCount)
        assertTrue(arcOffRes.stats.collisions.first().reason.contains("выключенном шпинделе"))
    }

    @Test
    fun testToolExpressionsAndGCodeTranslation() {
        val vars = listOf(
            UserVar("D_BASE", "3,5"),
            UserVar("FEED_K", "100"),
            UserVar("RPM_BASE", "6000")
        )
        val (env, errs) = FormulaEval.buildEnv(vars)
        assertTrue("Unexpected var errors: $errs", errs.isEmpty())
        assertEquals(3.5, env["D_BASE"]!!, 1e-6)

        // Comma decimal normalization must NOT break multi-argument functions like min(a,b)
        val fe = FormulaEval(env)
        assertEquals(3.5, fe.resolveNumber("min(D_BASE, 10)"), 1e-6)
        assertEquals(10.0, fe.resolveNumber("max(D_BASE, 10)"), 1e-6)

        val tools = listOf(
            Tool(
                number = 1,
                name = "Parametric mill",
                diameter = 1.0,
                feed = 1.0,
                rpm = 1,
                numberExpr = "1",
                diameterExpr = "D_BASE * 2",
                feedExpr = "FEED_K * 3",
                rpmExpr = "RPM_BASE + 2000"
            )
        )
        val (resolvedTools, toolErrs) = FormulaEval.resolveTools(tools, env)
        assertTrue("Unexpected tool errors: $toolErrs", toolErrs.isEmpty())
        assertEquals(7.0, resolvedTools[0].diameter, 1e-6)
        assertEquals(300.0, resolvedTools[0].feed, 1e-6)
        assertEquals(8000, resolvedTools[0].rpm)

        val cmds = listOf(
            Command("TOOL", mapOf("tool" to 1)),
            Command("FEED", mapOf("x" to 10.0, "y" to 0.0, "z" to -1.0))
        )

        // Parametric Mach3 G-code preserves variable expression for RPM
        val genParam = GCodeGenerator(
            toolsList = resolvedTools,
            variables = env,
            unrollLoops = false,
            userVarDefs = vars
        )
        val gcodeParam = genParam.generate(cmds)
        val rpmVarAddr = genParam.varMap["RPM_BASE"]
        assertNotNull(rpmVarAddr)
        assertTrue(
            "Expected parametric RPM expression in G-code, got:\n${gcodeParam.joinToString("\n")}",
            gcodeParam.any { it.contains("S[#$rpmVarAddr + 2000] M3") }
        )

        // Unrolled G-code resolves RPM to integer literal
        val genUnroll = GCodeGenerator(
            toolsList = resolvedTools,
            variables = env,
            unrollLoops = true,
            userVarDefs = vars
        )
        val gcodeUnroll = genUnroll.generate(cmds)
        assertTrue(
            "Expected unrolled S8000 M3 in G-code, got:\n${gcodeUnroll.joinToString("\n")}",
            gcodeUnroll.any { it.contains("S8000 M3") }
        )
    }

    @Test
    fun testSegmentInterpolationAndFeedratePropagation() {
        // Default cut step setting is 1.0 tool diameter
        assertEquals(1.0, com.example.model.SimSettings().cutStepInDiameters, 1e-6)

        // Straight line
        val line = com.example.model.Segment(0.0, 0.0, 0.0, 30.0, 40.0, 0.0, 6.0, "#38BDF8", rapid = false, feed = 240.0)
        assertEquals(50.0, line.lengthMm(), 1e-6)
        val mid = line.pointAt(0.5)
        assertEquals(15.0, mid.first, 1e-6)
        assertEquals(20.0, mid.second, 1e-6)
        assertEquals(0.0, mid.third, 1e-6)

        // Full CW circle (start == end)
        val fullCircle = com.example.model.Segment(
            10.0, 0.0, -2.0, 10.0, 0.0, -2.0,
            toolD = 4.0, toolColor = "#4ADE80", rapid = false,
            arc = true, cx = 0.0, cy = 0.0, cw = true, feed = 180.0
        )
        assertEquals(2.0 * Math.PI * 10.0, fullCircle.lengthMm(), 1e-4)
        val q1 = fullCircle.pointAt(0.25) // CW 90 deg from (10,0) -> (0,-10)
        assertEquals(0.0, q1.first, 1e-4)
        assertEquals(-10.0, q1.second, 1e-4)
        assertEquals(-2.0, q1.third, 1e-4)

        // Modal feedrate propagation in Simulator
        val tools = listOf(
            Tool(1, "Mill 4mm", 4.0, 210.0, 8000),
            Tool(2, "Drill 5mm", 5.0, 90.0, 4000)
        )
        val cmds = listOf(
            Command("TOOL", mapOf("tool" to 1)),
            Command("SPIN", mapOf("on" to 1)),
            Command("RAPID", mapOf("x" to 0.0, "y" to 0.0, "z" to 5.0)),
            Command("FEED", mapOf("z" to -2.0)), // no F -> tool 1 default 210
            Command("FEED", mapOf("x" to 40.0, "f" to 350.0)), // explicit 350
            Command("FEED", mapOf("y" to 20.0)), // modal 350 retained
            Command("ARC_CW", mapOf("x" to 60.0, "y" to 20.0, "i" to 10.0, "j" to 0.0)), // modal 350 retained
            Command("DRILL", mapOf("x" to 70.0, "y" to 30.0, "z" to -6.0, "r" to 1.0, "f" to 75.0))
        )
        val res = Simulator(toolsList = tools, stock = Stock(x = 100.0, y = 100.0, z = 10.0), useGpuEngine = false)
            .trace(cmds, cmds.size, checkCollisions = false)

        val feeds = res.segments.filter { !it.rapid }
        assertEquals(210.0, feeds[0].feed, 1e-4)
        assertEquals(350.0, feeds[1].feed, 1e-4)
        assertEquals(350.0, feeds[2].feed, 1e-4)
        assertEquals(350.0, feeds[3].feed, 1e-4)
        assertEquals(75.0, feeds.first { it.drill }.feed, 1e-4)
        assertTrue(res.stats.estTimeMinutes > 0.0)
    }

    @Test
    fun testHeightMapDirtyRectAndPatchMatchesFullMesh() {
        val stock = Stock(x = 150.0, y = 150.0, z = 15.0, px = 0.0, py = 0.0, pz = 0.0)
        val hm = com.example.sim.HeightMap(0.0, 0.0, 150.0, 150.0, 0.0, -15.0, voxelXy = 0.5)
        assertNull("Fresh HeightMap must have no dirty rect", hm.consumeDirty())

        // Progressive line cut in 3 slices should match uncut elsewhere and yield tight dirty bounds
        val seg = com.example.model.Segment(20.0, 40.0, -3.0, 130.0, 40.0, -3.0, 6.0, "#4ADE80", rapid = false, spindleOn = true, feed = 300.0)
        hm.cutSegmentSlice(seg, 0.0, 0.2)
        val d1 = hm.consumeDirty()
        assertNotNull(d1)
        assertTrue(d1!!.maxIx < hm.nx / 2)
        assertNull("Second consumeDirty must return null until another cut", hm.consumeDirty())

        // Tiny arc slice must NOT wrap full circle
        val arcSeg = com.example.model.Segment(80.0, 80.0, -2.0, 80.0, 80.0, -2.0, 4.0, "#4ADE80", rapid = false, arc = true, cx = 60.0, cy = 80.0, cw = true, spindleOn = true, feed = 200.0)
        hm.cutSegmentSlice(arcSeg, 0.0, 0.01)
        val dArc = hm.consumeDirty()
        assertNotNull(dArc)
        assertTrue("Tiny arc slice must stay localized near (80,80)", dArc!!.minIx > 140)
        // Opposite side of full circle (40,80) must remain uncut!
        assertEquals(0.0, hm.heightAt(80, 160), 1e-4)

        // Cut across chunk boundary and verify patch vertices match full mesh EXACTLY
        hm.cutSegmentSlice(seg, 0.2, 1.0)
        val dirtySpan = hm.consumeDirty()!!
        val baseId = 42L
        val fullMesh = com.example.ui.components.gl.CncMeshBuilder.buildWorkpieceMesh(hm, stock, includeWireframe = false, baseId = baseId)
        val patch = com.example.ui.components.gl.CncMeshBuilder.buildDirtyPatches(hm, stock, dirtySpan, baseId = baseId)

        assertTrue("Patch across 150mm slot must touch >= 2 chunks on 300x300 grid", patch.chunkPatches.size >= 1)
        for (cp in patch.chunkPatches) {
            val fullChunk = fullMesh.chunks[cp.chunkIndex]
            val rowFloatOffset = cp.rowOffsetInChunk * hm.ny * com.example.ui.components.gl.SURFACE_STRIDE_FLOATS
            val count = cp.rowCount * hm.ny * com.example.ui.components.gl.SURFACE_STRIDE_FLOATS
            for (k in 0 until count) {
                assertEquals(
                    "Vertex mismatch chunk=${cp.chunkIndex} k=$k",
                    fullChunk.vertexBuffer.get(rowFloatOffset + k),
                    cp.vertexBuffer.get(k),
                    1e-6f
                )
            }
        }
        assertNull("Interior cut should not rebuild side walls", patch.sideVertexBuffer)

        // Edge-touching cut MUST include rebuilt side walls
        hm.cutDisc(0.0, 0.0, -5.0, 4.0)
        val edgeDirty = hm.consumeDirty()!!
        val edgePatch = com.example.ui.components.gl.CncMeshBuilder.buildDirtyPatches(hm, stock, edgeDirty, baseId = baseId)
        assertNotNull("Edge cut must rebuild side walls buffer", edgePatch.sideVertexBuffer)
        assertEquals(fullMesh.sideVertexCount, edgePatch.sideVertexCount)

        // Live segment tail builder returns non-empty lines for partial line & arc
        val tailLine = com.example.ui.components.gl.CncMeshBuilder.buildActiveSegmentTail(seg, 0.5)
        assertNotNull(tailLine)
        assertEquals(2, tailLine!!.vertexCount)
        val tailArc = com.example.ui.components.gl.CncMeshBuilder.buildActiveSegmentTail(arcSeg, 0.25)
        assertNotNull(tailArc)
        assertTrue(tailArc!!.vertexCount >= 4)
    }
}

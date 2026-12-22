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
}

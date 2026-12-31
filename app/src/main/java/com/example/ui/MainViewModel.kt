package com.example.ui

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.CommandsDef
import com.example.core.FormulaEval
import com.example.core.FunctionIo
import com.example.core.GCodeGenerator
import com.example.core.GCodeParser
import com.example.model.*
import com.example.sim.Simulator
import com.example.ui.components.gl.CncMeshBuilder
import com.example.ui.components.gl.CncPlaybackBridge
import com.example.ui.components.gl.CutterPose
import com.example.ui.components.gl.LiveCutterHud
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class MainViewModel(application: Application) : AndroidViewModel(application) {

    // Main program state
    val tools = MutableStateFlow<List<Tool>>(listOf(
        Tool(1, "End mill 3мм", 3.0, 200.0, 8000, "#38BDF8"),
        Tool(2, "Drill 5мм", 5.0, 80.0, 4000, "#F59E0B")
    ))

    val variables = MutableStateFlow<List<UserVar>>(listOf(
        UserVar("W", "60"),
        UserVar("L", "100"),
        UserVar("STEP", "5"),
        UserVar("PASS", "{W//STEP + 1}"),
        UserVar("DEPTH", "-1")
    ))

    val stock = MutableStateFlow(
        Stock(mode = "box", x = 100.0, y = 120.0, z = 15.0, px = 0.0, py = 0.0, pz = 0.0, color = "#7080B0", visible = true)
    )

    val commands = MutableStateFlow<List<Command>>(emptyList())

    val functions = MutableStateFlow<List<FunctionDef>>(CommandsDef.buildSeedFunctions())

    val preamble = MutableStateFlow<List<Command>>(defaultPreambleCommands())

    val postamble = MutableStateFlow<List<Command>>(defaultPostambleCommands())

    val settings = MutableStateFlow(SimSettings())

    val gcodeLines = MutableStateFlow<List<String>>(emptyList())
    val simulationSegments = MutableStateFlow<List<Segment>>(emptyList())
    val simulationBounds = MutableStateFlow(Bounds3D())
    val simulationStats = MutableStateFlow(SimulationStats())
    val collisionIndices = MutableStateFlow<Set<Int>>(emptySet())
    val evaluatedVars = MutableStateFlow<Map<String, Double>>(emptyMap())
    val heightMap = MutableStateFlow<com.example.sim.HeightMap?>(null)

    // Translation state (no auto-translation during editing)
    val isGCodeOutdated = MutableStateFlow(false)
    val translationWarnings = MutableStateFlow<List<String>>(emptyList())
    val varAddressMap = MutableStateFlow<Map<String, Int>>(emptyMap())
    val labelToNMap = MutableStateFlow<Map<String, Int>>(emptyMap())
    val highlightedGLineIndices = MutableStateFlow<Set<Int>>(emptySet())
    val lastTranslateTimestamp = MutableStateFlow(0L)
    val currentProjectName = MutableStateFlow("demo_project.gcp")

    // Function editing mode (when a function's body is loaded into the main pseudocode editor)
    val editingFunctionName = MutableStateFlow<String?>(null)
    private var savedMainCommandsBackup: List<Command>? = null
    private var savedMainSelectedIndex: Int = 0

    // Range selection state for converting a block of pseudocode lines into a function
    val isRangeSelectMode = MutableStateFlow(false)
    val selectedRange = MutableStateFlow<IntRange?>(null)
    private var rangeAnchorIndex: Int? = null

    // Selection & Playback
    val selectedCommandIndex = MutableStateFlow(0)
    val currentStepIndex = MutableStateFlow(0)
    val currentStepT = MutableStateFlow(1.0)
    val isPlaying = MutableStateFlow(false)
    val speedMultiplier = MutableStateFlow(1.0f)
    val liveCutterHud = MutableStateFlow<LiveCutterHud?>(null)
    val playbackBridge = CncPlaybackBridge()

    private var lastGlineToCmd: Map<Int, Int> = emptyMap()
    private var lastCmdToGLines: Map<Int, List<Int>> = emptyMap()
    private var fullHeightMap: com.example.sim.HeightMap? = null
    private var incrementalHeightMap: com.example.sim.HeightMap? = null
    private var publishHmA: com.example.sim.HeightMap? = null
    private var publishHmB: com.example.sim.HeightMap? = null
    private var publishUseA: Boolean = true
    private var lastPublishedHmVersion: Long = -1L
    private var incrementalStep: Int = -1
    private var incrementalStepT: Double = 1.0
    private var incrementalCutT: Double = 1.0
    private var incrementalSegsRef: List<Segment>? = null
    private var incrementalStock: Stock? = null
    private var incrementalVoxelXy: Double = -1.0
    private var workpieceBaseIdCounter: Long = 1L
    private var activeWorkpieceBaseId: Long = 0L
    private var pendingPlaybackStep: Int? = null
    private var playbackJob: Job? = null
    private var simulationJob: Job? = null
    private var stepSimJob: Job? = null

    private val functionsIoLock = Any()
    private val functionsLibraryFile: File
        get() = File(getApplication<Application>().filesDir, "functions_library.json")

    init {
        loadPersistedFunctionsLibrary()
        loadDemoProject()
    }

    private fun loadPersistedFunctionsLibrary() {
        val loaded = FunctionIo.loadLibraryFromFile(functionsLibraryFile)
        if (loaded != null) {
            functions.value = loaded
        }
    }

    private fun persistFunctionsLibrary(list: List<FunctionDef>) {
        val snapshot = list.toList()
        val targetFile = functionsLibraryFile
        viewModelScope.launch(Dispatchers.IO) {
            synchronized(functionsIoLock) {
                FunctionIo.saveLibraryToFile(targetFile, snapshot)
            }
        }
    }

    /**
     * Explicit manual translation: Pseudocode -> Mach3 G-Code -> 3D milling simulation from G-Code.
     */
    fun translatePseudocodeToGCode(): Pair<Int, Int> {
        pausePlayback()
        val currentVars = variables.value
        val (env, varErrors) = FormulaEval.buildEnv(currentVars)
        evaluatedVars.value = env

        val curCommands = commands.value
        val (resolvedTools, toolErrors) = FormulaEval.resolveTools(tools.value, env)
        if (resolvedTools != tools.value) {
            tools.value = resolvedTools
        }
        val curSettings = settings.value

        val warnings = mutableListOf<String>()
        warnings.addAll(varErrors)
        warnings.addAll(toolErrors)

        val generated: List<String> = try {
            val gen = GCodeGenerator(
                toolsList = resolvedTools,
                variables = env,
                unrollLoops = curSettings.unrollLoops,
                functionsList = functions.value,
                preamble = preamble.value,
                postamble = postamble.value,
                userVarDefs = currentVars
            )
            val lines = gen.generate(curCommands)
            warnings.addAll(gen.warnings)
            varAddressMap.value = gen.varMap.toMap()
            labelToNMap.value = gen.labelToN.toMap()
            lastGlineToCmd = gen.glineToCmd.toMap()
            lastCmdToGLines = gen.cmdToGLines.mapValues { it.value.toList() }
            lines
        } catch (e: Exception) {
            warnings.add("Ошибка транслятора: ${e.message}")
            lastGlineToCmd = emptyMap()
            lastCmdToGLines = emptyMap()
            listOf("%", "(Ошибка генератора: ${e.message})", "%")
        }

        gcodeLines.value = generated
        translationWarnings.value = warnings
        isGCodeOutdated.value = false
        lastTranslateTimestamp.value = System.currentTimeMillis()
        highlightedGLineIndices.value = lastCmdToGLines[selectedCommandIndex.value]?.toSet() ?: emptySet()

        // Always run 3D milling simulation EXCLUSIVELY from the translated G-code
        simulateFromCurrentGCode(extraWarnings = warnings)
        return Pair(generated.size, warnings.size)
    }

    /**
     * Simulates 3D milling EXCLUSIVELY by parsing and executing [gcodeLines].
     * Never reads pseudocode commands directly!
     */
    fun simulateFromCurrentGCode(extraWarnings: List<String>? = null) {
        simulationJob?.cancel()
        simulationJob = viewModelScope.launch {
            val lines = gcodeLines.value
            val curTools = tools.value
            val curStock = stock.value
            val curSettings = settings.value
            val curGlineToCmd = lastGlineToCmd
            if (lines.isEmpty()) {
                simulationSegments.value = emptyList()
                fullHeightMap = null
                resetIncrementalHeightMap()
                heightMap.value = null
                collisionIndices.value = emptySet()
                simulationStats.value = SimulationStats()
                return@launch
            }
            try {
                val result = withContext(Dispatchers.Default) {
                    val sim = Simulator(
                        toolsList = curTools,
                        variables = emptyMap(),
                        stock = curStock,
                        settings = curSettings
                    )
                    sim.traceFromGCode(
                        gcodeLines = lines,
                        glineToCmd = curGlineToCmd,
                        checkCollisions = true,
                        stepLimit = if (curSettings.stepLimit > 0) curSettings.stepLimit else null
                    )
                }
                simulationSegments.value = result.segments
                simulationBounds.value = result.bounds
                simulationStats.value = result.stats
                collisionIndices.value = result.stats.collisions
                    .map { it.cmdIndex }
                    .filter { it >= 0 }
                    .toSet()
                fullHeightMap = result.heightMap
                resetIncrementalHeightMap()
                heightMap.value = result.heightMap

                val mergedWarnings = (extraWarnings ?: translationWarnings.value).toMutableList()
                for (w in result.gcodeWarnings) {
                    if (w !in mergedWarnings) mergedWarnings.add(w)
                }
                translationWarnings.value = mergedWarnings

                if (currentStepIndex.value >= result.segments.size) {
                    currentStepIndex.value = maxOf(0, result.segments.size - 1)
                }
            } catch (e: Exception) {
                simulationSegments.value = emptyList()
                fullHeightMap = null
                resetIncrementalHeightMap()
                heightMap.value = null
                translationWarnings.value = translationWarnings.value + "Ошибка 3D-симуляции G-кода: ${e.message}"
            }
        }
    }

    /** Backwards-compatible alias that triggers G-code simulation without re-translating pseudocode. */
    fun recalculate() {
        simulateFromCurrentGCode()
    }

    fun updateRawGCodeAndSimulate(text: String): Pair<Int, Int> {
        pausePlayback()
        val lines = text.lines()
        gcodeLines.value = lines
        lastGlineToCmd = emptyMap()
        lastCmdToGLines = emptyMap()
        highlightedGLineIndices.value = emptySet()
        val parseRes = GCodeParser().parseDetailed(text)
        translationWarnings.value = parseRes.warnings
        simulateFromCurrentGCode(extraWarnings = parseRes.warnings)
        return Pair(lines.size, parseRes.warnings.size)
    }

    private fun markPseudocodeDirty() {
        isGCodeOutdated.value = true
    }

    private fun refreshEvaluatedVarsPreview() {
        val (env, _) = FormulaEval.buildEnv(variables.value)
        evaluatedVars.value = env
        val (resolvedTools, _) = FormulaEval.resolveTools(tools.value, env)
        if (resolvedTools != tools.value) {
            tools.value = resolvedTools
        }
    }

    fun selectCommand(index: Int) {
        selectedCommandIndex.value = index
        highlightedGLineIndices.value = lastCmdToGLines[index]?.toSet() ?: emptySet()
    }

    fun toggleRangeSelectMode() {
        if (isRangeSelectMode.value) {
            clearRangeSelection()
        } else {
            if (commands.value.isEmpty()) return
            isRangeSelectMode.value = true
            rangeAnchorIndex = null
            selectedRange.value = null
        }
    }

    fun startRangeSelectionAt(index: Int) {
        val list = commands.value
        if (index !in list.indices) return
        isRangeSelectMode.value = true
        rangeAnchorIndex = index
        selectedRange.value = index..index
        selectedCommandIndex.value = index
    }

    fun handleRangeTap(index: Int) {
        val list = commands.value
        if (index !in list.indices) return
        val anchor = rangeAnchorIndex
        if (anchor == null || anchor !in list.indices) {
            rangeAnchorIndex = index
            selectedRange.value = index..index
        } else {
            val start = minOf(anchor, index)
            val end = maxOf(anchor, index)
            selectedRange.value = start..end
        }
        selectedCommandIndex.value = index
    }

    fun clearRangeSelection() {
        isRangeSelectMode.value = false
        selectedRange.value = null
        rangeAnchorIndex = null
    }

    fun addCommand(cmd: Command) {
        val list = commands.value.toMutableList()
        val cur = selectedCommandIndex.value
        val insertAt = if (cur in list.indices) cur + 1 else list.size
        list.add(insertAt, cmd)
        commands.value = list
        selectedCommandIndex.value = insertAt
        clearRangeSelection()
        markPseudocodeDirty()
    }

    fun editCommand(index: Int, cmd: Command) {
        if (index in commands.value.indices) {
            val list = commands.value.toMutableList()
            list[index] = cmd
            commands.value = list
            markPseudocodeDirty()
        }
    }

    fun deleteCommand(index: Int) {
        if (index in commands.value.indices) {
            val list = commands.value.toMutableList()
            list.removeAt(index)
            commands.value = list
            selectedCommandIndex.value = (index - 1).coerceAtLeast(0)
            clearRangeSelection()
            markPseudocodeDirty()
        }
    }

    fun moveCommand(index: Int, delta: Int) {
        val list = commands.value.toMutableList()
        val target = index + delta
        if (index in list.indices && target in list.indices) {
            val item = list.removeAt(index)
            list.add(target, item)
            commands.value = list
            selectedCommandIndex.value = target
            clearRangeSelection()
            markPseudocodeDirty()
        }
    }

    fun duplicateCommand(index: Int) {
        if (index in commands.value.indices) {
            val list = commands.value.toMutableList()
            list.add(index + 1, list[index].copy())
            commands.value = list
            selectedCommandIndex.value = index + 1
            clearRangeSelection()
            markPseudocodeDirty()
        }
    }

    private fun buildCutterPose(seg: Segment, stepIdx: Int, stepT: Double): CutterPose {
        val (px, py, pz) = seg.pointAt(stepT)
        val tail = if (stepT < 0.999 && settings.value.showToolpath) {
            CncMeshBuilder.buildActiveSegmentTail(seg, stepT)
        } else {
            null
        }
        return CutterPose(
            visible = settings.value.showToolpath,
            x = px.toFloat(),
            y = py.toFloat(),
            z = pz.toFloat(),
            radius = (seg.toolD * 0.5).toFloat().coerceAtLeast(0.4f),
            height = 12f,
            activeStepIndex = stepIdx,
            activeStepT = stepT.toFloat(),
            activeTail = tail
        )
    }

    private fun buildLiveHud(seg: Segment, stepIdx: Int, stepT: Double): LiveCutterHud {
        val (px, py, pz) = seg.pointAt(stepT)
        return LiveCutterHud(
            x = px,
            y = py,
            z = pz,
            toolD = seg.toolD,
            feedMmPerMin = seg.effectiveFeedMmPerMin(Simulator.RAPID_FEED_MM_MIN),
            isRapid = seg.rapid,
            isDrill = seg.drill,
            stepIndex = stepIdx,
            stepT = stepT
        )
    }

    private fun currentVoxelParams(): Pair<Double, Double> {
        val curSettings = settings.value
        val minToolD = tools.value.filter { it.diameter > 0 }.minOfOrNull { it.diameter } ?: 3.0
        val vxy = if (curSettings.autoVoxelXy) {
            kotlin.math.max(minToolD / 3.0, 0.05)
        } else {
            kotlin.math.max(curSettings.voxelXy, 0.05)
        }
        val vz = kotlin.math.max(curSettings.voxelZ, 0.2)
        return Pair(vxy, vz)
    }

    // Playback controls
    fun togglePlayPause() {
        if (isPlaying.value) {
            pausePlayback()
        } else {
            startPlayback()
        }
    }

    fun startPlayback() {
        val segs = simulationSegments.value
        if (segs.isEmpty()) return
        val st = stock.value
        val (curVoxelXy, curVoxelZ) = currentVoxelParams()

        // Cancel any queued discrete step rebuild so playback owns the workpiece VBOs cleanly
        pendingPlaybackStep = null
        stepSimJob?.cancel()
        stepSimJob = null

        playbackJob?.cancel()
        isPlaying.value = true

        playbackJob = viewModelScope.launch {
            val resumingMidSeg = incrementalHeightMap != null &&
                incrementalSegsRef === segs &&
                incrementalStock == st &&
                incrementalVoxelXy == curVoxelXy &&
                incrementalStep in segs.indices &&
                incrementalStep == currentStepIndex.value &&
                incrementalStepT in 0.0..0.999 &&
                currentStepT.value < 0.999

            var segIdx: Int
            var segT: Double
            var cutT: Double
            val workHm: com.example.sim.HeightMap
            val baseId: Long

            if (resumingMidSeg) {
                workHm = incrementalHeightMap!!
                segIdx = incrementalStep
                segT = incrementalStepT
                cutT = incrementalCutT
                baseId = activeWorkpieceBaseId
                if (!playbackBridge.isDrivingWorkpiece) {
                    val includeWire = settings.value.shadingMode == ShadingMode.WIREFRAME
                    val newBase = ++workpieceBaseIdCounter
                    val baseMesh = withContext(Dispatchers.Default) {
                        CncMeshBuilder.buildWorkpieceMesh(workHm, st, includeWire, baseId = newBase)
                    }
                    activeWorkpieceBaseId = newBase
                    playbackBridge.emitBase(baseMesh, buildCutterPose(segs[segIdx], segIdx, segT))
                }
            } else {
                val curIdx = currentStepIndex.value.coerceIn(0, segs.size - 1)
                val restartFromBeginning = curIdx >= segs.size - 1
                val preCutLastIdx: Int
                if (restartFromBeginning || curIdx == 0) {
                    preCutLastIdx = -1
                    segIdx = 0
                    segT = 0.0
                    cutT = 0.0
                } else {
                    preCutLastIdx = curIdx
                    segIdx = curIdx + 1
                    segT = 0.0
                    cutT = 0.0
                }

                val newBase = ++workpieceBaseIdCounter
                val includeWire = settings.value.shadingMode == ShadingMode.WIREFRAME
                val initPair = withContext(Dispatchers.Default) {
                    val b = st.bounds()
                    val hm = com.example.sim.HeightMap(
                        b[0], b[1], b[2], b[3], b[4], b[5],
                        voxelXy = curVoxelXy,
                        voxelZ = curVoxelZ
                    )
                    if (preCutLastIdx >= 0) {
                        for (i in 0..preCutLastIdx) {
                            hm.cutSegmentSlice(segs[i], 0.0, 1.0)
                        }
                    }
                    hm.clearDirty()
                    val baseMesh = CncMeshBuilder.buildWorkpieceMesh(hm, st, includeWire, baseId = newBase)
                    Pair(hm, baseMesh)
                }

                workHm = initPair.first
                activeWorkpieceBaseId = newBase
                incrementalHeightMap = workHm
                incrementalSegsRef = segs
                incrementalStock = st
                incrementalVoxelXy = curVoxelXy
                incrementalStep = segIdx
                incrementalStepT = segT
                incrementalCutT = cutT
                currentStepIndex.value = segIdx
                currentStepT.value = segT

                val initialPose = buildCutterPose(segs[segIdx], segIdx, segT)
                liveCutterHud.value = buildLiveHud(segs[segIdx], segIdx, segT)
                playbackBridge.emitBase(initPair.second, initialPose)
                baseId = newBase
            }

            var lastFrameNanos = System.nanoTime()
            var lastHudUpdateNanos = 0L
            var finished = false

            while (isPlaying.value && !finished) {
                delay(16L)
                if (!isPlaying.value) break

                val nowNanos = System.nanoTime()
                val dtMs = ((nowNanos - lastFrameNanos) / 1_000_000.0).coerceIn(1.0, 100.0)
                lastFrameNanos = nowNanos

                val mult = speedMultiplier.value.toDouble().coerceAtLeast(0.1)
                val cutStepDiam = settings.value.cutStepInDiameters.coerceIn(0.1, 10.0)
                val activeBaseId = activeWorkpieceBaseId

                val stepOut = withContext(Dispatchers.Default) {
                    var remainingDistMm = 0.0
                    val firstSeg = segs[segIdx]
                    val initialSpeed = firstSeg.effectiveFeedMmPerMin(Simulator.RAPID_FEED_MM_MIN) * mult
                    remainingDistMm = (initialSpeed / 60_000.0) * dtMs
                    var timeBudgetMs = dtMs

                    var iterGuard = 0
                    while (timeBudgetMs > 0.0 && iterGuard++ < 64 && segIdx < segs.size) {
                        val s = segs[segIdx]
                        val segLen = s.lengthMm()
                        val segSpeedMmPerMin = s.effectiveFeedMmPerMin(Simulator.RAPID_FEED_MM_MIN) * mult
                        val mmPerMs = segSpeedMmPerMin / 60_000.0
                        val canCut = s.spindleOn && !s.collision && !s.probe && !s.rapid
                        val cutThresholdMm = kotlin.math.max(s.toolD * cutStepDiam, 0.05)

                        if (segLen <= 1e-5 || mmPerMs <= 1e-8) {
                            if (canCut && cutT < 1.0) {
                                workHm.cutSegmentSlice(s, cutT, 1.0)
                            }
                            if (segIdx >= segs.size - 1) {
                                segT = 1.0
                                cutT = 1.0
                                finished = true
                                break
                            }
                            segIdx++
                            segT = 0.0
                            cutT = 0.0
                            continue
                        }

                        val distThisSeg = mmPerMs * timeBudgetMs
                        val remainingOnSeg = (1.0 - segT) * segLen
                        val newT: Double
                        if (distThisSeg >= remainingOnSeg) {
                            newT = 1.0
                            timeBudgetMs -= remainingOnSeg / mmPerMs
                        } else {
                            newT = (segT + distThisSeg / segLen).coerceIn(0.0, 1.0)
                            timeBudgetMs = 0.0
                        }
                        // keep remainingDistMm updated for debugging clarity
                        remainingDistMm = mmPerMs * timeBudgetMs

                        if (canCut) {
                            val uncutDistMm = (newT - cutT) * segLen
                            if (uncutDistMm >= cutThresholdMm || newT >= 1.0) {
                                workHm.cutSegmentSlice(s, cutT, newT)
                                cutT = newT
                            }
                        } else {
                            cutT = newT
                        }

                        segT = newT
                        if (newT >= 1.0) {
                            if (segIdx >= segs.size - 1) {
                                finished = true
                                break
                            }
                            segIdx++
                            segT = 0.0
                            cutT = 0.0
                        }
                    }

                    val dirty = workHm.consumeDirty()
                    val patch = dirty?.let {
                        CncMeshBuilder.buildDirtyPatches(workHm, st, it, baseId = activeBaseId)
                    }
                    val curSeg = segs[segIdx]
                    val pose = buildCutterPose(curSeg, segIdx, segT)
                    Pair(patch, pose)
                }

                incrementalStep = segIdx
                incrementalStepT = segT
                incrementalCutT = cutT

                if (outOfDateBase(activeBaseId, baseId)) break

                if (stepOut.first != null) {
                    playbackBridge.emitPatch(stepOut.first, stepOut.second)
                } else {
                    playbackBridge.emitCutter(stepOut.second)
                }

                currentStepIndex.value = segIdx
                currentStepT.value = segT

                if (finished || nowNanos - lastHudUpdateNanos >= 60_000_000L) {
                    lastHudUpdateNanos = nowNanos
                    liveCutterHud.value = buildLiveHud(segs[segIdx], segIdx, segT)
                }
            }

            if (finished) {
                isPlaying.value = false
                currentStepIndex.value = maxOf(0, segs.size - 1)
                currentStepT.value = 1.0
                incrementalStep = maxOf(0, segs.size - 1)
                incrementalStepT = 1.0
                incrementalCutT = 1.0
                liveCutterHud.value = null
                // Sync final authoritative heightMap snapshot (also refreshes wireframe indices cleanly)
                playbackBridge.isDrivingWorkpiece = false
                lastPublishedHmVersion = fullHeightMap?.version ?: -1L
                heightMap.value = fullHeightMap
            }
        }
    }

    private fun outOfDateBase(expected: Long, current: Long): Boolean = expected != activeWorkpieceBaseId && current != activeWorkpieceBaseId

    fun pausePlayback() {
        val wasPlaying = isPlaying.value
        isPlaying.value = false
        playbackJob?.cancel()
        playbackJob = null

        val segs = simulationSegments.value
        val workHm = incrementalHeightMap
        val st = stock.value
        if (wasPlaying && workHm != null && playbackBridge.isDrivingWorkpiece &&
            incrementalSegsRef === segs && incrementalStep in segs.indices
        ) {
            val s = segs[incrementalStep]
            val segT = incrementalStepT
            val cutT = incrementalCutT
            val baseId = activeWorkpieceBaseId
            val needsFlush = s.spindleOn && !s.collision && !s.probe && !s.rapid && segT > cutT
            if (needsFlush) {
                workHm.cutSegmentSlice(s, cutT, segT)
                incrementalCutT = segT
                val dirty = workHm.consumeDirty()
                val patch = dirty?.let { CncMeshBuilder.buildDirtyPatches(workHm, st, it, baseId) }
                playbackBridge.emitPatch(patch, buildCutterPose(s, incrementalStep, segT))
            } else {
                playbackBridge.emitCutter(buildCutterPose(s, incrementalStep, segT))
            }
            liveCutterHud.value = buildLiveHud(s, incrementalStep, segT)
        }
    }

    fun setStepIndex(step: Int) {
        pausePlayback()
        val total = simulationSegments.value.size
        val targetStep = step.coerceIn(0, maxOf(0, total - 1))
        playbackBridge.isDrivingWorkpiece = false
        liveCutterHud.value = null
        currentStepIndex.value = targetStep
        currentStepT.value = 1.0
        incrementalStepT = 1.0
        incrementalCutT = 1.0
        updateHeightMapForStep(targetStep)
    }

    fun rewind() {
        pausePlayback()
        playbackBridge.isDrivingWorkpiece = false
        liveCutterHud.value = null
        currentStepIndex.value = 0
        currentStepT.value = 0.0
        incrementalStepT = 0.0
        incrementalCutT = 0.0
        updateHeightMapForStep(0)
    }

    fun fastForward() {
        pausePlayback()
        playbackBridge.isDrivingWorkpiece = false
        liveCutterHud.value = null
        val total = simulationSegments.value.size
        val lastIdx = maxOf(0, total - 1)
        currentStepIndex.value = lastIdx
        currentStepT.value = 1.0
        incrementalStep = lastIdx
        incrementalStepT = 1.0
        incrementalCutT = 1.0
        lastPublishedHmVersion = fullHeightMap?.version ?: -1L
        heightMap.value = fullHeightMap
    }

    private fun resetIncrementalHeightMap() {
        playbackBridge.isDrivingWorkpiece = false
        liveCutterHud.value = null
        pendingPlaybackStep = null
        stepSimJob?.cancel()
        stepSimJob = null
        incrementalHeightMap = null
        publishHmA = null
        publishHmB = null
        lastPublishedHmVersion = -1L
        incrementalStep = -1
        incrementalStepT = 1.0
        incrementalCutT = 1.0
        incrementalSegsRef = null
        incrementalStock = null
        incrementalVoxelXy = -1.0
        activeWorkpieceBaseId = 0L
    }

    private fun updateHeightMapForStep(step: Int) {
        val segs = simulationSegments.value
        val fullHm = fullHeightMap
        if (segs.isEmpty() || fullHm == null || step >= segs.size - 1) {
            pendingPlaybackStep = null
            stepSimJob?.cancel()
            stepSimJob = null
            lastPublishedHmVersion = fullHm?.version ?: -1L
            heightMap.value = fullHm
            return
        }
        val targetStep = step.coerceIn(0, segs.size - 1)
        pendingPlaybackStep = targetStep
        // Never cancel an in-flight frame during playback — conflate and let the worker catch up!
        if (stepSimJob?.isActive == true) return

        stepSimJob = viewModelScope.launch {
            while (true) {
                val desiredStep = pendingPlaybackStep ?: break
                pendingPlaybackStep = null

                val st = stock.value
                val curSegs = simulationSegments.value
                val curFullHm = fullHeightMap
                if (curSegs.isEmpty() || curFullHm == null || desiredStep >= curSegs.size - 1) {
                    lastPublishedHmVersion = curFullHm?.version ?: -1L
                    heightMap.value = curFullHm
                    continue
                }
                val curSettings = settings.value
                val minToolD = tools.value.filter { it.diameter > 0 }.minOfOrNull { it.diameter } ?: 3.0
                val curVoxelXy = if (curSettings.autoVoxelXy) {
                    kotlin.math.max(minToolD / 3.0, 0.05)
                } else {
                    kotlin.math.max(curSettings.voxelXy, 0.05)
                }
                val curVoxelZ = kotlin.math.max(curSettings.voxelZ, 0.2)
                val clampedTarget = desiredStep.coerceIn(0, curSegs.size - 1)

                val resultPair = withContext(Dispatchers.Default) {
                    val canAdvance = incrementalHeightMap != null &&
                        incrementalSegsRef === curSegs &&
                        incrementalStock == st &&
                        incrementalVoxelXy == curVoxelXy &&
                        clampedTarget >= incrementalStep

                    val startIdx: Int
                    val workHm: com.example.sim.HeightMap
                    if (canAdvance) {
                        workHm = incrementalHeightMap!!
                        startIdx = incrementalStep + 1
                    } else {
                        val b = st.bounds()
                        workHm = com.example.sim.HeightMap(
                            b[0], b[1], b[2], b[3], b[4], b[5],
                            voxelXy = curVoxelXy,
                            voxelZ = curVoxelZ
                        )
                        startIdx = 0
                    }

                    for (i in startIdx..clampedTarget) {
                        val s = curSegs[i]
                        if (s.spindleOn && !s.collision && !s.probe) {
                            val radius = s.toolD / 2.0
                            if (s.drill) {
                                workHm.cutDrill(s.x1, s.y1, s.z0, s.z1, radius)
                            } else if (s.arc) {
                                val r = kotlin.math.hypot(s.x0 - s.cx, s.y0 - s.cy)
                                val a0 = kotlin.math.atan2(s.y0 - s.cy, s.x0 - s.cx)
                                var a1 = kotlin.math.atan2(s.y1 - s.cy, s.x1 - s.cx)
                                if (kotlin.math.abs(a1 - a0) < 1e-7) {
                                    a1 = a0 + if (!s.cw) 2 * Math.PI else -2 * Math.PI
                                }
                                workHm.cutArc(s.cx, s.cy, r, a0, a1, s.z0, s.z1, radius, s.cw)
                            } else if (!s.rapid) {
                                workHm.cutLine(s.x0, s.y0, s.z0, s.x1, s.y1, s.z1, radius)
                            }
                        }
                    }

                    val changed = !canAdvance || workHm.version != lastPublishedHmVersion
                    val snapshot: com.example.sim.HeightMap? = if (changed) {
                        val buf = if (publishUseA) {
                            workHm.copyInto(publishHmA).also { publishHmA = it }
                        } else {
                            workHm.copyInto(publishHmB).also { publishHmB = it }
                        }
                        publishUseA = !publishUseA
                        buf
                    } else {
                        null
                    }
                    Pair(workHm, snapshot)
                }

                incrementalHeightMap = resultPair.first
                incrementalStep = clampedTarget
                incrementalSegsRef = curSegs
                incrementalStock = st
                incrementalVoxelXy = curVoxelXy
                resultPair.second?.let { published ->
                    lastPublishedHmVersion = published.version
                    heightMap.value = published
                }
            }
        }
    }

    fun updateShadingMode(mode: ShadingMode) {
        settings.value = settings.value.copy(shadingMode = mode)
    }

    fun updateTransparency(transparency: Float) {
        settings.value = settings.value.copy(transparency = transparency)
    }

    fun toggleShowToolpath(show: Boolean) {
        settings.value = settings.value.copy(showToolpath = show)
    }

    fun toggleShowMaterial(show: Boolean) {
        settings.value = settings.value.copy(showMaterial = show)
    }

    fun updateGridSize(sizeMm: Double) {
        val clamped = sizeMm.coerceIn(0.1, 20.0)
        settings.value = settings.value.copy(voxelXy = clamped, autoVoxelXy = false)
        simulateFromCurrentGCode()
    }

    fun setSpeed(mult: Float) {
        speedMultiplier.value = mult
    }

    // Tools (editing marks pseudocode outdated; user triggers translation explicitly)
    fun addTool(tool: Tool) {
        tools.value = tools.value + tool
        markPseudocodeDirty()
    }

    fun editTool(tool: Tool, previousNumber: Int = tool.number) {
        tools.value = tools.value.map { if (it.number == previousNumber) tool else it }
        markPseudocodeDirty()
    }

    fun deleteTool(tool: Tool) {
        if (tools.value.size > 1) {
            tools.value = tools.value.filter { it.number != tool.number }
            markPseudocodeDirty()
        }
    }

    // Variables (editing updates preview values only; does NOT auto-translate G-code)
    fun addVariable(v: UserVar) {
        variables.value = variables.value + v
        refreshEvaluatedVarsPreview()
        markPseudocodeDirty()
    }

    fun editVariable(v: UserVar, previousName: String = v.name) {
        variables.value = variables.value.map { if (it.name == previousName) v else it }
        refreshEvaluatedVarsPreview()
        markPseudocodeDirty()
    }

    fun deleteVariable(v: UserVar) {
        variables.value = variables.value.filter { it.name != v.name }
        refreshEvaluatedVarsPreview()
        markPseudocodeDirty()
    }

    // Stock (re-simulates existing G-code only)
    fun updateStock(st: Stock) {
        stock.value = st
        simulateFromCurrentGCode()
    }

    // Preamble / Postamble (marks G-code outdated until user translates)
    fun updatePreamble(list: List<Command>) {
        preamble.value = list.map { it.copy(params = LinkedHashMap(it.params)) }
        markPseudocodeDirty()
    }

    fun updatePostamble(list: List<Command>) {
        postamble.value = list.map { it.copy(params = LinkedHashMap(it.params)) }
        markPseudocodeDirty()
    }

    // Settings
    fun updateSettings(st: SimSettings) {
        val prev = settings.value
        val normalized = st.copy(cutStepInDiameters = st.cutStepInDiameters.coerceIn(0.1, 10.0))
        settings.value = normalized
        if (prev.shadingMode != normalized.shadingMode && playbackBridge.isDrivingWorkpiece && !isPlaying.value) {
            // Ensure wireframe lines refresh accurately when toggled while paused mid-playback
            val snap = incrementalHeightMap?.copy()
            playbackBridge.isDrivingWorkpiece = false
            if (snap != null) {
                lastPublishedHmVersion = snap.version
                heightMap.value = snap
            }
        }
        if (prev.unrollLoops != normalized.unrollLoops) {
            markPseudocodeDirty()
        } else if (prev.voxelXy != normalized.voxelXy ||
            prev.voxelZ != normalized.voxelZ ||
            prev.autoVoxelXy != normalized.autoVoxelXy ||
            prev.ignoreRapidInMaterial != normalized.ignoreRapidInMaterial ||
            prev.stepLimit != normalized.stepLimit
        ) {
            simulateFromCurrentGCode()
        }
    }

    fun insertFunctionCall(
        fn: FunctionDef,
        argValuesByParam: Map<String, String> = emptyMap(),
        mode: String = "inline",
        paramOrder: List<String> = fn.params.map { it.name }
    ) {
        val callCmd = FunctionIo.buildCallCommand(
            fn = fn,
            argValuesByParam = argValuesByParam,
            mode = mode,
            paramOrder = paramOrder
        )
        addCommand(callCmd)
    }

    fun saveFunction(fn: FunctionDef, oldName: String? = null) {
        val cleanName = fn.name.trim()
        if (cleanName.isEmpty()) return
        val normalized = fn.copy(name = cleanName)
        val current = functions.value.toMutableList()
        val matchKey = oldName?.takeIf { it.isNotBlank() } ?: cleanName
        val idx = current.indexOfFirst { it.name == matchKey }
        if (idx >= 0) {
            current[idx] = normalized
            // If renamed, remove any duplicate with the new name
            if (matchKey != cleanName) {
                current.removeAll { it.name == cleanName && it !== current[idx] }
            }
        } else {
            val existingNewIdx = current.indexOfFirst { it.name == cleanName }
            if (existingNewIdx >= 0) current[existingNewIdx] = normalized else current.add(normalized)
        }
        functions.value = current
        persistFunctionsLibrary(current)
        // Update editingFunctionName if we renamed the currently loaded function
        if (editingFunctionName.value != null && editingFunctionName.value == matchKey) {
            editingFunctionName.value = cleanName
        }
        markPseudocodeDirty()
    }

    fun deleteFunction(name: String) {
        val updated = functions.value.filterNot { it.name == name }
        functions.value = updated
        persistFunctionsLibrary(updated)
        if (editingFunctionName.value == name) {
            closeFunctionEditor(restoreMain = true)
        }
        markPseudocodeDirty()
    }

    fun replaceRangeWithFunctionCall(fromIdx: Int, toIdx: Int, callCmd: Command) {
        val list = commands.value.toMutableList()
        if (list.isEmpty()) {
            addCommand(callCmd)
            return
        }
        val start = fromIdx.coerceIn(0, list.lastIndex)
        val end = toIdx.coerceIn(start, list.lastIndex)
        for (i in end downTo start) {
            list.removeAt(i)
        }
        list.add(start, callCmd)
        commands.value = list
        selectedCommandIndex.value = start
        clearRangeSelection()
        markPseudocodeDirty()
    }

    /**
     * Loads a function's body commands into the main pseudocode editor so the user can edit
     * them with the full command editor and save back to the library.
     */
    fun loadFunctionIntoEditor(fn: FunctionDef) {
        pausePlayback()
        clearRangeSelection()
        if (editingFunctionName.value == null) {
            savedMainCommandsBackup = commands.value.toList()
            savedMainSelectedIndex = selectedCommandIndex.value
        }
        editingFunctionName.value = fn.name
        commands.value = fn.body.map { it.copy(params = LinkedHashMap(it.params)) }
        selectedCommandIndex.value = if (fn.body.isNotEmpty()) 0 else 0
    }

    /**
     * Inserts a copy of the function's body commands directly into the current pseudocode program
     * right after the selected command.
     */
    fun insertFunctionBodyIntoEditor(fn: FunctionDef) {
        if (fn.body.isEmpty()) return
        val list = commands.value.toMutableList()
        val cur = selectedCommandIndex.value
        val insertAt = if (cur in list.indices) cur + 1 else list.size
        val copies = fn.body.map { it.copy(params = LinkedHashMap(it.params)) }
        list.addAll(insertAt, copies)
        commands.value = list
        selectedCommandIndex.value = insertAt
        clearRangeSelection()
        markPseudocodeDirty()
    }

    fun saveEditingFunctionBody(): FunctionDef? {
        val fnName = editingFunctionName.value ?: return null
        val existing = functions.value.find { it.name == fnName } ?: return null
        val updated = existing.copy(body = commands.value.map { it.copy(params = LinkedHashMap(it.params)) })
        saveFunction(updated, oldName = fnName)
        return updated
    }

    fun closeFunctionEditor(restoreMain: Boolean = true) {
        editingFunctionName.value = null
        clearRangeSelection()
        if (restoreMain) {
            savedMainCommandsBackup?.let { backup ->
                commands.value = backup
                selectedCommandIndex.value = savedMainSelectedIndex.coerceIn(0, maxOf(0, backup.size - 1))
            }
        }
        savedMainCommandsBackup = null
    }

    fun getCurrentFunctionForEditing(): FunctionDef? {
        val fnName = editingFunctionName.value ?: return null
        return functions.value.find { it.name == fnName }
    }

    fun newProject() {
        pausePlayback()
        commands.value = emptyList()
        gcodeLines.value = emptyList()
        simulationSegments.value = emptyList()
        fullHeightMap = null
        heightMap.value = null
        collisionIndices.value = emptySet()
        translationWarnings.value = emptyList()
        labelToNMap.value = emptyMap()
        lastGlineToCmd = emptyMap()
        lastCmdToGLines = emptyMap()
        highlightedGLineIndices.value = emptySet()
        simulationStats.value = SimulationStats()
        selectedCommandIndex.value = 0
        currentStepIndex.value = 0
        isGCodeOutdated.value = false
        editingFunctionName.value = null
        savedMainCommandsBackup = null
        clearRangeSelection()
        currentProjectName.value = "new_project.gcp"
    }

    fun loadDemoProject() {
        editingFunctionName.value = null
        savedMainCommandsBackup = null
        clearRangeSelection()
        currentProjectName.value = "demo_project.gcp"
        tools.value = listOf(
            Tool(1, "End mill 3мм", 3.0, 200.0, 8000, "#38BDF8"),
            Tool(2, "Drill 5мм", 5.0, 80.0, 4000, "#F59E0B")
        )
        variables.value = listOf(
            UserVar("W", "60"),
            UserVar("L", "100"),
            UserVar("STEP", "5"),
            UserVar("PASS", "{W//STEP + 1}"),
            UserVar("DEPTH", "-1")
        )
        stock.value = Stock(
            mode = "box", x = 100.0, y = 120.0, z = 15.0, px = 0.0, py = 0.0, pz = 0.0, color = "#7080B0", visible = true
        )
        // Clean idiomatic pseudocode with omitted axes (preamble handles G21/G90/G17, postamble handles M5/M9/M30)
        commands.value = listOf(
            Command("TOOL", mapOf("tool" to 1)),
            Command("RAPID", mapOf("z" to 5.0)),
            Command("#", mapOf("text" to "Фрезерование кармана зигзагом"), "Фрезерование кармана зигзагом"),
            Command("VAR", mapOf("name" to "#200", "value" to "0")),
            Command("LABEL", mapOf("name" to "LOOP")),
            Command("RAPID", mapOf("x" to 0.0, "y" to "{#200*STEP}")),
            Command("FEED", mapOf("z" to "{DEPTH}", "f" to 150.0)),
            Command("FEED", mapOf("x" to "{L}")),
            Command("RAPID", mapOf("z" to 5.0)),
            Command("VAR_ADD", mapOf("name" to "#200", "delta" to "1")),
            Command("IF", mapOf("lhs" to "#200", "op" to "LT", "rhs" to "{PASS}", "target" to "LOOP")),
            Command("#", mapOf("text" to "Сверление центровочного отверстия"), "Сверление центровочного отверстия"),
            Command("TOOL", mapOf("tool" to 2)),
            Command("DRILL", mapOf("x" to "{W/2}", "y" to "{L/2}", "z" to -8.0, "r" to 1.0, "f" to 60.0)),
            Command("RAPID", mapOf("x" to 0.0, "y" to 0.0, "z" to 10.0))
        )
        selectedCommandIndex.value = commands.value.size - 1
        currentStepIndex.value = 0
        // Translate once when loading the demo project; afterwards only the Translate button runs it
        translatePseudocodeToGCode()
    }

    private fun commandToJson(c: Command): JSONObject = FunctionIo.commandToJson(c)

    private fun jsonToCommand(o: JSONObject): Command = FunctionIo.jsonToCommand(o)

    fun exportProjectJson(): String {
        val root = JSONObject()
        root.put("version", 2)

        val toolsArr = JSONArray()
        tools.value.forEach { t ->
            toolsArr.put(JSONObject().apply {
                put("number", t.number)
                put("name", t.name)
                put("diameter", t.diameter)
                put("feed", t.feed)
                put("rpm", t.rpm)
                put("color", t.color)
                put("lengthOffset", t.lengthOffset)
                put("radiusOffset", t.radiusOffset)
                if (t.numberExpr.isNotBlank()) put("numberExpr", t.numberExpr)
                if (t.diameterExpr.isNotBlank()) put("diameterExpr", t.diameterExpr)
                if (t.feedExpr.isNotBlank()) put("feedExpr", t.feedExpr)
                if (t.rpmExpr.isNotBlank()) put("rpmExpr", t.rpmExpr)
            })
        }
        root.put("tools", toolsArr)

        val varsArr = JSONArray()
        variables.value.forEach { v ->
            varsArr.put(JSONObject().apply {
                put("name", v.name)
                put("value", v.value)
            })
        }
        root.put("variables", varsArr)

        val st = stock.value
        root.put("stock", JSONObject().apply {
            put("mode", st.mode)
            put("x", st.x); put("y", st.y); put("z", st.z)
            put("px", st.px); put("py", st.py); put("pz", st.pz)
            put("visible", st.visible); put("color", st.color)
        })

        val cmdsArr = JSONArray()
        commands.value.forEach { cmdsArr.put(commandToJson(it)) }
        root.put("commands", cmdsArr)

        val preArr = JSONArray()
        preamble.value.forEach { preArr.put(commandToJson(it)) }
        root.put("preamble", preArr)

        val postArr = JSONArray()
        postamble.value.forEach { postArr.put(commandToJson(it)) }
        root.put("postamble", postArr)

        val fnArr = JSONArray()
        functions.value.forEach { fn -> fnArr.put(FunctionIo.functionToJson(fn)) }
        root.put("functions", fnArr)

        val cfg = settings.value
        root.put("settings", JSONObject().apply {
            put("autoVoxelXy", cfg.autoVoxelXy)
            put("voxelXy", cfg.voxelXy)
            put("voxelZ", cfg.voxelZ)
            put("showToolpath", cfg.showToolpath)
            put("showMaterial", cfg.showMaterial)
            put("shadingMode", cfg.shadingMode.name)
            put("transparency", cfg.transparency.toDouble())
            put("rapidDash", cfg.rapidDash)
            put("ignoreRapidInMaterial", cfg.ignoreRapidInMaterial)
            put("unrollLoops", cfg.unrollLoops)
            put("stepLimit", cfg.stepLimit)
            put("cutStepInDiameters", cfg.cutStepInDiameters)
        })

        val gArr = JSONArray()
        gcodeLines.value.forEach { gArr.put(it) }
        root.put("gcodeLines", gArr)

        return root.toString(2)
    }

    fun importProjectJson(text: String): Result<Int> {
        return runCatching {
            val root = JSONObject(text)

            val newTools = mutableListOf<Tool>()
            root.optJSONArray("tools")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    newTools.add(
                        Tool(
                            number = o.getInt("number"),
                            name = o.getString("name"),
                            diameter = o.getDouble("diameter"),
                            feed = o.getDouble("feed"),
                            rpm = o.getInt("rpm"),
                            color = o.optString("color", "#38BDF8"),
                            lengthOffset = o.optDouble("lengthOffset", 0.0),
                            radiusOffset = o.optDouble("radiusOffset", 0.0),
                            numberExpr = o.optString("numberExpr", ""),
                            diameterExpr = o.optString("diameterExpr", ""),
                            feedExpr = o.optString("feedExpr", ""),
                            rpmExpr = o.optString("rpmExpr", "")
                        )
                    )
                }
            }

            val newVars = mutableListOf<UserVar>()
            root.optJSONArray("variables")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    newVars.add(UserVar(o.getString("name"), o.getString("value")))
                }
            }

            val newStock = root.optJSONObject("stock")?.let { stObj ->
                Stock(
                    mode = stObj.optString("mode", "box"),
                    x = stObj.getDouble("x"), y = stObj.getDouble("y"), z = stObj.getDouble("z"),
                    px = stObj.getDouble("px"), py = stObj.getDouble("py"), pz = stObj.getDouble("pz"),
                    visible = stObj.optBoolean("visible", true), color = stObj.optString("color", "#7080B0")
                )
            } ?: Stock()

            val newCmds = mutableListOf<Command>()
            root.optJSONArray("commands")?.let { arr ->
                for (i in 0 until arr.length()) {
                    newCmds.add(jsonToCommand(arr.getJSONObject(i)))
                }
            }

            val newPreamble = mutableListOf<Command>()
            root.optJSONArray("preamble")?.let { arr ->
                for (i in 0 until arr.length()) newPreamble.add(jsonToCommand(arr.getJSONObject(i)))
            }

            val newPostamble = mutableListOf<Command>()
            root.optJSONArray("postamble")?.let { arr ->
                for (i in 0 until arr.length()) newPostamble.add(jsonToCommand(arr.getJSONObject(i)))
            }

            val newFunctions = mutableListOf<FunctionDef>()
            root.optJSONArray("functions")?.let { arr ->
                for (i in 0 until arr.length()) {
                    newFunctions.add(FunctionIo.jsonToFunction(arr.getJSONObject(i)))
                }
            }

            root.optJSONObject("settings")?.let { sObj ->
                val shading = runCatching {
                    ShadingMode.valueOf(sObj.optString("shadingMode", ShadingMode.SOLID.name))
                }.getOrDefault(ShadingMode.SOLID)
                settings.value = settings.value.copy(
                    autoVoxelXy = sObj.optBoolean("autoVoxelXy", false),
                    voxelXy = sObj.optDouble("voxelXy", settings.value.voxelXy),
                    voxelZ = sObj.optDouble("voxelZ", settings.value.voxelZ),
                    showToolpath = sObj.optBoolean("showToolpath", true),
                    showMaterial = sObj.optBoolean("showMaterial", true),
                    shadingMode = shading,
                    transparency = sObj.optDouble("transparency", 0.45).toFloat().coerceIn(0.15f, 1.0f),
                    rapidDash = sObj.optBoolean("rapidDash", true),
                    ignoreRapidInMaterial = sObj.optBoolean("ignoreRapidInMaterial", false),
                    unrollLoops = sObj.optBoolean("unrollLoops", false),
                    stepLimit = sObj.optInt("stepLimit", 0),
                    cutStepInDiameters = sObj.optDouble("cutStepInDiameters", 1.0).coerceIn(0.1, 10.0)
                )
            }

            val savedGCode = mutableListOf<String>()
            root.optJSONArray("gcodeLines")?.let { gArr ->
                for (i in 0 until gArr.length()) savedGCode.add(gArr.getString(i))
            }

            pausePlayback()
            if (newTools.isNotEmpty()) tools.value = newTools
            variables.value = newVars
            refreshEvaluatedVarsPreview()
            stock.value = newStock
            commands.value = newCmds
            if (root.has("preamble")) preamble.value = newPreamble
            if (root.has("postamble")) postamble.value = newPostamble
            if (newFunctions.isNotEmpty()) {
                val merged = functions.value.toMutableList()
                for (fn in newFunctions) {
                    val idx = merged.indexOfFirst { it.name == fn.name }
                    if (idx >= 0) merged[idx] = fn else merged.add(fn)
                }
                functions.value = merged
                persistFunctionsLibrary(merged)
            }
            selectedCommandIndex.value = maxOf(0, newCmds.size - 1)
            currentStepIndex.value = 0
            clearRangeSelection()

            lastGlineToCmd = emptyMap()
            lastCmdToGLines = emptyMap()
            highlightedGLineIndices.value = emptySet()

            if (savedGCode.isNotEmpty()) {
                gcodeLines.value = savedGCode
                isGCodeOutdated.value = false
                simulateFromCurrentGCode()
            } else {
                gcodeLines.value = emptyList()
                simulationSegments.value = emptyList()
                heightMap.value = null
                fullHeightMap = null
                markPseudocodeDirty()
            }

            newCmds.size
        }
    }

    private fun getUriDisplayName(uri: Uri, fallback: String): String {
        return try {
            val cr = getApplication<Application>().contentResolver
            cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx)?.takeIf { it.isNotBlank() } else null
                } else null
            } ?: uri.lastPathSegment?.substringAfterLast('/') ?: fallback
        } catch (_: Exception) {
            fallback
        }
    }

    // SAF File Picker Save / Open for Project (.gcp / .json)
    fun saveProjectToUri(uri: Uri): Result<String> {
        return runCatching {
            val json = exportProjectJson()
            val cr = getApplication<Application>().contentResolver
            val stream = cr.openOutputStream(uri, "wt")
                ?: throw IllegalStateException("Не удалось открыть файл для записи")
            stream.bufferedWriter(Charsets.UTF_8).use { it.write(json) }
            val displayName = getUriDisplayName(uri, "project.gcp")
            currentProjectName.value = displayName
            displayName
        }
    }

    fun loadProjectFromUri(uri: Uri): Result<Pair<String, Int>> {
        return runCatching {
            val cr = getApplication<Application>().contentResolver
            val stream = cr.openInputStream(uri)
                ?: throw IllegalStateException("Не удалось открыть выбранный файл")
            val text = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val cmdCount = importProjectJson(text).getOrThrow()
            val displayName = getUriDisplayName(uri, "project.gcp")
            currentProjectName.value = displayName
            Pair(displayName, cmdCount)
        }
    }

    // SAF File Picker Export / Import for G-Code (.tap / .nc / .gcode / .txt)
    fun exportGCodeToUri(uri: Uri): Result<Pair<String, Int>> {
        return runCatching {
            val lines = gcodeLines.value
            if (lines.isEmpty()) {
                throw IllegalStateException("Нет G-кода для экспорта — сначала нажмите «Транслировать код»")
            }
            val text = lines.joinToString("\n")
            val cr = getApplication<Application>().contentResolver
            val stream = cr.openOutputStream(uri, "wt")
                ?: throw IllegalStateException("Не удалось открыть файл для записи")
            stream.bufferedWriter(Charsets.UTF_8).use { it.write(text) }
            val displayName = getUriDisplayName(uri, "program.tap")
            Pair(displayName, lines.size)
        }
    }

    fun importGCodeFromUri(uri: Uri): Result<Triple<String, Int, Int>> {
        return runCatching {
            val cr = getApplication<Application>().contentResolver
            val stream = cr.openInputStream(uri)
                ?: throw IllegalStateException("Не удалось открыть выбранный файл G-кода")
            val text = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            if (text.isBlank()) {
                throw IllegalStateException("Файл G-кода пуст")
            }
            val (cmdCount, warnCount) = parseAndLoadGCode(text)
            val displayName = getUriDisplayName(uri, "program.tap")
            Triple(displayName, cmdCount, warnCount)
        }
    }

    // SAF File Picker Export / Import for Single Function (.json / .gcf) and Library
    fun exportFunctionToUri(uri: Uri, fn: FunctionDef): Result<String> {
        return runCatching {
            val json = FunctionIo.exportSingleFunctionJson(fn)
            val cr = getApplication<Application>().contentResolver
            val stream = cr.openOutputStream(uri, "wt")
                ?: throw IllegalStateException("Не удалось открыть файл для записи")
            stream.bufferedWriter(Charsets.UTF_8).use { it.write(json) }
            getUriDisplayName(uri, "${fn.name}.json")
        }
    }

    fun exportFunctionLibraryToUri(uri: Uri): Result<Pair<String, Int>> {
        return runCatching {
            val list = functions.value
            if (list.isEmpty()) {
                throw IllegalStateException("Библиотека функций пуста")
            }
            val json = FunctionIo.exportLibraryJson(list)
            val cr = getApplication<Application>().contentResolver
            val stream = cr.openOutputStream(uri, "wt")
                ?: throw IllegalStateException("Не удалось открыть файл для записи")
            stream.bufferedWriter(Charsets.UTF_8).use { it.write(json) }
            Pair(getUriDisplayName(uri, "functions_library.json"), list.size)
        }
    }

    fun importFunctionsFromUri(uri: Uri): Result<Pair<String, List<FunctionDef>>> {
        return runCatching {
            val cr = getApplication<Application>().contentResolver
            val stream = cr.openInputStream(uri)
                ?: throw IllegalStateException("Не удалось открыть выбранный файл функции")
            val text = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val imported = FunctionIo.importFunctionsJson(text).getOrThrow()
            val merged = functions.value.toMutableList()
            for (fn in imported) {
                val idx = merged.indexOfFirst { it.name == fn.name }
                if (idx >= 0) merged[idx] = fn else merged.add(fn)
            }
            functions.value = merged
            persistFunctionsLibrary(merged)
            markPseudocodeDirty()
            Pair(getUriDisplayName(uri, "function.json"), imported)
        }
    }

    // Legacy internal storage helpers (kept for compatibility)
    fun saveProjectToFile(filename: String = "last_project.gcp"): Boolean {
        return try {
            val file = File(getApplication<Application>().filesDir, filename)
            file.writeText(exportProjectJson(), Charsets.UTF_8)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun loadProjectFromFile(filename: String = "last_project.gcp"): Boolean {
        return try {
            val file = File(getApplication<Application>().filesDir, filename)
            if (!file.exists()) return false
            importProjectJson(file.readText(Charsets.UTF_8)).isSuccess
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Reverse-translates raw G-code text into clean pseudocode commands (+ recovers named variables
     * from `(Var map: ...)` when present), keeps the exact G-code text, and simulates 3D strictly
     * from that G-code.
     */
    fun parseAndLoadGCode(text: String): Pair<Int, Int> {
        pausePlayback()
        val lines = text.lines()
        val parseRes = GCodeParser().parseForPseudocode(text)
        // Store the exact imported G-code text so 3D simulates strictly from it!
        gcodeLines.value = lines
        lastGlineToCmd = emptyMap()
        lastCmdToGLines = emptyMap()
        highlightedGLineIndices.value = emptySet()
        translationWarnings.value = parseRes.warnings

        if (parseRes.recoveredVarMap.isNotEmpty()) {
            val reverseMap = LinkedHashMap<String, Int>()
            parseRes.recoveredVarMap.forEach { (hash, name) ->
                hash.removePrefix("#").toIntOrNull()?.let { reverseMap[name] = it }
            }
            varAddressMap.value = reverseMap
        }
        if (parseRes.extractedVars.isNotEmpty()) {
            variables.value = parseRes.extractedVars
            refreshEvaluatedVarsPreview()
        }
        if (parseRes.commands.isNotEmpty()) {
            commands.value = parseRes.commands
            selectedCommandIndex.value = parseRes.commands.size - 1
            clearRangeSelection()
        }
        labelToNMap.value = parseRes.nLabels.entries.associate { (n, name) -> name to n }
        isGCodeOutdated.value = false
        simulateFromCurrentGCode(extraWarnings = parseRes.warnings)
        return Pair(parseRes.commands.size, parseRes.warnings.size)
    }

    companion object {
        fun defaultPreambleCommands(): List<Command> = listOf(
            Command("UNITS_MM"),
            Command("ABS"),
            Command("PLANE_XY")
        )

        fun defaultPostambleCommands(): List<Command> = listOf(
            Command("SPIN", mapOf("on" to 0)),
            Command("COOL", mapOf("on" to 0)),
            Command("RAPID", mapOf("z" to 20.0)),
            Command("END")
        )
    }
}

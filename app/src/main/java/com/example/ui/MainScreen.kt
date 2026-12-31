package com.example.ui

import android.content.res.Configuration
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.core.FunctionIo
import com.example.model.Command
import com.example.model.FunctionDef
import com.example.model.Tool
import com.example.model.UserVar
import com.example.ui.components.PlayController
import com.example.ui.components.Touch3DView
import com.example.ui.components.rememberCamera3DState
import com.example.ui.dialogs.*
import com.example.ui.tabs.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(viewModel: MainViewModel) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    // State flows
    val tools by viewModel.tools.collectAsState()
    val variables by viewModel.variables.collectAsState()
    val stock by viewModel.stock.collectAsState()
    val commands by viewModel.commands.collectAsState()
    val functions by viewModel.functions.collectAsState()
    val preamble by viewModel.preamble.collectAsState()
    val postamble by viewModel.postamble.collectAsState()
    val settings by viewModel.settings.collectAsState()

    val gcodeLines by viewModel.gcodeLines.collectAsState()
    val segments by viewModel.simulationSegments.collectAsState()
    val bounds by viewModel.simulationBounds.collectAsState()
    val stats by viewModel.simulationStats.collectAsState()
    val collisionIndices by viewModel.collisionIndices.collectAsState()
    val evaluatedVars by viewModel.evaluatedVars.collectAsState()
    val heightMap by viewModel.heightMap.collectAsState()

    val selectedCmdIndex by viewModel.selectedCommandIndex.collectAsState()
    val currentStepIndex by viewModel.currentStepIndex.collectAsState()
    val currentStepT by viewModel.currentStepT.collectAsState()
    val liveCutterHud by viewModel.liveCutterHud.collectAsState()
    val isPlaying by viewModel.isPlaying.collectAsState()
    val speedMultiplier by viewModel.speedMultiplier.collectAsState()
    val currentProjectName by viewModel.currentProjectName.collectAsState()
    val selectedRange by viewModel.selectedRange.collectAsState()

    // Interactive window split ratio (Requirement 1)
    var splitRatio by remember { mutableFloatStateOf(if (isLandscape) 0.50f else 0.46f) }

    // UI Navigation Tab in Work Area (Requirement 2)
    var activeWorkTab by remember { mutableIntStateOf(0) }
    val workTabTitles = listOf("Псевдокод", "G-код", "Инструменты", "Журнал", "Остальное")

    // Dialogs state
    var showMainMenu by remember { mutableStateOf(false) }
    var showCommandDialog by remember { mutableStateOf(false) }
    var commandToEdit by remember { mutableStateOf<Pair<Int, Command>?>(null) }
    var showToolDialog by remember { mutableStateOf(false) }
    var toolToEdit by remember { mutableStateOf<Tool?>(null) }
    var showVarDialog by remember { mutableStateOf(false) }
    var varToEdit by remember { mutableStateOf<UserVar?>(null) }
    var showStockDialog by remember { mutableStateOf(false) }
    var showHelpDialog by remember { mutableStateOf(false) }
    var showGCodeImportDialog by remember { mutableStateOf(false) }
    var showGridSettingsDialog by remember { mutableStateOf(false) }
    var showPreambleDialog by remember { mutableStateOf(false) }
    var showPostambleDialog by remember { mutableStateOf(false) }

    // Function dialogs & SAF export target state
    var showLoadFunctionDialog by remember { mutableStateOf(false) }
    var showFunctionEditorDialog by remember { mutableStateOf(false) }
    var functionToEdit by remember { mutableStateOf<FunctionDef?>(null) }
    var isCreatingFunctionFromEditor by remember { mutableStateOf(false) }
    var functionToCall by remember { mutableStateOf<FunctionDef?>(null) }
    var pendingExportFunction by remember { mutableStateOf<FunctionDef?>(null) }
    var moreInitialSubSection by remember { mutableIntStateOf(0) }

    // Android SAF file pickers (zero storage permissions required)
    val saveProjectLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            viewModel.saveProjectToUri(uri).onSuccess { name ->
                Toast.makeText(context, "Проект сохранён: $name", Toast.LENGTH_SHORT).show()
            }.onFailure { err ->
                Toast.makeText(context, "Ошибка сохранения: ${err.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    val openProjectLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.loadProjectFromUri(uri).onSuccess { (name, count) ->
                activeWorkTab = 0
                Toast.makeText(context, "Открыт $name ($count команд)", Toast.LENGTH_SHORT).show()
            }.onFailure { err ->
                Toast.makeText(context, "Ошибка открытия проекта: ${err.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    val exportGCodeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        if (uri != null) {
            viewModel.exportGCodeToUri(uri).onSuccess { (name, count) ->
                Toast.makeText(context, "G-код сохранён: $name ($count строк)", Toast.LENGTH_SHORT).show()
            }.onFailure { err ->
                Toast.makeText(context, "Ошибка экспорта: ${err.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    val importGCodeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importGCodeFromUri(uri).onSuccess { (name, count, warns) ->
                activeWorkTab = 0
                val msg = if (warns > 0) {
                    "Импортирован $name → $count команд ($warns предупрежд.)"
                } else {
                    "Импортирован $name → $count команд"
                }
                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
            }.onFailure { err ->
                Toast.makeText(context, "Ошибка импорта G-кода: ${err.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    val onSaveProjectPick: () -> Unit = {
        val suggested = currentProjectName.ifBlank { "project.gcp" }
        saveProjectLauncher.launch(suggested)
    }
    val onOpenProjectPick: () -> Unit = {
        openProjectLauncher.launch(arrayOf("*/*"))
    }
    val onExportGCodePick: () -> Unit = {
        if (gcodeLines.isEmpty()) {
            Toast.makeText(context, "Сначала нажмите «Транслировать код»", Toast.LENGTH_SHORT).show()
        } else {
            val baseName = currentProjectName.substringBeforeLast('.').ifBlank { "program" }
            exportGCodeLauncher.launch("${baseName}.tap")
        }
    }
    val onImportGCodePick: () -> Unit = {
        importGCodeLauncher.launch(arrayOf("*/*"))
    }

    val exportFunctionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        val fn = pendingExportFunction
        pendingExportFunction = null
        if (uri != null && fn != null) {
            viewModel.exportFunctionToUri(uri, fn).onSuccess { name ->
                Toast.makeText(context, "Функция ${fn.name} сохранена: $name", Toast.LENGTH_SHORT).show()
            }.onFailure { err ->
                Toast.makeText(context, "Ошибка выгрузки функции: ${err.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    val exportLibraryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            viewModel.exportFunctionLibraryToUri(uri).onSuccess { (name, count) ->
                Toast.makeText(context, "Библиотека сохранена: $name ($count ф.)", Toast.LENGTH_SHORT).show()
            }.onFailure { err ->
                Toast.makeText(context, "Ошибка выгрузки библиотеки: ${err.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    val importFunctionsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importFunctionsFromUri(uri).onSuccess { (name, list) ->
                val msg = if (list.size == 1) {
                    "Загружена функция ${list[0].name} из $name"
                } else {
                    "Загружено функций: ${list.size} из $name"
                }
                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
            }.onFailure { err ->
                Toast.makeText(context, "Ошибка загрузки функции: ${err.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    val onExportFunctionPick: (FunctionDef) -> Unit = { fn ->
        pendingExportFunction = fn
        exportFunctionLauncher.launch("${fn.name}.json")
    }
    val onExportLibraryPick: () -> Unit = {
        if (functions.isEmpty()) {
            Toast.makeText(context, "Библиотека функций пуста", Toast.LENGTH_SHORT).show()
        } else {
            exportLibraryLauncher.launch("functions_library.json")
        }
    }
    val onImportFunctionsPick: () -> Unit = {
        importFunctionsLauncher.launch(arrayOf("*/*"))
    }
    val onSaveToFunctionFromEditor: () -> Unit = {
        functionToEdit = null
        isCreatingFunctionFromEditor = true
        showFunctionEditorDialog = true
    }
    val onCreateNewFunction: () -> Unit = {
        functionToEdit = null
        isCreatingFunctionFromEditor = false
        showFunctionEditorDialog = true
    }
    val onEditExistingFunction: (FunctionDef) -> Unit = { fn ->
        functionToEdit = fn
        isCreatingFunctionFromEditor = false
        showFunctionEditorDialog = true
    }

    val cameraState = rememberCamera3DState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "Mach3 G-Code",
                            fontWeight = FontWeight.Bold,
                            fontSize = 18.sp,
                            color = Color.White
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        if (stats.collisionCount > 0) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = Color(0xFFEF4444)
                            ) {
                                Text(
                                    text = "⛔ ${stats.collisionCount}",
                                    color = Color.White,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                )
                            }
                        } else {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = Color(0xFF065F46)
                            ) {
                                Text(
                                    text = "✓ OK",
                                    color = Color(0xFF34D399),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                },
                actions = {
                    Button(
                        onClick = { showMainMenu = true },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0284C7)),
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        modifier = Modifier
                            .height(38.dp)
                            .padding(end = 8.dp)
                    ) {
                        Icon(Icons.Default.Menu, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Меню", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color(0xFF1E293B),
                    titleContentColor = Color.White
                )
            )
        }
    ) { innerPadding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(Color(0xFF0F172A))
        ) {
            val totalWidth = maxWidth
            val totalHeight = maxHeight
            val density = LocalDensity.current

            if (isLandscape) {
                // Landscape: Horizontal split with interactive draggable vertical divider
                val totalWidthPx = with(density) { totalWidth.toPx() }
                val leftWidth = (totalWidth * splitRatio).coerceIn(200.dp, totalWidth - 250.dp)
                val rightWidth = totalWidth - leftWidth - 20.dp

                Row(modifier = Modifier.fillMaxSize()) {
                    // Left: 3D Simulation + PlayController
                    Column(
                        modifier = Modifier
                            .width(leftWidth)
                            .fillMaxHeight()
                    ) {
                        Box(modifier = Modifier.weight(1f)) {
                            Touch3DView(
                                segments = segments,
                                stock = stock,
                                bounds = bounds,
                                heightMap = heightMap,
                                currentStepIndex = currentStepIndex,
                                currentStepT = currentStepT,
                                liveCutterHud = liveCutterHud,
                                playbackBridge = viewModel.playbackBridge,
                                isPlaying = isPlaying,
                                gridSizeMm = settings.voxelXy,
                                cameraState = cameraState,
                                showToolpath = settings.showToolpath,
                                showMaterial = settings.showMaterial,
                                shadingMode = settings.shadingMode,
                                transparency = settings.transparency,
                                onToggleToolpath = { viewModel.toggleShowToolpath(it) },
                                onToggleMaterial = { viewModel.toggleShowMaterial(it) },
                                onChangeShadingMode = { viewModel.updateShadingMode(it) },
                                onChangeTransparency = { viewModel.updateTransparency(it) },
                                onChangeGridSize = { viewModel.updateGridSize(it) },
                                onOpenGridDialog = { showGridSettingsDialog = true },
                                usedGpu = stats.usedGpu,
                                computeTimeMs = stats.computeTimeMs
                            )
                        }
                        PlayController(
                            currentStep = currentStepIndex,
                            totalSteps = segments.size,
                            isPlaying = isPlaying,
                            speedMultiplier = speedMultiplier,
                            onStepChange = { viewModel.setStepIndex(it) },
                            onPlayPauseToggle = { viewModel.togglePlayPause() },
                            onRewind = { viewModel.rewind() },
                            onFastForward = { viewModel.fastForward() },
                            onSpeedChange = { viewModel.setSpeed(it) }
                        )
                    }

                    // Draggable Vertical Divider Handle
                    Surface(
                        modifier = Modifier
                            .width(20.dp)
                            .fillMaxHeight()
                            .pointerInput(totalWidthPx) {
                                detectHorizontalDragGestures { _, dragAmount ->
                                    if (totalWidthPx > 0f) {
                                        splitRatio = (splitRatio + dragAmount / totalWidthPx).coerceIn(0.20f, 0.80f)
                                    }
                                }
                            },
                        color = Color(0xFF1E293B)
                    ) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Box(
                                modifier = Modifier
                                    .width(4.dp)
                                    .height(48.dp)
                                    .background(Color(0xFF64748B), RoundedCornerShape(2.dp))
                            )
                        }
                    }

                    // Right: Work Area with Tabs
                    Column(
                        modifier = Modifier
                            .width(rightWidth)
                            .fillMaxHeight()
                    ) {
                        WorkTabsHeader(
                            activeTab = activeWorkTab,
                            titles = workTabTitles,
                            collisionCount = stats.collisionCount,
                            onSelectTab = { activeWorkTab = it }
                        )
                        Box(modifier = Modifier.weight(1f)) {
                            WorkTabContent(
                                activeTab = activeWorkTab,
                                viewModel = viewModel,
                                onAddCommand = { showCommandDialog = true },
                                onEditCommand = { idx ->
                                    commandToEdit = Pair(idx, commands[idx])
                                },
                                onAddTool = {
                                    toolToEdit = null
                                    showToolDialog = true
                                },
                                onEditTool = { t ->
                                    toolToEdit = t
                                    showToolDialog = true
                                },
                                onAddVar = {
                                    varToEdit = null
                                    showVarDialog = true
                                },
                                onEditVar = { v ->
                                    varToEdit = v
                                    showVarDialog = true
                                },
                                onEditStock = { showStockDialog = true },
                                onExportGCode = onExportGCodePick,
                                onImportGCode = onImportGCodePick,
                                onPasteGCode = { showGCodeImportDialog = true },
                                moreInitialSubSection = moreInitialSubSection,
                                onSaveToFunction = onSaveToFunctionFromEditor,
                                onLoadFunction = { showLoadFunctionDialog = true },
                                onCallFunction = { fn -> functionToCall = fn },
                                onCreateFunction = onCreateNewFunction,
                                onEditFunction = onEditExistingFunction,
                                onLoadFunctionToEditor = { fn ->
                                    viewModel.loadFunctionIntoEditor(fn)
                                    activeWorkTab = 0
                                    Toast.makeText(context, "Функция ${fn.name} открыта в редакторе", Toast.LENGTH_SHORT).show()
                                },
                                onImportFunctions = onImportFunctionsPick,
                                onExportFunction = onExportFunctionPick,
                                onExportLibrary = onExportLibraryPick,
                                onEditPreamble = { showPreambleDialog = true },
                                onEditPostamble = { showPostambleDialog = true }
                            )
                        }
                    }
                }
            } else {
                // Portrait: Vertical split with interactive draggable horizontal divider
                val totalHeightPx = with(density) { totalHeight.toPx() }
                val topHeight = (totalHeight * splitRatio).coerceIn(120.dp, totalHeight - 160.dp)
                val bottomHeight = totalHeight - topHeight - 20.dp

                Column(modifier = Modifier.fillMaxSize()) {
                    // Top: 3D Simulation View + PlayController
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(topHeight)
                    ) {
                        Box(modifier = Modifier.weight(1f)) {
                            Touch3DView(
                                segments = segments,
                                stock = stock,
                                bounds = bounds,
                                heightMap = heightMap,
                                currentStepIndex = currentStepIndex,
                                currentStepT = currentStepT,
                                liveCutterHud = liveCutterHud,
                                playbackBridge = viewModel.playbackBridge,
                                isPlaying = isPlaying,
                                gridSizeMm = settings.voxelXy,
                                cameraState = cameraState,
                                showToolpath = settings.showToolpath,
                                showMaterial = settings.showMaterial,
                                shadingMode = settings.shadingMode,
                                transparency = settings.transparency,
                                onToggleToolpath = { viewModel.toggleShowToolpath(it) },
                                onToggleMaterial = { viewModel.toggleShowMaterial(it) },
                                onChangeShadingMode = { viewModel.updateShadingMode(it) },
                                onChangeTransparency = { viewModel.updateTransparency(it) },
                                onChangeGridSize = { viewModel.updateGridSize(it) },
                                onOpenGridDialog = { showGridSettingsDialog = true },
                                usedGpu = stats.usedGpu,
                                computeTimeMs = stats.computeTimeMs
                            )
                        }
                        PlayController(
                            currentStep = currentStepIndex,
                            totalSteps = segments.size,
                            isPlaying = isPlaying,
                            speedMultiplier = speedMultiplier,
                            onStepChange = { viewModel.setStepIndex(it) },
                            onPlayPauseToggle = { viewModel.togglePlayPause() },
                            onRewind = { viewModel.rewind() },
                            onFastForward = { viewModel.fastForward() },
                            onSpeedChange = { viewModel.setSpeed(it) }
                        )
                    }

                    // Draggable Horizontal Divider Handle
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(20.dp)
                            .pointerInput(totalHeightPx) {
                                detectVerticalDragGestures { _, dragAmount ->
                                    if (totalHeightPx > 0f) {
                                        splitRatio = (splitRatio + dragAmount / totalHeightPx).coerceIn(0.18f, 0.82f)
                                    }
                                }
                            },
                        color = Color(0xFF1E293B)
                    ) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Box(
                                modifier = Modifier
                                    .width(48.dp)
                                    .height(4.dp)
                                    .background(Color(0xFF64748B), RoundedCornerShape(2.dp))
                            )
                        }
                    }

                    // Bottom: Work Area with Tabs (Requirement 2: Smooth Scrolling Tabs)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(bottomHeight)
                    ) {
                        WorkTabsHeader(
                            activeTab = activeWorkTab,
                            titles = workTabTitles,
                            collisionCount = stats.collisionCount,
                            onSelectTab = { activeWorkTab = it }
                        )
                        Box(modifier = Modifier.weight(1f)) {
                            WorkTabContent(
                                activeTab = activeWorkTab,
                                viewModel = viewModel,
                                onAddCommand = { showCommandDialog = true },
                                onEditCommand = { idx ->
                                    commandToEdit = Pair(idx, commands[idx])
                                },
                                onAddTool = {
                                    toolToEdit = null
                                    showToolDialog = true
                                },
                                onEditTool = { t ->
                                    toolToEdit = t
                                    showToolDialog = true
                                },
                                onAddVar = {
                                    varToEdit = null
                                    showVarDialog = true
                                },
                                onEditVar = { v ->
                                    varToEdit = v
                                    showVarDialog = true
                                },
                                onEditStock = { showStockDialog = true },
                                onExportGCode = onExportGCodePick,
                                onImportGCode = onImportGCodePick,
                                onPasteGCode = { showGCodeImportDialog = true },
                                moreInitialSubSection = moreInitialSubSection,
                                onSaveToFunction = onSaveToFunctionFromEditor,
                                onLoadFunction = { showLoadFunctionDialog = true },
                                onCallFunction = { fn -> functionToCall = fn },
                                onCreateFunction = onCreateNewFunction,
                                onEditFunction = onEditExistingFunction,
                                onLoadFunctionToEditor = { fn ->
                                    viewModel.loadFunctionIntoEditor(fn)
                                    activeWorkTab = 0
                                    Toast.makeText(context, "Функция ${fn.name} открыта в редакторе", Toast.LENGTH_SHORT).show()
                                },
                                onImportFunctions = onImportFunctionsPick,
                                onExportFunction = onExportFunctionPick,
                                onExportLibrary = onExportLibraryPick,
                                onEditPreamble = { showPreambleDialog = true },
                                onEditPostamble = { showPostambleDialog = true }
                            )
                        }
                    }
                }
            }
        }
    }

    // Modal Main Menu Sheet
    if (showMainMenu) {
        MainMenuSheet(
            onDismiss = { showMainMenu = false },
            onNewProject = {
                viewModel.newProject()
                Toast.makeText(context, "Создан новый проект", Toast.LENGTH_SHORT).show()
            },
            onLoadDemo = {
                viewModel.loadDemoProject()
                Toast.makeText(context, "Загружен пример фрезерования", Toast.LENGTH_SHORT).show()
            },
            onSaveProject = onSaveProjectPick,
            onOpenProject = onOpenProjectPick,
            onExportGCode = onExportGCodePick,
            onImportGCode = onImportGCodePick,
            onEditStock = { showStockDialog = true },
            onOpenTools = { activeWorkTab = 2 },
            onOpenFunctions = { moreInitialSubSection = 2; activeWorkTab = 4 },
            onOpenSettings = { moreInitialSubSection = 4; activeWorkTab = 4 },
            onOpenGridDialog = { showGridSettingsDialog = true },
            onOpenHelp = { showHelpDialog = true },
            onRegenerate = {
                val (lineCount, warnCount) = viewModel.translatePseudocodeToGCode()
                val msg = if (warnCount > 0) "Транслировано: $lineCount строк ($warnCount предупрежд.)" else "Транслировано: $lineCount строк"
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            },
            currentProjectName = currentProjectName
        )
    }

    // Command Dialog (Add)
    if (showCommandDialog) {
        CommandDialog(
            initialCommand = null,
            functions = functions,
            knownVariables = evaluatedVars,
            projectVariables = variables,
            projectCommands = commands,
            onDismiss = { showCommandDialog = false },
            onConfirm = { cmd ->
                viewModel.addCommand(cmd)
                showCommandDialog = false
            }
        )
    }

    // Command Dialog (Edit)
    commandToEdit?.let { (idx, cmd) ->
        CommandDialog(
            initialCommand = cmd,
            functions = functions,
            knownVariables = evaluatedVars,
            projectVariables = variables,
            projectCommands = commands,
            onDismiss = { commandToEdit = null },
            onConfirm = { newCmd ->
                viewModel.editCommand(idx, newCmd)
                commandToEdit = null
            }
        )
    }

    // Tool Dialog
    if (showToolDialog) {
        ToolDialog(
            initialTool = toolToEdit,
            projectVariables = variables,
            evaluatedVars = evaluatedVars,
            projectCommands = commands,
            onDismiss = { showToolDialog = false },
            onConfirm = { t ->
                val editing = toolToEdit
                if (editing == null) {
                    viewModel.addTool(t)
                } else {
                    viewModel.editTool(t, previousNumber = editing.number)
                }
                showToolDialog = false
            }
        )
    }

    // Variable Dialog
    if (showVarDialog) {
        VarDialog(
            initialVar = varToEdit,
            projectVariables = variables,
            evaluatedVars = evaluatedVars,
            projectCommands = commands,
            onDismiss = { showVarDialog = false },
            onConfirm = { v ->
                val editing = varToEdit
                if (editing == null) {
                    viewModel.addVariable(v)
                } else {
                    viewModel.editVariable(v, previousName = editing.name)
                }
                showVarDialog = false
            }
        )
    }

    // Stock Dialog
    if (showStockDialog) {
        StockDialog(
            initialStock = stock,
            projectVariables = variables,
            evaluatedVars = evaluatedVars,
            projectCommands = commands,
            onDismiss = { showStockDialog = false },
            onConfirm = { newStock ->
                viewModel.updateStock(newStock)
                showStockDialog = false
            }
        )
    }

    // Help Dialog
    if (showHelpDialog) {
        HelpDialog(onDismiss = { showHelpDialog = false })
    }

    // G-Code Import Dialog
    if (showGCodeImportDialog) {
        var importText by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showGCodeImportDialog = false },
            title = { Text("Импорт G-кода в псевдокод", color = Color.White) },
            text = {
                Column {
                    Text("Вставьте G-код (строки G0, G1, G2, циклы сверления):", color = Color(0xFF94A3B8), fontSize = 12.sp)
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = importText,
                        onValueChange = { importText = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(180.dp),
                        colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White)
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val (count, warns) = viewModel.parseAndLoadGCode(importText)
                        showGCodeImportDialog = false
                        Toast.makeText(context, "Импортировано $count команд ($warns предупреждений)", Toast.LENGTH_SHORT).show()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0284C7))
                ) {
                    Text("Импортировать")
                }
            },
            dismissButton = {
                TextButton(onClick = { showGCodeImportDialog = false }) {
                    Text("Отмена", color = Color(0xFF94A3B8))
                }
            },
            containerColor = Color(0xFF1E293B)
        )
    }

    // Grid Size Dialog (Direct numeric/formula input)
    if (showGridSettingsDialog) {
        GridDialog(
            initialSizeMm = settings.voxelXy,
            stockWidth = stock.x,
            stockHeight = stock.y,
            projectVariables = variables,
            evaluatedVars = evaluatedVars,
            projectCommands = commands,
            onDismiss = { showGridSettingsDialog = false },
            onConfirm = { newSize ->
                viewModel.updateGridSize(newSize)
                showGridSettingsDialog = false
                Toast.makeText(context, "Размер ячейки сетки установлен: $newSize мм", Toast.LENGTH_SHORT).show()
            }
        )
    }

    // Load Function Picker (from PseudocodeTab)
    if (showLoadFunctionDialog) {
        LoadFunctionDialog(
            functions = functions,
            onDismiss = { showLoadFunctionDialog = false },
            onImportFromFile = {
                showLoadFunctionDialog = false
                onImportFunctionsPick()
            },
            onCreateNew = {
                showLoadFunctionDialog = false
                onCreateNewFunction()
            },
            onCallFunction = { fn ->
                showLoadFunctionDialog = false
                functionToCall = fn
            },
            onLoadBodyToEdit = { fn ->
                showLoadFunctionDialog = false
                viewModel.loadFunctionIntoEditor(fn)
                activeWorkTab = 0
                Toast.makeText(context, "Функция ${fn.name} открыта в редакторе", Toast.LENGTH_SHORT).show()
            },
            onInsertBodyCopy = { fn ->
                showLoadFunctionDialog = false
                viewModel.insertFunctionBodyIntoEditor(fn)
                activeWorkTab = 0
                Toast.makeText(context, "Вставлено ${fn.body.size} команд из ${fn.name}", Toast.LENGTH_SHORT).show()
            }
        )
    }

    // Function Editor Dialog (Create from scratch, Save from editor, or Edit existing)
    if (showFunctionEditorDialog) {
        FunctionEditorDialog(
            initialFunction = functionToEdit,
            editorCommands = commands,
            selectedCommandIndex = selectedCmdIndex,
            initialRange = if (isCreatingFunctionFromEditor) selectedRange else null,
            projectVariables = variables,
            existingFunctionNames = functions.map { it.name }.toSet(),
            isCreatingFromEditor = isCreatingFunctionFromEditor,
            onDismiss = { showFunctionEditorDialog = false },
            onOpenBodyInEditor = { fn ->
                viewModel.saveFunction(fn, oldName = functionToEdit?.name)
                showFunctionEditorDialog = false
                viewModel.loadFunctionIntoEditor(fn)
                activeWorkTab = 0
                Toast.makeText(context, "Тело ${fn.name} открыто в редакторе", Toast.LENGTH_SHORT).show()
            },
            onSave = { result ->
                val fn = result.functionDef
                viewModel.saveFunction(fn, oldName = functionToEdit?.name)
                if (result.replaceRange != null) {
                    val argDefaults = fn.params.associate { it.name to it.defaultVal }
                    val callCmd = FunctionIo.buildCallCommand(
                        fn = fn,
                        argValuesByParam = argDefaults,
                        mode = result.callMode,
                        paramOrder = fn.params.map { it.name }
                    )
                    viewModel.replaceRangeWithFunctionCall(
                        fromIdx = result.replaceRange.first,
                        toIdx = result.replaceRange.last,
                        callCmd = callCmd
                    )
                } else {
                    viewModel.clearRangeSelection()
                }
                showFunctionEditorDialog = false
                Toast.makeText(
                    context,
                    "Функция ${fn.name}(${fn.params.joinToString(", ") { it.name }}) сохранена",
                    Toast.LENGTH_SHORT
                ).show()
                if (result.exportToFile) {
                    onExportFunctionPick(fn)
                }
            }
        )
    }

    // Ordered Function Call Binding Dialog
    functionToCall?.let { fn ->
        FunctionCallDialog(
            functionDef = fn,
            projectVariables = variables,
            evaluatedVars = evaluatedVars,
            projectCommands = commands,
            onDismiss = { functionToCall = null },
            onInsertBody = {
                viewModel.insertFunctionBodyIntoEditor(fn)
                functionToCall = null
                activeWorkTab = 0
                Toast.makeText(context, "Вставлено ${fn.body.size} команд из ${fn.name}", Toast.LENGTH_SHORT).show()
            },
            onConfirmCall = { callCmd ->
                viewModel.addCommand(callCmd)
                functionToCall = null
                activeWorkTab = 0
                val sig = FunctionIo.formatCallSignature(callCmd, fn, includeMode = true)
                Toast.makeText(context, "Добавлен вызов: $sig", Toast.LENGTH_SHORT).show()
            }
        )
    }

    // Preamble Editor Dialog
    if (showPreambleDialog) {
        AffixEditorDialog(
            title = "Начало программы",
            subtitle = "Команды, добавляемые перед основным G-кодом (Preamble)",
            initialCommands = preamble,
            defaultCommands = MainViewModel.defaultPreambleCommands(),
            functions = functions,
            knownVariables = evaluatedVars,
            projectVariables = variables,
            projectCommands = commands,
            onDismiss = { showPreambleDialog = false },
            onConfirm = { updated ->
                viewModel.updatePreamble(updated)
                showPreambleDialog = false
                Toast.makeText(context, "Начало программы обновлено (${updated.size} ком.)", Toast.LENGTH_SHORT).show()
            }
        )
    }

    // Postamble Editor Dialog
    if (showPostambleDialog) {
        AffixEditorDialog(
            title = "Конец программы",
            subtitle = "Команды, добавляемые после основного G-кода (Postamble)",
            initialCommands = postamble,
            defaultCommands = MainViewModel.defaultPostambleCommands(),
            functions = functions,
            knownVariables = evaluatedVars,
            projectVariables = variables,
            projectCommands = commands,
            onDismiss = { showPostambleDialog = false },
            onConfirm = { updated ->
                viewModel.updatePostamble(updated)
                showPostambleDialog = false
                Toast.makeText(context, "Конец программы обновлён (${updated.size} ком.)", Toast.LENGTH_SHORT).show()
            }
        )
    }
}

@Composable
private fun WorkTabsHeader(
    activeTab: Int,
    titles: List<String>,
    collisionCount: Int,
    onSelectTab: (Int) -> Unit
) {
    val icons: List<ImageVector> = listOf(
        Icons.Default.Code,
        Icons.Default.Terminal,
        Icons.Default.Build,
        Icons.Default.Assessment,
        Icons.Default.MoreHoriz
    )

    ScrollableTabRow(
        selectedTabIndex = activeTab,
        edgePadding = 12.dp,
        containerColor = Color(0xFF1E293B),
        contentColor = Color(0xFF38BDF8),
        modifier = Modifier
            .fillMaxWidth()
            .height(50.dp)
    ) {
        titles.forEachIndexed { index, title ->
            val isSelected = activeTab == index
            Tab(
                selected = isSelected,
                onClick = { onSelectTab(index) },
                text = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = icons.getOrElse(index) { Icons.Default.Circle },
                            contentDescription = null,
                            tint = if (isSelected) Color(0xFF38BDF8) else Color(0xFF94A3B8),
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = title,
                            fontSize = 13.sp,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                        )
                        if (index == 3 && collisionCount > 0) {
                            Spacer(modifier = Modifier.width(4.dp))
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = Color(0xFFEF4444)
                            ) {
                                Text(
                                    text = "$collisionCount",
                                    color = Color.White,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                )
                            }
                        }
                    }
                }
            )
        }
    }
}

@Composable
private fun WorkTabContent(
    activeTab: Int,
    viewModel: MainViewModel,
    onAddCommand: () -> Unit,
    onEditCommand: (Int) -> Unit,
    onAddTool: () -> Unit,
    onEditTool: (Tool) -> Unit,
    onAddVar: () -> Unit,
    onEditVar: (UserVar) -> Unit,
    onEditStock: () -> Unit,
    onExportGCode: () -> Unit,
    onImportGCode: () -> Unit,
    onPasteGCode: () -> Unit,
    moreInitialSubSection: Int = 0,
    onSaveToFunction: () -> Unit = {},
    onLoadFunction: () -> Unit = {},
    onCallFunction: (FunctionDef) -> Unit = {},
    onCreateFunction: () -> Unit = {},
    onEditFunction: (FunctionDef) -> Unit = {},
    onLoadFunctionToEditor: (FunctionDef) -> Unit = {},
    onImportFunctions: () -> Unit = {},
    onExportFunction: (FunctionDef) -> Unit = {},
    onExportLibrary: () -> Unit = {},
    onEditPreamble: () -> Unit = {},
    onEditPostamble: () -> Unit = {}
) {
    val commands by viewModel.commands.collectAsState()
    val selectedIndex by viewModel.selectedCommandIndex.collectAsState()
    val collisionIndices by viewModel.collisionIndices.collectAsState()
    val gcodeLines by viewModel.gcodeLines.collectAsState()
    val settings by viewModel.settings.collectAsState()
    val tools by viewModel.tools.collectAsState()
    val stats by viewModel.simulationStats.collectAsState()
    val variables by viewModel.variables.collectAsState()
    val stock by viewModel.stock.collectAsState()
    val functions by viewModel.functions.collectAsState()
    val editingFunctionName by viewModel.editingFunctionName.collectAsState()
    val isRangeSelectMode by viewModel.isRangeSelectMode.collectAsState()
    val selectedRange by viewModel.selectedRange.collectAsState()
    val preamble by viewModel.preamble.collectAsState()
    val postamble by viewModel.postamble.collectAsState()
    val evaluatedVars by viewModel.evaluatedVars.collectAsState()
    val isGCodeOutdated by viewModel.isGCodeOutdated.collectAsState()
    val translationWarnings by viewModel.translationWarnings.collectAsState()
    val varAddressMap by viewModel.varAddressMap.collectAsState()
    val labelToNMap by viewModel.labelToNMap.collectAsState()
    val highlightedGLineIndices by viewModel.highlightedGLineIndices.collectAsState()
    val context = LocalContext.current

    val onTranslate: () -> Unit = {
        val (lineCount, warnCount) = viewModel.translatePseudocodeToGCode()
        val msg = if (warnCount > 0) "Mach3 G-код: $lineCount строк ($warnCount предупрежд.)" else "Mach3 G-код готов: $lineCount строк"
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
    }

    when (activeTab) {
        0 -> {
            PseudocodeTab(
                commands = commands,
                selectedIndex = selectedIndex,
                collisionCommandIndices = collisionIndices,
                isGCodeOutdated = isGCodeOutdated,
                labelToNMap = labelToNMap,
                functions = functions,
                editingFunctionName = editingFunctionName,
                isRangeSelectMode = isRangeSelectMode,
                selectedRange = selectedRange,
                onTranslateCode = onTranslate,
                onSelectIndex = { viewModel.selectCommand(it) },
                onAddCommand = onAddCommand,
                onEditCommand = onEditCommand,
                onDeleteCommand = { viewModel.deleteCommand(it) },
                onMoveCommand = { idx, delta -> viewModel.moveCommand(idx, delta) },
                onDuplicateCommand = { viewModel.duplicateCommand(it) },
                onSaveToFunction = onSaveToFunction,
                onLoadFunction = onLoadFunction,
                onSaveEditingFunction = {
                    val saved = viewModel.saveEditingFunctionBody()
                    if (saved != null) {
                        Toast.makeText(context, "Функция ${saved.name} обновлена (${saved.body.size} команд)", Toast.LENGTH_SHORT).show()
                    }
                },
                onCloseEditingFunction = {
                    viewModel.closeFunctionEditor(restoreMain = true)
                    Toast.makeText(context, "Возврат к основной программе", Toast.LENGTH_SHORT).show()
                },
                onToggleRangeSelectMode = { viewModel.toggleRangeSelectMode() },
                onStartRangeAt = { idx -> viewModel.startRangeSelectionAt(idx) },
                onRangeTap = { idx -> viewModel.handleRangeTap(idx) },
                onClearRange = { viewModel.clearRangeSelection() }
            )
        }
        1 -> {
            GCodeTab(
                gcodeLines = gcodeLines,
                unrollLoops = settings.unrollLoops,
                isGCodeOutdated = isGCodeOutdated,
                warnings = translationWarnings,
                highlightedLineIndices = highlightedGLineIndices,
                onTranslateCode = onTranslate,
                onToggleUnrollLoops = {
                    viewModel.updateSettings(settings.copy(unrollLoops = it))
                },
                onApplyEditedGCode = { raw ->
                    val (lineCount, warnCount) = viewModel.updateRawGCodeAndSimulate(raw)
                    val msg = if (warnCount > 0) "3D по G-коду: $lineCount строк ($warnCount предупрежд.)" else "3D пересчитано по G-коду ($lineCount строк)"
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                },
                onExportGCode = onExportGCode,
                onImportGCode = onImportGCode,
                onPasteGCode = onPasteGCode
            )
        }
        2 -> {
            ToolsTab(
                tools = tools,
                onAddTool = onAddTool,
                onEditTool = onEditTool,
                onDeleteTool = { viewModel.deleteTool(it) },
                onExportCsv = {},
                onImportCsv = {}
            )
        }
        3 -> {
            LogTab(
                stats = stats,
                onSelectCollision = { cmdIdx ->
                    viewModel.selectCommand(cmdIdx)
                }
            )
        }
        4 -> {
            MoreTab(
                variables = variables,
                stock = stock,
                functions = functions,
                preamble = preamble,
                postamble = postamble,
                settings = settings,
                evaluatedVars = evaluatedVars,
                varAddressMap = varAddressMap,
                commands = commands,
                onAddVar = onAddVar,
                onEditVar = onEditVar,
                onDeleteVar = { viewModel.deleteVariable(it) },
                onEditStock = onEditStock,
                onInsertFunction = onCallFunction,
                onCreateFunction = onCreateFunction,
                onEditFunction = onEditFunction,
                onDeleteFunction = { fn ->
                    viewModel.deleteFunction(fn.name)
                    Toast.makeText(context, "Функция ${fn.name} удалена", Toast.LENGTH_SHORT).show()
                },
                onLoadFunctionToEditor = onLoadFunctionToEditor,
                onImportFunctions = onImportFunctions,
                onExportFunction = onExportFunction,
                onExportLibrary = onExportLibrary,
                onEditPreamble = onEditPreamble,
                onEditPostamble = onEditPostamble,
                onUpdateSettings = { viewModel.updateSettings(it) },
                initialSubSection = moreInitialSubSection
            )
        }
    }
}

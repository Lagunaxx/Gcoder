package com.example.ui.tabs

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import java.util.Locale
import com.example.core.FormulaEval
import com.example.model.*
import com.example.ui.dialogs.AutocompleteHelper
import com.example.ui.dialogs.AutocompleteMode
import com.example.ui.dialogs.AutocompleteOutlinedTextField

@Composable
fun MoreTab(
    variables: List<UserVar>,
    stock: Stock,
    functions: List<FunctionDef>,
    preamble: List<Command>,
    postamble: List<Command>,
    settings: SimSettings,
    evaluatedVars: Map<String, Double>,
    varAddressMap: Map<String, Int> = emptyMap(),
    commands: List<Command> = emptyList(),
    onAddVar: () -> Unit,
    onEditVar: (UserVar) -> Unit,
    onDeleteVar: (UserVar) -> Unit,
    onEditStock: () -> Unit,
    onInsertFunction: (FunctionDef) -> Unit,
    onCreateFunction: () -> Unit = {},
    onEditFunction: (FunctionDef) -> Unit = {},
    onDeleteFunction: (FunctionDef) -> Unit = {},
    onLoadFunctionToEditor: (FunctionDef) -> Unit = {},
    onImportFunctions: () -> Unit = {},
    onExportFunction: (FunctionDef) -> Unit = {},
    onExportLibrary: () -> Unit = {},
    onEditPreamble: () -> Unit,
    onEditPostamble: () -> Unit,
    onUpdateSettings: (SimSettings) -> Unit,
    initialSubSection: Int = 0,
    modifier: Modifier = Modifier
) {
    var subSection by remember(initialSubSection) { mutableIntStateOf(initialSubSection) }
    val subSections = listOf("Переменные", "Заготовка", "Функции", "Начало/Конец", "Настройки")

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF0F172A))
    ) {
        // Horizontal Chip Selector
        ScrollableTabRow(
            selectedTabIndex = subSection,
            edgePadding = 8.dp,
            containerColor = Color(0xFF1E293B),
            contentColor = Color(0xFF38BDF8),
            modifier = Modifier.fillMaxWidth().height(44.dp)
        ) {
            subSections.forEachIndexed { index, label ->
                Tab(
                    selected = subSection == index,
                    onClick = { subSection = index },
                    text = {
                        Text(
                            text = label,
                            fontSize = 12.sp,
                            fontWeight = if (subSection == index) FontWeight.Bold else FontWeight.Normal
                        )
                    }
                )
            }
        }

        // Sub-section content
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(8.dp)
        ) {
            when (subSection) {
                0 -> {
                    // Variables Section
                    Column(modifier = Modifier.fillMaxSize()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Именованные переменные", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                            Button(
                                onClick = onAddVar,
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0284C7)),
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.height(36.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp)
                            ) {
                                Icon(Icons.Default.Add, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Переменная", fontSize = 12.sp)
                            }
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        if (variables.isEmpty()) {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text("Нет переменных. Добавьте W, L, STEP...", color = Color(0xFF64748B), fontSize = 13.sp)
                            }
                        } else {
                            LazyColumn(modifier = Modifier.fillMaxSize()) {
                                items(variables) { v ->
                                    val calcVal = evaluatedVars[v.name]
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = Color(0xFF1E293B),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 3.dp)
                                            .clickable { onEditVar(v) }
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(10.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            val machAddr = varAddressMap[v.name]
                                            Column(modifier = Modifier.width(78.dp)) {
                                                Text(
                                                    text = v.name,
                                                    color = Color(0xFF38BDF8),
                                                    fontFamily = FontFamily.Monospace,
                                                    fontWeight = FontWeight.Bold,
                                                    fontSize = 13.sp
                                                )
                                                if (machAddr != null) {
                                                    Text(
                                                        text = "#$machAddr",
                                                        color = Color(0xFF2DD4BF),
                                                        fontFamily = FontFamily.Monospace,
                                                        fontSize = 10.sp
                                                    )
                                                }
                                            }
                                            Text(
                                                text = "= ${v.value}",
                                                color = Color.White,
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 13.sp,
                                                modifier = Modifier.weight(1f)
                                            )
                                            if (calcVal != null) {
                                                Text(
                                                    text = "(%.2f)".format(calcVal),
                                                    color = Color(0xFF4ADE80),
                                                    fontFamily = FontFamily.Monospace,
                                                    fontSize = 12.sp
                                                )
                                            }
                                            Spacer(modifier = Modifier.width(6.dp))
                                            IconButton(
                                                onClick = { onDeleteVar(v) },
                                                modifier = Modifier.size(32.dp)
                                            ) {
                                                Icon(Icons.Default.Delete, contentDescription = "Удалить", tint = Color(0xFFEF4444), modifier = Modifier.size(16.dp))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                1 -> {
                    // Stock Section
                    Column(modifier = Modifier.fillMaxSize()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Параметры заготовки", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                            Button(
                                onClick = onEditStock,
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0284C7)),
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.height(36.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp)
                            ) {
                                Icon(Icons.Default.Edit, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Изменить", fontSize = 12.sp)
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = Color(0xFF1E293B),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(14.dp)) {
                                Text("Габариты заготовки:", color = Color(0xFF38BDF8), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                Spacer(modifier = Modifier.height(6.dp))
                                Text("• Длина X: ${stock.x} мм", color = Color(0xFFCBD5E1), fontSize = 13.sp)
                                Text("• Ширина Y: ${stock.y} мм", color = Color(0xFFCBD5E1), fontSize = 13.sp)
                                Text("• Высота Z: ${stock.z} мм", color = Color(0xFFCBD5E1), fontSize = 13.sp)
                                Spacer(modifier = Modifier.height(10.dp))
                                Text("Смещение нуля (G54):", color = Color(0xFF38BDF8), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                Spacer(modifier = Modifier.height(6.dp))
                                Text("• Смещение X: ${stock.px} мм", color = Color(0xFFCBD5E1), fontSize = 13.sp)
                                Text("• Смещение Y: ${stock.py} мм", color = Color(0xFFCBD5E1), fontSize = 13.sp)
                                Text("• Верх Z: ${stock.pz} мм", color = Color(0xFFCBD5E1), fontSize = 13.sp)
                                Spacer(modifier = Modifier.height(10.dp))
                                Text("• Статус: ${if (stock.visible) "Отображается в 3D" else "Скрыта"}", color = if (stock.visible) Color(0xFF4ADE80) else Color(0xFF94A3B8), fontSize = 12.sp)
                            }
                        }
                    }
                }
                2 -> {
                    // Functions Library with Create / Import / Export / Edit / Load-to-editor
                    Column(modifier = Modifier.fillMaxSize()) {
                        Text("Библиотека функций", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        Spacer(modifier = Modifier.height(6.dp))

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Button(
                                onClick = onCreateFunction,
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0284C7)),
                                shape = RoundedCornerShape(8.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("create_function_button")
                            ) {
                                Icon(Icons.Default.Add, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Создать", fontSize = 12.sp, color = Color.White)
                            }

                            OutlinedButton(
                                onClick = onImportFunctions,
                                shape = RoundedCornerShape(8.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("import_functions_button")
                            ) {
                                Icon(Icons.Default.FileUpload, contentDescription = null, tint = Color(0xFF38BDF8), modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Загрузить", fontSize = 12.sp, color = Color(0xFF38BDF8))
                            }

                            OutlinedButton(
                                onClick = onExportLibrary,
                                enabled = functions.isNotEmpty(),
                                shape = RoundedCornerShape(8.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("export_library_button")
                            ) {
                                Icon(Icons.Default.FileDownload, contentDescription = null, tint = Color(0xFF6EE7B7), modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Выгрузить все", fontSize = 12.sp, color = Color(0xFF6EE7B7))
                            }
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        if (functions.isEmpty()) {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text("Библиотека пуста. Создайте функцию или загрузите файл.", color = Color(0xFF64748B), fontSize = 13.sp)
                            }
                        } else {
                            LazyColumn(modifier = Modifier.fillMaxSize()) {
                                items(functions, key = { it.name }) { fn ->
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = Color(0xFF1E293B),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 4.dp)
                                    ) {
                                        Column(modifier = Modifier.padding(12.dp)) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(
                                                    text = "${fn.name}(${fn.params.joinToString(", ") { it.name }})",
                                                    color = Color(0xFF38BDF8),
                                                    fontWeight = FontWeight.Bold,
                                                    fontFamily = FontFamily.Monospace,
                                                    fontSize = 13.sp,
                                                    modifier = Modifier.weight(1f)
                                                )
                                                Text(
                                                    text = "${fn.body.size} ком.",
                                                    color = Color(0xFF64748B),
                                                    fontSize = 11.sp
                                                )
                                            }
                                            if (fn.title.isNotBlank()) {
                                                Spacer(modifier = Modifier.height(3.dp))
                                                Text(fn.title, color = Color.White, fontWeight = FontWeight.Medium, fontSize = 13.sp)
                                            }
                                            if (fn.description.isNotBlank()) {
                                                Spacer(modifier = Modifier.height(2.dp))
                                                Text(fn.description, color = Color(0xFF94A3B8), fontSize = 11.sp)
                                            }
                                            if (fn.params.isNotEmpty()) {
                                                Spacer(modifier = Modifier.height(4.dp))
                                                Text(
                                                    text = fn.params.mapIndexed { idx, p -> "#${idx + 1} ${p.name}=${p.defaultVal}" }.joinToString(", "),
                                                    color = Color(0xFF64748B),
                                                    fontSize = 10.sp,
                                                    fontFamily = FontFamily.Monospace
                                                )
                                            }

                                            Spacer(modifier = Modifier.height(8.dp))

                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .horizontalScroll(rememberScrollState()),
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Button(
                                                    onClick = { onInsertFunction(fn) },
                                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF059669)),
                                                    shape = RoundedCornerShape(6.dp),
                                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                                    modifier = Modifier.heightIn(min = 48.dp)
                                                ) {
                                                    Text("Вызвать", fontSize = 11.sp, color = Color.White, fontWeight = FontWeight.Bold)
                                                }
                                                OutlinedButton(
                                                    onClick = { onLoadFunctionToEditor(fn) },
                                                    shape = RoundedCornerShape(6.dp),
                                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                                    modifier = Modifier.heightIn(min = 48.dp)
                                                ) {
                                                    Text("В ред.", fontSize = 11.sp, color = Color(0xFF38BDF8))
                                                }
                                                IconButton(onClick = { onEditFunction(fn) }) {
                                                    Icon(Icons.Default.Edit, contentDescription = "Параметры функции", tint = Color(0xFFCBD5E1))
                                                }
                                                IconButton(onClick = { onExportFunction(fn) }) {
                                                    Icon(Icons.Default.FileDownload, contentDescription = "Выгрузить функцию", tint = Color(0xFF6EE7B7))
                                                }
                                                IconButton(onClick = { onDeleteFunction(fn) }) {
                                                    Icon(Icons.Default.Delete, contentDescription = "Удалить функцию", tint = Color(0xFFEF4444))
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                3 -> {
                    // Preamble / Postamble
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                    ) {
                        Text("Начало и Конец программы", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        Spacer(modifier = Modifier.height(10.dp))

                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = Color(0xFF1E293B),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("edit_preamble_card")
                                .clickable { onEditPreamble() }
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("Начало программы (Preamble):", color = Color(0xFF38BDF8), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                    IconButton(
                                        onClick = onEditPreamble,
                                        modifier = Modifier.testTag("edit_preamble_button")
                                    ) {
                                        Icon(Icons.Default.Edit, contentDescription = "Редактировать начало программы", tint = Color(0xFF38BDF8), modifier = Modifier.size(18.dp))
                                    }
                                }
                                Text(
                                    text = if (preamble.isEmpty()) "Список пуст (нажмите для редактирования)" else preamble.joinToString("\n") { "• ${it.toPseudo()}" },
                                    color = if (preamble.isEmpty()) Color(0xFF64748B) else Color(0xFFCBD5E1),
                                    fontSize = 12.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = Color(0xFF1E293B),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("edit_postamble_card")
                                .clickable { onEditPostamble() }
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("Конец программы (Postamble):", color = Color(0xFF38BDF8), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                    IconButton(
                                        onClick = onEditPostamble,
                                        modifier = Modifier.testTag("edit_postamble_button")
                                    ) {
                                        Icon(Icons.Default.Edit, contentDescription = "Редактировать конец программы", tint = Color(0xFF38BDF8), modifier = Modifier.size(18.dp))
                                    }
                                }
                                Text(
                                    text = if (postamble.isEmpty()) "Список пуст (нажмите для редактирования)" else postamble.joinToString("\n") { "• ${it.toPseudo()}" },
                                    color = if (postamble.isEmpty()) Color(0xFF64748B) else Color(0xFFCBD5E1),
                                    fontSize = 12.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                        }
                    }
                }
                4 -> {
                    // Settings Section
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                    ) {
                        Text("Настройки симуляции", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        Spacer(modifier = Modifier.height(10.dp))

                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = Color(0xFF1E293B),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(14.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(
                                        checked = settings.showMaterial,
                                        onCheckedChange = { onUpdateSettings(settings.copy(showMaterial = it)) },
                                        colors = CheckboxDefaults.colors(checkedColor = Color(0xFF059669))
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Отображать фрезерование (3D снятие материала)", color = Color.White, fontSize = 13.sp)
                                }

                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(
                                        checked = settings.showToolpath,
                                        onCheckedChange = { onUpdateSettings(settings.copy(showToolpath = it)) },
                                        colors = CheckboxDefaults.colors(checkedColor = Color(0xFF0284C7))
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Отображать траектории (G0/G1/G2)", color = Color.White, fontSize = 13.sp)
                                }

                                Spacer(modifier = Modifier.height(8.dp))
                                Text("Режим поверхности (шейдинг):", color = Color(0xFF38BDF8), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                Spacer(modifier = Modifier.height(4.dp))
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    val modes = listOf(
                                        Pair(ShadingMode.SOLID, "Сплошной"),
                                        Pair(ShadingMode.WIREFRAME, "Сетка (каркас)"),
                                        Pair(ShadingMode.TRANSPARENT, "Прозрачный")
                                    )
                                    for ((m, label) in modes) {
                                        val isSel = settings.shadingMode == m
                                        FilterChip(
                                            selected = isSel,
                                            onClick = { onUpdateSettings(settings.copy(shadingMode = m)) },
                                            label = { Text(label, fontSize = 11.sp) },
                                            colors = FilterChipDefaults.filterChipColors(
                                                selectedContainerColor = Color(0xFF0284C7),
                                                selectedLabelColor = Color.White
                                            ),
                                            modifier = Modifier.height(32.dp)
                                        )
                                    }
                                }

                                Spacer(modifier = Modifier.height(8.dp))
                                Text("Прозрачность заготовки: ${(settings.transparency * 100).toInt()}%", color = Color(0xFF38BDF8), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                Slider(
                                    value = settings.transparency,
                                    onValueChange = { onUpdateSettings(settings.copy(transparency = it)) },
                                    valueRange = 0.15f..1.0f,
                                    colors = SliderDefaults.colors(thumbColor = Color(0xFF38BDF8), activeTrackColor = Color(0xFF0284C7))
                                )

                                Spacer(modifier = Modifier.height(8.dp))
                                Text("Размер ячейки сетки (вводимая величина):", color = Color(0xFF38BDF8), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                Spacer(modifier = Modifier.height(4.dp))
                                val gridSuggestions = remember(variables, evaluatedVars, commands) {
                                    AutocompleteHelper.collectProjectVariables(variables, evaluatedVars, commands)
                                }
                                var gridInputText by remember(settings.voxelXy) {
                                    mutableStateOf(String.format(Locale.US, "%.2f", settings.voxelXy).trimEnd('0').trimEnd('.'))
                                }
                                val gridEval = remember(gridInputText, evaluatedVars) {
                                    val t = gridInputText.trim()
                                    if (t.isEmpty()) Triple(null, null, false)
                                    else {
                                        val fe = FormulaEval(evaluatedVars)
                                        val v = fe.resolveNumber(t)
                                        Triple(if (fe.lastError == null) v else null, fe.lastError, !FormulaEval.isPlainNumberLiteral(t))
                                    }
                                }
                                val parsedGridInput = gridEval.first
                                val gridEvalError = gridEval.second
                                val isGridExpr = gridEval.third
                                val isGridValid = parsedGridInput != null && gridEvalError == null && parsedGridInput in 0.1..20.0

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    AutocompleteOutlinedTextField(
                                        value = gridInputText,
                                        onValueChange = {
                                            gridInputText = it
                                            val fe = FormulaEval(evaluatedVars)
                                            val p = fe.resolveNumber(it)
                                            if (it.isNotBlank() && fe.lastError == null && p in 0.1..20.0) {
                                                onUpdateSettings(settings.copy(voxelXy = p, autoVoxelXy = false))
                                            }
                                        },
                                        suggestions = gridSuggestions,
                                        mode = AutocompleteMode.EXPRESSION,
                                        label = { Text("Размер ячейки (мм)") },
                                        placeholder = { Text("например: 1.0 или STEP/10") },
                                        isError = !isGridValid && gridInputText.isNotBlank(),
                                        supportingText = when {
                                            gridEvalError != null && gridInputText.isNotBlank() -> {
                                                { Text(gridEvalError, color = Color(0xFFEF4444), fontSize = 10.sp) }
                                            }
                                            !isGridValid && gridInputText.isNotBlank() -> {
                                                { Text("Диапазон: 0.1..20.0 мм", color = Color(0xFFEF4444), fontSize = 10.sp) }
                                            }
                                            isGridValid && isGridExpr && parsedGridInput != null -> {
                                                {
                                                    Text(
                                                        "= ${FormulaEval.formatCleanNumber(parsedGridInput)} мм",
                                                        color = Color(0xFF34D399),
                                                        fontSize = 10.sp,
                                                        fontFamily = FontFamily.Monospace
                                                    )
                                                }
                                            }
                                            else -> null
                                        },
                                        modifier = Modifier.weight(1f),
                                        fieldModifier = Modifier.testTag("settings_grid_input"),
                                        popupTestTag = "settings_grid_popup"
                                    )

                                    Spacer(modifier = Modifier.width(6.dp))

                                    // Stepper -0.1
                                    Button(
                                        onClick = {
                                            val cur = parsedGridInput ?: settings.voxelXy
                                            val updated = (cur - 0.1).coerceIn(0.1, 20.0)
                                            gridInputText = String.format(Locale.US, "%.2f", updated).trimEnd('0').trimEnd('.')
                                            onUpdateSettings(settings.copy(voxelXy = updated, autoVoxelXy = false))
                                        },
                                        contentPadding = PaddingValues(0.dp),
                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF334155)),
                                        shape = RoundedCornerShape(8.dp),
                                        modifier = Modifier
                                            .size(44.dp)
                                            .padding(top = 4.dp)
                                    ) {
                                        Text("-0.1", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color.White)
                                    }

                                    Spacer(modifier = Modifier.width(4.dp))

                                    // Stepper +0.1
                                    Button(
                                        onClick = {
                                            val cur = parsedGridInput ?: settings.voxelXy
                                            val updated = (cur + 0.1).coerceIn(0.1, 20.0)
                                            gridInputText = String.format(Locale.US, "%.2f", updated).trimEnd('0').trimEnd('.')
                                            onUpdateSettings(settings.copy(voxelXy = updated, autoVoxelXy = false))
                                        },
                                        contentPadding = PaddingValues(0.dp),
                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF334155)),
                                        shape = RoundedCornerShape(8.dp),
                                        modifier = Modifier
                                            .size(44.dp)
                                            .padding(top = 4.dp)
                                    ) {
                                        Text("+0.1", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color.White)
                                    }
                                }

                                Text(
                                    text = "Задается числом в миллиметрах (от 0.1 до 20.0 мм). Меньший шаг повышает детализацию 3D среза, больший — ускоряет симуляцию.",
                                    color = Color(0xFF94A3B8),
                                    fontSize = 11.sp,
                                    lineHeight = 15.sp,
                                    modifier = Modifier.padding(top = 4.dp)
                                )

                                Spacer(modifier = Modifier.height(12.dp))
                                Text("Периодичность прорисовки среза (в диаметрах фрезы):", color = Color(0xFF38BDF8), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                Spacer(modifier = Modifier.height(4.dp))
                                var cutStepInputText by remember(settings.cutStepInDiameters) {
                                    mutableStateOf(String.format(Locale.US, "%.2f", settings.cutStepInDiameters).trimEnd('0').trimEnd('.'))
                                }
                                val cutStepEval = remember(cutStepInputText, evaluatedVars) {
                                    val t = cutStepInputText.trim()
                                    if (t.isEmpty()) Triple(null, null, false)
                                    else {
                                        val fe = FormulaEval(evaluatedVars)
                                        val v = fe.resolveNumber(t)
                                        Triple(if (fe.lastError == null) v else null, fe.lastError, !FormulaEval.isPlainNumberLiteral(t))
                                    }
                                }
                                val parsedCutStep = cutStepEval.first
                                val cutStepError = cutStepEval.second
                                val isCutStepExpr = cutStepEval.third
                                val isCutStepValid = parsedCutStep != null && cutStepError == null && parsedCutStep in 0.1..10.0

                                AutocompleteOutlinedTextField(
                                    value = cutStepInputText,
                                    onValueChange = {
                                        cutStepInputText = it
                                        val fe = FormulaEval(evaluatedVars)
                                        val p = fe.resolveNumber(it)
                                        if (it.isNotBlank() && fe.lastError == null && p in 0.1..10.0) {
                                            onUpdateSettings(settings.copy(cutStepInDiameters = p))
                                        }
                                    },
                                    suggestions = gridSuggestions,
                                    mode = AutocompleteMode.EXPRESSION,
                                    label = { Text("Шаг прорисовки (D)") },
                                    placeholder = { Text("по умолчанию: 1") },
                                    isError = !isCutStepValid && cutStepInputText.isNotBlank(),
                                    supportingText = when {
                                        cutStepError != null && cutStepInputText.isNotBlank() -> {
                                            { Text(cutStepError, color = Color(0xFFEF4444), fontSize = 10.sp) }
                                        }
                                        !isCutStepValid && cutStepInputText.isNotBlank() -> {
                                            { Text("Диапазон: 0.1..10.0 D", color = Color(0xFFEF4444), fontSize = 10.sp) }
                                        }
                                        isCutStepValid && isCutStepExpr && parsedCutStep != null -> {
                                            {
                                                Text(
                                                    "= ${FormulaEval.formatCleanNumber(parsedCutStep)} D",
                                                    color = Color(0xFF34D399),
                                                    fontSize = 10.sp,
                                                    fontFamily = FontFamily.Monospace
                                                )
                                            }
                                        }
                                        else -> null
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                    fieldModifier = Modifier.testTag("settings_cut_step_input"),
                                    popupTestTag = "settings_cut_step_popup"
                                )

                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    val presets = listOf(0.25 to "0.25D", 0.5 to "0.5D", 1.0 to "1D", 2.0 to "2D")
                                    for ((valD, label) in presets) {
                                        val isSel = kotlin.math.abs(settings.cutStepInDiameters - valD) < 0.01
                                        FilterChip(
                                            selected = isSel,
                                            onClick = {
                                                cutStepInputText = String.format(Locale.US, "%.2f", valD).trimEnd('0').trimEnd('.')
                                                onUpdateSettings(settings.copy(cutStepInDiameters = valD))
                                            },
                                            label = { Text(label, fontSize = 11.sp) },
                                            colors = FilterChipDefaults.filterChipColors(
                                                selectedContainerColor = Color(0xFF0284C7),
                                                selectedLabelColor = Color.White
                                            ),
                                            modifier = Modifier
                                                .minimumInteractiveComponentSize()
                                                .testTag("settings_cut_step_preset_${label.replace('.', '_')}")
                                        )
                                    }
                                }

                                Text(
                                    text = "По умолчанию 1 диаметр инструмента. Меньше — чаще обновляется срез при движении фрезы, больше — меньше нагрузка.",
                                    color = Color(0xFF94A3B8),
                                    fontSize = 11.sp,
                                    lineHeight = 15.sp,
                                    modifier = Modifier.padding(top = 2.dp)
                                )

                                Spacer(modifier = Modifier.height(6.dp))

                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(
                                        checked = settings.ignoreRapidInMaterial,
                                        onCheckedChange = { onUpdateSettings(settings.copy(ignoreRapidInMaterial = it)) },
                                        colors = CheckboxDefaults.colors(checkedColor = Color(0xFF0284C7))
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Игнорировать RAPID в материале", color = Color.White, fontSize = 13.sp)
                                }

                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(
                                        checked = settings.rapidDash,
                                        onCheckedChange = { onUpdateSettings(settings.copy(rapidDash = it)) },
                                        colors = CheckboxDefaults.colors(checkedColor = Color(0xFF0284C7))
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Отображать G0 (RAPID) пунктиром", color = Color.White, fontSize = 13.sp)
                                }

                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(
                                        checked = settings.autoVoxelXy,
                                        onCheckedChange = { onUpdateSettings(settings.copy(autoVoxelXy = it)) },
                                        colors = CheckboxDefaults.colors(checkedColor = Color(0xFF0284C7))
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Авто-подбор сетки по фрезе (ручной ввод отключает)", color = Color.White, fontSize = 13.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

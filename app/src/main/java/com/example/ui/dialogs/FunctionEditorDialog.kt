package com.example.ui.dialogs

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.core.FunctionIo
import com.example.model.Command
import com.example.model.FunctionDef
import com.example.model.FunctionParam
import com.example.model.UserVar

data class FunctionSaveResult(
    val functionDef: FunctionDef,
    val replaceRange: IntRange? = null,
    val callMode: String = "inline",
    val exportToFile: Boolean = false
)

private enum class BodySource {
    ALL, SELECTED, RANGE, EMPTY
}

@Composable
fun FunctionEditorDialog(
    initialFunction: FunctionDef? = null,
    editorCommands: List<Command> = emptyList(),
    selectedCommandIndex: Int = 0,
    initialRange: IntRange? = null,
    projectVariables: List<UserVar> = emptyList(),
    existingFunctionNames: Set<String> = emptySet(),
    isCreatingFromEditor: Boolean = false,
    onDismiss: () -> Unit,
    onOpenBodyInEditor: ((FunctionDef) -> Unit)? = null,
    onSave: (FunctionSaveResult) -> Unit
) {
    val isEditingExisting = initialFunction != null && !isCreatingFromEditor
    val clampedInitialRange = remember(initialRange, editorCommands.size) {
        if (initialRange == null || editorCommands.isEmpty()) null
        else {
            val s = initialRange.first.coerceIn(0, editorCommands.lastIndex)
            val e = initialRange.last.coerceIn(s, editorCommands.lastIndex)
            s..e
        }
    }

    var name by remember { mutableStateOf(initialFunction?.name ?: "MY_FUNC") }
    var title by remember { mutableStateOf(initialFunction?.title ?: "") }
    var description by remember { mutableStateOf(initialFunction?.description ?: "") }
    var validationError by remember { mutableStateOf<String?>(null) }

    var bodySource by remember {
        mutableStateOf(
            when {
                isCreatingFromEditor && clampedInitialRange != null -> BodySource.RANGE
                isCreatingFromEditor && editorCommands.isNotEmpty() -> BodySource.ALL
                initialFunction != null -> BodySource.ALL
                else -> BodySource.EMPTY
            }
        )
    }

    var rangeStartText by remember {
        mutableStateOf(
            ((clampedInitialRange?.first ?: selectedCommandIndex.coerceIn(0, maxOf(0, editorCommands.lastIndex))) + 1).toString()
        )
    }
    var rangeEndText by remember {
        mutableStateOf(
            ((clampedInitialRange?.last ?: editorCommands.lastIndex.coerceAtLeast(0)) + 1).toString()
        )
    }
    var replaceWithCall by remember { mutableStateOf(isCreatingFromEditor && clampedInitialRange != null) }
    var callMode by remember { mutableStateOf("inline") }

    val activeRange: IntRange? = remember(bodySource, editorCommands.size, selectedCommandIndex, rangeStartText, rangeEndText) {
        if (editorCommands.isEmpty()) null
        else when (bodySource) {
            BodySource.ALL -> 0..editorCommands.lastIndex
            BodySource.SELECTED -> {
                val idx = selectedCommandIndex.coerceIn(0, editorCommands.lastIndex)
                idx..idx
            }
            BodySource.RANGE -> {
                val s = (rangeStartText.toIntOrNull() ?: 1).coerceIn(1, editorCommands.size) - 1
                val e = (rangeEndText.toIntOrNull() ?: editorCommands.size).coerceIn(1, editorCommands.size) - 1
                if (s <= e) s..e else e..s
            }
            BodySource.EMPTY -> null
        }
    }

    val bodyCommands: List<Command> = remember(bodySource, activeRange, editorCommands, initialFunction) {
        when {
            isCreatingFromEditor -> {
                if (activeRange == null) emptyList()
                else editorCommands.subList(activeRange.first, activeRange.last + 1).map { it.copy(params = LinkedHashMap(it.params)) }
            }
            initialFunction != null -> initialFunction.body
            else -> emptyList()
        }
    }

    val projectVarMap = remember(projectVariables) {
        projectVariables.associate { it.name to it.value }
    }

    val detectedVars = remember(bodyCommands, projectVariables) {
        FunctionIo.detectVariablesInCommands(bodyCommands, projectVariables.map { it.name })
    }

    val paramsList = remember {
        mutableStateListOf<FunctionParam>().apply {
            if (initialFunction != null) {
                addAll(initialFunction.params)
            } else if (isCreatingFromEditor) {
                // Pre-populate detected external variables strictly from the chosen range/program!
                val initialSlice = if (clampedInitialRange != null) {
                    editorCommands.subList(clampedInitialRange.first, clampedInitialRange.last + 1)
                } else {
                    editorCommands
                }
                val initialDetected = FunctionIo.detectVariablesInCommands(
                    initialSlice,
                    projectVariables.map { it.name }
                )
                initialDetected.forEach { vName ->
                    val defVal = if (vName in projectVarMap) vName else "0"
                    add(FunctionParam(vName, defVal, if (vName in projectVarMap) "Переменная $vName" else ""))
                }
            }
        }
    }

    val cleanName = name.trim().replace(Regex("\\s+"), "_").uppercase()
    val willOverwrite = cleanName.isNotEmpty() &&
        cleanName in existingFunctionNames &&
        cleanName != initialFunction?.name

    val signaturePreview = remember(cleanName, paramsList.toList()) {
        val pStr = paramsList.joinToString(", ") { it.name.ifBlank { "?" } }
        "${cleanName.ifBlank { "FUNC" }}($pStr)"
    }

    fun buildValidatedResult(exportToFile: Boolean): FunctionSaveResult? {
        if (cleanName.isEmpty()) {
            validationError = "Введите имя функции (например, POCKET_1)"
            return null
        }
        val cleanedParams = paramsList
            .map { it.copy(name = it.name.trim(), defaultVal = it.defaultVal.trim().ifEmpty { "0" }, description = it.description.trim()) }
            .filter { it.name.isNotEmpty() }
        val dupNames = cleanedParams.groupBy { it.name }.filter { it.value.size > 1 }.keys
        if (dupNames.isNotEmpty()) {
            validationError = "Повторяющиеся параметры: ${dupNames.joinToString(", ")}"
            return null
        }
        validationError = null
        val fn = FunctionDef(
            name = cleanName,
            title = title.trim().ifEmpty { cleanName },
            description = description.trim(),
            params = cleanedParams,
            body = bodyCommands
        )
        return FunctionSaveResult(
            functionDef = fn,
            replaceRange = if (isCreatingFromEditor && replaceWithCall && activeRange != null) activeRange else null,
            callMode = callMode,
            exportToFile = exportToFile
        )
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .fillMaxHeight(0.93f),
            shape = RoundedCornerShape(16.dp),
            color = Color(0xFF1E293B),
            tonalElevation = 8.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(14.dp)
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = when {
                                isCreatingFromEditor -> "Сохранить в функцию"
                                isEditingExisting -> "Редактировать функцию"
                                else -> "Новая функция"
                            },
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                        Text(
                            text = signaturePreview,
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                            color = Color(0xFF38BDF8)
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "Закрыть", tint = Color(0xFF94A3B8))
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // Metadata
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it; validationError = null },
                        label = { Text("Имя функции (латиница, без пробелов)") },
                        placeholder = { Text("MY_POCKET") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("function_name_input"),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedBorderColor = Color(0xFF38BDF8),
                            unfocusedBorderColor = Color(0xFF475569)
                        )
                    )

                    if (willOverwrite) {
                        Surface(
                            color = Color(0xFF78350F),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.Warning, contentDescription = null, tint = Color(0xFFFCD34D), modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Функция «$cleanName» уже есть в библиотеке — она будет перезаписана.",
                                    color = Color(0xFFFEF3C7),
                                    fontSize = 11.sp
                                )
                            }
                        }
                    }

                    OutlinedTextField(
                        value = title,
                        onValueChange = { title = it },
                        label = { Text("Короткое название (по-русски)") },
                        placeholder = { Text("Например: Проход кармана") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedBorderColor = Color(0xFF38BDF8),
                            unfocusedBorderColor = Color(0xFF475569)
                        )
                    )

                    OutlinedTextField(
                        value = description,
                        onValueChange = { description = it },
                        label = { Text("Описание (необязательно)") },
                        modifier = Modifier.fillMaxWidth(),
                        maxLines = 2,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedBorderColor = Color(0xFF38BDF8),
                            unfocusedBorderColor = Color(0xFF475569)
                        )
                    )

                    // Source commands selector when creating from pseudocode editor
                    if (isCreatingFromEditor) {
                        Surface(
                            color = Color(0xFF0F172A),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Text(
                                    text = "Какие команды включить в тело функции:",
                                    color = Color(0xFF38BDF8),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    val sources = listOf(
                                        BodySource.ALL to "Вся (${editorCommands.size})",
                                        BodySource.SELECTED to "Строка №${selectedCommandIndex + 1}",
                                        BodySource.RANGE to "Диапазон",
                                        BodySource.EMPTY to "Пустая"
                                    )
                                    sources.forEach { (src, label) ->
                                        FilterChip(
                                            selected = bodySource == src,
                                            onClick = { bodySource = src },
                                            enabled = src == BodySource.EMPTY || editorCommands.isNotEmpty(),
                                            label = { Text(label, fontSize = 11.sp) },
                                            colors = FilterChipDefaults.filterChipColors(
                                                selectedContainerColor = Color(0xFF0284C7),
                                                selectedLabelColor = Color.White
                                            )
                                        )
                                    }
                                }

                                if (bodySource == BodySource.RANGE && editorCommands.isNotEmpty()) {
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        OutlinedTextField(
                                            value = rangeStartText,
                                            onValueChange = { rangeStartText = it.filter { ch -> ch.isDigit() } },
                                            label = { Text("С №") },
                                            singleLine = true,
                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                            modifier = Modifier.weight(1f),
                                            colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White)
                                        )
                                        OutlinedTextField(
                                            value = rangeEndText,
                                            onValueChange = { rangeEndText = it.filter { ch -> ch.isDigit() } },
                                            label = { Text("По №") },
                                            singleLine = true,
                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                            modifier = Modifier.weight(1f),
                                            colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White)
                                        )
                                    }
                                }

                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "Команд в функции: ${bodyCommands.size}",
                                    color = Color(0xFF94A3B8),
                                    fontSize = 11.sp
                                )

                                if (activeRange != null && editorCommands.isNotEmpty()) {
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Checkbox(
                                            checked = replaceWithCall,
                                            onCheckedChange = { replaceWithCall = it },
                                            colors = CheckboxDefaults.colors(checkedColor = Color(0xFF059669))
                                        )
                                        Text(
                                            text = "Заменить эти строки на вызов CALL_FUNC",
                                            color = Color.White,
                                            fontSize = 12.sp
                                        )
                                    }
                                    if (replaceWithCall) {
                                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            FilterChip(
                                                selected = callMode == "inline",
                                                onClick = { callMode = "inline" },
                                                label = { Text("inline (встроить)", fontSize = 11.sp) }
                                            )
                                            FilterChip(
                                                selected = callMode == "m98",
                                                onClick = { callMode = "m98" },
                                                label = { Text("m98 (подпрограмма)", fontSize = 11.sp) }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    } else if (isEditingExisting) {
                        Surface(
                            color = Color(0xFF0F172A),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Команд в теле: ${bodyCommands.size}",
                                    color = Color(0xFFCBD5E1),
                                    fontSize = 12.sp
                                )
                                if (onOpenBodyInEditor != null) {
                                    TextButton(
                                        onClick = {
                                            val res = buildValidatedResult(false)
                                            if (res != null) onOpenBodyInEditor(res.functionDef)
                                        }
                                    ) {
                                        Icon(Icons.Default.Edit, contentDescription = null, tint = Color(0xFF38BDF8), modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("Открыть тело в редакторе", color = Color(0xFF38BDF8), fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                    }

                    // Ordered Parameters Section
                    Surface(
                        color = Color(0xFF0F172A),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Параметры (в точном порядке вызова):",
                                        color = Color(0xFF38BDF8),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = "Используйте ↑ / ↓ чтобы задать порядок передачи.",
                                        color = Color(0xFF64748B),
                                        fontSize = 10.sp
                                    )
                                }
                                FilledTonalButton(
                                    onClick = {
                                        var idx = paramsList.size + 1
                                        while (paramsList.any { it.name == "p$idx" }) idx++
                                        paramsList.add(FunctionParam("p$idx", "0", ""))
                                    },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("add_function_param_button")
                                ) {
                                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Параметр", fontSize = 11.sp)
                                }
                            }

                            // Quick-add detected variables from body
                            val missingDetected = detectedVars.filter { dv -> paramsList.none { it.name == dv } }
                            if (missingDetected.isNotEmpty()) {
                                Spacer(modifier = Modifier.height(6.dp))
                                Text("Найдено в командах (нажмите чтобы добавить):", color = Color(0xFF94A3B8), fontSize = 10.sp)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    missingDetected.forEach { vName ->
                                        AssistChip(
                                            onClick = {
                                                val def = if (vName in projectVarMap) vName else "0"
                                                paramsList.add(FunctionParam(vName, def, ""))
                                            },
                                            label = { Text("+ $vName", fontSize = 11.sp, fontFamily = FontFamily.Monospace) }
                                        )
                                    }
                                }
                            }

                            // Quick-add other project variables
                            val missingProject = projectVariables.map { it.name }
                                .filter { pv -> paramsList.none { it.name == pv } && pv !in missingDetected }
                            if (missingProject.isNotEmpty()) {
                                Spacer(modifier = Modifier.height(4.dp))
                                Text("Переменные проекта:", color = Color(0xFF64748B), fontSize = 10.sp)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    missingProject.forEach { vName ->
                                        AssistChip(
                                            onClick = {
                                                paramsList.add(FunctionParam(vName, vName, "Переменная $vName"))
                                            },
                                            label = { Text("+ $vName", fontSize = 11.sp, fontFamily = FontFamily.Monospace) }
                                        )
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(6.dp))

                            if (paramsList.isEmpty()) {
                                Text(
                                    text = "Без параметров (функция вызывается как $cleanName()).",
                                    color = Color(0xFF64748B),
                                    fontSize = 11.sp,
                                    modifier = Modifier.padding(vertical = 4.dp)
                                )
                            } else {
                                paramsList.forEachIndexed { index, prm ->
                                    Surface(
                                        color = Color(0xFF1E293B),
                                        shape = RoundedCornerShape(8.dp),
                                        border = BorderStroke(1.dp, Color(0xFF334155)),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 3.dp)
                                    ) {
                                        Column(modifier = Modifier.padding(8.dp)) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                // Position badge
                                                Surface(
                                                    color = Color(0xFF0284C7),
                                                    shape = RoundedCornerShape(4.dp),
                                                    modifier = Modifier.padding(end = 6.dp)
                                                ) {
                                                    Text(
                                                        text = "#${index + 1}",
                                                        color = Color.White,
                                                        fontSize = 11.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        fontFamily = FontFamily.Monospace,
                                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                    )
                                                }
                                                Text(
                                                    text = "Позиция ${index + 1}",
                                                    color = Color(0xFFCBD5E1),
                                                    fontSize = 11.sp,
                                                    modifier = Modifier.weight(1f)
                                                )
                                                IconButton(
                                                    onClick = {
                                                        if (index > 0) {
                                                            val item = paramsList.removeAt(index)
                                                            paramsList.add(index - 1, item)
                                                        }
                                                    },
                                                    enabled = index > 0
                                                ) {
                                                    Icon(
                                                        Icons.Default.ArrowUpward,
                                                        contentDescription = "Выше",
                                                        tint = if (index > 0) Color(0xFF38BDF8) else Color(0xFF475569)
                                                    )
                                                }
                                                IconButton(
                                                    onClick = {
                                                        if (index < paramsList.lastIndex) {
                                                            val item = paramsList.removeAt(index)
                                                            paramsList.add(index + 1, item)
                                                        }
                                                    },
                                                    enabled = index < paramsList.lastIndex
                                                ) {
                                                    Icon(
                                                        Icons.Default.ArrowDownward,
                                                        contentDescription = "Ниже",
                                                        tint = if (index < paramsList.lastIndex) Color(0xFF38BDF8) else Color(0xFF475569)
                                                    )
                                                }
                                                IconButton(onClick = { paramsList.removeAt(index) }) {
                                                    Icon(Icons.Default.Delete, contentDescription = "Удалить параметр", tint = Color(0xFFEF4444))
                                                }
                                            }
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                OutlinedTextField(
                                                    value = prm.name,
                                                    onValueChange = { paramsList[index] = prm.copy(name = it) },
                                                    label = { Text("Имя") },
                                                    singleLine = true,
                                                    modifier = Modifier.weight(1f),
                                                    colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White)
                                                )
                                                OutlinedTextField(
                                                    value = prm.defaultVal,
                                                    onValueChange = { paramsList[index] = prm.copy(defaultVal = it) },
                                                    label = { Text("По умолч. / перем.") },
                                                    singleLine = true,
                                                    modifier = Modifier.weight(1f),
                                                    colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White)
                                                )
                                            }
                                            Spacer(modifier = Modifier.height(4.dp))
                                            OutlinedTextField(
                                                value = prm.description,
                                                onValueChange = { paramsList[index] = prm.copy(description = it) },
                                                label = { Text("Описание параметра") },
                                                singleLine = true,
                                                modifier = Modifier.fillMaxWidth(),
                                                colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    validationError?.let { err ->
                        Text(err, color = Color(0xFFF87171), fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Footer Buttons
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text("Отмена", color = Color(0xFF94A3B8))
                    }
                    OutlinedButton(
                        onClick = {
                            buildValidatedResult(exportToFile = true)?.let(onSave)
                        },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("save_function_and_export_button")
                    ) {
                        Icon(Icons.Default.FileDownload, contentDescription = null, tint = Color(0xFF38BDF8), modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("В файл", color = Color(0xFF38BDF8))
                    }
                    Button(
                        onClick = {
                            buildValidatedResult(exportToFile = false)?.let(onSave)
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF059669)),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("save_function_button")
                    ) {
                        Icon(Icons.Default.Save, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Сохранить", color = Color.White, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

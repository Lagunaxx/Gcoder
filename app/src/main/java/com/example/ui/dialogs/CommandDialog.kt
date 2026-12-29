package com.example.ui.dialogs

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.example.core.CommandsDef
import com.example.core.FormulaEval
import com.example.core.FunctionIo
import com.example.model.Command
import com.example.model.FunctionDef
import com.example.model.UserVar

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CommandDialog(
    initialCommand: Command? = null,
    functions: List<FunctionDef> = emptyList(),
    knownVariables: Map<String, Double> = emptyMap(),
    projectVariables: List<UserVar> = emptyList(),
    projectCommands: List<Command> = emptyList(),
    onDismiss: () -> Unit,
    onConfirm: (Command) -> Unit
) {
    var selectedMnemonic by remember { mutableStateOf(initialCommand?.mnemonic ?: "FEED") }
    var searchQuery by remember { mutableStateOf("") }
    val paramValues = remember {
        mutableStateMapOf<String, String>().apply {
            initialCommand?.params?.forEach { (k, v) ->
                put(k, v.toString())
            }
        }
    }
    var callMode by remember { mutableStateOf(initialCommand?.params?.get("mode")?.toString()?.lowercase() ?: "inline") }
    val callArgValues = remember {
        mutableStateMapOf<String, String>().apply {
            initialCommand?.params?.forEach { (k, v) ->
                if (k.startsWith("p_")) put(k.removePrefix("p_"), v.toString())
            }
        }
    }
    var commentText by remember { mutableStateOf(initialCommand?.raw ?: (initialCommand?.params?.get("text")?.toString() ?: "")) }

    val variableSuggestions = remember(projectVariables, knownVariables, projectCommands) {
        AutocompleteHelper.collectProjectVariables(projectVariables, knownVariables, projectCommands)
    }
    val labelSuggestions = remember(projectCommands) {
        AutocompleteHelper.collectLabels(projectCommands)
    }

    val cmdDef = CommandsDef.DEFINITIONS[selectedMnemonic]

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.92f),
            shape = RoundedCornerShape(16.dp),
            color = Color(0xFF1E293B),
            tonalElevation = 8.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(16.dp)
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (initialCommand == null) "Добавить команду" else "Изменить команду",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "Закрыть", tint = Color(0xFF94A3B8))
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                // Search Filter for Mnemonics
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Поиск команды (G0, сверление, шпиндель...)", fontSize = 12.sp) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = Color(0xFF94A3B8)) },
                    trailingIcon = if (searchQuery.isNotEmpty()) {
                        {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(Icons.Default.Clear, contentDescription = "Очистить поиск", tint = Color(0xFF94A3B8))
                            }
                        }
                    } else null,
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedBorderColor = Color(0xFF38BDF8),
                        unfocusedBorderColor = Color(0xFF475569)
                    )
                )

                Spacer(modifier = Modifier.height(8.dp))

                // Horizontal chips / list of filtered commands
                val filteredDefs = CommandsDef.DEFINITIONS.values.filter {
                    searchQuery.isBlank() ||
                            it.mnemonic.contains(searchQuery, ignoreCase = true) ||
                            it.description.contains(searchQuery, ignoreCase = true) ||
                            it.group.contains(searchQuery, ignoreCase = true)
                }

                if (filteredDefs.isEmpty()) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp),
                        color = Color(0xFF0F172A),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = "Команда не найдена",
                                color = Color(0xFF94A3B8),
                                fontSize = 12.sp
                            )
                        }
                    }
                } else {
                    val selectedIndex = filteredDefs
                        .indexOfFirst { it.mnemonic == selectedMnemonic }
                        .coerceIn(0, filteredDefs.lastIndex)
                    ScrollableTabRow(
                        selectedTabIndex = selectedIndex,
                        edgePadding = 0.dp,
                        containerColor = Color(0xFF0F172A),
                        contentColor = Color(0xFF38BDF8),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp)
                    ) {
                        filteredDefs.forEach { def ->
                            val isSelected = def.mnemonic == selectedMnemonic
                            Tab(
                                selected = isSelected,
                                onClick = {
                                    selectedMnemonic = def.mnemonic
                                    // Populate default params only for REQUIRED (non-optional) params.
                                    // Optional axes stay empty so they are omitted in generated G-code.
                                    def.params.forEach { p ->
                                        if (!paramValues.containsKey(p.name)) {
                                            paramValues[p.name] = if (CommandsDef.isOptionalParam(def.mnemonic, p.name)) {
                                                ""
                                            } else {
                                                p.defaultVal.toString()
                                            }
                                        }
                                    }
                                },
                                text = {
                                    Text(
                                        text = def.mnemonic,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                        fontSize = 12.sp
                                    )
                                }
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                // Description card
                cmdDef?.let {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = Color(0xFF0F172A),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Info, contentDescription = null, tint = Color(0xFF38BDF8), modifier = Modifier.size(20.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "${it.mnemonic}: ${it.description}",
                                color = Color(0xFFE2E8F0),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                // Parameters Form
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                ) {
                    if (selectedMnemonic == "#") {
                        OutlinedTextField(
                            value = commentText,
                            onValueChange = { commentText = it },
                            label = { Text("Текст комментария") },
                            modifier = Modifier.fillMaxWidth(),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedTextColor = Color.White,
                                unfocusedTextColor = Color.White
                            )
                        )
                    } else if (selectedMnemonic == "CALL_FUNC") {
                        // Function Picker + Ordered Argument Binding
                        Text("Выберите функцию:", color = Color(0xFF94A3B8), fontSize = 12.sp)
                        val selectedFnName = paramValues["name"]?.takeIf { it.isNotBlank() } ?: functions.firstOrNull()?.name ?: ""

                        var expandedFn by remember { mutableStateOf(false) }
                        ExposedDropdownMenuBox(
                            expanded = expandedFn,
                            onExpandedChange = { expandedFn = !expandedFn }
                        ) {
                            OutlinedTextField(
                                value = selectedFnName,
                                onValueChange = {},
                                readOnly = true,
                                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expandedFn) },
                                modifier = Modifier
                                    .menuAnchor()
                                    .fillMaxWidth(),
                                colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White)
                            )
                            ExposedDropdownMenu(
                                expanded = expandedFn,
                                onDismissRequest = { expandedFn = false }
                            ) {
                                functions.forEach { fn ->
                                    DropdownMenuItem(
                                        text = { Text("${fn.name}(${fn.params.joinToString(", ") { it.name }}) — ${fn.title}") },
                                        onClick = {
                                            paramValues["name"] = fn.name
                                            callArgValues.clear()
                                            fn.params.forEach { p ->
                                                callArgValues[p.name] = p.defaultVal
                                            }
                                            expandedFn = false
                                        }
                                    )
                                }
                            }
                        }

                        val activeFn = functions.find { it.name == selectedFnName }
                        if (activeFn != null) {
                            LaunchedEffect(activeFn.name) {
                                activeFn.params.forEach { p ->
                                    if (!callArgValues.containsKey(p.name)) {
                                        callArgValues[p.name] = p.defaultVal
                                    }
                                }
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            OrderedCallArgsEditor(
                                fn = activeFn,
                                argValues = callArgValues,
                                mode = callMode,
                                onModeChange = { callMode = it },
                                projectVariables = projectVariables,
                                evaluatedVars = knownVariables,
                                projectCommands = projectCommands
                            )
                        } else {
                            Spacer(modifier = Modifier.height(8.dp))
                            Text("Функция не выбрана или библиотека пуста.", color = Color(0xFFF87171), fontSize = 12.sp)
                        }
                    } else {
                        cmdDef?.params?.forEach { p ->
                            val isOptional = CommandsDef.isOptionalParam(selectedMnemonic, p.name)
                            val curVal = paramValues[p.name] ?: if (isOptional) "" else p.defaultVal.toString()
                            if (p.type == "op") {
                                // Dropdown for IF operations
                                var expandedOp by remember { mutableStateOf(false) }
                                ExposedDropdownMenuBox(
                                    expanded = expandedOp,
                                    onExpandedChange = { expandedOp = !expandedOp }
                                ) {
                                    OutlinedTextField(
                                        value = curVal.ifEmpty { "EQ" },
                                        onValueChange = {},
                                        readOnly = true,
                                        label = { Text("Условие сравнения") },
                                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expandedOp) },
                                        modifier = Modifier
                                            .menuAnchor()
                                            .fillMaxWidth()
                                            .padding(vertical = 4.dp),
                                        colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White)
                                    )
                                    ExposedDropdownMenu(
                                        expanded = expandedOp,
                                        onDismissRequest = { expandedOp = false }
                                    ) {
                                        listOf("EQ", "NE", "GT", "LT", "GE", "LE").forEach { op ->
                                            DropdownMenuItem(
                                                text = { Text(op) },
                                                onClick = {
                                                    paramValues[p.name] = op
                                                    expandedOp = false
                                                }
                                            )
                                        }
                                    }
                                }
                            } else {
                                val acMode = when {
                                    (selectedMnemonic == "IF" || selectedMnemonic == "GOTO") && p.name == "target" ->
                                        AutocompleteMode.LABEL
                                    (selectedMnemonic == "VAR" || selectedMnemonic == "VAR_ADD") && p.name == "name" ->
                                        AutocompleteMode.VAR_NAME
                                    selectedMnemonic == "LABEL" && p.name == "name" ->
                                        AutocompleteMode.VAR_NAME
                                    else ->
                                        AutocompleteMode.EXPRESSION
                                }
                                val acSuggestions = when {
                                    acMode == AutocompleteMode.LABEL -> labelSuggestions
                                    selectedMnemonic == "LABEL" && p.name == "name" -> emptyList()
                                    else -> variableSuggestions
                                }
                                val placeholderText = when {
                                    isOptional -> "пусто — не указывать в G-коде"
                                    acMode == AutocompleteMode.LABEL && labelSuggestions.isNotEmpty() ->
                                        "выберите или введите метку"
                                    else -> null
                                }
                                val exprEval = remember(curVal, knownVariables, acMode) {
                                    if (acMode == AutocompleteMode.EXPRESSION && curVal.isNotBlank() && !FormulaEval.isPlainNumberLiteral(curVal)) {
                                        val fe = FormulaEval(knownVariables)
                                        val v = fe.resolveNumber(curVal)
                                        Pair(v, fe.lastError)
                                    } else {
                                        null
                                    }
                                }
                                AutocompleteOutlinedTextField(
                                    value = curVal,
                                    onValueChange = { paramValues[p.name] = it },
                                    suggestions = acSuggestions,
                                    mode = acMode,
                                    label = {
                                        Text(
                                            if (isOptional) "${p.name.uppercase()} — ${p.description} (необяз.)"
                                            else "${p.name} — ${p.description}"
                                        )
                                    },
                                    placeholder = placeholderText?.let { txt ->
                                        { Text(txt, fontSize = 12.sp, color = Color(0xFF64748B)) }
                                    },
                                    isError = exprEval?.second != null,
                                    supportingText = exprEval?.let { (v, err) ->
                                        {
                                            if (err != null) {
                                                Text(err, color = Color(0xFFEF4444), fontSize = 10.sp)
                                            } else {
                                                Text(
                                                    "= ${FormulaEval.formatCleanNumber(v)}",
                                                    color = Color(0xFF34D399),
                                                    fontSize = 10.sp,
                                                    fontFamily = FontFamily.Monospace
                                                )
                                            }
                                        }
                                    },
                                    showClearButton = isOptional,
                                    clearContentDescription = "Убрать ось",
                                    onClear = { paramValues[p.name] = "" },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 4.dp),
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedTextColor = Color.White,
                                        unfocusedTextColor = Color.White,
                                        focusedBorderColor = if (acMode == AutocompleteMode.LABEL) Color(0xFFF59E0B) else Color(0xFF38BDF8),
                                        unfocusedBorderColor = if (isOptional && curVal.isBlank()) Color(0xFF334155) else Color(0xFF475569)
                                    ),
                                    popupTestTag = "cmd_param_popup_${p.name}"
                                )
                            }
                        }
                        if (cmdDef?.params?.any { CommandsDef.isOptionalParam(selectedMnemonic, it.name) } == true) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Пустые оси не попадают в G-код (сохраняется предыдущая координата станка).",
                                color = Color(0xFF38BDF8),
                                fontSize = 11.sp
                            )
                        }
                    }

                    // Formula hint card
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Поддерживаются формулы: {W/2}, {L*STEP+1}, {#200*5}, min, max, sin, cos, pi",
                        color = Color(0xFF64748B),
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Actions: Cancel & OK
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier.height(48.dp)
                    ) {
                        Text("Отмена", color = Color(0xFF94A3B8))
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = {
                            if (selectedMnemonic == "CALL_FUNC") {
                                val selectedFnName = paramValues["name"]?.takeIf { it.isNotBlank() } ?: functions.firstOrNull()?.name ?: ""
                                val activeFn = functions.find { it.name == selectedFnName }
                                if (activeFn != null) {
                                    onConfirm(
                                        FunctionIo.buildCallCommand(
                                            fn = activeFn,
                                            argValuesByParam = callArgValues.toMap(),
                                            mode = callMode,
                                            paramOrder = activeFn.params.map { it.name }
                                        )
                                    )
                                } else {
                                    val fallbackParams = LinkedHashMap<String, Any>()
                                    fallbackParams["name"] = selectedFnName
                                    fallbackParams["mode"] = callMode
                                    callArgValues.forEach { (k, v) ->
                                        if (v.isNotBlank()) fallbackParams["p_$k"] = v.trim()
                                    }
                                    onConfirm(Command("CALL_FUNC", fallbackParams, commentText))
                                }
                                return@Button
                            }
                            val finalParams = mutableMapOf<String, Any>()
                            if (selectedMnemonic == "#") {
                                finalParams["text"] = commentText
                            } else {
                                cmdDef?.params?.forEach { p ->
                                    val isOptional = CommandsDef.isOptionalParam(selectedMnemonic, p.name)
                                    val rawStr = paramValues[p.name]?.trim()
                                    if (isOptional) {
                                        // Omit blank optional axis/param completely!
                                        if (rawStr.isNullOrEmpty()) return@forEach
                                    }
                                    val strVal = (rawStr?.takeIf { it.isNotEmpty() } ?: p.defaultVal.toString()).trim()
                                    val normalizedNum = FormulaEval.normalizeStandaloneDecimal(strVal)
                                    when (p.type) {
                                        "int" -> {
                                            val num = normalizedNum.toIntOrNull()
                                            finalParams[p.name] = num ?: strVal
                                        }
                                        "float" -> {
                                            val num = normalizedNum.toDoubleOrNull()
                                            finalParams[p.name] = num ?: strVal
                                        }
                                        else -> finalParams[p.name] = strVal
                                    }
                                }
                            }
                            onConfirm(Command(selectedMnemonic, finalParams, commentText))
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0284C7)),
                        modifier = Modifier.height(48.dp)
                    ) {
                        Icon(Icons.Default.Check, contentDescription = null, tint = Color.White)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Применить", color = Color.White, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

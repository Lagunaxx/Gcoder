package com.example.ui.dialogs

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.core.FunctionIo
import com.example.model.Command
import com.example.model.FunctionDef
import com.example.model.UserVar

/**
 * Reusable ordered parameter binding widget for CALL_FUNC:
 * Shows each formal parameter in its exact position (#1, #2, ...), lets the user
 * pick any project variable from a dropdown or enter a formula/number, and lets the user
 * swap argument values up/down (↑/↓) between positions.
 */
@Composable
fun OrderedCallArgsEditor(
    fn: FunctionDef,
    argValues: MutableMap<String, String>,
    mode: String,
    onModeChange: (String) -> Unit,
    projectVariables: List<UserVar>,
    evaluatedVars: Map<String, Double>,
    projectCommands: List<Command> = emptyList(),
    modifier: Modifier = Modifier
) {
    val paramNames = remember(fn) { fn.params.map { it.name } }
    val variableSuggestions = remember(projectVariables, evaluatedVars, projectCommands) {
        AutocompleteHelper.collectProjectVariables(projectVariables, evaluatedVars, projectCommands)
    }

    Column(modifier = modifier) {
        // Live call preview banner
        Surface(
            color = Color(0xFF064E3B),
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            val argsStr = paramNames.joinToString(", ") { pName ->
                argValues[pName]?.takeIf { it.isNotBlank() }
                    ?: fn.params.find { it.name == pName }?.defaultVal
                    ?: "0"
            }
            Column(modifier = Modifier.padding(10.dp)) {
                Text("Порядок вызова:", color = Color(0xFF6EE7B7), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                Text(
                    text = "${fn.name}($argsStr)",
                    color = Color.White,
                    fontSize = 13.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Call mode selector
        Text("Способ трансляции в G-код:", color = Color(0xFF94A3B8), fontSize = 11.sp)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(
                selected = mode != "m98",
                onClick = { onModeChange("inline") },
                label = { Text("inline (встроить)", fontSize = 11.sp) },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = Color(0xFF0284C7),
                    selectedLabelColor = Color.White
                )
            )
            FilterChip(
                selected = mode == "m98",
                onClick = { onModeChange("m98") },
                label = { Text("m98 (подпрограмма)", fontSize = 11.sp) },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = Color(0xFF0284C7),
                    selectedLabelColor = Color.White
                )
            )
        }

        Spacer(modifier = Modifier.height(6.dp))

        if (fn.params.isEmpty()) {
            Text(
                text = "У этой функции нет входных параметров.",
                color = Color(0xFF94A3B8),
                fontSize = 12.sp
            )
        } else {
            Text(
                text = "Передаваемые переменные и значения (по порядку):",
                color = Color(0xFF38BDF8),
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(4.dp))

            fn.params.forEachIndexed { index, prm ->
                val curVal = argValues[prm.name] ?: prm.defaultVal
                var showVarMenu by remember { mutableStateOf(false) }

                Surface(
                    color = Color(0xFF0F172A),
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
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = prm.name,
                                    color = Color(0xFF38BDF8),
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp
                                )
                                if (prm.description.isNotBlank()) {
                                    Text(
                                        text = prm.description,
                                        color = Color(0xFF94A3B8),
                                        fontSize = 10.sp
                                    )
                                }
                            }
                            // Swap passed value with previous/next position
                            IconButton(
                                onClick = {
                                    if (index > 0) {
                                        val prevName = fn.params[index - 1].name
                                        val prevVal = argValues[prevName] ?: fn.params[index - 1].defaultVal
                                        argValues[prevName] = curVal
                                        argValues[prm.name] = prevVal
                                    }
                                },
                                enabled = index > 0
                            ) {
                                Icon(
                                    Icons.Default.ArrowUpward,
                                    contentDescription = "Поменять с предыдущим",
                                    tint = if (index > 0) Color(0xFFCBD5E1) else Color(0xFF475569)
                                )
                            }
                            IconButton(
                                onClick = {
                                    if (index < fn.params.lastIndex) {
                                        val nextName = fn.params[index + 1].name
                                        val nextVal = argValues[nextName] ?: fn.params[index + 1].defaultVal
                                        argValues[nextName] = curVal
                                        argValues[prm.name] = nextVal
                                    }
                                },
                                enabled = index < fn.params.lastIndex
                            ) {
                                Icon(
                                    Icons.Default.ArrowDownward,
                                    contentDescription = "Поменять со следующим",
                                    tint = if (index < fn.params.lastIndex) Color(0xFFCBD5E1) else Color(0xFF475569)
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            AutocompleteOutlinedTextField(
                                value = curVal,
                                onValueChange = { argValues[prm.name] = it },
                                suggestions = variableSuggestions,
                                mode = AutocompleteMode.EXPRESSION,
                                label = { Text("Переменная или значение") },
                                placeholder = { Text("напр. W, {W/2}, #200 или ${prm.defaultVal}") },
                                modifier = Modifier.weight(1f),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedTextColor = Color.White,
                                    unfocusedTextColor = Color.White,
                                    focusedBorderColor = Color(0xFF38BDF8),
                                    unfocusedBorderColor = Color(0xFF475569)
                                ),
                                popupTestTag = "call_arg_popup_${prm.name}"
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Box {
                                OutlinedButton(
                                    onClick = { showVarMenu = true },
                                    contentPadding = PaddingValues(horizontal = 10.dp),
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text("Перем.", fontSize = 11.sp, color = Color(0xFF38BDF8))
                                    Icon(Icons.Default.ArrowDropDown, contentDescription = "Выбрать переменную", tint = Color(0xFF38BDF8))
                                }
                                DropdownMenu(
                                    expanded = showVarMenu,
                                    onDismissRequest = { showVarMenu = false }
                                ) {
                                    if (projectVariables.isEmpty()) {
                                        DropdownMenuItem(
                                            text = { Text("Нет переменных проекта") },
                                            onClick = { showVarMenu = false }
                                        )
                                    } else {
                                        projectVariables.forEach { v ->
                                            val calc = evaluatedVars[v.name]
                                            val label = if (calc != null) {
                                                "${v.name} (= ${"%.2f".format(calc).trimEnd('0').trimEnd('.')})"
                                            } else {
                                                "${v.name} (= ${v.value})"
                                            }
                                            DropdownMenuItem(
                                                text = { Text(label, fontFamily = FontFamily.Monospace) },
                                                onClick = {
                                                    argValues[prm.name] = v.name
                                                    showVarMenu = false
                                                }
                                            )
                                        }
                                    }
                                    HorizontalDivider()
                                    DropdownMenuItem(
                                        text = { Text("По умолч. (${prm.defaultVal})") },
                                        onClick = {
                                            argValues[prm.name] = prm.defaultVal
                                            showVarMenu = false
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Dialog for configuring and inserting a CALL_FUNC with explicit ordered variable binding.
 */
@Composable
fun FunctionCallDialog(
    functionDef: FunctionDef,
    projectVariables: List<UserVar>,
    evaluatedVars: Map<String, Double>,
    projectCommands: List<Command> = emptyList(),
    initialMode: String = "inline",
    onDismiss: () -> Unit,
    onInsertBody: (() -> Unit)? = null,
    onConfirmCall: (Command) -> Unit
) {
    var mode by remember { mutableStateOf(initialMode) }
    val argValues = remember(functionDef) {
        mutableStateMapOf<String, String>().apply {
            functionDef.params.forEach { prm ->
                put(prm.name, prm.defaultVal)
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .fillMaxHeight(0.88f),
            shape = RoundedCornerShape(16.dp),
            color = Color(0xFF1E293B),
            tonalElevation = 8.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Вызов: ${functionDef.name}",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                        if (functionDef.title.isNotBlank()) {
                            Text(functionDef.title, color = Color(0xFF94A3B8), fontSize = 12.sp)
                        }
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "Закрыть", tint = Color(0xFF94A3B8))
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                ) {
                    OrderedCallArgsEditor(
                        fn = functionDef,
                        argValues = argValues,
                        mode = mode,
                        onModeChange = { mode = it },
                        projectVariables = projectVariables,
                        evaluatedVars = evaluatedVars,
                        projectCommands = projectCommands
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text("Отмена", color = Color(0xFF94A3B8))
                    }
                    if (onInsertBody != null && functionDef.body.isNotEmpty()) {
                        OutlinedButton(
                            onClick = onInsertBody,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text("Вставить тело", color = Color(0xFF38BDF8))
                        }
                    }
                    Button(
                        onClick = {
                            val cmd = FunctionIo.buildCallCommand(
                                fn = functionDef,
                                argValuesByParam = argValues.toMap(),
                                mode = mode,
                                paramOrder = functionDef.params.map { it.name }
                            )
                            onConfirmCall(cmd)
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0284C7)),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("confirm_insert_call_button")
                    ) {
                        Icon(Icons.Default.CallMade, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Вставить вызов", color = Color.White, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

/**
 * Picker dialog invoked from PseudocodeTab ("Загрузить функцию"):
 * lets the user either pick a function from the library or import one from a JSON file,
 * and choose whether to call it (CALL_FUNC), load its body into the editor, or insert its commands.
 */
@Composable
fun LoadFunctionDialog(
    functions: List<FunctionDef>,
    onDismiss: () -> Unit,
    onImportFromFile: () -> Unit,
    onCreateNew: () -> Unit,
    onCallFunction: (FunctionDef) -> Unit,
    onLoadBodyToEdit: (FunctionDef) -> Unit,
    onInsertBodyCopy: (FunctionDef) -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .fillMaxHeight(0.84f),
            shape = RoundedCornerShape(16.dp),
            color = Color(0xFF1E293B),
            tonalElevation = 8.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Загрузить функцию", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "Закрыть", tint = Color(0xFF94A3B8))
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onImportFromFile,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0284C7)),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("load_function_from_file_button")
                    ) {
                        Icon(Icons.Default.FileUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Из файла", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    OutlinedButton(
                        onClick = onCreateNew,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, tint = Color(0xFF38BDF8), modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Создать новую", fontSize = 12.sp, color = Color(0xFF38BDF8))
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                if (functions.isEmpty()) {
                    Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Text("Библиотека пуста. Импортируйте или создайте функцию.", color = Color(0xFF94A3B8), fontSize = 13.sp)
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(functions) { fn ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = Color(0xFF0F172A),
                                border = BorderStroke(1.dp, Color(0xFF334155)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Text(
                                        text = "${fn.name}(${fn.params.joinToString(", ") { it.name }})",
                                        color = Color(0xFF38BDF8),
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 13.sp
                                    )
                                    if (fn.title.isNotBlank()) {
                                        Text(fn.title, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                                    }
                                    Text(
                                        text = "Команд: ${fn.body.size}",
                                        color = Color(0xFF64748B),
                                        fontSize = 11.sp
                                    )
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Button(
                                            onClick = { onCallFunction(fn) },
                                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF059669)),
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                            modifier = Modifier.heightIn(min = 48.dp)
                                        ) {
                                            Text("Вызов (CALL_FUNC)", fontSize = 11.sp, color = Color.White)
                                        }
                                        OutlinedButton(
                                            onClick = { onLoadBodyToEdit(fn) },
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                            modifier = Modifier.heightIn(min = 48.dp)
                                        ) {
                                            Text("Открыть в ред.", fontSize = 11.sp, color = Color(0xFF38BDF8))
                                        }
                                        OutlinedButton(
                                            onClick = { onInsertBodyCopy(fn) },
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                            modifier = Modifier.heightIn(min = 48.dp)
                                        ) {
                                            Text("Вставить тело", fontSize = 11.sp, color = Color(0xFFCBD5E1))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

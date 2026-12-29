package com.example.ui.tabs

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.core.CommandsDef
import com.example.core.FunctionIo
import com.example.model.Command
import com.example.model.FunctionDef

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PseudocodeTab(
    commands: List<Command>,
    selectedIndex: Int,
    collisionCommandIndices: Set<Int>,
    isGCodeOutdated: Boolean,
    labelToNMap: Map<String, Int>,
    functions: List<FunctionDef> = emptyList(),
    editingFunctionName: String? = null,
    isRangeSelectMode: Boolean = false,
    selectedRange: IntRange? = null,
    onTranslateCode: () -> Unit,
    onSelectIndex: (Int) -> Unit,
    onAddCommand: () -> Unit,
    onEditCommand: (Int) -> Unit,
    onDeleteCommand: (Int) -> Unit,
    onMoveCommand: (Int, Int) -> Unit,
    onDuplicateCommand: (Int) -> Unit,
    onSaveToFunction: () -> Unit = {},
    onLoadFunction: () -> Unit = {},
    onSaveEditingFunction: () -> Unit = {},
    onCloseEditingFunction: () -> Unit = {},
    onToggleRangeSelectMode: () -> Unit = {},
    onStartRangeAt: (Int) -> Unit = {},
    onRangeTap: (Int) -> Unit = {},
    onClearRange: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState()

    LaunchedEffect(selectedIndex) {
        if (selectedIndex in commands.indices) {
            listState.animateScrollToItem(selectedIndex.coerceAtLeast(0))
        }
    }

    Column(modifier = modifier.fillMaxSize().background(Color(0xFF0F172A))) {
        // Compact 2-Row Action Bar:
        // Row 1: Single item editing (+ Команда, Edit, Duplicate, Up, Down, Delete)
        // Row 2: Range selection, Functions, and Translate
        Surface(
            color = Color(0xFF1E293B),
            tonalElevation = 2.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides androidx.compose.ui.unit.Dp.Unspecified) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    // Row 1: Editing selected item
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 6.dp, vertical = 3.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Button(
                            onClick = onAddCommand,
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0284C7)),
                            contentPadding = PaddingValues(horizontal = 9.dp, vertical = 0.dp),
                            shape = RoundedCornerShape(7.dp),
                            modifier = Modifier
                                .height(30.dp)
                                .testTag("add_command_button")
                        ) {
                            Icon(Icons.Default.Add, contentDescription = null, tint = Color.White, modifier = Modifier.size(15.dp))
                            Spacer(modifier = Modifier.width(3.dp))
                            Text("Команда", fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                        }

                        Spacer(modifier = Modifier.width(2.dp))

                        val hasSel = selectedIndex in commands.indices
                        IconButton(
                            onClick = { if (selectedIndex >= 0) onEditCommand(selectedIndex) },
                            enabled = hasSel,
                            modifier = Modifier
                                .size(width = 36.dp, height = 30.dp)
                                .testTag("edit_command_button")
                        ) {
                            Icon(
                                Icons.Default.Edit,
                                contentDescription = "Изменить",
                                tint = if (hasSel) Color(0xFF38BDF8) else Color(0xFF475569),
                                modifier = Modifier.size(18.dp)
                            )
                        }

                        IconButton(
                            onClick = { if (selectedIndex >= 0) onDuplicateCommand(selectedIndex) },
                            enabled = hasSel,
                            modifier = Modifier.size(width = 36.dp, height = 30.dp)
                        ) {
                            Icon(
                                Icons.Default.ContentCopy,
                                contentDescription = "Дублировать",
                                tint = if (hasSel) Color(0xFFCBD5E1) else Color(0xFF475569),
                                modifier = Modifier.size(17.dp)
                            )
                        }

                        IconButton(
                            onClick = { if (selectedIndex > 0) onMoveCommand(selectedIndex, -1) },
                            enabled = selectedIndex > 0,
                            modifier = Modifier.size(width = 36.dp, height = 30.dp)
                        ) {
                            Icon(
                                Icons.Default.ArrowUpward,
                                contentDescription = "Вверх",
                                tint = if (selectedIndex > 0) Color(0xFFCBD5E1) else Color(0xFF475569),
                                modifier = Modifier.size(18.dp)
                            )
                        }

                        IconButton(
                            onClick = { if (selectedIndex in 0 until commands.size - 1) onMoveCommand(selectedIndex, 1) },
                            enabled = selectedIndex in 0 until commands.size - 1,
                            modifier = Modifier.size(width = 36.dp, height = 30.dp)
                        ) {
                            Icon(
                                Icons.Default.ArrowDownward,
                                contentDescription = "Вниз",
                                tint = if (selectedIndex in 0 until commands.size - 1) Color(0xFFCBD5E1) else Color(0xFF475569),
                                modifier = Modifier.size(18.dp)
                            )
                        }

                        IconButton(
                            onClick = { if (hasSel) onDeleteCommand(selectedIndex) },
                            enabled = hasSel,
                            modifier = Modifier
                                .size(width = 36.dp, height = 30.dp)
                                .testTag("delete_command_button")
                        ) {
                            Icon(
                                Icons.Default.Delete,
                                contentDescription = "Удалить",
                                tint = if (hasSel) Color(0xFFEF4444) else Color(0xFF475569),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    HorizontalDivider(color = Color(0xFF334155), thickness = 1.dp)

                    // Row 2: Range selection, Functions, and Translate
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 6.dp, vertical = 3.dp),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (editingFunctionName == null) {
                            Button(
                                onClick = onTranslateCode,
                                enabled = commands.isNotEmpty(),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (isGCodeOutdated) Color(0xFFD97706) else Color(0xFF059669),
                                    disabledContainerColor = Color(0xFF334155)
                                ),
                                contentPadding = PaddingValues(horizontal = 9.dp, vertical = 0.dp),
                                shape = RoundedCornerShape(7.dp),
                                modifier = Modifier
                                    .height(30.dp)
                                    .testTag("translate_code_button")
                            ) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(15.dp))
                                Spacer(modifier = Modifier.width(3.dp))
                                Text(
                                    text = if (isGCodeOutdated) "Транслировать *" else "Транслировать",
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White
                                )
                            }

                            if (isRangeSelectMode) {
                                Button(
                                    onClick = onToggleRangeSelectMode,
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0D9488)),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                    shape = RoundedCornerShape(7.dp),
                                    modifier = Modifier
                                        .height(30.dp)
                                        .testTag("range_select_button")
                                ) {
                                    Icon(Icons.Default.SelectAll, contentDescription = null, tint = Color.White, modifier = Modifier.size(15.dp))
                                    Spacer(modifier = Modifier.width(3.dp))
                                    Text(
                                        text = if (selectedRange != null) "Диапазон ${selectedRange.first + 1}–${selectedRange.last + 1}" else "Диапазон...",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color.White
                                    )
                                }
                            } else {
                                OutlinedButton(
                                    onClick = onToggleRangeSelectMode,
                                    enabled = commands.isNotEmpty(),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                    shape = RoundedCornerShape(7.dp),
                                    modifier = Modifier
                                        .height(30.dp)
                                        .testTag("range_select_button")
                                ) {
                                    Icon(Icons.Default.SelectAll, contentDescription = null, tint = if (commands.isNotEmpty()) Color(0xFF2DD4BF) else Color(0xFF475569), modifier = Modifier.size(15.dp))
                                    Spacer(modifier = Modifier.width(3.dp))
                                    Text("Диапазон", fontSize = 11.sp, color = if (commands.isNotEmpty()) Color(0xFF2DD4BF) else Color(0xFF475569), fontWeight = FontWeight.Medium)
                                }
                            }

                            OutlinedButton(
                                onClick = onLoadFunction,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                shape = RoundedCornerShape(7.dp),
                                modifier = Modifier
                                    .height(30.dp)
                                    .testTag("load_function_button")
                            ) {
                                Icon(Icons.Default.Functions, contentDescription = null, tint = Color(0xFF38BDF8), modifier = Modifier.size(15.dp))
                                Spacer(modifier = Modifier.width(3.dp))
                                Text("Загрузить fn", fontSize = 11.sp, color = Color(0xFF38BDF8), fontWeight = FontWeight.Medium)
                            }

                            if (selectedRange != null) {
                                Button(
                                    onClick = onSaveToFunction,
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF059669)),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                    shape = RoundedCornerShape(7.dp),
                                    modifier = Modifier
                                        .height(30.dp)
                                        .testTag("save_to_function_button")
                                ) {
                                    Icon(Icons.Default.SaveAs, contentDescription = null, tint = Color.White, modifier = Modifier.size(15.dp))
                                    Spacer(modifier = Modifier.width(3.dp))
                                    Text(
                                        text = "В функцию (${selectedRange.first + 1}–${selectedRange.last + 1})",
                                        fontSize = 11.sp,
                                        color = Color.White,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            } else {
                                OutlinedButton(
                                    onClick = onSaveToFunction,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                    shape = RoundedCornerShape(7.dp),
                                    modifier = Modifier
                                        .height(30.dp)
                                        .testTag("save_to_function_button")
                                ) {
                                    Icon(Icons.Default.SaveAs, contentDescription = null, tint = Color(0xFF6EE7B7), modifier = Modifier.size(15.dp))
                                    Spacer(modifier = Modifier.width(3.dp))
                                    Text("В функцию", fontSize = 11.sp, color = Color(0xFF6EE7B7), fontWeight = FontWeight.Medium)
                                }
                            }
                        } else {
                            Button(
                                onClick = onSaveEditingFunction,
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF059669)),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                                shape = RoundedCornerShape(7.dp),
                                modifier = Modifier
                                    .height(30.dp)
                                    .testTag("save_editing_function_button")
                            ) {
                                Icon(Icons.Default.Save, contentDescription = null, tint = Color.White, modifier = Modifier.size(15.dp))
                                Spacer(modifier = Modifier.width(3.dp))
                                Text("Сохранить $editingFunctionName", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color.White)
                            }

                            OutlinedButton(
                                onClick = onCloseEditingFunction,
                                contentPadding = PaddingValues(horizontal = 9.dp, vertical = 0.dp),
                                shape = RoundedCornerShape(7.dp),
                                modifier = Modifier.height(30.dp)
                            ) {
                                Text("К программе", fontSize = 11.sp, color = Color(0xFFCBD5E1))
                            }
                        }
                    }
                }
            }
        }

        // Range selection banner (takes top visual priority when selecting lines for a function)
        if (isRangeSelectMode || selectedRange != null) {
            Surface(
                color = Color(0xFF064E3B),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Default.SelectAll, contentDescription = null, tint = Color(0xFF6EE7B7), modifier = Modifier.size(18.dp))
                    Text(
                        text = when {
                            selectedRange == null -> "Нажмите первую строку блока, затем последнюю"
                            selectedRange.first == selectedRange.last -> "Выбрана строка №${selectedRange.first + 1}. Нажмите конец диапазона."
                            else -> "Выбраны строки №${selectedRange.first + 1}–${selectedRange.last + 1} (${selectedRange.count()} шт.)"
                        },
                        color = Color(0xFFD1FAE5),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                    if (selectedRange != null) {
                        Button(
                            onClick = onSaveToFunction,
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981)),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                            shape = RoundedCornerShape(6.dp),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("convert_range_to_function_button")
                        ) {
                            Text("В функцию", fontSize = 11.sp, color = Color(0xFF022C22), fontWeight = FontWeight.Bold)
                        }
                    }
                    OutlinedButton(
                        onClick = onClearRange,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                        shape = RoundedCornerShape(6.dp),
                        border = BorderStroke(1.dp, Color(0xFF6EE7B7)),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("clear_range_button")
                    ) {
                        Text("Сбросить", fontSize = 11.sp, color = Color(0xFFD1FAE5))
                    }
                }
            }
        } else if (editingFunctionName != null) {
            Surface(
                color = Color(0xFF0C4A6E),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.Functions, contentDescription = null, tint = Color(0xFF7DD3FC), modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Редактируется тело функции «$editingFunctionName». После правок нажмите «Сохранить».",
                        color = Color(0xFFE0F2FE),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        } else if (isGCodeOutdated) {
            Surface(
                color = Color(0xFF78350F),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = commands.isNotEmpty(), onClick = onTranslateCode)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.Info, contentDescription = null, tint = Color(0xFFFCD34D), modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Есть изменения. Нажмите «Транслировать код» для обновления G-кода и 3D.",
                        color = Color(0xFFFEF3C7),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }

        // Commands List
        if (commands.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Default.Code, contentDescription = null, tint = Color(0xFF475569), modifier = Modifier.size(48.dp))
                    Spacer(modifier = Modifier.height(8.dp))
                    Text("Программа пуста", color = Color(0xFF94A3B8), fontSize = 16.sp)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text("Нажмите «+ Команда», чтобы добавить перемещение", color = Color(0xFF64748B), fontSize = 12.sp)
                }
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                itemsIndexed(commands) { index, cmd ->
                    val isSelected = index == selectedIndex
                    val hasCollision = index in collisionCommandIndices
                    val def = CommandsDef.DEFINITIONS[cmd.mnemonic]
                    val group = def?.group ?: "MISC"

                    val groupColor = when (group) {
                        "MOTION" -> Color(0xFF0284C7)
                        "CANNED" -> Color(0xFF8B5CF6)
                        "TOOL", "SPINDLE" -> Color(0xFFF59E0B)
                        "PSEUDO" -> Color(0xFF10B981)
                        "OFFSET", "PLANE" -> Color(0xFFEC4899)
                        else -> Color(0xFF64748B)
                    }

                    // Show exact translated Mach3 N-number for LABEL / IF / GOTO when available
                    val resolvedNBadge: String? = if (!isGCodeOutdated) {
                        when (cmd.mnemonic) {
                            "LABEL" -> {
                                val nm = cmd.params["name"]?.toString()?.trim()
                                nm?.let { labelToNMap[it] }?.let { "N%04d".format(it) }
                            }
                            "IF", "GOTO" -> {
                                val tgt = cmd.params["target"]?.toString()?.trim()
                                tgt?.let { labelToNMap[it] }?.let { "→ N%04d".format(it) }
                            }
                            else -> null
                        }
                    } else null

                    val isInRange = selectedRange != null && index in selectedRange
                    val isRangeStart = selectedRange != null && index == selectedRange.first
                    val isRangeEnd = selectedRange != null && index == selectedRange.last

                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = when {
                            isInRange -> Color(0xFF0A3A30)
                            hasCollision -> Color(0x33EF4444)
                            isSelected -> Color(0xFF1E293B)
                            else -> Color(0xFF131D31)
                        },
                        border = when {
                            isRangeStart || isRangeEnd -> BorderStroke(2.dp, Color(0xFF34D399))
                            isInRange -> BorderStroke(1.dp, Color(0xFF10B981))
                            hasCollision -> BorderStroke(1.5.dp, Color(0xFFEF4444))
                            isSelected -> BorderStroke(1.5.dp, Color(0xFF38BDF8))
                            else -> null
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 2.dp)
                            .combinedClickable(
                                onClick = {
                                    if (isRangeSelectMode) onRangeTap(index) else onSelectIndex(index)
                                },
                                onLongClick = { onStartRangeAt(index) }
                            )
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            // Selection check indicator when inside a chosen range
                            if (isInRange) {
                                Icon(
                                    imageVector = Icons.Default.CheckCircle,
                                    contentDescription = "Выбрано в диапазон",
                                    tint = Color(0xFF34D399),
                                    modifier = Modifier
                                        .size(16.dp)
                                        .padding(end = 2.dp)
                                )
                            }

                            // Sequential step index (not fake G-code N-numbers!)
                            Text(
                                text = "%2d".format(index + 1),
                                color = when {
                                    isInRange -> Color(0xFF6EE7B7)
                                    isSelected -> Color(0xFF38BDF8)
                                    else -> Color(0xFF64748B)
                                },
                                fontSize = 11.sp,
                                fontWeight = if (isInRange) FontWeight.Bold else FontWeight.Normal,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.width(24.dp)
                            )

                            // Mnemonic Badge
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = groupColor.copy(alpha = 0.2f),
                                border = BorderStroke(1.dp, groupColor),
                                modifier = Modifier.padding(horizontal = 4.dp)
                            ) {
                                Text(
                                    text = cmd.mnemonic,
                                    color = groupColor,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace,
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                                )
                            }

                            Spacer(modifier = Modifier.width(6.dp))

                            // Parameters & Description
                            Column(modifier = Modifier.weight(1f)) {
                                if (cmd.mnemonic == "#") {
                                    Text(
                                        text = "; ${cmd.params["text"] ?: cmd.raw}",
                                        color = Color(0xFF94A3B8),
                                        fontSize = 12.sp,
                                        fontStyle = FontStyle.Italic
                                    )
                                } else if (cmd.mnemonic == "CALL_FUNC") {
                                    val fnName = cmd.params["name"]?.toString()?.trim().orEmpty()
                                    val fnDef = functions.find { it.name == fnName }
                                    val sig = FunctionIo.formatCallSignature(cmd, fnDef, includeMode = true)
                                    Text(
                                        text = sig,
                                        color = Color(0xFF6EE7B7),
                                        fontSize = 12.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    if (fnDef != null && fnDef.params.isNotEmpty()) {
                                        Text(
                                            text = "Парам.: " + fnDef.params.mapIndexed { idx, prm -> "#${idx + 1} ${prm.name}" }.joinToString(", "),
                                            color = Color(0xFF64748B),
                                            fontSize = 10.sp,
                                            fontFamily = FontFamily.Monospace
                                        )
                                    } else if (fnDef == null) {
                                        Text(
                                            text = "Функция не найдена в библиотеке",
                                            color = Color(0xFFF87171),
                                            fontSize = 10.sp
                                        )
                                    }
                                } else {
                                    val paramStr = cmd.params.entries.joinToString(" ") { (k, v) ->
                                        if (v is Double) "$k=%.3f".format(v).trimEnd('0').trimEnd('.') else "$k=$v"
                                    }
                                    if (paramStr.isNotEmpty()) {
                                        Text(
                                            text = paramStr,
                                            color = Color.White,
                                            fontSize = 12.sp,
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Medium
                                        )
                                    } else {
                                        Text(
                                            text = def?.description ?: cmd.mnemonic,
                                            color = Color(0xFFCBD5E1),
                                            fontSize = 12.sp
                                        )
                                    }
                                }
                            }

                            if (resolvedNBadge != null) {
                                Surface(
                                    shape = RoundedCornerShape(4.dp),
                                    color = Color(0xFF064E3B),
                                    modifier = Modifier.padding(end = 4.dp)
                                ) {
                                    Text(
                                        text = resolvedNBadge,
                                        color = Color(0xFF6EE7B7),
                                        fontSize = 10.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                                    )
                                }
                            }

                            // Range boundary badge (for clarity)
                            if (isRangeStart || isRangeEnd) {
                                Surface(
                                    shape = RoundedCornerShape(4.dp),
                                    color = Color(0xFF059669),
                                    modifier = Modifier.padding(end = 4.dp)
                                ) {
                                    Text(
                                        text = when {
                                            isRangeStart && isRangeEnd -> "БЛОК"
                                            isRangeStart -> "НАЧ"
                                            else -> "КОН"
                                        },
                                        color = Color.White,
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                                    )
                                }
                            }

                            // Collision Warning Badge
                            if (hasCollision) {
                                Icon(
                                    Icons.Default.Warning,
                                    contentDescription = "Коллизия",
                                    tint = Color(0xFFEF4444),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

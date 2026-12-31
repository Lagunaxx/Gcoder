package com.example.ui.dialogs

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.example.model.Command
import com.example.model.FunctionDef
import com.example.model.UserVar

/**
 * Full command-list editor dialog for program Preamble ("Начало") and Postamble ("Конец").
 * Reuses [CommandDialog] so every G/M-code command, variable, formula, and autocomplete works identically.
 */
@Composable
fun AffixEditorDialog(
    title: String,
    subtitle: String,
    initialCommands: List<Command>,
    defaultCommands: List<Command>,
    functions: List<FunctionDef> = emptyList(),
    knownVariables: Map<String, Double> = emptyMap(),
    projectVariables: List<UserVar> = emptyList(),
    projectCommands: List<Command> = emptyList(),
    onDismiss: () -> Unit,
    onConfirm: (List<Command>) -> Unit
) {
    var items by remember(initialCommands) {
        mutableStateOf(initialCommands.map { it.copy(params = LinkedHashMap(it.params)) })
    }
    var showAddCmd by remember { mutableStateOf(false) }
    var editingCmd by remember { mutableStateOf<Pair<Int, Command>?>(null) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.88f),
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
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = title,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                        Text(
                            text = subtitle,
                            fontSize = 11.sp,
                            color = Color(0xFF94A3B8)
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "Закрыть", tint = Color(0xFF94A3B8))
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Action toolbar: Add / Reset / Clear
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = { showAddCmd = true },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0284C7)),
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("affix_add_command_button")
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Команда", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    }

                    OutlinedButton(
                        onClick = {
                            items = defaultCommands.map { it.copy(params = LinkedHashMap(it.params)) }
                        },
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("affix_reset_button")
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, tint = Color(0xFF38BDF8), modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("По умолч.", fontSize = 12.sp, color = Color(0xFF38BDF8))
                    }

                    if (items.isNotEmpty()) {
                        IconButton(
                            onClick = { items = emptyList() },
                            modifier = Modifier.testTag("affix_clear_button")
                        ) {
                            Icon(Icons.Default.DeleteSweep, contentDescription = "Очистить всё", tint = Color(0xFFF87171))
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Commands list
                if (items.isEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = Color(0xFF0F172A),
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(16.dp)
                        ) {
                            Text(
                                text = "Список пуст — дополнительные команды добавляться не будут.\nНажмите «+ Команда» или «По умолч.».",
                                color = Color(0xFF64748B),
                                fontSize = 13.sp
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        itemsIndexed(items) { idx, cmd ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = Color(0xFF0F172A),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("affix_cmd_item_$idx")
                                    .clickable { editingCmd = Pair(idx, cmd) }
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "${idx + 1}.",
                                            color = Color(0xFF64748B),
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 12.sp,
                                            modifier = Modifier.width(24.dp)
                                        )
                                        Text(
                                            text = cmd.toPseudo(),
                                            color = Color.White,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                    }

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.End,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        IconButton(
                                            onClick = { editingCmd = Pair(idx, cmd) }
                                        ) {
                                            Icon(Icons.Default.Edit, contentDescription = "Изменить команду", tint = Color(0xFF38BDF8), modifier = Modifier.size(18.dp))
                                        }
                                        IconButton(
                                            onClick = {
                                                if (idx > 0) {
                                                    val next = items.toMutableList()
                                                    val moved = next.removeAt(idx)
                                                    next.add(idx - 1, moved)
                                                    items = next
                                                }
                                            },
                                            enabled = idx > 0
                                        ) {
                                            Icon(
                                                Icons.Default.ArrowUpward,
                                                contentDescription = "Выше",
                                                tint = if (idx > 0) Color(0xFFCBD5E1) else Color(0xFF334155),
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                        IconButton(
                                            onClick = {
                                                if (idx < items.lastIndex) {
                                                    val next = items.toMutableList()
                                                    val moved = next.removeAt(idx)
                                                    next.add(idx + 1, moved)
                                                    items = next
                                                }
                                            },
                                            enabled = idx < items.lastIndex
                                        ) {
                                            Icon(
                                                Icons.Default.ArrowDownward,
                                                contentDescription = "Ниже",
                                                tint = if (idx < items.lastIndex) Color(0xFFCBD5E1) else Color(0xFF334155),
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                        IconButton(
                                            onClick = {
                                                val next = items.toMutableList()
                                                next.add(idx + 1, cmd.copy(params = LinkedHashMap(cmd.params)))
                                                items = next
                                            }
                                        ) {
                                            Icon(Icons.Default.ContentCopy, contentDescription = "Дублировать", tint = Color(0xFF94A3B8), modifier = Modifier.size(17.dp))
                                        }
                                        IconButton(
                                            onClick = {
                                                val next = items.toMutableList()
                                                next.removeAt(idx)
                                                items = next
                                            }
                                        ) {
                                            Icon(Icons.Default.Delete, contentDescription = "Удалить", tint = Color(0xFFEF4444), modifier = Modifier.size(18.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Footer actions
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text("Отмена", color = Color(0xFF94A3B8))
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = { onConfirm(items) },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0284C7)),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("affix_save_button")
                    ) {
                        Icon(Icons.Default.Check, contentDescription = null, tint = Color.White)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Сохранить", color = Color.White, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }

    if (showAddCmd) {
        CommandDialog(
            initialCommand = null,
            functions = functions,
            knownVariables = knownVariables,
            projectVariables = projectVariables,
            projectCommands = items + projectCommands,
            onDismiss = { showAddCmd = false },
            onConfirm = { newCmd ->
                items = items + newCmd
                showAddCmd = false
            }
        )
    }

    editingCmd?.let { (idx, cmd) ->
        CommandDialog(
            initialCommand = cmd,
            functions = functions,
            knownVariables = knownVariables,
            projectVariables = projectVariables,
            projectCommands = items + projectCommands,
            onDismiss = { editingCmd = null },
            onConfirm = { updated ->
                if (idx in items.indices) {
                    val next = items.toMutableList()
                    next[idx] = updated
                    items = next
                }
                editingCmd = null
            }
        )
    }
}

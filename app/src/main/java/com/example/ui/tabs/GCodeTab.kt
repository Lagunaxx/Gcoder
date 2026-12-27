package com.example.ui.tabs

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun GCodeTab(
    gcodeLines: List<String>,
    unrollLoops: Boolean,
    isGCodeOutdated: Boolean,
    warnings: List<String>,
    highlightedLineIndices: Set<Int>,
    onTranslateCode: () -> Unit,
    onToggleUnrollLoops: (Boolean) -> Unit,
    onApplyEditedGCode: (String) -> Unit,
    onExportGCode: () -> Unit,
    onImportGCode: () -> Unit,
    onPasteGCode: () -> Unit,
    modifier: Modifier = Modifier
) {
    val clipboardManager = LocalClipboardManager.current
    val context = LocalContext.current
    var showEditDialog by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF0F172A))
    ) {
        // Toolbar
        Surface(
            color = Color(0xFF1E293B),
            tonalElevation = 2.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = onTranslateCode,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isGCodeOutdated) Color(0xFFD97706) else Color(0xFF059669)
                    ),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("gcode_translate_button")
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = if (isGCodeOutdated) "Транслировать *" else "Транслировать",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = unrollLoops,
                        onCheckedChange = onToggleUnrollLoops,
                        colors = CheckboxDefaults.colors(checkedColor = Color(0xFF0284C7))
                    )
                    Text("Развернуть IF/GOTO", color = Color(0xFFCBD5E1), fontSize = 12.sp)
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = { showEditDialog = true },
                        modifier = Modifier.testTag("edit_raw_gcode_button")
                    ) {
                        Icon(Icons.Default.EditNote, contentDescription = "Редактировать G-код", tint = Color(0xFF38BDF8))
                    }

                    IconButton(
                        onClick = onExportGCode,
                        modifier = Modifier.testTag("export_gcode_button")
                    ) {
                        Icon(Icons.Default.FileDownload, contentDescription = "Экспорт G-кода в файл", tint = Color(0xFF4ADE80))
                    }

                    IconButton(
                        onClick = onImportGCode,
                        modifier = Modifier.testTag("import_gcode_button")
                    ) {
                        Icon(Icons.Default.FileUpload, contentDescription = "Импорт G-кода из файла", tint = Color(0xFFF59E0B))
                    }

                    IconButton(
                        onClick = onPasteGCode,
                        modifier = Modifier.testTag("paste_gcode_button")
                    ) {
                        Icon(Icons.Default.ContentPasteGo, contentDescription = "Вставить G-код текстом", tint = Color(0xFFCBD5E1))
                    }

                    IconButton(
                        onClick = {
                            val text = gcodeLines.joinToString("\n")
                            clipboardManager.setText(AnnotatedString(text))
                            Toast.makeText(context, "G-код скопирован в буфер", Toast.LENGTH_SHORT).show()
                        }
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = "Копировать", tint = Color(0xFF94A3B8))
                    }
                }
            }
        }

        // Outdated banner
        if (isGCodeOutdated) {
            Surface(
                color = Color(0xFF78350F),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onTranslateCode)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.Warning, contentDescription = null, tint = Color(0xFFFCD34D), modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Показан предыдущий G-код. Нажмите «Транслировать» для обновления.",
                        color = Color(0xFFFEF3C7),
                        fontSize = 11.sp
                    )
                }
            }
        }

        // Translator / Mach3 Warnings
        if (warnings.isNotEmpty()) {
            Surface(
                color = Color(0xFF1E293B),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                    warnings.take(3).forEach { w ->
                        Row(verticalAlignment = Alignment.Top, modifier = Modifier.padding(vertical = 1.dp)) {
                            Icon(Icons.Default.Info, contentDescription = null, tint = Color(0xFFFBBF24), modifier = Modifier.size(14.dp).padding(top = 2.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(text = w, color = Color(0xFFFDE68A), fontSize = 11.sp, lineHeight = 14.sp)
                        }
                    }
                }
            }
        }

        // G-Code Display
        if (gcodeLines.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Default.Terminal, contentDescription = null, tint = Color(0xFF475569), modifier = Modifier.size(48.dp))
                    Spacer(modifier = Modifier.height(8.dp))
                    Text("G-код ещё не транслирован", color = Color(0xFF94A3B8), fontSize = 15.sp)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text("Нажмите «Транслировать», чтобы получить Mach3 G-код", color = Color(0xFF64748B), fontSize = 12.sp)
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                itemsIndexed(gcodeLines) { index, line ->
                    val lineTrimmed = line.trim()
                    val isHighlighted = index in highlightedLineIndices
                    val isComment = lineTrimmed.startsWith("(") || lineTrimmed.startsWith(";") || lineTrimmed.contains("(LABEL ")
                    val isM30 = Regex("\\bM30\\b|\\bM0?2\\b").containsMatchIn(lineTrimmed)
                    val isJump = Regex("\\bIF\\b|\\bGOTO\\b|\\bM98\\b|\\bM99\\b", RegexOption.IGNORE_CASE).containsMatchIn(lineTrimmed)
                    val isVar = lineTrimmed.contains("=") && lineTrimmed.contains("#")
                    val isRapid = Regex("\\bG0?0\\b").containsMatchIn(lineTrimmed)
                    val isFeed = Regex("\\bG0?[123]\\b").containsMatchIn(lineTrimmed)
                    val isTool = Regex("\\bM0?6\\b|\\bT\\d+").containsMatchIn(lineTrimmed)

                    val textColor = when {
                        isComment -> Color(0xFF94A3B8)
                        isM30 -> Color(0xFFEF4444)
                        isJump -> Color(0xFFC084FC)
                        isVar -> Color(0xFF2DD4BF)
                        isRapid -> Color(0xFF38BDF8)
                        isFeed -> Color(0xFF4ADE80)
                        isTool -> Color(0xFFFBBF24)
                        else -> Color(0xFFE2E8F0)
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(if (isHighlighted) Color(0x3338BDF8) else Color.Transparent)
                            .padding(vertical = 1.dp, horizontal = 2.dp)
                    ) {
                        Text(
                            text = "%3d".format(index + 1),
                            color = if (isHighlighted) Color(0xFF38BDF8) else Color(0xFF475569),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            modifier = Modifier.width(30.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = line,
                            color = textColor,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            fontWeight = if (isRapid || isFeed || isTool || isJump) FontWeight.SemiBold else FontWeight.Normal
                        )
                    }
                }
            }
        }
    }

    if (showEditDialog) {
        var rawText by remember(gcodeLines) { mutableStateOf(gcodeLines.joinToString("\n")) }
        AlertDialog(
            onDismissRequest = { showEditDialog = false },
            title = { Text("Правка Mach3 G-кода", color = Color.White) },
            text = {
                Column {
                    Text(
                        "3D-фрезерование строится строго по этому G-коду.",
                        color = Color(0xFF94A3B8),
                        fontSize = 12.sp
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = rawText,
                        onValueChange = { rawText = it },
                        textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(260.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedBorderColor = Color(0xFF38BDF8),
                            unfocusedBorderColor = Color(0xFF475569)
                        )
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onApplyEditedGCode(rawText)
                        showEditDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF059669))
                ) {
                    Text("Симулировать 3D")
                }
            },
            dismissButton = {
                TextButton(onClick = { showEditDialog = false }) {
                    Text("Отмена", color = Color(0xFF94A3B8))
                }
            },
            containerColor = Color(0xFF1E293B)
        )
    }
}

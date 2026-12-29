package com.example.ui.dialogs

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.example.core.FormulaEval
import com.example.model.Command
import com.example.model.Tool
import com.example.model.UserVar
import kotlin.math.roundToInt

@Composable
fun ToolDialog(
    initialTool: Tool? = null,
    projectVariables: List<UserVar> = emptyList(),
    evaluatedVars: Map<String, Double> = emptyMap(),
    projectCommands: List<Command> = emptyList(),
    onDismiss: () -> Unit,
    onConfirm: (Tool) -> Unit
) {
    var number by remember {
        mutableStateOf(
            initialTool?.numberExpr?.takeIf { it.isNotBlank() }
                ?: (initialTool?.number ?: 1).toString()
        )
    }
    var name by remember { mutableStateOf(initialTool?.name ?: "Фреза 3мм") }
    var diameter by remember {
        mutableStateOf(
            initialTool?.diameterExpr?.takeIf { it.isNotBlank() }
                ?: FormulaEval.formatCleanNumber(initialTool?.diameter ?: 3.0)
        )
    }
    var feed by remember {
        mutableStateOf(
            initialTool?.feedExpr?.takeIf { it.isNotBlank() }
                ?: FormulaEval.formatCleanNumber(initialTool?.feed ?: 200.0)
        )
    }
    var rpm by remember {
        mutableStateOf(
            initialTool?.rpmExpr?.takeIf { it.isNotBlank() }
                ?: (initialTool?.rpm ?: 8000).toString()
        )
    }
    var colorHex by remember { mutableStateOf(initialTool?.color ?: "#38BDF8") }

    val variableSuggestions = remember(projectVariables, evaluatedVars, projectCommands) {
        AutocompleteHelper.collectProjectVariables(projectVariables, evaluatedVars, projectCommands)
    }

    val numEval = remember(number, evaluatedVars) { evalField(number, evaluatedVars) }
    val diaEval = remember(diameter, evaluatedVars) { evalField(diameter, evaluatedVars) }
    val feedEval = remember(feed, evaluatedVars) { evalField(feed, evaluatedVars) }
    val rpmEval = remember(rpm, evaluatedVars) { evalField(rpm, evaluatedVars) }

    val numInvalid = number.isBlank() || numEval.error != null || numEval.value < 1.0
    val diaInvalid = diameter.isBlank() || diaEval.error != null || diaEval.value <= 0.0
    val feedInvalid = feed.isBlank() || feedEval.error != null || feedEval.value <= 0.0
    val rpmInvalid = rpm.isBlank() || rpmEval.error != null || rpmEval.value < 0.0
    val canSave = !numInvalid && !diaInvalid && !feedInvalid && !rpmInvalid

    val presetColors = listOf(
        "#38BDF8", "#3B82F6", "#6366F1", "#A855F7",
        "#EC4899", "#EF4444", "#F97316", "#F59E0B",
        "#10B981", "#14B8A6", "#06B6D4", "#84CC16"
    )

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = Color(0xFF1E293B),
            tonalElevation = 8.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .padding(20.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    text = if (initialTool == null) "Новый инструмент" else "Параметры инструмента",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )

                Spacer(modifier = Modifier.height(12.dp))

                Row(modifier = Modifier.fillMaxWidth()) {
                    AutocompleteOutlinedTextField(
                        value = number,
                        onValueChange = { number = it },
                        suggestions = variableSuggestions,
                        mode = AutocompleteMode.EXPRESSION,
                        label = { Text("№ инстр. (T)") },
                        isError = numInvalid && number.isNotBlank(),
                        supportingText = toolSupportingText(number, numEval, minExclusive = null, minInclusive = 1.0),
                        modifier = Modifier.weight(1f),
                        fieldModifier = Modifier.testTag("tool_number_input"),
                        popupTestTag = "tool_number_popup"
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    AutocompleteOutlinedTextField(
                        value = diameter,
                        onValueChange = { diameter = it },
                        suggestions = variableSuggestions,
                        mode = AutocompleteMode.EXPRESSION,
                        label = { Text("Диаметр D (мм)") },
                        isError = diaInvalid && diameter.isNotBlank(),
                        supportingText = toolSupportingText(diameter, diaEval, minExclusive = 0.0, minInclusive = null),
                        modifier = Modifier.weight(1f),
                        fieldModifier = Modifier.testTag("tool_diameter_input"),
                        popupTestTag = "tool_diameter_popup"
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Название (напр. Концевая фреза 3мм)") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("tool_name_input"),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedBorderColor = Color(0xFF38BDF8),
                        unfocusedBorderColor = Color(0xFF475569)
                    )
                )

                Spacer(modifier = Modifier.height(6.dp))

                Row(modifier = Modifier.fillMaxWidth()) {
                    AutocompleteOutlinedTextField(
                        value = feed,
                        onValueChange = { feed = it },
                        suggestions = variableSuggestions,
                        mode = AutocompleteMode.EXPRESSION,
                        label = { Text("Подача F (мм/мин)") },
                        isError = feedInvalid && feed.isNotBlank(),
                        supportingText = toolSupportingText(feed, feedEval, minExclusive = 0.0, minInclusive = null),
                        modifier = Modifier.weight(1f),
                        fieldModifier = Modifier.testTag("tool_feed_input"),
                        popupTestTag = "tool_feed_popup"
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    AutocompleteOutlinedTextField(
                        value = rpm,
                        onValueChange = { rpm = it },
                        suggestions = variableSuggestions,
                        mode = AutocompleteMode.EXPRESSION,
                        label = { Text("Обороты RPM") },
                        isError = rpmInvalid && rpm.isNotBlank(),
                        supportingText = toolSupportingText(rpm, rpmEval, minExclusive = null, minInclusive = 0.0),
                        modifier = Modifier.weight(1f),
                        fieldModifier = Modifier.testTag("tool_rpm_input"),
                        popupTestTag = "tool_rpm_popup"
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Поддерживаются переменные и формулы: {D_MILL}, W/2, {RPM_BASE*1.2}, min/max",
                    color = Color(0xFF64748B),
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace
                )

                Spacer(modifier = Modifier.height(12.dp))

                Text("Цвет фрезы в симуляции:", color = Color(0xFF94A3B8), fontSize = 12.sp)
                Spacer(modifier = Modifier.height(6.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    presetColors.take(6).forEach { hex ->
                        val isSel = colorHex.equals(hex, ignoreCase = true)
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .background(parseColor(hex), CircleShape)
                                .border(if (isSel) 3.dp else 1.dp, if (isSel) Color.White else Color.Transparent, CircleShape)
                                .clickable { colorHex = hex }
                        )
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    presetColors.drop(6).forEach { hex ->
                        val isSel = colorHex.equals(hex, ignoreCase = true)
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .background(parseColor(hex), CircleShape)
                                .border(if (isSel) 3.dp else 1.dp, if (isSel) Color.White else Color.Transparent, CircleShape)
                                .clickable { colorHex = hex }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(18.dp))

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.height(48.dp)) {
                        Text("Отмена", color = Color(0xFF94A3B8))
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = {
                            val numTrim = number.trim()
                            val diaTrim = diameter.trim()
                            val feedTrim = feed.trim()
                            val rpmTrim = rpm.trim()

                            val num = numEval.value.roundToInt().coerceAtLeast(1)
                            val dia = diaEval.value.coerceAtLeast(0.05)
                            val f = feedEval.value.coerceAtLeast(1.0)
                            val r = rpmEval.value.roundToInt().coerceAtLeast(0)

                            onConfirm(
                                (initialTool ?: Tool(num, name, dia, f, r, colorHex)).copy(
                                    number = num,
                                    name = name.trim().ifBlank { "T$num" },
                                    diameter = dia,
                                    feed = f,
                                    rpm = r,
                                    color = colorHex,
                                    numberExpr = if (FormulaEval.isPlainNumberLiteral(numTrim)) "" else numTrim,
                                    diameterExpr = if (FormulaEval.isPlainNumberLiteral(diaTrim)) "" else diaTrim,
                                    feedExpr = if (FormulaEval.isPlainNumberLiteral(feedTrim)) "" else feedTrim,
                                    rpmExpr = if (FormulaEval.isPlainNumberLiteral(rpmTrim)) "" else rpmTrim
                                )
                            )
                        },
                        enabled = canSave,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF0284C7),
                            disabledContainerColor = Color(0xFF334155)
                        ),
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("tool_save_button")
                    ) {
                        Text("Сохранить", color = Color.White, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

private data class FieldEval(val value: Double, val error: String?, val isExpression: Boolean)

private fun evalField(raw: String, env: Map<String, Double>): FieldEval {
    val t = raw.trim()
    if (t.isEmpty()) return FieldEval(0.0, null, false)
    val fe = FormulaEval(env)
    val v = fe.resolveNumber(t)
    val isExpr = !FormulaEval.isPlainNumberLiteral(t)
    return FieldEval(v, fe.lastError, isExpr)
}

private fun toolSupportingText(
    raw: String,
    eval: FieldEval,
    minExclusive: Double?,
    minInclusive: Double?
): (@Composable () -> Unit)? {
    if (raw.isBlank()) return null
    if (eval.error != null) {
        return { Text(eval.error, color = Color(0xFFEF4444), fontSize = 10.sp) }
    }
    if (minExclusive != null && eval.value <= minExclusive) {
        return { Text("Должно быть > ${FormulaEval.formatCleanNumber(minExclusive)}", color = Color(0xFFEF4444), fontSize = 10.sp) }
    }
    if (minInclusive != null && eval.value < minInclusive) {
        return { Text("Должно быть ≥ ${FormulaEval.formatCleanNumber(minInclusive)}", color = Color(0xFFEF4444), fontSize = 10.sp) }
    }
    if (eval.isExpression) {
        return { Text("= ${FormulaEval.formatCleanNumber(eval.value)}", color = Color(0xFF34D399), fontSize = 10.sp, fontFamily = FontFamily.Monospace) }
    }
    return null
}

private fun parseColor(hex: String): Color {
    return try {
        val clean = hex.removePrefix("#")
        val colorInt = clean.toLong(16)
        Color((0xFF000000 or colorInt).toInt())
    } catch (_: Exception) {
        Color(0xFF38BDF8)
    }
}

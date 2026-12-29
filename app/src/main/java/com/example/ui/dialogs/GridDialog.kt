package com.example.ui.dialogs

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GridOn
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
import com.example.core.FormulaEval
import com.example.model.Command
import com.example.model.UserVar
import java.util.Locale

@Composable
fun GridDialog(
    initialSizeMm: Double,
    stockWidth: Double = 100.0,
    stockHeight: Double = 80.0,
    projectVariables: List<UserVar> = emptyList(),
    evaluatedVars: Map<String, Double> = emptyMap(),
    projectCommands: List<Command> = emptyList(),
    onDismiss: () -> Unit,
    onConfirm: (Double) -> Unit
) {
    var textValue by remember {
        mutableStateOf(String.format(Locale.US, "%.2f", initialSizeMm).trimEnd('0').trimEnd('.'))
    }

    val variableSuggestions = remember(projectVariables, evaluatedVars, projectCommands) {
        AutocompleteHelper.collectProjectVariables(projectVariables, evaluatedVars, projectCommands)
    }

    val evalResult = remember(textValue, evaluatedVars) {
        val t = textValue.trim()
        if (t.isEmpty()) Triple(null, null, false)
        else {
            val fe = FormulaEval(evaluatedVars)
            val v = fe.resolveNumber(t)
            Triple(if (fe.lastError == null) v else null, fe.lastError, !FormulaEval.isPlainNumberLiteral(t))
        }
    }
    val parsedValue = evalResult.first
    val evalError = evalResult.second
    val isExpression = evalResult.third
    val isValid = parsedValue != null && evalError == null && parsedValue in 0.1..20.0

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = Color(0xFF1E293B),
            tonalElevation = 8.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.GridOn,
                        contentDescription = null,
                        tint = Color(0xFF38BDF8),
                        modifier = Modifier.size(24.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "Размер ячейки сетки",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Задайте размер ячейки (мм) числом или формулой с переменными.",
                    color = Color(0xFF94A3B8),
                    fontSize = 12.sp,
                    lineHeight = 16.sp
                )

                Spacer(modifier = Modifier.height(14.dp))

                AutocompleteOutlinedTextField(
                    value = textValue,
                    onValueChange = { textValue = it },
                    suggestions = variableSuggestions,
                    mode = AutocompleteMode.EXPRESSION,
                    label = { Text("Размер ячейки (мм)") },
                    placeholder = { Text("Например: 1.0, 0.75 или STEP/10") },
                    isError = !isValid && textValue.isNotBlank(),
                    supportingText = {
                        if (evalError != null && textValue.isNotBlank()) {
                            Text(evalError, color = Color(0xFFEF4444), fontSize = 11.sp)
                        } else if (!isValid && textValue.isNotBlank()) {
                            Text("Допустимый диапазон: от 0.1 до 20.0 мм", color = Color(0xFFEF4444), fontSize = 11.sp)
                        } else if (isValid && parsedValue != null) {
                            val nx = kotlin.math.ceil(stockWidth / parsedValue).toInt().coerceIn(10, com.example.sim.HeightMap.MAX_RES)
                            val ny = kotlin.math.ceil(stockHeight / parsedValue).toInt().coerceIn(10, com.example.sim.HeightMap.MAX_RES)
                            val trisK = ((nx - 1) * (ny - 1) * 2) / 1000
                            val exprPrefix = if (isExpression) "= ${FormulaEval.formatCleanNumber(parsedValue)} мм • " else ""
                            Text(
                                "${exprPrefix}Плотность: $nx × $ny (~${trisK}к полигонов, GPU)",
                                color = Color(0xFF34D399),
                                fontSize = 11.sp,
                                fontFamily = if (isExpression) FontFamily.Monospace else FontFamily.Default
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    fieldModifier = Modifier.testTag("grid_size_input"),
                    popupTestTag = "grid_size_popup"
                )

                Spacer(modifier = Modifier.height(10.dp))

                Text(
                    text = "Быстрая подстройка величины:",
                    color = Color(0xFF94A3B8),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                )
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val steps = listOf(-0.5, -0.1, +0.1, +0.5)
                    steps.forEach { delta ->
                        Button(
                            onClick = {
                                val current = parsedValue ?: initialSizeMm
                                val updated = (current + delta).coerceIn(0.1, 20.0)
                                textValue = String.format(Locale.US, "%.2f", updated).trimEnd('0').trimEnd('.')
                            },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 40.dp),
                            contentPadding = PaddingValues(0.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF334155)),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text(
                                text = if (delta > 0) "+${delta} мм" else "${delta} мм",
                                fontSize = 11.sp,
                                color = Color.White
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text("Отмена", color = Color(0xFF94A3B8))
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = {
                            if (isValid && parsedValue != null) {
                                onConfirm(parsedValue)
                            }
                        },
                        enabled = isValid,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF0284C7),
                            disabledContainerColor = Color(0xFF334155)
                        ),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("grid_apply_button")
                    ) {
                        Text("Применить", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

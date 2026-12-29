package com.example.ui.dialogs

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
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
import com.example.model.UserVar

@Composable
fun VarDialog(
    initialVar: UserVar? = null,
    projectVariables: List<UserVar> = emptyList(),
    evaluatedVars: Map<String, Double> = emptyMap(),
    projectCommands: List<Command> = emptyList(),
    onDismiss: () -> Unit,
    onConfirm: (UserVar) -> Unit
) {
    var name by remember { mutableStateOf(initialVar?.name ?: "W") }
    var value by remember { mutableStateOf(initialVar?.value ?: "60") }

    val variableSuggestions = remember(projectVariables, evaluatedVars, projectCommands, name) {
        val currentName = name.trim()
        AutocompleteHelper.collectProjectVariables(projectVariables, evaluatedVars, projectCommands)
            .filterNot { it.value == currentName }
    }

    val previewEval = remember(value, evaluatedVars) {
        val t = value.trim()
        if (t.isEmpty()) Pair(null, null)
        else {
            val fe = FormulaEval(evaluatedVars)
            val v = fe.resolveNumber(t)
            Pair(v, fe.lastError)
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = Color(0xFF1E293B),
            tonalElevation = 8.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(20.dp)) {
                Text(
                    text = if (initialVar == null) "Добавить переменную" else "Изменить переменную",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )

                Spacer(modifier = Modifier.height(14.dp))

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Имя переменной (W, L, STEP, #100)") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("var_name_input"),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedBorderColor = Color(0xFF38BDF8),
                        unfocusedBorderColor = Color(0xFF475569)
                    )
                )

                Spacer(modifier = Modifier.height(10.dp))

                AutocompleteOutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    suggestions = variableSuggestions,
                    mode = AutocompleteMode.EXPRESSION,
                    label = { Text("Значение или формула") },
                    placeholder = { Text("100, {W*2}, {L//STEP + 1}") },
                    isError = previewEval.second != null,
                    supportingText = when {
                        previewEval.second != null -> {
                            { Text(previewEval.second!!, color = Color(0xFFEF4444), fontSize = 11.sp) }
                        }
                        previewEval.first != null && value.isNotBlank() && !FormulaEval.isPlainNumberLiteral(value) -> {
                            {
                                Text(
                                    "= ${FormulaEval.formatCleanNumber(previewEval.first!!)}",
                                    color = Color(0xFF34D399),
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                        }
                        else -> null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    fieldModifier = Modifier.testTag("var_value_input"),
                    popupTestTag = "var_value_popup"
                )

                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    text = "Формулы: {W-10}, {W*L/STEP + 1}, {max(W,L)}, {#200*5}\nОперации: + - * / // % ** ( ), min, max, sin, cos, pi",
                    color = Color(0xFF64748B),
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace
                )

                Spacer(modifier = Modifier.height(18.dp))

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.height(48.dp)) {
                        Text("Отмена", color = Color(0xFF94A3B8))
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = {
                            val cleanName = name.trim()
                            if (cleanName.isNotEmpty()) {
                                onConfirm(UserVar(cleanName, value.trim()))
                            }
                        },
                        enabled = name.trim().isNotEmpty(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF0284C7),
                            disabledContainerColor = Color(0xFF334155)
                        ),
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("var_save_button")
                    ) {
                        Text("Сохранить", color = Color.White, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

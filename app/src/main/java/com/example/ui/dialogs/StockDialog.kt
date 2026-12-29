package com.example.ui.dialogs

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import com.example.model.Stock
import com.example.model.UserVar

@Composable
fun StockDialog(
    initialStock: Stock,
    projectVariables: List<UserVar> = emptyList(),
    evaluatedVars: Map<String, Double> = emptyMap(),
    projectCommands: List<Command> = emptyList(),
    onDismiss: () -> Unit,
    onConfirm: (Stock) -> Unit
) {
    var sizeX by remember { mutableStateOf(FormulaEval.formatCleanNumber(initialStock.x)) }
    var sizeY by remember { mutableStateOf(FormulaEval.formatCleanNumber(initialStock.y)) }
    var sizeZ by remember { mutableStateOf(FormulaEval.formatCleanNumber(initialStock.z)) }

    var posX by remember { mutableStateOf(FormulaEval.formatCleanNumber(initialStock.px)) }
    var posY by remember { mutableStateOf(FormulaEval.formatCleanNumber(initialStock.py)) }
    var posZ by remember { mutableStateOf(FormulaEval.formatCleanNumber(initialStock.pz)) }

    var visible by remember { mutableStateOf(initialStock.visible) }

    val variableSuggestions = remember(projectVariables, evaluatedVars, projectCommands) {
        AutocompleteHelper.collectProjectVariables(projectVariables, evaluatedVars, projectCommands)
    }

    val evalX = remember(sizeX, evaluatedVars) { evalStockField(sizeX, evaluatedVars) }
    val evalY = remember(sizeY, evaluatedVars) { evalStockField(sizeY, evaluatedVars) }
    val evalZ = remember(sizeZ, evaluatedVars) { evalStockField(sizeZ, evaluatedVars) }
    val evalPx = remember(posX, evaluatedVars) { evalStockField(posX, evaluatedVars) }
    val evalPy = remember(posY, evaluatedVars) { evalStockField(posY, evaluatedVars) }
    val evalPz = remember(posZ, evaluatedVars) { evalStockField(posZ, evaluatedVars) }

    val canApply = sizeX.isNotBlank() && evalX.error == null && evalX.value > 0.0 &&
        sizeY.isNotBlank() && evalY.error == null && evalY.value > 0.0 &&
        sizeZ.isNotBlank() && evalZ.error == null && evalZ.value > 0.0 &&
        evalPx.error == null && evalPy.error == null && evalPz.error == null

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
                    text = "Параметры заготовки",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )

                Spacer(modifier = Modifier.height(14.dp))

                Text("Размеры заготовки (мм):", color = Color(0xFF38BDF8), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Spacer(modifier = Modifier.height(4.dp))
                Row(modifier = Modifier.fillMaxWidth()) {
                    AutocompleteOutlinedTextField(
                        value = sizeX,
                        onValueChange = { sizeX = it },
                        suggestions = variableSuggestions,
                        mode = AutocompleteMode.EXPRESSION,
                        label = { Text("Длина X") },
                        isError = sizeX.isNotBlank() && (evalX.error != null || evalX.value <= 0.0),
                        supportingText = stockSupportingText(sizeX, evalX, positiveOnly = true),
                        modifier = Modifier.weight(1f),
                        fieldModifier = Modifier.testTag("stock_x_input")
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    AutocompleteOutlinedTextField(
                        value = sizeY,
                        onValueChange = { sizeY = it },
                        suggestions = variableSuggestions,
                        mode = AutocompleteMode.EXPRESSION,
                        label = { Text("Ширина Y") },
                        isError = sizeY.isNotBlank() && (evalY.error != null || evalY.value <= 0.0),
                        supportingText = stockSupportingText(sizeY, evalY, positiveOnly = true),
                        modifier = Modifier.weight(1f),
                        fieldModifier = Modifier.testTag("stock_y_input")
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    AutocompleteOutlinedTextField(
                        value = sizeZ,
                        onValueChange = { sizeZ = it },
                        suggestions = variableSuggestions,
                        mode = AutocompleteMode.EXPRESSION,
                        label = { Text("Высота Z") },
                        isError = sizeZ.isNotBlank() && (evalZ.error != null || evalZ.value <= 0.0),
                        supportingText = stockSupportingText(sizeZ, evalZ, positiveOnly = true),
                        modifier = Modifier.weight(1f),
                        fieldModifier = Modifier.testTag("stock_z_input")
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                Text("Положение заготовки (смещение нуля):", color = Color(0xFF38BDF8), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Spacer(modifier = Modifier.height(4.dp))
                Row(modifier = Modifier.fillMaxWidth()) {
                    AutocompleteOutlinedTextField(
                        value = posX,
                        onValueChange = { posX = it },
                        suggestions = variableSuggestions,
                        mode = AutocompleteMode.EXPRESSION,
                        label = { Text("Смещ. X") },
                        isError = evalPx.error != null,
                        supportingText = stockSupportingText(posX, evalPx, positiveOnly = false),
                        modifier = Modifier.weight(1f),
                        fieldModifier = Modifier.testTag("stock_px_input")
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    AutocompleteOutlinedTextField(
                        value = posY,
                        onValueChange = { posY = it },
                        suggestions = variableSuggestions,
                        mode = AutocompleteMode.EXPRESSION,
                        label = { Text("Смещ. Y") },
                        isError = evalPy.error != null,
                        supportingText = stockSupportingText(posY, evalPy, positiveOnly = false),
                        modifier = Modifier.weight(1f),
                        fieldModifier = Modifier.testTag("stock_py_input")
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    AutocompleteOutlinedTextField(
                        value = posZ,
                        onValueChange = { posZ = it },
                        suggestions = variableSuggestions,
                        mode = AutocompleteMode.EXPRESSION,
                        label = { Text("Верх Z") },
                        isError = evalPz.error != null,
                        supportingText = stockSupportingText(posZ, evalPz, positiveOnly = false),
                        modifier = Modifier.weight(1f),
                        fieldModifier = Modifier.testTag("stock_pz_input")
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Поддерживаются формулы и переменные: W+20, {L}, {-W/2}",
                    color = Color(0xFF64748B),
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace
                )

                Spacer(modifier = Modifier.height(10.dp))

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = visible,
                        onCheckedChange = { visible = it },
                        colors = CheckboxDefaults.colors(checkedColor = Color(0xFF0284C7))
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Отображать заготовку в 3D", color = Color(0xFFE2E8F0), fontSize = 14.sp)
                }

                Spacer(modifier = Modifier.height(16.dp))

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.height(48.dp)) {
                        Text("Отмена", color = Color(0xFF94A3B8))
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = {
                            onConfirm(
                                initialStock.copy(
                                    x = evalX.value,
                                    y = evalY.value,
                                    z = evalZ.value,
                                    px = if (posX.isBlank()) 0.0 else evalPx.value,
                                    py = if (posY.isBlank()) 0.0 else evalPy.value,
                                    pz = if (posZ.isBlank()) 0.0 else evalPz.value,
                                    visible = visible
                                )
                            )
                        },
                        enabled = canApply,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF0284C7),
                            disabledContainerColor = Color(0xFF334155)
                        ),
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("stock_apply_button")
                    ) {
                        Text("Применить", color = Color.White, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

private data class StockFieldEval(val value: Double, val error: String?, val isExpression: Boolean)

private fun evalStockField(raw: String, env: Map<String, Double>): StockFieldEval {
    val t = raw.trim()
    if (t.isEmpty()) return StockFieldEval(0.0, null, false)
    val fe = FormulaEval(env)
    val v = fe.resolveNumber(t)
    return StockFieldEval(v, fe.lastError, !FormulaEval.isPlainNumberLiteral(t))
}

private fun stockSupportingText(
    raw: String,
    eval: StockFieldEval,
    positiveOnly: Boolean
): (@Composable () -> Unit)? {
    if (raw.isBlank()) return null
    if (eval.error != null) {
        return { Text(eval.error, color = Color(0xFFEF4444), fontSize = 10.sp) }
    }
    if (positiveOnly && eval.value <= 0.0) {
        return { Text("> 0", color = Color(0xFFEF4444), fontSize = 10.sp) }
    }
    if (eval.isExpression) {
        return { Text("= ${FormulaEval.formatCleanNumber(eval.value)}", color = Color(0xFF34D399), fontSize = 10.sp, fontFamily = FontFamily.Monospace) }
    }
    return null
}

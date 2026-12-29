package com.example.ui.dialogs

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Label
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Functions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.example.core.FormulaEval
import com.example.model.Command
import com.example.model.UserVar

enum class AutocompleteMode {
    /** Parameter or formula field: completes variable tokens inside expressions like {W/2 + ST}. */
    EXPRESSION,

    /** Variable assignment name field (VAR / VAR_ADD): completes full variable name. */
    VAR_NAME,

    /** Jump target field (IF / GOTO): shows available labels when focused and filters while typing. */
    LABEL
}

data class AutocompleteItem(
    val value: String,
    val hint: String = "",
    val isLabel: Boolean = false
)

data class TokenSpan(
    val start: Int,
    val end: Int,
    val text: String
)

object AutocompleteHelper {
    private fun isTokenChar(ch: Char): Boolean {
        return ch.isLetterOrDigit() || ch == '_' || ch == '#'
    }

    fun collectProjectVariables(
        projectVariables: List<UserVar>,
        evaluatedVars: Map<String, Double>,
        commands: List<Command> = emptyList()
    ): List<AutocompleteItem> {
        val result = LinkedHashMap<String, AutocompleteItem>()
        for (uv in projectVariables) {
            val name = uv.name.trim()
            if (name.isEmpty()) continue
            val evalVal = evaluatedVars[name]
            val hint = if (evalVal != null) {
                "= ${FormulaEval.formatCleanNumber(evalVal)}"
            } else {
                "= ${uv.value.trim()}"
            }
            result[name] = AutocompleteItem(value = name, hint = hint, isLabel = false)
        }
        for (cmd in commands) {
            if (cmd.mnemonic == "VAR" || cmd.mnemonic == "VAR_ADD") {
                val rawName = cmd.params["name"]?.toString()?.trim().orEmpty()
                if (rawName.isNotEmpty() && rawName !in result) {
                    val evalVal = evaluatedVars[rawName]
                    val hint = if (evalVal != null) {
                        "= ${FormulaEval.formatCleanNumber(evalVal)}"
                    } else {
                        "VAR"
                    }
                    result[rawName] = AutocompleteItem(value = rawName, hint = hint, isLabel = false)
                }
            }
        }
        for ((k, v) in evaluatedVars) {
            val name = k.trim()
            if (name.isEmpty() || name.startsWith("#FN_") || name in result) continue
            result[name] = AutocompleteItem(
                value = name,
                hint = "= ${FormulaEval.formatCleanNumber(v)}",
                isLabel = false
            )
        }
        return result.values.toList()
    }

    fun collectLabels(commands: List<Command>): List<AutocompleteItem> {
        val seen = linkedSetOf<String>()
        for (cmd in commands) {
            if (cmd.mnemonic == "LABEL") {
                val lname = cmd.params["name"]?.toString()?.trim().orEmpty()
                if (lname.isNotEmpty()) {
                    seen.add(lname)
                }
            }
        }
        return seen.map { AutocompleteItem(value = it, hint = "метка", isLabel = true) }
    }

    fun extractActiveToken(text: String, cursorPos: Int, mode: AutocompleteMode): TokenSpan {
        if (mode == AutocompleteMode.LABEL || mode == AutocompleteMode.VAR_NAME) {
            val trimmedStart = text.indexOfFirst { !it.isWhitespace() }.takeIf { it >= 0 } ?: 0
            val trimmedEnd = text.indexOfLast { !it.isWhitespace() }.takeIf { it >= 0 }?.plus(1) ?: 0
            return if (trimmedEnd <= trimmedStart) {
                TokenSpan(0, text.length, "")
            } else {
                TokenSpan(0, text.length, text.substring(trimmedStart, trimmedEnd))
            }
        }
        val clampedCursor = cursorPos.coerceIn(0, text.length)
        var start = clampedCursor
        while (start > 0 && isTokenChar(text[start - 1])) {
            start--
        }
        var end = clampedCursor
        while (end < text.length && isTokenChar(text[end])) {
            end++
        }
        // Only treat substring up to cursor as active filter if user is at/inside token
        val tokenText = text.substring(start, end)
        return TokenSpan(start, end, tokenText)
    }

    fun filterSuggestions(
        items: List<AutocompleteItem>,
        token: String,
        mode: AutocompleteMode,
        forceShowAll: Boolean = false
    ): List<AutocompleteItem> {
        if (items.isEmpty()) return emptyList()
        val query = token.trim()

        if (mode == AutocompleteMode.LABEL) {
            if (query.isEmpty() || forceShowAll) return items
            val matches = items.filter { it.value.contains(query, ignoreCase = true) }
            if (matches.isEmpty()) return emptyList()
            if (matches.size == 1 && matches[0].value.equals(query, ignoreCase = true)) {
                return emptyList()
            }
            return matches.sortedWith(
                compareBy<AutocompleteItem> { !it.value.startsWith(query, ignoreCase = true) }
                    .thenBy { it.value.lowercase() }
            )
        }

        // EXPRESSION or VAR_NAME
        if (query.isEmpty()) {
            return if (forceShowAll) items else emptyList()
        }
        // Don't pop up numeric-address vars while typing regular numbers like "20" or "150"
        if (!forceShowAll && query.all { it.isDigit() }) {
            return emptyList()
        }
        val matches = if (query == "#") {
            items.filter { it.value.startsWith("#") }
        } else {
            items.filter { it.value.contains(query, ignoreCase = true) }
        }
        if (matches.isEmpty()) return emptyList()
        if (!forceShowAll && matches.size == 1 && matches[0].value.equals(query, ignoreCase = true)) {
            return emptyList()
        }
        return matches.sortedWith(
            compareBy<AutocompleteItem> { !it.value.startsWith(query, ignoreCase = true) }
                .thenBy { it.value.lowercase() }
        )
    }

    fun applySuggestion(
        text: String,
        span: TokenSpan,
        suggestion: String,
        mode: AutocompleteMode
    ): TextFieldValue {
        return if (mode == AutocompleteMode.LABEL || mode == AutocompleteMode.VAR_NAME) {
            TextFieldValue(text = suggestion, selection = TextRange(suggestion.length))
        } else {
            val safeStart = span.start.coerceIn(0, text.length)
            val safeEnd = span.end.coerceIn(safeStart, text.length)
            val newText = text.substring(0, safeStart) + suggestion + text.substring(safeEnd)
            val newCursor = safeStart + suggestion.length
            TextFieldValue(text = newText, selection = TextRange(newCursor))
        }
    }
}

private class FieldPopupPositionProvider(
    private val verticalMarginPx: Int
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize
    ): IntOffset {
        val x = anchorBounds.left
            .coerceIn(8, (windowSize.width - popupContentSize.width - 8).coerceAtLeast(8))
        val spaceBelow = windowSize.height - anchorBounds.bottom - verticalMarginPx
        val spaceAbove = anchorBounds.top - verticalMarginPx
        val y = if (spaceBelow >= popupContentSize.height || spaceBelow >= spaceAbove) {
            (anchorBounds.bottom + verticalMarginPx).coerceAtMost((windowSize.height - popupContentSize.height - 8).coerceAtLeast(0))
        } else {
            (anchorBounds.top - popupContentSize.height - verticalMarginPx).coerceAtLeast(8)
        }
        return IntOffset(x, y)
    }
}

@Composable
fun AutocompleteOutlinedTextField(
    value: String,
    onValueChange: (String) -> Unit,
    suggestions: List<AutocompleteItem>,
    mode: AutocompleteMode,
    modifier: Modifier = Modifier,
    fieldModifier: Modifier = Modifier,
    label: @Composable (() -> Unit)? = null,
    placeholder: @Composable (() -> Unit)? = null,
    showClearButton: Boolean = false,
    clearContentDescription: String = "Очистить",
    onClear: (() -> Unit)? = null,
    isError: Boolean = false,
    supportingText: (@Composable () -> Unit)? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    colors: TextFieldColors = OutlinedTextFieldDefaults.colors(
        focusedTextColor = Color.White,
        unfocusedTextColor = Color.White,
        focusedBorderColor = Color(0xFF38BDF8),
        unfocusedBorderColor = Color(0xFF475569)
    ),
    popupTestTag: String = "autocomplete_popup"
) {
    var fieldValue by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
    // Keep internal TextFieldValue synchronized when parent updates value externally (e.g. swap or clear)
    LaunchedEffect(value) {
        if (fieldValue.text != value) {
            fieldValue = TextFieldValue(value, TextRange(value.length))
        }
    }

    var isFocused by remember { mutableStateOf(false) }
    var dismissedByUser by remember { mutableStateOf(false) }
    var forceShowAll by remember { mutableStateOf(false) }

    val activeToken = remember(fieldValue, mode) {
        AutocompleteHelper.extractActiveToken(fieldValue.text, fieldValue.selection.end, mode)
    }
    val matches = remember(suggestions, activeToken.text, mode, forceShowAll) {
        AutocompleteHelper.filterSuggestions(
            items = suggestions,
            token = activeToken.text,
            mode = mode,
            forceShowAll = forceShowAll
        )
    }
    val showPopup = (isFocused || forceShowAll) && !dismissedByUser && matches.isNotEmpty()

    val density = LocalDensity.current
    val marginPx = with(density) { 4.dp.roundToPx() }
    val positionProvider = remember(marginPx) { FieldPopupPositionProvider(marginPx) }
    val accentColor = if (mode == AutocompleteMode.LABEL) Color(0xFFF59E0B) else Color(0xFF38BDF8)

    Box(modifier = modifier) {
        OutlinedTextField(
            value = fieldValue,
            onValueChange = { next ->
                val textChanged = next.text != fieldValue.text
                fieldValue = next
                if (textChanged) {
                    dismissedByUser = false
                    forceShowAll = false
                    onValueChange(next.text)
                }
            },
            label = label,
            placeholder = placeholder,
            isError = isError,
            supportingText = supportingText,
            keyboardOptions = keyboardOptions,
            trailingIcon = when {
                mode == AutocompleteMode.LABEL && suggestions.isNotEmpty() -> {
                    {
                        IconButton(
                            onClick = {
                                if (showPopup && forceShowAll) {
                                    forceShowAll = false
                                    dismissedByUser = true
                                } else {
                                    dismissedByUser = false
                                    forceShowAll = true
                                }
                            },
                            modifier = Modifier.testTag("toggle_label_popup_button")
                        ) {
                            Icon(
                                Icons.Default.ArrowDropDown,
                                contentDescription = "Выбрать метку",
                                tint = accentColor
                            )
                        }
                    }
                }
                showClearButton && value.isNotEmpty() -> {
                    {
                        IconButton(
                            onClick = {
                                dismissedByUser = true
                                forceShowAll = false
                                onClear?.invoke() ?: onValueChange("")
                            }
                        ) {
                            Icon(
                                Icons.Default.Clear,
                                contentDescription = clearContentDescription,
                                tint = Color(0xFF94A3B8)
                            )
                        }
                    }
                }
                else -> null
            },
            singleLine = true,
            colors = colors,
            modifier = fieldModifier
                .fillMaxWidth()
                .onFocusChanged { state ->
                    val gainedFocus = state.isFocused && !isFocused
                    isFocused = state.isFocused
                    if (gainedFocus) {
                        dismissedByUser = false
                        // When entering a LABEL field with available labels, show suggestions immediately
                        if (mode == AutocompleteMode.LABEL && suggestions.isNotEmpty()) {
                            forceShowAll = fieldValue.text.isBlank()
                        }
                    } else if (!state.isFocused) {
                        forceShowAll = false
                    }
                }
        )

        if (showPopup) {
            Popup(
                popupPositionProvider = positionProvider,
                onDismissRequest = {
                    dismissedByUser = true
                    forceShowAll = false
                },
                properties = PopupProperties(
                    focusable = false,
                    dismissOnBackPress = false,
                    dismissOnClickOutside = true
                )
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = Color(0xFF0F172A),
                    border = BorderStroke(1.dp, accentColor.copy(alpha = 0.7f)),
                    shadowElevation = 10.dp,
                    modifier = Modifier
                        .widthIn(min = 200.dp, max = 300.dp)
                        .testTag(popupTestTag)
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Color(0xFF1E293B))
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = if (mode == AutocompleteMode.LABEL) Icons.AutoMirrored.Filled.Label else Icons.Default.Functions,
                                    contentDescription = null,
                                    tint = accentColor,
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = if (mode == AutocompleteMode.LABEL) "Метки перехода" else "Переменные проекта",
                                    color = accentColor,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            Text(
                                text = matches.size.toString(),
                                color = Color(0xFF94A3B8),
                                fontSize = 10.sp
                            )
                        }

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 196.dp)
                                .verticalScroll(rememberScrollState())
                        ) {
                            matches.forEachIndexed { idx, item ->
                                if (idx > 0) {
                                    HorizontalDivider(color = Color(0xFF1E293B), thickness = 1.dp)
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .clickable {
                                            val updated = AutocompleteHelper.applySuggestion(
                                                text = fieldValue.text,
                                                span = activeToken,
                                                suggestion = item.value,
                                                mode = mode
                                            )
                                            fieldValue = updated
                                            dismissedByUser = true
                                            forceShowAll = false
                                            onValueChange(updated.text)
                                        }
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = item.value,
                                        color = Color.White,
                                        fontSize = 13.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    if (item.hint.isNotEmpty()) {
                                        Spacer(modifier = Modifier.width(10.dp))
                                        Text(
                                            text = item.hint,
                                            color = if (item.isLabel) Color(0xFFFBBF24) else Color(0xFF7DD3FC),
                                            fontSize = 11.sp,
                                            fontFamily = FontFamily.Monospace,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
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
}

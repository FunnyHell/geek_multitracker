package app.yearbook.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.yearbook.collector.RatedKind
import app.yearbook.ui.AppViewModel

/** Свои оценки вида [kind]: id сущности → 1–10. Перечитываются после каждой новой оценки. */
@Composable
internal fun rememberRatings(vm: AppViewModel, kind: RatedKind): Map<String, Int> {
    val version by vm.ratingsVersion.collectAsState()
    val data by vm.dataVersion.collectAsState()
    return remember(version, data, kind) { runCatching { vm.graph.ratings.all(kind) }.getOrDefault(emptyMap()) }
}

/**
 * Кнопка «★ n» с меню 10…1. [score] — своя оценка (0 — нет), [fallback] — чужая, показывается приглушённо
 * (например, оценка с MAL, пока своей нет).
 */
@Composable
internal fun RatingButton(score: Int, onSet: (Int) -> Unit, fallback: Int = 0, fallbackLabel: String = "") {
    var open by remember { mutableStateOf(false) }
    Box {
        AssistChip(
            onClick = { open = true },
            label = {
                Text(
                    when {
                        score > 0 -> "★ $score"
                        fallback > 0 -> "★ $fallback$fallbackLabel"
                        else -> "Оценить"
                    },
                    color = if (score == 0 && fallback > 0) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
                )
            },
        )
        DropdownMenu(open, { open = false }) {
            (10 downTo 1).forEach { n ->
                DropdownMenuItem(text = { Text("★".repeat((n + 1) / 2) + "  $n" + if (n == score) "  ✓" else "") }, onClick = { open = false; onSet(n) })
            }
            if (score > 0) DropdownMenuItem(text = { Text("Убрать оценку") }, onClick = { open = false; onSet(0) })
        }
    }
}

/**
 * «− [n] +»: число можно вписать сразу (Enter или уход из поля), кнопки — поправить на одну.
 * [total] ограничивает сверху, когда известен.
 */
@Composable
internal fun ProgressStepper(value: Int, total: Int?, enabled: Boolean, onSet: (Int) -> Unit) {
    var text by remember(value) { mutableStateOf(value.toString()) }
    fun commit() {
        val n = text.trim().toIntOrNull()?.coerceAtLeast(0)?.let { if (total != null) it.coerceAtMost(total) else it }
        if (n == null || n == value) text = value.toString() else onSet(n)
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        TextButton(enabled = enabled && value > 0, onClick = { onSet(value - 1) }) { Text("−1") }
        OutlinedTextField(
            text, { s -> text = s.filter { it.isDigit() }.take(5) }, enabled = enabled, singleLine = true,
            textStyle = TextStyle(textAlign = TextAlign.Center),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { commit() }),
            modifier = Modifier.width(72.dp).onFocusChanged { if (!it.isFocused) commit() },
        )
        TextButton(enabled = enabled && (total == null || value < total), onClick = { onSet(value + 1) }) { Text("+1") }
    }
}

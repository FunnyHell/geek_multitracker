package app.yearbook.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Вариант сортировки списка: подпись и компаратор. */
class SortOption<T>(val label: String, val comparator: Comparator<T>)

/**
 * Строка над списком: поиск по названию и выбор сортировки. Используется во всех разделах
 * (игры, аниме, манга, музыка, фильмы), чтобы управление списками было одинаковым.
 */
@Composable
fun <T> ListControls(
    query: String, onQuery: (String) -> Unit,
    sorts: List<SortOption<T>>, sort: SortOption<T>, onSort: (SortOption<T>) -> Unit,
    placeholder: String = "Поиск",
    modifier: Modifier = Modifier,
) {
    var open by remember { mutableStateOf(false) }
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            query, onQuery, singleLine = true, modifier = Modifier.weight(1f),
            placeholder = { Text(placeholder) },
            leadingIcon = { Icon(AppIcons.Search, null) },
            trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { onQuery("") }) { Icon(AppIcons.Close, "Очистить") } },
        )
        Box {
            TextButton(onClick = { open = true }) { Text("⇅ ${sort.label}") }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                sorts.forEach { s -> DropdownMenuItem(text = { Text(s.label) }, onClick = { onSort(s); open = false }) }
            }
        }
    }
}

/** Совпадение по подстроке без учёта регистра и «ё». */
fun matches(text: String, query: String): Boolean {
    if (query.isBlank()) return true
    fun n(s: String) = s.lowercase().replace('ё', 'е')
    return n(query.trim()).split(' ').filter { it.isNotBlank() }.all { n(text).contains(it) }
}

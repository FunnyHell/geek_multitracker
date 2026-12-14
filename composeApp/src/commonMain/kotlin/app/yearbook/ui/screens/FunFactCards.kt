package app.yearbook.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.yearbook.funfacts.FunFact
import app.yearbook.ui.SectionCard
import kotlin.random.Random

/** Случайный факт из списка и «Ещё факт» — следующий случайный, без повтора текущего. */
@Composable
private fun rememberFactPicker(facts: List<FunFact>): Pair<FunFact?, () -> Unit> {
    val ids = facts.map { it.id }
    var i by remember(ids) { mutableIntStateOf(if (facts.isEmpty()) 0 else Random.nextInt(facts.size)) }
    val next = { if (facts.size > 1) i = (i + 1 + Random.nextInt(facts.size - 1)) % facts.size }
    return facts.getOrNull(i % facts.size.coerceAtLeast(1)) to next
}

/** Карточка «А знаете ли вы» для обзора. */
@Composable
internal fun FunFactCard(facts: List<FunFact>, modifier: Modifier = Modifier.fillMaxWidth()) {
    val (fact, next) = rememberFactPicker(facts)
    fact ?: return
    SectionCard("А знаете ли вы", modifier) {
        Text(fact.text, style = MaterialTheme.typography.bodyLarge)
        if (facts.size > 1) TextButton(onClick = next) { Text("Ещё факт · ${facts.size}") }
    }
}

/** Строка с фактом по теме раздела ([topics] — темы из конфига фактов). */
@Composable
internal fun FunFactLine(facts: List<FunFact>?, vararg topics: String) {
    val list = facts.orEmpty().filter { it.topic in topics }
    val (fact, next) = rememberFactPicker(list)
    fact ?: return
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp)
            .background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(10.dp)).padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("💡 ${fact.text}", Modifier.weight(1f).padding(vertical = 8.dp), style = MaterialTheme.typography.bodyMedium)
        if (list.size > 1) TextButton(onClick = next) { Text("Ещё") }
    }
}

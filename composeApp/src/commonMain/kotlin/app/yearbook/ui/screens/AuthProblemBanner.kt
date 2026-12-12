package app.yearbook.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.yearbook.ui.AppViewModel
import kotlinx.coroutines.launch

/** Плашка поверх любого экрана: сервис просит войти заново. «Позже» скрывает её до следующего запуска. */
@Composable
internal fun AuthProblemBanner(vm: AppViewModel, onOpenSettings: () -> Unit) {
    val problems by vm.authProblems.collectAsState()
    var hidden by remember { mutableStateOf(emptySet<String>()) }
    val problem = problems.firstOrNull { it.service !in hidden } ?: return
    val scope = rememberCoroutineScope()
    var busy by remember(problem.service) { mutableStateOf(false) }
    var error by remember(problem.service) { mutableStateOf<String?>(null) }
    Surface(
        color = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = MaterialTheme.shapes.large, shadowElevation = 6.dp, modifier = Modifier.widthIn(max = 420.dp),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("${problem.service}: данные не обновляются", style = MaterialTheme.typography.titleSmall)
            Text((error ?: problem.reason).replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.bodyMedium)
            Row(Modifier.align(Alignment.End), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { hidden = hidden + problem.service }) { Text("Позже") }
                if (vm.loginProvider(problem.service) != null) {
                    Button(enabled = !busy, onClick = {
                        busy = true
                        scope.launch {
                            error = vm.relogin(problem.service).exceptionOrNull()?.let { "не удалось войти: ${it.message}" }
                            busy = false
                        }
                    }) { Text(if (busy) "Жду браузер…" else "Войти заново") }
                } else Button(onClick = onOpenSettings) { Text("В настройки") }
            }
        }
    }
}

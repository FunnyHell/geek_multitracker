package app.yearbook.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.yearbook.ui.AppIcons
import app.yearbook.ui.AppViewModel
import app.yearbook.ui.Destination
import app.yearbook.ui.EmptyHint
import app.yearbook.ui.LayoutItem
import app.yearbook.ui.Layout
import app.yearbook.ui.SectionCard
import app.yearbook.ui.Sections

/** Какие разделы показывать и в каком порядке; отдельно — нижняя панель телефона. */
@Composable
internal fun SectionsCard(vm: AppViewModel) {
    val sections by vm.sections.collectAsState()
    val phone by vm.phoneBar.collectAsState()
    SectionCard("Разделы") {
        EmptyHint("Скрытый раздел пропадает только из меню: данные по нему собираются и остаются в статистике. Сбор выключается отключением самого сервиса.")
        OrderList(sections, hint = { if (it == Destination.GACHA) "История молитв, прыжков и сигналов: пити, 50/50, гаранты" else null }, onChange = vm::setSections)
        TextButton(onClick = { vm.setSections(Sections.menuDefaults(gacha = false)) }) { Text("Вернуть как было") }
        // На ПК нижняя панель видна только в совсем узком окне — там она не стоит места в настройках.
        if (!vm.platform.isDesktop) {
            Text("Нижняя панель", style = MaterialTheme.typography.titleSmall)
            EmptyHint("«Обзор» есть всегда, к нему — ещё до четырёх пунктов. Остальные разделы открываются из профиля.")
            val full = phone.count { it.visible } >= Sections.PHONE_LIMIT - 1
            OrderList(phone, canEnable = !full, onChange = vm::setPhoneBar)
            TextButton(onClick = { vm.setPhoneBar(Sections.phoneDefaults) }) { Text("Вернуть как было") }
        }
    }
}

@Composable
private fun OrderList(
    items: List<LayoutItem<Destination>>, hint: (Destination) -> String? = { null }, canEnable: Boolean = true,
    onChange: (List<LayoutItem<Destination>>) -> Unit,
) {
    Column {
        items.forEachIndexed { i, item ->
            val d = item.value
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val tint = if (item.visible) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline
                Icon(d.icon, null, Modifier.size(22.dp), tint = tint)
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(d.title, color = tint)
                    hint(d)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
                IconButton(enabled = i > 0, onClick = { onChange(Layout.move(items, d, items[i - 1].value)) }) { Icon(AppIcons.Up, "Выше") }
                IconButton(enabled = i < items.lastIndex, onClick = { onChange(Layout.move(items, d, items[i + 1].value)) }) { Icon(AppIcons.Down, "Ниже") }
                Switch(
                    item.visible, enabled = item.visible || canEnable,
                    onCheckedChange = { on -> onChange(Layout.update(items, d) { it.copy(visible = on) }) },
                )
            }
        }
    }
}

package ru.liftzip.orders.app.feature.groups

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ru.liftzip.orders.app.ui.label
import ru.liftzip.orders.domain.model.GroupDetails
import ru.liftzip.orders.domain.model.GroupState
import ru.liftzip.orders.domain.model.GroupSummary
import java.util.UUID

@Composable
internal fun GroupTransferDialog(
    details: GroupDetails,
    groups: List<GroupSummary>,
    onDismiss: () -> Unit,
    onConfirm: (Set<UUID>, UUID?) -> Unit,
) {
    val source = details.summary.group
    val forming = source.state == GroupState.FORMING
    val candidates = details.orders.filterNot { it.order.fulfillment.isComplete }.sortedBy { it.order.number }
    val destinations = groups.map { it.group }.filter {
        it.number > source.number && it.state != GroupState.COMPLETED
    }.sortedBy { it.number }
    var selectedIds by rememberSaveable(source.id) { mutableStateOf(emptySet<String>()) }
    var selectedTarget by rememberSaveable(source.id) { mutableStateOf<String?>(null) }
    val target = if (selectedTarget == null) destinations.firstOrNull()
        else destinations.firstOrNull { it.id.toString() == selectedTarget }
    val validIds = candidates.map { it.order.id.toString() }.toSet()
    val validSelection = selectedIds.isNotEmpty() && validIds.containsAll(selectedIds) &&
        selectedIds.size < details.orders.size
    val canTransfer = source.state != GroupState.COMPLETED && validSelection && (forming || target != null)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Перенести заказы") },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Выберите заказы", fontWeight = FontWeight.SemiBold)
                candidates.forEach { summary ->
                    val order = summary.order
                    val id = order.id.toString()
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("transfer-order-${order.number}")
                            .toggleable(value = id in selectedIds, role = Role.Checkbox, onValueChange = { checked ->
                                selectedIds = if (checked) selectedIds + id else selectedIds - id
                            }).padding(vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = id in selectedIds, onCheckedChange = null)
                        Column(Modifier.weight(1f)) {
                            Text(order.counterparty.ifBlank { "Заказ №${order.number}" })
                            Text("Заказ №${order.number}", style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                if (details.orders.size <= 1 || selectedIds.size >= details.orders.size) {
                    Text("В текущей группе должен остаться хотя бы один заказ.", color = MaterialTheme.colorScheme.error)
                }
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                Text("Куда перенести", fontWeight = FontWeight.SemiBold)
                if (forming) {
                    Text("Новая группа №${(groups.maxOfOrNull { it.group.number } ?: source.number) + 1}",
                        fontWeight = FontWeight.Medium)
                    Text("Оставшиеся заказы будут отправлены на расчёт, выбранные перейдут в новую формируемую группу.")
                } else if (destinations.isEmpty()) {
                    Text("Нет доступной следующей группы.")
                } else {
                    Column(Modifier.selectableGroup()) {
                        destinations.forEach { destination ->
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                    .testTag("transfer-target-${destination.number}")
                                    .selectable(selected = target?.id == destination.id,
                                        role = Role.RadioButton, onClick = { selectedTarget = destination.id.toString() })
                                    .padding(vertical = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(selected = target?.id == destination.id, onClick = null)
                                Column(Modifier.weight(1f)) {
                                    Text("Группа №${destination.number}")
                                    Text(destination.state.label(), style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = canTransfer, modifier = Modifier.testTag("transfer-confirm"), onClick = {
                onConfirm(selectedIds.mapTo(mutableSetOf(), UUID::fromString), if (forming) null else target?.id)
            }) { Text(if (forming) "Завершить и перенести" else "Перенести") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

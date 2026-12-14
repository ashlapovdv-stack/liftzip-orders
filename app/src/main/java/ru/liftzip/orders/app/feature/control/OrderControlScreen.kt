package ru.liftzip.orders.app.feature.control

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ReportProblem
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import ru.liftzip.orders.app.ui.CompactSearchField
import ru.liftzip.orders.app.ui.EmptyState
import ru.liftzip.orders.app.ui.formatDateTime
import ru.liftzip.orders.app.ui.keepVisibleWithKeyboard
import ru.liftzip.orders.domain.model.OrderProblem
import ru.liftzip.orders.domain.repository.OrdersRepository
import ru.liftzip.orders.domain.search.SearchQuery
import java.util.UUID

private class OrderControlViewModel(private val repository: OrdersRepository, orderId: UUID? = null) : ViewModel() {
    val problems = repository.observeOrderProblems(orderId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null as List<OrderProblem>?)
    private val _busy = MutableStateFlow(false)
    val busy = _busy.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()

    fun save(orderId: UUID, problemId: UUID, revision: Long?, reason: String, comment: String, onSaved: () -> Unit) = change(onSaved) {
        repository.saveOrderProblem(orderId, problemId, revision, reason, comment)
    }

    fun resolve(problem: OrderProblem, resolution: String, onSaved: () -> Unit) = change(onSaved) {
        repository.resolveOrderProblem(problem.id, problem.revision, resolution)
    }

    fun clearError() { _error.value = null }

    private fun change(onSaved: () -> Unit, action: suspend () -> Unit) {
        if (_busy.value) return
        _busy.value = true
        _error.value = null
        viewModelScope.launch {
            try {
                action()
                onSaved()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _error.value = error.message ?: "Не удалось сохранить проблему"
            } finally {
                _busy.value = false
            }
        }
    }
}

private sealed interface ProblemDialog {
    data class Edit(val orderId: UUID, val problem: OrderProblem? = null) : ProblemDialog
    data class Resolve(val problem: OrderProblem) : ProblemDialog
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun OrderControlScreen(repository: OrdersRepository, onOpenOrder: (UUID) -> Unit) {
    val model = viewModel<OrderControlViewModel>(key = "order-control-list",
        factory = viewModelFactory { initializer { OrderControlViewModel(repository) } })
    val problems by model.problems.collectAsState()
    val busy by model.busy.collectAsState()
    var dialog by remember { mutableStateOf<ProblemDialog?>(null) }
    var showResolved by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val all = problems.orEmpty()
    val activeCount = all.count { it.active }
    val visible = remember(problems, query, showResolved) {
        val search = SearchQuery(query)
        problems.orEmpty().mapNotNull { problem ->
            if (problem.active == showResolved) null else search.rank(listOf(problem.orderTitle, problem.orderNumber.toString(), "Заказ №${problem.orderNumber}",
                problem.reason, problem.comment, problem.resolution))?.let { problem to it }
        }.sortedBy { it.second }.map { it.first }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        CompactSearchField(query, { query = it }, "Поиск заказа или причины", "Поиск проблемных заказов", "control-search")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = !showResolved, onClick = { showResolved = false },
                label = { Text("На контроле ($activeCount)") }, modifier = Modifier.testTag("control-active"))
            FilterChip(selected = showResolved, onClick = { showResolved = true },
                label = { Text("Решённые (${all.size - activeCount})") }, modifier = Modifier.testTag("control-resolved"))
        }
        if (problems == null) Text("Загрузка…", Modifier.padding(8.dp))
        else if (visible.isEmpty()) EmptyState(when {
            query.isNotBlank() -> "Заказы не найдены"
            showResolved -> "Нет решённых проблем"
            else -> "Нет заказов на контроле"
        })
        else LazyColumn(Modifier.fillMaxWidth().weight(1f).testTag("control-list"),
            contentPadding = PaddingValues(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(visible, key = { it.id }) { problem ->
                ProblemCard(problem, showOrder = true, enabled = !busy,
                    onOpenOrder = { onOpenOrder(problem.orderId) },
                    onEdit = { dialog = ProblemDialog.Edit(problem.orderId, problem) },
                    onResolve = { dialog = ProblemDialog.Resolve(problem) })
            }
        }
    }
    dialog?.let { ProblemDialogContent(it, model, onDismiss = { dialog = null }) }
}

@Composable
internal fun OrderControlSection(repository: OrdersRepository, orderId: UUID, enabled: Boolean) {
    val model = viewModel<OrderControlViewModel>(key = "order-control-$orderId",
        factory = viewModelFactory { initializer { OrderControlViewModel(repository, orderId) } })
    val problems by model.problems.collectAsState()
    val busy by model.busy.collectAsState()
    var dialog by remember { mutableStateOf<ProblemDialog?>(null) }
    var expanded by rememberSaveable(orderId) { mutableStateOf(false) }
    val active = problems?.firstOrNull { it.active }
    val previous = problems.orEmpty().filter { !it.active }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (active == null) {
            OutlinedButton(onClick = { dialog = ProblemDialog.Edit(orderId) },
                enabled = enabled && !busy && problems != null, modifier = Modifier.fillMaxWidth().testTag("control-open")) {
                Icon(Icons.Outlined.ReportProblem, null, Modifier.padding(end = 8.dp))
                Text("Поставить на контроль")
            }
        } else {
            ProblemCard(active, showOrder = false, enabled = enabled && !busy,
                onEdit = { dialog = ProblemDialog.Edit(orderId, active) }, onResolve = { dialog = ProblemDialog.Resolve(active) })
        }
        if (previous.isNotEmpty()) {
            TextButton(onClick = { expanded = !expanded }) {
                Text(if (expanded) "Скрыть решённые проблемы" else "Решённые проблемы (${previous.size})")
            }
            if (expanded) previous.forEach { ProblemCard(it, showOrder = false, enabled = false) }
        }
    }
    dialog?.let { ProblemDialogContent(it, model, onDismiss = { dialog = null }) }
}

@Composable
internal fun OrderControlBadge(active: Boolean = true) {
    val background = if (active) Color(0xFFFFF0CE) else Color(0xFFD9F0E3)
    val foreground = if (active) Color(0xFF805600) else Color(0xFF17613B)
    Surface(color = background, contentColor = foreground, shape = RoundedCornerShape(8.dp)) {
        Text(if (active) "На контроле" else "Решена", Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Medium)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProblemCard(problem: OrderProblem, showOrder: Boolean, enabled: Boolean,
    onOpenOrder: (() -> Unit)? = null, onEdit: (() -> Unit)? = null, onResolve: (() -> Unit)? = null) {
    val color = if (problem.active) Color(0xFFFFDA90) else MaterialTheme.colorScheme.outlineVariant
    OutlinedCard(modifier = Modifier.fillMaxWidth().testTag("control-card-${problem.id}")
        .then(if (onOpenOrder != null) Modifier.clickable(onClick = onOpenOrder) else Modifier),
        shape = RoundedCornerShape(12.dp), border = androidx.compose.foundation.BorderStroke(1.dp, color),
        colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            if (showOrder) {
                Text(problem.orderTitle, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text("Заказ №${problem.orderNumber} · Группа №${problem.groupNumber}", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OrderControlBadge(problem.active)
                Text("${if (problem.active) "С" else "Открыта"} ${problem.openedAt.formatDateTime()}",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 4.dp))
            }
            Text(problem.reason, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
            if (problem.comment.isNotBlank()) Text(problem.comment, style = MaterialTheme.typography.bodyMedium)
            problem.resolvedAt?.let { date ->
                Text("Решена ${date.formatDateTime()}", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (problem.resolution.isNotBlank()) Text(problem.resolution, style = MaterialTheme.typography.bodyMedium)
            }
            if (problem.active && onEdit != null && onResolve != null) {
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    TextButton(onClick = onEdit, enabled = enabled, modifier = Modifier.testTag("control-edit-${problem.id}")) { Text("Изменить") }
                    TextButton(onClick = onResolve, enabled = enabled, modifier = Modifier.testTag("control-close-${problem.id}")) { Text("Снять с контроля") }
                }
            }
        }
    }
}

@Composable
private fun ProblemDialogContent(dialog: ProblemDialog, model: OrderControlViewModel, onDismiss: () -> Unit) {
    val busy by model.busy.collectAsState()
    val error by model.error.collectAsState()
    val dismiss = { if (!busy) { model.clearError(); onDismiss() } }
    when (dialog) {
        is ProblemDialog.Edit -> {
            val old = dialog.problem
            val commandId = rememberSaveable(dialog.orderId, old?.id) { (old?.id ?: UUID.randomUUID()).toString() }
            var reason by rememberSaveable(commandId) { mutableStateOf(old?.reason.orEmpty()) }
            var comment by rememberSaveable(commandId) { mutableStateOf(old?.comment.orEmpty()) }
            AlertDialog(onDismissRequest = dismiss,
                title = { Text(if (old == null) "Поставить на контроль" else "Изменить проблему") },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(reason, { reason = it; model.clearError() }, label = { Text("Причина") },
                            placeholder = { Text("Возврат, брак, недостача…") }, enabled = !busy,
                            modifier = Modifier.fillMaxWidth().testTag("control-reason").keepVisibleWithKeyboard(), minLines = 2)
                        OutlinedTextField(comment, { comment = it; model.clearError() }, label = { Text("Комментарий") },
                            enabled = !busy, minLines = 2, modifier = Modifier.fillMaxWidth().testTag("control-comment").keepVisibleWithKeyboard())
                        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    }
                },
                confirmButton = {
                    TextButton(enabled = !busy && reason.isNotBlank(), modifier = Modifier.testTag("control-submit"), onClick = {
                        model.save(dialog.orderId, UUID.fromString(commandId), old?.revision, reason, comment, onDismiss)
                    }) { Text(if (old == null) "Поставить" else "Сохранить") }
                },
                dismissButton = { TextButton(onClick = dismiss, enabled = !busy) { Text("Отмена") } })
        }
        is ProblemDialog.Resolve -> {
            var result by rememberSaveable(dialog.problem.id) { mutableStateOf("") }
            AlertDialog(onDismissRequest = dismiss, title = { Text("Снять с контроля?") },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(dialog.problem.reason, style = MaterialTheme.typography.bodyMedium)
                        OutlinedTextField(result, { result = it; model.clearError() }, label = { Text("Результат") },
                            placeholder = { Text("Что сделано") }, enabled = !busy, minLines = 2,
                            modifier = Modifier.fillMaxWidth().testTag("control-resolution").keepVisibleWithKeyboard())
                        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    }
                },
                confirmButton = { TextButton(enabled = !busy, modifier = Modifier.testTag("control-confirm-close"),
                    onClick = { model.resolve(dialog.problem, result, onDismiss) }) { Text("Снять") } },
                dismissButton = { TextButton(onClick = dismiss, enabled = !busy) { Text("Отмена") } })
        }
    }
}

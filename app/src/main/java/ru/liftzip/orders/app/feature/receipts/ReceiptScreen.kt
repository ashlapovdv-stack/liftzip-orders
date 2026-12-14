package ru.liftzip.orders.app.feature.receipts

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.liftzip.orders.app.ui.EmptyState
import ru.liftzip.orders.app.ui.formatDecimal
import ru.liftzip.orders.app.ui.formatRubles
import ru.liftzip.orders.app.ui.parseDecimal
import ru.liftzip.orders.app.ui.rememberLoaded
import ru.liftzip.orders.domain.calculation.ReceiptCalculator
import ru.liftzip.orders.domain.calculation.ReceiptSummary
import ru.liftzip.orders.domain.model.DomainValidationException
import ru.liftzip.orders.domain.model.Order
import ru.liftzip.orders.domain.model.OrderAction
import ru.liftzip.orders.domain.model.OrderStage
import ru.liftzip.orders.domain.model.ReceiptPosition
import ru.liftzip.orders.domain.model.ReceiptProgress
import ru.liftzip.orders.domain.model.ReceiptState
import ru.liftzip.orders.domain.repository.OrdersRepository
import ru.liftzip.orders.domain.search.SearchQuery
import java.util.UUID

private val PartialBackground = Color(0xFFFFEDBE)
private val PartialForeground = Color(0xFF79510A)
private val ReceivedBackground = Color(0xFFD9F0E3)
private val ReceivedForeground = Color(0xFF17613B)

private data class ReceiptSnapshot(
    val positions: List<ReceiptPosition>,
    val summary: ReceiptSummary,
    val emptyOrders: List<Order> = emptyList(),
)

private enum class ReceiptFilter(val label: String) {
    AWAITING("Ожидаются"), IN_DELIVERY("В пути"), ALL("Все")
}

private class ReceiptViewModel(
    private val repository: OrdersRepository,
    orderId: UUID? = null,
) : ViewModel() {
    private val positions = repository.observeReceiptPositions(orderId)
    val snapshot = (if (orderId == null) {
        combine(positions, repository.observeEmptyReceiptOrders()) { items, emptyOrders ->
            ReceiptSnapshot(items, ReceiptCalculator.summarize(items), emptyOrders)
        }
    } else {
        positions.map { items -> ReceiptSnapshot(items, ReceiptCalculator.summarize(items)) }
    })
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null as ReceiptSnapshot?)
    private val _busy = MutableStateFlow(false)
    val busy = _busy.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()

    fun setReceipt(position: ReceiptPosition, target: ReceiptProgress) = change {
        repository.setLineReceipt(position.id, position.progress, target)
    }

    fun setAll(orderId: UUID, complete: Boolean, onSaved: () -> Unit) = change {
        repository.setOrderAction(orderId, OrderAction.RECEIVED, complete)
        onSaved()
    }

    fun clearError() { _error.value = null }

    private fun change(operation: suspend () -> Unit) {
        if (_busy.value) return
        _busy.value = true
        _error.value = null
        viewModelScope.launch {
            try {
                operation()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _error.value = error.message ?: "Не удалось сохранить приёмку"
            } finally {
                _busy.value = false
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReceiptScreen(repository: OrdersRepository, onOpenOrder: (UUID) -> Unit) {
    val model = viewModel<ReceiptViewModel>(factory = viewModelFactory { initializer { ReceiptViewModel(repository) } })
    val snapshot by model.snapshot.collectAsState()
    val positions = snapshot?.positions
    val busy by model.busy.collectAsState()
    val error by model.error.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(ReceiptFilter.AWAITING) }
    var accepting by remember { mutableStateOf<ReceiptPosition?>(null) }
    var acceptingEmptyOrder by remember { mutableStateOf<Order?>(null) }
    val search = remember(query) { SearchQuery(query) }
    val filtered = remember(positions, search, filter) {
        positions.orEmpty().mapNotNull { position ->
            val matchesFilter = when (filter) {
                ReceiptFilter.AWAITING -> !position.progress.complete
                ReceiptFilter.IN_DELIVERY -> position.inDelivery
                ReceiptFilter.ALL -> true
            }
            if (!matchesFilter) null else search.rank(
                listOf(position.name, position.article, position.orderTitle, position.orderNumber.toString(), "Заказ №${position.orderNumber}"),
            )?.let { position to it }
        }.sortedBy { it.second }.map { it.first }
    }
    val emptyOrders = snapshot?.emptyOrders.orEmpty()
    val filteredEmptyOrders = remember(emptyOrders, search, filter) {
        emptyOrders.mapNotNull { order ->
            val matchesFilter = when (filter) {
                ReceiptFilter.AWAITING -> !order.fulfillment.received
                ReceiptFilter.IN_DELIVERY -> order.fulfillment.stage == OrderStage.IN_DELIVERY
                ReceiptFilter.ALL -> true
            }
            if (!matchesFilter) null else search.rank(listOf(order.counterparty, order.number.toString(), "Заказ №${order.number}"))?.let { order to it }
        }.sortedBy { it.second }.map { it.first }
    }
    val focusManager = LocalFocusManager.current
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        ReceiptOverview(snapshot?.summary)
        OutlinedTextField(
            query, { query = it }, modifier = Modifier.fillMaxWidth().testTag("receipt-search"),
            placeholder = { Text("Товар, артикул, заказ") },
            leadingIcon = { Icon(Icons.Default.Search, null) }, singleLine = true,
            trailingIcon = if (query.isNotEmpty()) ({
                IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, "Очистить поиск") }
            }) else null,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
            shape = RoundedCornerShape(12.dp),
            textStyle = MaterialTheme.typography.bodyMedium,
        )
        FlowRow(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ReceiptFilter.entries.forEach { option ->
                FilterChip(selected = filter == option, onClick = { filter = option }, label = { Text(option.label) },
                    modifier = Modifier.testTag("receipt-filter-${option.name.lowercase()}"))
            }
        }
        if (positions == null) Text("Загрузка…", Modifier.padding(8.dp))
        else if (filtered.isEmpty() && filteredEmptyOrders.isEmpty()) EmptyState(when {
            query.isNotBlank() || filter == ReceiptFilter.ALL -> "Товары не найдены"
            filter == ReceiptFilter.IN_DELIVERY -> "Нет товаров в пути"
            else -> "Нет ожидаемых товаров"
        })
        else LazyColumn(
            Modifier.fillMaxWidth().weight(1f).testTag("receipt-list"),
            contentPadding = PaddingValues(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            items(filtered, key = { it.id }) { position ->
                ReceiptTile(repository, position, enabled = !busy,
                    onOpen = { onOpenOrder(position.orderId) }, onReceive = { accepting = position })
            }
            items(filteredEmptyOrders, key = { "empty-${it.id}" }) { order ->
                EmptyReceiptOrderTile(order, enabled = !busy, onOpen = { onOpenOrder(order.id) },
                    onReceive = { acceptingEmptyOrder = order })
            }
        }
    }
    accepting?.let { position ->
        ReceiptQuantityDialog(position.name, position.progress, onDismiss = { accepting = null }) { target ->
            model.setReceipt(position, target)
            accepting = null
        }
    }
    acceptingEmptyOrder?.let { order ->
        OrderReceiptDialog(repository, order.id, order.fulfillment.received, onDismiss = { acceptingEmptyOrder = null })
    }
    error?.let { ReceiptError(it, model::clearError) }
}

@Composable
private fun ReceiptOverview(summary: ReceiptSummary?) {
    OutlinedCard(
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).padding(vertical = 8.dp)) {
            ReceiptMetric(
                label = "В пути",
                value = summary?.let { "${it.positionCount} поз." } ?: "…",
                detail = summary?.let {
                    buildString {
                        append(summaryValue("${it.knownQuantity.formatDecimal()} шт.", it.positionCount, it.unknownQuantityCount))
                        if (it.unknownQuantityCount > 0) append("\nБез кол-ва: ${it.unknownQuantityCount} поз.")
                    }
                },
                tag = "receipt-total-positions",
                modifier = Modifier.weight(1f),
                detailTag = "receipt-total-quantity",
            )
            VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            ReceiptMetric(
                label = "Расчётная доставка",
                value = summary?.let { summaryValue(it.knownDeliveryRubles.formatRubles(), it.positionCount, it.unknownDeliveryCount) } ?: "…",
                detail = summary?.unknownDeliveryCount?.takeIf { it > 0 }?.let { "Без расчёта: $it поз." },
                tag = "receipt-total-delivery",
                modifier = Modifier.weight(1f),
            )
        }
    }
}

private fun summaryValue(knownValue: String, positionCount: Int, unknownCount: Int): String = when {
    unknownCount == 0 -> knownValue
    unknownCount == positionCount -> "—"
    else -> "от $knownValue"
}

@Composable
private fun ReceiptMetric(label: String, value: String, detail: String?, tag: String, modifier: Modifier, detailTag: String? = null) {
    Column(modifier.padding(horizontal = 8.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center)
        Text(value, modifier = Modifier.testTag(tag), style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        detail?.let { Text(it, modifier = detailTag?.let { tag -> Modifier.testTag(tag) } ?: Modifier,
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center) }
    }
}

@Composable
private fun ReceiptTile(
    repository: OrdersRepository,
    position: ReceiptPosition,
    enabled: Boolean,
    onOpen: () -> Unit,
    onReceive: () -> Unit,
) {
    val progress = position.progress
    OutlinedCard(
        modifier = Modifier.fillMaxWidth().testTag("receipt-position-${position.id}").clickable(onClick = onOpen),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ReceiptThumbnail(repository, position.imageId)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(position.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                position.article?.takeIf { it.isNotBlank() }?.let {
                    Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text("Заказ №${position.orderNumber}", style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(progress.quantityText(), style = MaterialTheme.typography.bodySmall,
                    color = progress.foreground(), fontWeight = FontWeight.Medium)
            }
            FilledTonalButton(onClick = onReceive, enabled = enabled,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                modifier = Modifier.testTag("receive-${position.id}")) {
                Text(if (progress.complete) "Исправить" else "Принять", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

/** Previously saved orders without lines still have a valid whole-order receipt state. */
@Composable
private fun EmptyReceiptOrderTile(order: Order, enabled: Boolean, onOpen: () -> Unit, onReceive: () -> Unit) {
    OutlinedCard(
        modifier = Modifier.fillMaxWidth().testTag("receipt-empty-${order.id}").clickable(onClick = onOpen),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(order.counterparty.ifBlank { "Заказ №${order.number}" }, style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold)
                Text("Заказ №${order.number} · Без позиций", style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(if (order.fulfillment.received) "Получено" else "Ожидается", style = MaterialTheme.typography.bodySmall,
                    color = if (order.fulfillment.received) ReceivedForeground else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            FilledTonalButton(onClick = onReceive, enabled = enabled,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                modifier = Modifier.testTag("receive-empty-${order.id}")) {
                Text(if (order.fulfillment.received) "Исправить" else "Принять", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun ReceiptThumbnail(repository: OrdersRepository, imageId: UUID?) {
    val bitmap by rememberLoaded<ImageBitmap?>(null, imageId) {
        withContext(Dispatchers.IO) {
            val bytes = imageId?.let { repository.receiptImage(it) } ?: return@withContext null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null
            val sample = generateSequence(1) { it * 2 }.first { maxOf(bounds.outWidth, bounds.outHeight) / it <= 256 }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
        }
    }
    Surface(Modifier.size(62.dp), shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
        Box(contentAlignment = Alignment.Center) {
            val image = bitmap
            if (image != null) Image(image, "Фото товара", Modifier.fillMaxSize().clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Fit)
            else Icon(Icons.Default.Image, "Нет фото", Modifier.size(24.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun ReceiptProgress.quantityText(): String {
    val total = ordered
    return when {
        complete && total != null -> "Получено ${total.formatDecimal()} шт."
        complete -> received?.let { "Получено ${it.formatDecimal()} шт." } ?: "Позиция получена"
        total != null -> "Осталось ${remaining!!.formatDecimal()} из ${total.formatDecimal()} шт."
        (received?.signum() ?: 0) > 0 -> "Получено ${received!!.formatDecimal()} шт."
        else -> "Количество не указано"
    }
}

@Composable
private fun ReceiptProgress.foreground() = when (state) {
    ReceiptState.COMPLETE -> ReceivedForeground
    ReceiptState.PARTIAL -> PartialForeground
    ReceiptState.NONE -> MaterialTheme.colorScheme.onSurfaceVariant
}

@Composable
internal fun LineReceiptMark(progress: ReceiptProgress, enabled: Boolean = true, onClick: (() -> Unit)? = null) {
    val state = when (progress.state) {
        ReceiptState.NONE -> ToggleableState.Off
        ReceiptState.PARTIAL -> ToggleableState.Indeterminate
        ReceiptState.COMPLETE -> ToggleableState.On
    }
    val background = when (progress.state) {
        ReceiptState.NONE -> MaterialTheme.colorScheme.surfaceVariant
        ReceiptState.PARTIAL -> PartialBackground
        ReceiptState.COMPLETE -> ReceivedBackground
    }
    val color = progress.foreground()
    val interaction = if (onClick == null) Modifier
        else Modifier.triStateToggleable(state, enabled = enabled, role = Role.Checkbox, onClick = onClick)
    Surface(shape = RoundedCornerShape(8.dp), color = background) {
        Row(Modifier.testTag("line-receipt-mark")
            .then(interaction)
            .semantics { stateDescription = when (progress.state) {
                ReceiptState.NONE -> "Ожидается"
                ReceiptState.PARTIAL -> "Получено частично"
                ReceiptState.COMPLETE -> "Получено полностью"
            } }.heightIn(min = 38.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val icon = if (progress.complete) Icons.Default.Check else Icons.Default.Remove
            if (progress.state == ReceiptState.NONE) {
                androidx.compose.foundation.Canvas(Modifier.size(14.dp)) {
                    drawRoundRect(color, size = size, cornerRadius = androidx.compose.ui.geometry.CornerRadius(3.dp.toPx()),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.dp.toPx()))
                }
            } else Icon(icon, null, Modifier.size(16.dp), tint = color)
            val received = progress.received?.formatDecimal() ?: "—"
            val ordered = progress.ordered?.formatDecimal() ?: "?"
            Text("Получено $received / $ordered", color = color, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun ReceiptQuantityDialog(
    name: String,
    progress: ReceiptProgress,
    onDismiss: () -> Unit,
    onApply: (ReceiptProgress) -> Unit,
) {
    var correcting by rememberSaveable { mutableStateOf(progress.complete || progress.received == null) }
    var value by rememberSaveable { mutableStateOf(if (correcting) progress.received?.formatDecimal().orEmpty() else progress.remaining?.formatDecimal().orEmpty()) }
    var completeUnknown by rememberSaveable { mutableStateOf(progress.complete) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (correcting) "Исправить приёмку" else "Приёмка товара") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Text(name, style = MaterialTheme.typography.titleSmall)
                Text("Заказано ${progress.ordered?.formatDecimal() ?: "—"} · Получено ${progress.received?.formatDecimal() ?: "—"}",
                    style = MaterialTheme.typography.bodySmall)
                progress.remaining?.let { Text("Осталось ${it.formatDecimal()} шт.", color = progress.foreground(), style = MaterialTheme.typography.titleSmall) }
                OutlinedTextField(value, { value = it; error = null },
                    label = { Text(if (correcting) "Всего получено" else "Пришло сейчас") },
                    singleLine = true, isError = error != null,
                    supportingText = if (error != null) ({ Text(error.orEmpty()) }) else null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth().testTag("receipt-quantity"))
                if (progress.ordered == null) Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = completeUnknown, onCheckedChange = { completeUnknown = it })
                    Text("Вся позиция получена", Modifier.clickable { completeUnknown = !completeUnknown })
                }
                if (!progress.complete && progress.received?.signum() == 1) TextButton(onClick = {
                    correcting = !correcting
                    value = (if (correcting) progress.received else progress.remaining)?.formatDecimal().orEmpty()
                    error = null
                }) { Text(if (correcting) "Указать новый приход" else "Исправить полученное") }
            }
        },
        confirmButton = {
            TextButton(modifier = Modifier.testTag("receipt-quantity-confirm"), onClick = {
                try {
                    val amount = value.parseDecimal()
                    val target = if (correcting) {
                        if (amount == null && !(value.isBlank() && progress.ordered == null && completeUnknown)) {
                            throw DomainValidationException("Укажите количество")
                        }
                        progress.withReceived(amount, completeUnknown)
                    } else progress.receive(amount ?: throw DomainValidationException("Укажите количество"), completeUnknown)
                    onApply(target)
                } catch (exception: DomainValidationException) {
                    error = exception.message
                }
            }) { Text(if (correcting) "Сохранить" else "Принять") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

@Composable
private fun OrderReceiptDialog(repository: OrdersRepository, orderId: UUID, alreadyReceived: Boolean, onDismiss: () -> Unit) {
    val model = viewModel<ReceiptViewModel>(key = "order-receipt-$orderId",
        factory = viewModelFactory { initializer { ReceiptViewModel(repository, orderId) } })
    val snapshot by model.snapshot.collectAsState()
    val busy by model.busy.collectAsState()
    val error by model.error.collectAsState()
    var accepting by remember { mutableStateOf<ReceiptPosition?>(null) }
    var confirmReset by remember { mutableStateOf(false) }
    val current = snapshot?.positions
    val complete = current?.let { if (it.isEmpty()) alreadyReceived else it.all { position -> position.progress.complete } } ?: alreadyReceived
    AlertDialog(onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Получение заказа") },
        text = {
            when {
                current == null -> Text("Загрузка…")
                current.isEmpty() -> Text("В заказе нет позиций. Можно изменить общую отметку получения.")
                else -> LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(current, key = { it.id }) { position ->
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(position.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            LineReceiptMark(position.progress, !busy) { accepting = position }
                            HorizontalDivider()
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && current != null, onClick = {
                if (complete) confirmReset = true else model.setAll(orderId, true, onDismiss)
            }) { Text(if (complete) "Снять отметки" else "Получено всё") }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("Закрыть") } },
    )
    accepting?.let { position -> ReceiptQuantityDialog(position.name, position.progress, onDismiss = { accepting = null }) { target ->
        model.setReceipt(position, target)
        accepting = null
    } }
    if (confirmReset) AlertDialog(onDismissRequest = { confirmReset = false },
        title = { Text("Снять отметки получения?") },
        text = { Text(if (current.isNullOrEmpty()) "Общая отметка получения будет снята."
            else "Полученное количество каждой позиции заказа станет нулевым.") },
        confirmButton = { TextButton(enabled = !busy, onClick = { confirmReset = false; model.setAll(orderId, false, onDismiss) }) { Text("Сбросить") } },
        dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("Отмена") } })
    error?.let { ReceiptError(it, model::clearError) }
}

@Composable
private fun ReceiptError(error: String, onDismiss: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Не удалось сохранить") },
        text = { Text(error) }, confirmButton = { TextButton(onClick = onDismiss) { Text("Закрыть") } })
}

package ru.liftzip.orders.app.feature.orders

import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.safeDrawingPadding
import ru.liftzip.orders.app.feature.receipts.LineReceiptMark
import ru.liftzip.orders.domain.model.orderReceiptState
import ru.liftzip.orders.app.ui.keepVisibleWithKeyboard
import ru.liftzip.orders.app.ui.rememberLoaded
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.semantics.invisibleToUser
import androidx.compose.ui.semantics.paneTitle
import android.content.Intent
import android.webkit.WebView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import android.webkit.WebViewClient
import android.webkit.WebResourceRequest
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.liftzip.orders.app.ui.parseDecimal
import androidx.compose.foundation.background
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.FileOpen
import ru.liftzip.orders.app.SettingsStore
import ru.liftzip.orders.app.feature.diagnostics.InvoiceDiagnostics
import androidx.compose.material3.Surface
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.foundation.clickable
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.sp
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.ButtonDefaults
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.material3.CardDefaults
import ru.liftzip.orders.app.ui.CompactTopBar
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import ru.liftzip.orders.app.ui.AppTextField
import ru.liftzip.orders.app.ui.copyOrderNameOnLongPress
import ru.liftzip.orders.app.ui.CostsEditor
import ru.liftzip.orders.app.ui.EmptyState
import ru.liftzip.orders.app.ui.PriceSearchViewModel
import ru.liftzip.orders.app.ui.OrderFulfillmentActions
import ru.liftzip.orders.app.feature.control.OrderControlSection
import ru.liftzip.orders.app.feature.mail.GroupDraftStore
import ru.liftzip.orders.app.feature.mail.OrderDocumentStore
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.MailOutline
import ru.liftzip.orders.app.ui.GroupStatusBadge
import ru.liftzip.orders.app.ui.SectionTitle
import ru.liftzip.orders.app.ui.StatusBadge
import ru.liftzip.orders.app.ui.format
import ru.liftzip.orders.app.ui.label
import ru.liftzip.orders.app.ui.formatDate
import ru.liftzip.orders.app.ui.formatDateTime
import ru.liftzip.orders.domain.model.Currency
import ru.liftzip.orders.domain.model.PositionEdit
import ru.liftzip.orders.domain.model.Product
import ru.liftzip.orders.domain.repository.OrdersRepository
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
fun OrderEditorScreen(
    repository: OrdersRepository,
    settings: SettingsStore,
    orderId: UUID?,
    onBack: () -> Unit,
    onOpenDraft: (UUID, UUID) -> Unit = { _, _ -> },
) {
    val model = viewModel<OrderEditorViewModel>(
        key = "order-${orderId ?: "new"}",
        factory = viewModelFactory { initializer { OrderEditorViewModel(repository, orderId) } },
    )
    val state by model.state.collectAsState()
    val preview = model.preview.collectAsState()
    val context = LocalContext.current
    val mailStore = remember { GroupDraftStore(context.applicationContext) }
    val documentStore = remember { OrderDocumentStore(context.applicationContext) }
    var documentsRevision by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    var documentError by remember { mutableStateOf<String?>(null) }
    var documentLineTarget by remember { mutableStateOf<UUID?>(null) }
    var confirmDeleteDocument by remember { mutableStateOf<Pair<UUID, java.io.File>?>(null) }
    val documentPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val target = documentLineTarget
        if (target != null && uris.isNotEmpty()) model.writeMedia {
            try {
                withContext(Dispatchers.IO) { uris.forEach { documentStore.addToLine(model.attachmentOrderId, target, it) } }
                model.markDocuments(target, true)
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                documentError = error.message
            } finally { documentsRevision++ }
        }
    }
    val galleryButtonFixed by settings.galleryButtonFixed.collectAsState(initial = true)
    val hasMailDraft by rememberLoaded(false, state.groupId, state.orderId) {
        withContext(Dispatchers.IO) {
            val group = state.groupId
            val order = state.orderId
            group != null && order != null && runCatching { mailStore.get(group, order) != null }.getOrDefault(false)
        }
    }
    val canFormMail = state.lines.isNotEmpty()
    var confirmDeletePhoto by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var imageTarget by remember { mutableStateOf<UUID?>(null) }
    var enlargedPhoto by remember { mutableStateOf<ByteArray?>(null) }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        val target = imageTarget
        if (target != null && uris.isNotEmpty()) {
            model.addImagesFromGallery(target, uris, context.contentResolver)
        }
    }

    val linkScope = rememberCoroutineScope()
    var invoiceLoading by remember { mutableStateOf(false) }
    var invoiceError by remember { mutableStateOf<String?>(null) }
    var invoiceItems by remember { mutableStateOf<List<InvoiceItem>?>(null) }
    var invoiceValidation by remember { mutableStateOf(false) }
    var repeatedInvoice by remember { mutableStateOf<List<InvoiceItem>?>(null) }
    val addedInvoices = remember { mutableSetOf<List<InvoiceItem>>() }
    val invoiceReader = remember { InvoicePdfReader() }
    var showInvoiceSource by remember { mutableStateOf(false) }
    fun importInvoice(uri: android.net.Uri, image: Boolean) {
        invoiceLoading = true
        invoiceError = null
        linkScope.launch {
            try {
                val items = if (image) invoiceReader.readImage(context, context.contentResolver, uri)
                    else invoiceReader.read(context, context.contentResolver, uri)
                if (items.isEmpty()) invoiceError = "Не удалось распознать товары. Проверьте качество изображения."
                else { invoiceValidation = false; invoiceItems = items }
            } catch (error: Exception) {
                InvoiceDiagnostics.record(context, "error", "${error.javaClass.simpleName}: ${error.message ?: "unknown"}")
                invoiceError = "Ошибка чтения счёта: ${error.message ?: "неизвестная ошибка"}"
            } finally { invoiceLoading = false }
        }
    }
    val invoicePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importInvoice(uri, false)
    }
    val invoiceGallery = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) importInvoice(uri, true)
    }
    var resolvingLineId by remember { mutableStateOf<UUID?>(null) }
    var browserLink by remember { mutableStateOf<Pair<Int, String>?>(null) }
    var resolveJob by remember { mutableStateOf<Job?>(null) }
    var editingLine by remember { mutableStateOf<Int?>(null) }
    var catalogLine by remember { mutableStateOf<UUID?>(null) }
    var historyExpanded by remember { mutableStateOf(false) }
    var confirmDeleteOrder by remember { mutableStateOf(false) }
    var deleteLineIndex by remember { mutableStateOf<Int?>(null) }


    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val positionIndex = editingLine?.takeIf { it in state.lines.indices }

    fun openPosition(index: Int) {
        focusManager.clearFocus()
        keyboard?.hide()
        editingLine = index
    }

    fun closePosition() {
        focusManager.clearFocus()
        keyboard?.hide()
        editingLine = null
    }

    BackHandler(enabled = enlargedPhoto == null) {
        when {
            confirmDeletePhoto != null -> confirmDeletePhoto = null
            editingLine != null -> if (!state.saving) closePosition()
            else -> if (model.requestBack()) onBack()
        }
    }

    Box(Modifier.fillMaxSize()) {
        Scaffold(
            modifier = if (positionIndex == null) Modifier else Modifier.clearAndSetSemantics { invisibleToUser() },
            topBar = {
                CompactTopBar(state.orderNumber?.let { "Заказ №$it" } ?: "Новый заказ",
                    onBack = { if (model.requestBack()) onBack() }) {
                    if (orderId != null && (hasMailDraft || canFormMail)) {
                        OutlinedButton(onClick = { state.groupId?.let { onOpenDraft(it, orderId) } },
                            modifier = Modifier.width(70.dp).height(44.dp),
                            enabled = state.loaded && !state.saving && !state.actionsSaving &&
                                !state.dirty && state.groupId != null,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center) {
                                Icon(Icons.Default.MailOutline,
                                    contentDescription = if (hasMailDraft) "Открыть черновик" else "Сформировать письмо",
                                    modifier = Modifier.size(20.dp))
                                Text(if (hasMailDraft) "Открыть" else "Создать",
                                    fontSize = 10.sp, maxLines = 1, lineHeight = 12.sp)
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                    }
                    OutlinedButton(onClick = { showInvoiceSource = true },
                        modifier = Modifier.width(70.dp).height(44.dp),
                        enabled = state.loaded && !state.saving && !state.salesLocked && !invoiceLoading,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center) {
                            Icon(Icons.Default.FileOpen, contentDescription = "Импорт счёта", modifier = Modifier.size(20.dp))
                            Text(if (invoiceLoading) "Читаю" else "Импорт", fontSize = 10.sp, maxLines = 1, lineHeight = 12.sp)
                        }
                    }
                    Spacer(Modifier.width(6.dp))
                    OutlinedButton(onClick = { model.save { onBack() } },
                        modifier = Modifier.width(72.dp).height(44.dp),
                        enabled = state.loaded && !state.saving && !state.actionsSaving && !state.mediaWriting,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center) {
                            Icon(Icons.Default.Save, contentDescription = "Сохранить заказ",
                                modifier = Modifier.size(20.dp))
                            Text(if (state.saving) "Сохраняю" else "Сохранить",
                                fontSize = 10.sp, maxLines = 1, lineHeight = 12.sp)
                        }
                    }
                }
            },
            containerColor = MaterialTheme.colorScheme.background,
        ) { padding ->
            LazyColumn(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!state.loaded) item { Text("Загрузка…") }
                state.generalError?.let { error -> item { Text(error, color = MaterialTheme.colorScheme.error) } }
                documentError?.let { message -> item { Text(message, color = MaterialTheme.colorScheme.error) } }
                invoiceError?.let { message -> item { Text(message, color = MaterialTheme.colorScheme.error) } }
                item {
                    Box(Modifier.fillMaxWidth().copyOrderNameOnLongPress(state.counterparty)) {
                        AppTextField(state.counterparty, { value -> model.update { it.copy(counterparty = value) } },
                            "Название заказа", error = state.errors["counterparty"], enabled = !state.salesLocked)
                    }
                }
                item {
                    OrderSection {
                        Row(Modifier.fillMaxWidth().testTag("order-actions"), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Box(Modifier.weight(1f)) {
                                OrderFulfillmentActions(state.orderNumber, state.fulfillment,
                                    mailDraftCreated = hasMailDraft,
                                    enabled = state.loaded && state.orderId != null && state.salesLocked && !state.saving && !state.actionsSaving,
                                    captionStyle = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp, letterSpacing = 0.sp),
                                    receiptState = orderReceiptState(state.fulfillment.received, state.receipts.values),
                                    onAction = model::setAction)
                            }
                            AppTextField(state.orderRate, { value -> model.update { it.copy(orderRate = value) } },
                                "Курс, ₽/¥", modifier = Modifier.width(96.dp), error = state.errors["orderRate"], decimal = true)
                        }
                        state.groupNumber?.let { number ->
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("Группа №$number", style = MaterialTheme.typography.bodySmall)
                                GroupStatusBadge(state.groupState)
                            }
                        }
                    }
                }
                if (state.loaded) state.orderId?.let { id ->
                    item(key = "order-control") { OrderControlSection(repository, id, enabled = !state.saving && !state.actionsSaving) }
                }
                item { SectionTitle("Товары · ${state.lines.size}") }
                items(state.lines.size) { index ->
                    val line = state.lines[index]
                    Card(Modifier.fillMaxWidth().clickable { openPosition(index) }, shape = RoundedCornerShape(12.dp),
                        colors = CardDefaults.cardColors(containerColor = Color.White), border = BorderStroke(1.dp, Color(0xFFD8E1E5))) {
                        Row(Modifier.padding(start = 12.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(line.name.ifBlank { "Новая позиция" }, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                if (line.article.isNotBlank()) Text(line.article, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text("${line.quantity} × ${line.salePrice.ifBlank { "—" }} ₽", style = MaterialTheme.typography.bodySmall)
                                val receipt = line.id?.let { state.receipts[it] }
                                if (receipt != null && (state.salesLocked || receipt.state != ru.liftzip.orders.domain.model.ReceiptState.NONE)) {
                                    LineReceiptMark(receipt)
                                }
                                if (state.errors.keys.any { it.startsWith("line_${index}_") }) Text("Проверьте поля позиции", color = MaterialTheme.colorScheme.error)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                if (line.temporaryProductUrl.isNotBlank()) {
                                    Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
                                        Icon(Icons.Default.Link, "У товара есть временная ссылка",
                                            Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                                    }
                                }
                                if (line.images.isNotEmpty()) {
                                    Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
                                        Icon(Icons.Default.Image, "К товару прикреплены фотографии",
                                            Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                                    }
                                }
                                val attachedDocuments by rememberLoaded(false, line.editorId, documentsRevision) {
                                    withContext(Dispatchers.IO) {
                                        documentStore.lineFiles(model.attachmentOrderId, line.editorId).isNotEmpty()
                                    }
                                }
                                if (attachedDocuments) {
                                    Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
                                        Icon(Icons.Default.AttachFile, "Документы товара",
                                            Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                                    }
                                }
                                IconButton(onClick = { deleteLineIndex = index },
                                    enabled = !state.saving, modifier = Modifier.size(28.dp)) {
                                    Icon(Icons.Default.Delete, "Удалить позицию ${index + 1}",
                                        Modifier.size(20.dp), tint = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }
                }
                if (!state.salesLocked) item {
                    OutlinedButton(onClick = { model.addLine(); openPosition(0) }, modifier = Modifier.fillMaxWidth().height(40.dp)) { Text("Добавить позицию") }
                }
                item {
                    OrderSection {
                        Text("Доставка", style = MaterialTheme.typography.titleSmall)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.weight(1.2f)) {
                                AppTextField(state.manualDeliveryPrice, { value -> model.update { it.copy(manualDeliveryPrice = value) } },
                                    "Цена доставки, ₽", error = state.errors["manualDeliveryPrice"], decimal = true)
                            }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text("Расчётная", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(preview.value.delivery?.format() ?: "Нет данных", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            }
                        }
                    }
                }
                item { AppTextField(state.purchaseTotal, { value -> model.update { it.copy(purchaseTotal = value) } },
                    "Закупка заказа, ₽", error = state.errors["purchaseTotal"], decimal = true) }
                item { AppTextField(state.comment, { value -> model.update { it.copy(comment = value) } }, "Комментарий", minLines = 2) }
                item { preview.value.totals?.let { calculation ->
                    OrderSection {
                        Text("Итого", style = MaterialTheme.typography.titleSmall)
                        listOf("Цена для Дениса" to (calculation.priceForDenis?.format() ?: "—"),
                            "Д · без доставки" to (calculation.income?.format() ?: "—"),
                            "К · закупка" to (calculation.purchaseCost?.format() ?: "—"),
                            "∆ · прибыль" to (calculation.profit?.format() ?: "—"))
                            .forEachIndexed { index, (label, value) ->
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                                    Text(value, modifier = Modifier.testTag("order-total-$index"), style = MaterialTheme.typography.bodySmall, fontWeight = if (index == 3) FontWeight.SemiBold else FontWeight.Medium,
                                        color = if (index == 3 && (calculation.profit ?: ru.liftzip.orders.domain.model.Money.ZERO) < ru.liftzip.orders.domain.model.Money.ZERO) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                                }
                            }
                        if (!calculation.isComplete) Text("Расчёт неполный", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                    }
                } }
                if (state.createdAt != null) item {
                    Text("Создан: ${state.createdAt!!.formatDateTime()}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (state.history.isNotEmpty()) item {
                    TextButton(onClick = { historyExpanded = !historyExpanded }) { Text(if (historyExpanded) "Скрыть изменения" else "История изменений (${state.history.size})") }
                    if (historyExpanded) state.history.forEach { event ->
                        val action = when (event.changeType) {
                            "LINE_RECEIPT_UPDATED" -> "Приёмка товара"
                            "PRODUCT_RELINKED" -> "Смена товара в каталоге"
                            "UPDATED" -> "Изменение заказа"
                            "CREATED" -> "Создание заказа"
                            else -> event.changeType
                        }
                        Text("${event.eventAt.formatDateTime()} · $action", style = MaterialTheme.typography.bodySmall)
                        if (event.changeType == "UPDATED" || event.changeType == "PRODUCT_RELINKED") {
                            val changes by rememberLoaded("", event.id) {
                                withContext(Dispatchers.Default) { event.positionChanges() }
                            }
                            if (changes.isNotBlank()) Text(changes, style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(vertical = 4.dp))
                        }
                    }
                }
                if (state.orderId != null) item {
                    Button(onClick = { confirmDeleteOrder = true }, enabled = state.loaded && !state.saving && !state.actionsSaving && !state.mediaWriting,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).semantics { contentDescription = "Удалить заказ" },
                        shape = RoundedCornerShape(12.dp), colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer)) {
                        Icon(Icons.Default.Delete, null, Modifier.size(20.dp))
                        Text("Удалить заказ", Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }

        positionIndex?.let { index ->
            PositionEditorOverlay(title = "Позиция ${index + 1}") {
                val original = state.lines[index]
                var draft by remember(original.editorId) { mutableStateOf<EditorLineDraft?>(null) }
                var choosing by remember(original.editorId) { mutableStateOf(false) }
                var pending by remember(original.editorId) { mutableStateOf<Pair<Product, Product>?>(null) }
                val line = draft ?: original
                val correcting = draft != null
                val editable = !state.salesLocked || (correcting && !state.saving)
                fun changeText(transform: (EditorLineDraft) -> EditorLineDraft) {
                    if (!state.salesLocked) model.updateLine(index, transform)
                    else if (editable) draft = transform(line)
                }
                if (choosing) ProductCatalogDialog(repository, onDismiss = { choosing = false }, onSelect = { target ->
                    val old = repository.catalogProduct(requireNotNull(original.productId))
                    if (old.id != target.id) pending = old to target
                    choosing = false
                })
                pending?.let { (old, target) ->
                    fun Product.label() = listOfNotNull(name, article).joinToString(" · ")
                    AlertDialog(
                        onDismissRequest = { pending = null },
                        title = { Text("Сменить товар в каталоге?") },
                        text = {
                            Column(Modifier.verticalScroll(rememberScrollState())) {
                                Text("Было — ${old.label()}\nСтанет — ${target.label()}")
                                Text("После подтверждения запись исчезнет из истории цен прежнего товара и появится в истории «${target.label()}». Данные позиции сохранятся.",
                                    modifier = Modifier.padding(top = 12.dp))
                            }
                        },
                        confirmButton = { TextButton(onClick = {
                            pending = null
                            model.savePosition(original, PositionEdit.ConfirmRelink(target.id), ::closePosition)
                        }) { Text("Подтвердить смену") } },
                        dismissButton = { TextButton(onClick = { pending = null }) { Text("Отмена") } },
                    )
                }
                Column(Modifier.fillMaxSize().imePadding().padding(horizontal = 12.dp).testTag("position-editor")) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Позиция ${index + 1}", modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        if (state.salesLocked && !correcting) {
                            IconButton(onClick = {
                                draft = original
                            }) {
                                Icon(Icons.Default.Edit, "Редактировать позицию", tint = MaterialTheme.colorScheme.primary)
                            }
                        }
                        if (correcting) {
                            TextButton(enabled = !state.saving, onClick = { draft = null }) { Text("Отмена") }
                            TextButton(enabled = !state.saving && line.name.isNotBlank(), onClick = {
                                model.savePosition(original, PositionEdit.Correct(original.positionText(), line.positionText()), ::closePosition)
                            }) { Text("Сохранить правку") }
                        } else TextButton(enabled = !state.saving, onClick = ::closePosition) { Text("Готово") }
                    }
                    Column(
                        Modifier.weight(1f).padding(bottom = 4.dp).testTag("position-scroll").verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        state.generalError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        CompactItemSection {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Text("Товар", style = MaterialTheme.typography.titleSmall)
                                if (!state.salesLocked) {
                                    TextButton(onClick = { catalogLine = line.editorId }) { Text("Из каталога") }
                                } else if (!correcting) {
                                    TextButton(enabled = !state.saving, onClick = { choosing = true }) { Text("Сменить товар в каталоге") }
                                }
                            }
                            CompactPositionField(line.name, { value -> changeText { it.copy(name = value.replace(productNameBreaks, " "), productId = if (state.salesLocked) it.productId else null) } },
                                "Название товара", error = state.errors["line_${index}_name"], enabled = editable, maxLines = 4)
                            Spacer(Modifier.height(6.dp))
                            val docs by rememberLoaded(emptyList<java.io.File>(), line.editorId, documentsRevision) {
                                withContext(Dispatchers.IO) { documentStore.lineFiles(model.attachmentOrderId, line.editorId) }
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                if (galleryButtonFixed && !state.salesLocked) {
                                    GalleryAddTile { imageTarget = line.editorId; gallery.launch("image/*") }
                                    if (!state.mediaWriting) {
                                        OutlinedButton(onClick = {
                                            documentLineTarget = line.editorId
                                            documentPicker.launch(arrayOf("application/pdf", "application/msword",
                                                "application/vnd.openxmlformats-officedocument.wordprocessingml.document"))
                                        }, modifier = Modifier.size(76.dp),
                                            shape = RoundedCornerShape(12.dp),
                                            contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
                                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary)) {
                                            Column(horizontalAlignment = Alignment.CenterHorizontally,
                                                verticalArrangement = Arrangement.Center) {
                                                Icon(Icons.Default.AttachFile, contentDescription = "Добавить документ",
                                                    modifier = Modifier.size(28.dp))
                                                Text("Добавить", style = MaterialTheme.typography.labelSmall)
                                            }
                                        }
                                    }
                                }
                                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    if (!galleryButtonFixed && !state.salesLocked) {
                                        GalleryAddTile { imageTarget = line.editorId; gallery.launch("image/*") }
                                        if (!state.mediaWriting) {
                                    OutlinedButton(onClick = {
                                        documentLineTarget = line.editorId
                                        documentPicker.launch(arrayOf("application/pdf", "application/msword",
                                            "application/vnd.openxmlformats-officedocument.wordprocessingml.document"))
                                    }, modifier = Modifier.size(76.dp),
                                        shape = RoundedCornerShape(12.dp),
                                        contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary)) {
                                        Column(horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.Center) {
                                            Icon(Icons.Default.AttachFile, contentDescription = "Добавить документ",
                                                modifier = Modifier.size(28.dp))
                                            Text("Добавить", style = MaterialTheme.typography.labelSmall)
                                        }
                                    }
                                        }
                                    }
                                line.images.forEachIndexed { photoIndex, bytes ->
                                    val bitmap by rememberLoaded<android.graphics.Bitmap?>(null, bytes) {
                                        withContext(Dispatchers.IO) {
                                            val options = BitmapFactory.Options().apply { inSampleSize = 4 }
                                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                                        }
                                    }
                                    Box(Modifier.size(76.dp)) {
                                        if (bitmap != null) Image(
                                            bitmap!!.asImageBitmap(), contentDescription = "Фото ${photoIndex + 1}",
                                            modifier = Modifier.fillMaxSize().clickable { enlargedPhoto = bytes }, contentScale = ContentScale.Crop,
                                        )
                                        if (!state.salesLocked) IconButton(
                                            onClick = { confirmDeletePhoto = index to photoIndex },
                                            modifier = Modifier.align(Alignment.TopEnd).size(22.dp)
                                                .background(Color.Transparent),
                                        ) {
                                            Icon(Icons.Default.DeleteOutline, "Удалить фото ${photoIndex + 1}",
                                                modifier = Modifier.size(17.dp), tint = Color(0xFFB71C1C))
                                        }
                                    }
                                }
                                    docs.forEach { file ->
                                        Box(Modifier.size(76.dp).background(Color(0xFFEAF3EB), RoundedCornerShape(10.dp))) {
                                            Column(Modifier.fillMaxSize().clickable {
                                                val mime = when (file.extension.lowercase()) {
                                                    "pdf" -> "application/pdf"
                                                    "doc" -> "application/msword"
                                                    "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                                                    else -> "application/octet-stream"
                                                }
                                                runCatching {
                                                    context.startActivity(Intent(Intent.ACTION_VIEW).apply {
                                                        setDataAndType(FileProvider.getUriForFile(context,
                                                            "${context.packageName}.files", file), mime)
                                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                                    })
                                                }.onFailure { documentError = it.message }
                                            }, horizontalAlignment = Alignment.CenterHorizontally,
                                                verticalArrangement = Arrangement.Center) {
                                                Icon(Icons.Default.AttachFile, contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(25.dp))
                                                Text(file.extension.uppercase(), style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.primary)
                                            }
                                            if (!state.salesLocked) IconButton(onClick = { confirmDeleteDocument = line.editorId to file },
                                                modifier = Modifier.align(Alignment.TopEnd).size(22.dp)) {
                                                Icon(Icons.Default.DeleteOutline, "Удалить документ",
                                                    modifier = Modifier.size(17.dp), tint = Color(0xFFB71C1C))
                                            }
                                        }
                                    }
                                }
                            }
                            CompactPositionField(line.article, { value -> changeText { it.copy(article = value, productId = if (state.salesLocked) it.productId else null) } },
                                "ZIP-код", enabled = editable)
                            CompactPositionField(line.temporaryProductUrl, { value ->
                                changeText { it.copy(temporaryProductUrl = value) }
                                resolveJob?.cancel()
                                resolvingLineId = null
                                if (!state.salesLocked && TaobaoLinks.sharedUrl(value) != null) {
                                    resolveJob = linkScope.launch {
                                        delay(600)
                                        resolvingLineId = line.editorId
                                        try {
                                            val httpUrl = try {
                                                TaobaoLinkResolver.resolve(value)
                                            } catch (error: CancellationException) {
                                                throw error
                                            } catch (_: Exception) {
                                                null
                                            }
                                            val resolved = httpUrl ?: resolveTaobaoInBackground(context, value)
                                            val current = model.state.value
                                            val target = current.lines.indexOfFirst { it.editorId == line.editorId }
                                            val latestLine = current.lines.getOrNull(target)
                                            if (resolved != null && !current.salesLocked &&
                                                latestLine?.temporaryProductUrl == value &&
                                                latestLine.productUrl == line.productUrl
                                            ) {
                                                model.updateLine(target) { it.copy(productUrl = resolved) }
                                            }
                                        } catch (error: CancellationException) {
                                            throw error
                                        } catch (_: RuntimeException) {
                                            // The temporary link remains available for manual opening.
                                        } finally {
                                            if (currentCoroutineContext()[Job] == resolveJob) resolvingLineId = null
                                        }
                                    }
                                }
                            }, "Временная ссылка", enabled = editable)
                            CompactPositionField(line.productUrl, { value ->
                                changeText { it.copy(productUrl = value) }
                            }, "Постоянная ссылка", enabled = editable)
                            val resolvingLink = resolvingLineId == line.editorId
                            if (resolvingLink) Text("Преобразование ссылки…", style = MaterialTheme.typography.labelSmall)
                            if (!state.salesLocked && line.temporaryProductUrl.isNotBlank() &&
                                line.productUrl.isBlank() && !resolvingLink) {
                                TextButton(onClick = { browserLink = index to line.temporaryProductUrl }) {
                                    Text("Открыть ссылку для определения товара")
                                }
                            }
                            val canEditSalePrice = !state.salesLocked && state.fulfillment.canEditSalePrice(state.groupState, state.carriedForward)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                CompactPositionField(line.quantity, { value -> model.updateLine(index) { it.copy(quantity = value) } },
                                    "Количество", Modifier.weight(0.8f), error = state.errors["line_${index}_quantity"], enabled = !state.salesLocked, decimal = true)
                                CompactPositionField(line.salePrice, { value -> model.updateLine(index) { it.copy(salePrice = value) } },
                                    "Денису, ₽/шт", Modifier.weight(1.2f), error = state.errors["line_${index}_sale"], enabled = canEditSalePrice, decimal = true)
                            }

                            state.errors["line_${index}_zero"]?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                            if (line.salePrice.replace(',', '.').toBigDecimalOrNull()?.signum() == 0) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(checked = line.zeroSalePriceConfirmed,
                                        onCheckedChange = { checked -> model.updateLine(index) { it.copy(zeroSalePriceConfirmed = checked) } }, enabled = canEditSalePrice)
                                    Text("Подтверждаю нулевую цену", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            CompactPositionField(
                                line.comment, { value -> model.updateLine(index) { it.copy(comment = value) } },
                                "Комментарий к позиции", enabled = !state.salesLocked, minLines = 2, maxLines = 3,
                            )
                        }
                        CompactItemSection {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("Факт, Закупка - справочно", style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.weight(1f))
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    Currency.entries.forEach { currency ->
                                        FilterChip(enabled = !state.salesLocked, selected = line.purchaseCurrency == currency,
                                            onClick = { model.updateLine(index) { it.copy(purchaseCurrency = currency) } },
                                            label = { Text(if (currency == Currency.RUB) "₽" else "¥") })
                                    }
                                }
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.Bottom) {
                                CompactPositionField(line.deliveryWeight, { value -> model.updateLine(index) { it.copy(deliveryWeight = value, deliveryPlanDate = LocalDate.now()) } },
                                    "Вес, кг", Modifier.weight(1f), enabled = !state.salesLocked, decimal = true)
                                CompactPositionField(line.deliveryTariff, { value -> model.updateLine(index) { it.copy(deliveryTariff = value, deliveryPlanDate = LocalDate.now()) } },
                                    "Тариф, ¥/кг", Modifier.weight(1f), enabled = !state.salesLocked, decimal = true)
                                CompactPositionField(line.actualWeight, { value -> model.updateLine(index) { it.copy(actualWeight = value) } },
                                    "Факт, кг", Modifier.weight(1f), enabled = !state.salesLocked, decimal = true)
                                Column(Modifier.weight(1.2f)) {
                                    CompactPositionField(line.purchasePrice, { value -> model.updateLine(index) { it.copy(purchasePrice = value) } },
                                        "Закупка, " + (if (line.purchaseCurrency == Currency.RUB) "₽" else "¥"),
                                        error = state.errors["line_" + index + "_purchase"], enabled = !state.salesLocked, decimal = true)
                                }
                            }
                            state.errors["line_" + index + "_delivery"]?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        }
                    }
                }
            }
        }
    }

    if (showInvoiceSource) AlertDialog(
        onDismissRequest = { showInvoiceSource = false },
        title = { Text("Импорт счёта") },
        text = { Text("Выберите источник счёта") },
        confirmButton = {
            TextButton(onClick = {
                showInvoiceSource = false
                invoicePicker.launch(arrayOf("application/pdf"))
            }) { Text("Файл PDF") }
        },
        dismissButton = {
            TextButton(onClick = {
                showInvoiceSource = false
                invoiceGallery.launch("image/*")
            }) { Text("Галерея") }
        }
    )

    invoiceItems?.let { items ->
        AlertDialog(
            onDismissRequest = { invoiceItems = null },
            modifier = Modifier.safeDrawingPadding(),
            properties = DialogProperties(decorFitsSystemWindows = false),
            title = { Text("Импорт товаров из счёта", style = MaterialTheme.typography.titleLarge) },
            text = {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Проверьте наименования и количество. Цены не импортируются.",
                        style = MaterialTheme.typography.bodySmall)
                    androidx.compose.foundation.lazy.LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 400.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        itemsIndexed(items) { index, item ->
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                            ) {
                                Column(Modifier.fillMaxWidth().padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text("Позиция ${index + 1}", style = MaterialTheme.typography.labelMedium)
                                    AppTextField(item.name, { value ->
                                        invoiceItems = invoiceItems?.mapIndexed { i, row ->
                                            if (i == index) row.copy(name = value) else row
                                        }
                                    }, "Наименование", error = "Укажите наименование".takeIf { invoiceValidation && item.name.isBlank() })
                                    AppTextField(item.quantity, { value ->
                                        invoiceItems = invoiceItems?.mapIndexed { i, row ->
                                            if (i == index) row.copy(quantity = value) else row
                                        }
                                    }, "Количество", decimal = true, error = "Укажите положительное число".takeIf {
                                        invoiceValidation && item.quantity.parseDecimal()?.let { it.signum() > 0 } != true
                                    })
                                    TextButton(onClick = {
                                        invoiceItems = items.filterIndexed { i, _ -> i != index }.takeIf { it.isNotEmpty() }
                                    }) { Text("Исключить позицию") }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val valid = items.filter { it.name.isNotBlank() && it.quantity.parseDecimal()?.let { q -> q.signum() > 0 } == true }
                    if (valid.size == items.size && valid.isNotEmpty()) {
                        val normalized = valid.map { item ->
                            item.copy(name = item.name.trim(), quantity = item.quantity.parseDecimal()!!.stripTrailingZeros().toPlainString())
                        }
                        if (normalized in addedInvoices) repeatedInvoice = normalized
                        else {
                            model.importLines(normalized)
                            addedInvoices += normalized
                            invoiceItems = null
                        }
                    } else invoiceValidation = true
                }) { Text("Добавить ${items.size}") }
            },
            dismissButton = { TextButton(onClick = { invoiceItems = null }) { Text("Отмена") } },
        )
    }

    repeatedInvoice?.let { rows ->
        AlertDialog(
            onDismissRequest = { repeatedInvoice = null },
            title = { Text("Эти позиции уже добавлены") },
            text = { Text("Повторный импорт добавит ещё ${rows.size} позиций к заказу.") },
            confirmButton = { TextButton(onClick = {
                model.importLines(rows)
                repeatedInvoice = null
                invoiceItems = null
            }) { Text("Добавить повторно") } },
            dismissButton = { TextButton(onClick = { repeatedInvoice = null }) { Text("Вернуться") } },
        )
    }

    if (confirmDeleteOrder) AlertDialog(onDismissRequest = { confirmDeleteOrder = false },
        title = { Text("Удалить заказ?") }, text = { Text("Заказ, его позиции, цены и записи контроля исчезнут из списков и расчётов. Запись об удалении сохранится в истории.") },
        confirmButton = { TextButton(onClick = { confirmDeleteOrder = false; model.delete(onBack) }) { Text("Удалить") } },
        dismissButton = { TextButton(onClick = { confirmDeleteOrder = false }) { Text("Отмена") } })
    deleteLineIndex?.takeIf { it in state.lines.indices }?.let { index ->
        val lastSavedLine = state.lines.size == 1 && state.orderId != null
        AlertDialog(onDismissRequest = { deleteLineIndex = null },
            title = { Text(if (lastSavedLine) "Удалить последнюю позицию и заказ?" else "Удалить позицию?") },
            text = { Text(state.lines[index].name.ifBlank { "Новая позиция" }) },
            confirmButton = { TextButton(onClick = { deleteLineIndex = null; if (lastSavedLine) model.delete(onBack) else model.removeLine(index) }) { Text("Удалить") } },
            dismissButton = { TextButton(onClick = { deleteLineIndex = null }) { Text("Отмена") } })
    }

    confirmDeleteDocument?.let { (lineId, file) ->
        AlertDialog(onDismissRequest = { confirmDeleteDocument = null },
            title = { Text("Удалить документ?") },
            text = { Text(file.name.substringAfter('_')) },
            confirmButton = { TextButton(onClick = {
                run {
                    model.writeMedia {
                        try {
                            val remaining = withContext(Dispatchers.IO) {
                                check(documentStore.delete(model.attachmentOrderId, lineId, file)) { "Не удалось удалить документ" }
                                documentStore.lineFiles(model.attachmentOrderId, lineId).isNotEmpty()
                            }
                            model.markDocuments(lineId, remaining)
                            documentsRevision++
                        } catch (error: Exception) {
                            if (error is kotlinx.coroutines.CancellationException) throw error
                            documentError = error.message
                        }
                    }
                }
                confirmDeleteDocument = null
            }) { Text("Удалить") } },
            dismissButton = { TextButton(onClick = { confirmDeleteDocument = null }) { Text("Отмена") } })
    }

    confirmDeletePhoto?.let { (lineIndex, photoIndex) ->
        AlertDialog(
            onDismissRequest = { confirmDeletePhoto = null },
            title = { Text("Удалить фотографию?") },
            text = { Text("Фотография будет удалена из позиции после сохранения заказа.") },
            confirmButton = { TextButton(onClick = {
                model.updateLine(lineIndex) { draft ->
                    draft.copy(images = draft.images.filterIndexed { n, _ -> n != photoIndex })
                }
                confirmDeletePhoto = null
            }) { Text("Удалить") } },
            dismissButton = { TextButton(onClick = { confirmDeletePhoto = null }) { Text("Отмена") } },
        )
    }

    browserLink?.let { (lineIndex, shareText) ->
        val initial = remember(shareText) { TaobaoLinks.sharedUrl(shareText)?.toString() }
        var foundUrl by remember(shareText) { mutableStateOf<String?>(null) }
        Dialog(onDismissRequest = { browserLink = null },
            properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)
                .navigationBarsPadding().padding(12.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("Определение ссылки", style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = { browserLink = null }) { Text("Закрыть") }
                }
                Text("Откройте карточку товара. Адрес сохраняется только после подтверждения.",
                    style = MaterialTheme.typography.bodySmall)
                if (initial != null) {
                    AndroidView(factory = { ctx ->
                        WebView(ctx).apply {
                            this.settings.javaScriptEnabled = true
                            this.settings.domStorageEnabled = true
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                    val url = request.url.toString()
                                    TaobaoLinks.sharedUrl(url)?.let { uri ->
                                        TaobaoLinks.canonicalUrl(uri)?.let { foundUrl = it }
                                    }
                                    return !request.url.scheme.equals("https", ignoreCase = true) ||
                                        TaobaoLinks.sharedUrl(url) == null
                                }
                                override fun onPageFinished(view: WebView, url: String) {
                                    TaobaoLinks.sharedUrl(url)?.let { uri ->
                                        TaobaoLinks.canonicalUrl(uri)?.let { foundUrl = it }
                                    }
                                }
                            }
                            loadUrl(initial)
                        }
                    }, modifier = Modifier.weight(1f).fillMaxWidth(),
                        onRelease = { it.stopLoading(); it.destroy() })
                } else Text("Некорректная ссылка", modifier = Modifier.weight(1f))
                Text(foundUrl ?: "Идентификатор товара пока не получен",
                    style = MaterialTheme.typography.bodySmall)
                Button(onClick = {
                    val url = foundUrl
                    if (url != null && model.state.value.lines.getOrNull(lineIndex)?.temporaryProductUrl == shareText) {
                        model.updateLine(lineIndex) { it.copy(productUrl = url) }
                        browserLink = null
                    }
                }, enabled = foundUrl != null, modifier = Modifier.fillMaxWidth()) {
                    Text("Использовать постоянную ссылку")
                }
            }
        }
    }

    enlargedPhoto?.let { bytes ->
        Dialog(onDismissRequest = { enlargedPhoto = null },
            properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Box(Modifier.fillMaxSize().background(Color(0xED101010))
                .clickable { enlargedPhoto = null }, contentAlignment = Alignment.Center) {
                val bitmap by rememberLoaded<android.graphics.Bitmap?>(null, bytes) {
                    withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }
                }
                bitmap?.let { photo ->
                    Image(photo.asImageBitmap(), contentDescription = "Увеличенное фото товара",
                        modifier = Modifier.fillMaxWidth().fillMaxHeight(0.85f),
                        contentScale = ContentScale.Fit)
                }
                TextButton(onClick = { enlargedPhoto = null },
                    modifier = Modifier.align(Alignment.TopEnd).padding(16.dp)) {
                    Text("Закрыть", color = Color.White)
                }
            }
        }
    }

    if (state.showLeaveConfirmation) {
        AlertDialog(
            onDismissRequest = model::keepEditing,
            title = { Text("Есть несохранённые изменения") },
            text = { Text("Сохранить заказ перед выходом?") },
            confirmButton = { TextButton(onClick = { model.save { onBack() } }) { Text("Сохранить") } },
            dismissButton = {
                Row {
                    TextButton(onClick = model::keepEditing) { Text("Остаться") }
                    TextButton(onClick = { model.discardChanges(); onBack() }) { Text("Отменить изменения") }
                }
            },
        )
    }

    catalogLine?.let { editorId ->
        ProductCatalogDialog(repository, onDismiss = { catalogLine = null }, onSelect = {
            resolveJob?.cancel()
            resolvingLineId = null
            model.selectProduct(editorId, it)
            catalogLine = null
        })
    }


}

@Composable
private fun PositionEditorOverlay(title: String, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.6f))
                .pointerInput(Unit) { detectTapGestures(onTap = {}) },
        )
        Box(
            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(),
            contentAlignment = Alignment.BottomCenter,
        ) {
            // Use the activity's keyboard insets while keeping the header anchored.
            Surface(
                modifier = Modifier.fillMaxWidth().fillMaxHeight(0.96f).semantics { paneTitle = title },
                shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                color = Color(0xFFF6F8F8),
                content = content,
            )
        }
    }
}

@Composable
private fun ProductCatalogDialog(
    repository: OrdersRepository,
    onDismiss: () -> Unit,
    onSelect: suspend (ru.liftzip.orders.domain.model.Product) -> Unit,
) {
    val model = viewModel<PriceSearchViewModel>(factory = viewModelFactory { initializer { PriceSearchViewModel(repository) } })
    val products by model.products.collectAsState()
    val query by model.currentQuery.collectAsState()
    val scope = rememberCoroutineScope()
    var selecting by remember { mutableStateOf(false) }
    var selectionError by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.safeDrawingPadding(),
        properties = DialogProperties(decorFitsSystemWindows = false),
        title = { Text("Каталог товаров") },
        text = {
            Column(Modifier.heightIn(max = 480.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AppTextField(query, model::search, "Название или артикул")
                if (selecting) Text("Заполняем позицию…", style = MaterialTheme.typography.bodySmall)
                if (selectionError) Text("Не удалось загрузить данные товара", color = MaterialTheme.colorScheme.error)
                LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (products.isEmpty()) item { EmptyState("Товар не найден") }
                    items(products, key = { it.id }) { product ->
                        Card(Modifier.fillMaxWidth().clickable(enabled = !selecting) {
                            selecting = true
                            selectionError = false
                            scope.launch {
                                try {
                                    onSelect(product)
                                } catch (error: CancellationException) {
                                    throw error
                                } catch (_: Exception) {
                                    selectionError = true
                                } finally {
                                    selecting = false
                                }
                            }
                        }) {
                            Column(Modifier.padding(12.dp)) {
                                Text(product.name, fontWeight = FontWeight.SemiBold)
                                product.article?.let { Text("Артикул: $it") }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Закрыть") } },
    )
}

@Composable
private fun OrderSection(content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), colors = CardDefaults.cardColors(containerColor = Color.White),
        border = BorderStroke(1.dp, Color(0xFFD8E1E5))) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp), content = content)
    }
}

@Composable
private fun CompactItemSection(content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        border = BorderStroke(1.dp, Color(0xFFD8E1E5))) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp), content = content)
    }
}

@Composable
private fun GalleryAddTile(onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, modifier = Modifier.size(76.dp),
        shape = RoundedCornerShape(12.dp),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center) {
            Icon(Icons.Default.AddPhotoAlternate, contentDescription = "Добавить фото из галереи",
                modifier = Modifier.size(28.dp))
            Text("Добавить", style = MaterialTheme.typography.labelSmall)
        }
    }
}

private val productNameBreaks = Regex("""[\p{Zs}\t]*[\r\n\u0085\u2028\u2029][\s\p{Z}\u0085]*""")

@Composable
private fun CompactPositionField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier.fillMaxWidth(),
    error: String? = null,
    enabled: Boolean = true,
    decimal: Boolean = false,
    minLines: Int = 1,
    maxLines: Int = 1,
) {
    Column(modifier,
        verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        Surface(shape = RoundedCornerShape(9.dp), color = Color.White,
            border = BorderStroke(1.dp, if (error != null) MaterialTheme.colorScheme.error else Color(0xFF888888))) {
            BasicTextField(value = value, onValueChange = onValueChange, readOnly = !enabled,
                singleLine = maxLines == 1, minLines = minLines, maxLines = maxLines,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                keyboardOptions = if (decimal) KeyboardOptions(keyboardType = KeyboardType.Decimal)
                                  else KeyboardOptions.Default,
                modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp).keepVisibleWithKeyboard()
                    .padding(horizontal = 10.dp, vertical = 10.dp)
                    .semantics { contentDescription = label },
                decorationBox = { inner ->
                    Box {
                        if (value.isEmpty()) Text(label, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                            overflow = TextOverflow.Ellipsis)
                        inner()
                    }
                })
        }
        if (error != null) Text(error, style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.error)
    }
}

package ru.liftzip.orders.app

import android.content.Context
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.view.accessibility.AccessibilityEvent
import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.activity.ComponentActivity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import ru.liftzip.orders.app.feature.receipts.ReceiptScreen
import ru.liftzip.orders.app.feature.control.OrderControlScreen
import ru.liftzip.orders.app.feature.prices.PricesScreen
import ru.liftzip.orders.app.feature.prices.ProductDetailScreen
import ru.liftzip.orders.app.feature.orders.OrdersScreen
import ru.liftzip.orders.app.feature.orders.OrderEditorScreen
import ru.liftzip.orders.app.feature.orders.positionChanges
import ru.liftzip.orders.app.feature.groups.GroupsScreen
import ru.liftzip.orders.app.feature.groups.GroupDetailScreen
import ru.liftzip.orders.app.feature.mail.GroupDraftStore
import ru.liftzip.orders.app.ui.MainScreenScaffold
import ru.liftzip.orders.app.ui.OrdersTheme
import ru.liftzip.orders.app.ui.format
import ru.liftzip.orders.data.database.OrdersDatabase
import ru.liftzip.orders.data.repository.RoomOrdersRepository
import ru.liftzip.orders.domain.model.*
import java.io.File
import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class GroupDetailScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private lateinit var database: OrdersDatabase
    private lateinit var repository: RoomOrdersRepository
    private val longTitle = "Заказ 11.11 тяговая цепь, лифтмонтаж ДВ 2"
    private lateinit var orderIds: List<UUID>
    private lateinit var orderId: UUID
    private lateinit var groupId: UUID
    private var openedOrder: UUID? = null
    private var showGroups by mutableStateOf(false)
    private var showOrder by mutableStateOf(false)
    private var showOrders by mutableStateOf(false)
    private var openedGroup: UUID? = null
    private var previewTab by mutableStateOf(0)
    private var newOrderPreview = false
    private var showPrices by mutableStateOf(false)
    private var showReceipt by mutableStateOf(false)
    private var showControl by mutableStateOf(false)
    private var openedProduct by mutableStateOf<UUID?>(null)
    private var keyboardHasSettled: () -> Boolean = { false }

    @Before fun setUp(): Unit = runBlocking {
        database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), OrdersDatabase::class.java).build()
        repository = RoomOrdersRepository(database)
        repository.initialize()
        orderIds = listOf(
            Triple(longTitle, "240000", "120000"),
            Triple("Заказ 11.11 электроника", "180000", "90000"),
            Triple("Заказ 12.11 комплектующие", "120000", "60000"),
        ).mapIndexed { index, (title, sale, purchase) ->
            repository.saveOrder(SaveOrderCommand(
                commandId = UUID.randomUUID(), date = LocalDate.parse("2026-11-11"), counterparty = title,
                receivedPayment = BigDecimal.ZERO, costsConfirmed = false,
                comment = if (index == 2) "Общий комментарий заказа" else "",
                lines = listOf(OrderLineDraft(productName = "Тестовая позиция", quantity = BigDecimal.ONE,
                    saleUnitPrice = BigDecimal(sale), zeroSalePriceConfirmed = true,
                    purchaseUnitPrice = if (index == 2) BigDecimal("800") else null,
                    purchaseCurrency = if (index == 2) Currency.CNY else null, purchaseRate = if (index == 2) BigDecimal("10") else null,
                    deliveryWeight = if (index == 2) BigDecimal("0.2") else null,
                    deliveryTariff = if (index == 2) BigDecimal("55") else null,
                    deliveryPlanDate = if (index == 2) LocalDate.parse("2026-11-11") else null,
                    comment = if (index == 2) "Примечание позиции" else "")),
                orderRate = BigDecimal("10"),
                costs = listOf(CostDraft(kind = CostKind.PURCHASE, amount = BigDecimal(purchase),
                    date = LocalDate.parse("2026-11-11"))), manualDeliveryPrice = BigDecimal.ZERO,
            ))
        }
        orderId = orderIds.first()
        groupId = repository.observeOrder(orderId).first()!!.group.id
        repository.finishGroup(FinishGroupCommand(UUID.randomUUID(), groupId))
    }

    @After fun tearDown() {
        // Activity destruction cancels ViewModels; await Room observer cleanup too.
        val jobs = compose.runOnIdle {
            val store = compose.activity.viewModelStore
            store.keys().mapNotNull { store[it]?.viewModelScope?.coroutineContext?.get(Job) }
        }
        compose.activityRule.scenario.close()
        runBlocking { jobs.joinAll() }
        database.close()
    }

    @Test fun longPressCopiesGroupOrderNameAndTapStillOpensIt() {
        showScreen(1f)
        seedClipboard("Предыдущий текст")
        val title = compose.onNodeWithText(longTitle)
        title.performTouchInput { longClick(center) }
        assertEquals(longTitle, clipboardText())
        org.junit.Assert.assertNull(openedOrder)

        val secondTitle = "Заказ 11.11 электроника"
        compose.onNodeWithText(secondTitle).performTouchInput { longClick(center) }
        assertEquals(secondTitle, clipboardText())
        org.junit.Assert.assertNull(openedOrder)

        title.performTouchInput { click(center) }
        assertEquals(orderId, openedOrder)
        assertEquals(secondTitle, clipboardText())
    }

    @Test fun transferFromGroupDialogCompletesSourceAndKeepsSavedDraft() {
        val movedOrder = orderIds.last()
        val context: Context = ApplicationProvider.getApplicationContext()
        val store = GroupDraftStore(context)
        val target = runBlocking {
            orderIds.take(2).forEach { id -> OrderAction.entries.forEach { repository.setOrderAction(id, it, true) } }
            repository.setOrderAction(movedOrder, OrderAction.WITHDRAWN, true)
            val details = repository.observeOrder(movedOrder).first()!!
            store.createIfAbsent(details)
            store.update(groupId, movedOrder, "test@example.invalid", "Тема сохранённого письма", "Ручная правка")
            repository.observeGroups().first().single { it.group.state == GroupState.FORMING }.group
        }
        try {
            showScreen(1f)
            compose.onNodeWithTag("group-transfer").performClick()
            compose.onNodeWithTag("transfer-confirm").assertIsNotEnabled()
            compose.onNodeWithTag("transfer-order-1").assertDoesNotExist()
            compose.onNodeWithTag("transfer-order-3").performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("transfer-target-${target.number}").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("transfer-target-${target.number}").assertIsSelected()
            compose.onNodeWithTag("transfer-confirm").assertIsEnabled().performClick()
            compose.waitUntil(10_000) {
                compose.onAllNodesWithText("Заказ перенесён в группу №${target.number}").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("Понятно").performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Выполнена").fetchSemanticsNodes().isNotEmpty() }
            assertEquals("420 000 ₽", summaryText("Д"))
            assertEquals("210 000 ₽", summaryText("К"))
            compose.onNodeWithText("Заказ 12.11 комплектующие").assertDoesNotExist()
            val moved = runBlocking { repository.observeOrder(movedOrder).first()!! }
            assertEquals(target.id, moved.group.id)
            org.junit.Assert.assertTrue(moved.order.fulfillment.withdrawn)
            assertEquals("Ручная правка", store.get(target.id, movedOrder)!!.body)
            org.junit.Assert.assertTrue(movedOrder in store.draftOrderIds())
            store.update(target.id, movedOrder, "test@example.invalid", "Обновлённая тема", "Новая правка")
            assertEquals("Новая правка", store.get(target.id, movedOrder)!!.body)
            org.junit.Assert.assertFalse(File(context.filesDir, "mail_drafts/${target.id}/$movedOrder.json").exists())
        } finally {
            File(context.filesDir, "mail_drafts/$groupId").deleteRecursively()
        }
    }

    @Test fun longPressCopiesNameInLockedOrderEditor() {
        showOrder = true
        showScreen(1f)
        seedClipboard("Предыдущий текст")
        val nameField = compose.onNodeWithText(longTitle).assertIsNotEnabled()
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeAndWaitForEvent(
            { nameField.performTouchInput { longClick(center) } },
            { event ->
                event.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED &&
                    event.className?.toString() == Toast::class.java.name &&
                    event.text.any { it.toString() == "Название заказа скопировано" }
            },
            10_000,
        ).recycle()
        assertEquals(longTitle, clipboardText())
    }

    @Test fun editableOrderNameCopiesCurrentTextAndRemainsEditable() {
        showOrder = true
        newOrderPreview = true
        showScreen(1f)
        val nameField = compose.onNodeWithText("Название заказа")
        seedClipboard("Предыдущий текст")
        nameField.performTouchInput { click(center) }.assertIsFocused()
        assertEquals("Предыдущий текст", clipboardText())

        val draftName = "Заказ для склада — новая позиция"
        nameField.performTextReplacement(draftName)
        nameField.performTouchInput { longClick(center) }
        assertEquals(draftName, clipboardText())
        nameField.performTextReplacement("Уточнённое название заказа")
        compose.onNodeWithText("Уточнённое название заказа").assertExists()
    }

    private fun seedClipboard(text: String) {
        compose.runOnIdle {
            checkNotNull(compose.activity.getSystemService(ClipboardManager::class.java))
                .setPrimaryClip(ClipData.newPlainText("Тест", text))
        }
    }

    private fun clipboardText(): String? = compose.runOnIdle {
        checkNotNull(compose.activity.getSystemService(ClipboardManager::class.java))
            .primaryClip?.getItemAt(0)?.text?.toString()
    }

    @Test fun compactTableShowsAllAmountsAndActionsCompleteAndReopenGroup() {
        showScreen(1f)
        compose.onNodeWithText("Полученная оплата: 0 ₽").assertDoesNotExist()
        compose.onNodeWithText("Статус «На расчёте» не означает утверждение расчёта или подтверждение выкупа").assertDoesNotExist()
        compose.onNodeWithText("Открыть ›").assertDoesNotExist()
        compose.onNodeWithText("Суммы в ₽ · Д — доход · К — расход · ∆ — прибыль").assertDoesNotExist()
        assertEquals("540 000 ₽", summaryText("Д"))
        assertEquals("270 000 ₽", summaryText("К"))
        assertEquals("270 000 ₽", summaryText("∆"))
        for ((title, word) in listOf(longTitle to "лифтмонтаж", "Заказ 11.11 электроника" to "электроника", "Заказ 12.11 комплектующие" to "комплектующие")) {
            val layout = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(title).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layout) }
            val text = layout.single()
            org.junit.Assert.assertTrue((0 until text.lineCount).any {
                title.substring(text.getLineStart(it), text.getLineEnd(it)).contains(word)
            })
        }
        capture("group-table.png")
        assertFiveColumnActions()
        orderIds.forEachIndexed { index, id ->
            for ((action, description) in listOf(
                OrderAction.WITHDRAWN to "Получены деньги от Дениса",
                OrderAction.TRANSFERRED to "Деньги за товар переданы посреднику",
                OrderAction.PAID to "Оплата товара подтверждена",
            )) {
                val nextAction = hasTestTag("order-${index + 1}-$action") and
                    SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Следующий этап, не отмечено")
                compose.waitUntil(10_000) { compose.onAllNodes(nextAction, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
                clickAction(description, index + 1)
                compose.waitUntil(10_000) {
                    runBlocking {
                        val p = repository.observeOrder(id).first()!!.order.fulfillment
                        when (action) {
                            OrderAction.WITHDRAWN -> p.withdrawn
                            OrderAction.TRANSFERRED -> p.transferred
                            OrderAction.PAID -> p.paid
                            OrderAction.RECEIVED -> p.received
                        }
                    }
                }
                compose.waitForIdle()
            }
            val receivedIndicator = compose.onNodeWithTag("order-${index + 1}-RECEIVED", useUnmergedTree = true)
            receivedIndicator.assertIsOff().assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))
            compose.onNodeWithTag("order-${index + 1}-RECEIVED-square", useUnmergedTree = true).performTouchInput { click(center) }
            compose.onNodeWithText("Получение заказа").assertDoesNotExist()
            receivedIndicator.assertIsOff()
            updateReceiptThroughRepository(id, true)
            compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("order-${index + 1}-RECEIVED") and isOn(), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
            if (index == 0) compose.onNodeWithText("1 / 3 выполнено").assertExists()
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Выполнена").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Выполнена").performScrollTo()
        capture("group-completed.png")
        updateReceiptThroughRepository(orderId, false)
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Доставка").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(longTitle).performScrollTo().performClick()
        assertEquals(orderId, openedOrder)
        compose.onNode(hasScrollToIndexAction()).performTouchInput { swipeUp() }
        compose.onNodeWithText("Расходы группы").assertDoesNotExist()
        compose.onNodeWithText("Ранее внесённые расходы").assertDoesNotExist()
        compose.onNodeWithText("Добавить расход").assertDoesNotExist()
        // Reuse this fixture for a visual preview of all three lifecycle colors.
        runBlocking {
            repository.setOrderAction(orderId, OrderAction.RECEIVED, true)
            val secondOrder = repository.saveOrder(SaveOrderCommand(
                commandId = UUID.randomUUID(), date = LocalDate.parse("2026-11-11"), counterparty = "Пример заказа",
                receivedPayment = BigDecimal.ZERO, costsConfirmed = false,
                lines = listOf(OrderLineDraft(productName = "Позиция", quantity = BigDecimal.ONE,
                    saleUnitPrice = BigDecimal("1220000"), zeroSalePriceConfirmed = true)),
                costs = listOf(CostDraft(kind = CostKind.PURCHASE, amount = BigDecimal("8500"),
                    date = LocalDate.parse("2026-11-11"))), manualDeliveryPrice = BigDecimal.ZERO,
            ))
            val secondGroup = repository.observeOrder(secondOrder).first()!!.group.id
            repository.finishGroup(FinishGroupCommand(UUID.randomUUID(), secondGroup))
        }
        compose.runOnIdle { showGroups = true }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Группа №3").fetchSemanticsNodes().isNotEmpty() }
        capture("groups-list.png")
    }

    @Test fun orderEditorUsesTheSameFulfillmentAsGroup() {
        showOrder = true
        showScreen(1f)
        actionNode(OrderAction.WITHDRAWN).assertIsOff()
        clickAction("Получены деньги от Дениса")
        waitAction(OrderAction.WITHDRAWN, true)
        val draft = "Комментарий не должен исчезнуть при обновлении отметок"
        scrollToEditorField("Комментарий")
        compose.onNodeWithText("Комментарий").performTextReplacement(draft)
        runBlocking {
            repository.setOrderAction(orderId, OrderAction.TRANSFERRED, true)
            orderIds.drop(1).forEach { id -> OrderAction.entries.forEach { repository.setOrderAction(id, it, true) } }
            repository.setOrderAction(orderId, OrderAction.RECEIVED, true)
        }
        scrollToEditorField("order-actions")
        waitAction(OrderAction.RECEIVED, true)
        actionNode(OrderAction.TRANSFERRED).assertIsOn()
        clickAction("Оплата товара подтверждена")
        waitAction(OrderAction.PAID, true)
        scrollToEditorField("Комментарий")
        compose.onNodeWithText(draft).assertExists()
        scrollToEditorField("order-actions")
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Выполнена").fetchSemanticsNodes().isNotEmpty() }
        actionNode(OrderAction.WITHDRAWN).performScrollTo()
        capture("order-editor-flags.png")
        clickAction("Получены деньги от Дениса")
        waitAction(OrderAction.WITHDRAWN, false)
        compose.onNodeWithText("Сохранить", useUnmergedTree = true).performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Группа №1 →").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(draft, runBlocking { repository.observeOrder(orderId).first()!!.order.comment })
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(longTitle))
        actionNode(OrderAction.WITHDRAWN).assertIsOff()
        actionNode(OrderAction.TRANSFERRED).assertIsOn()
        actionNode(OrderAction.RECEIVED).assertIsOn()
        actionNode(OrderAction.PAID).assertIsOn()
        org.junit.Assert.assertFalse(actionNode(OrderAction.WITHDRAWN).fetchSemanticsNode().config.contains(SemanticsActions.OnClick))
        capture("orders-list.png")
        compose.onAllNodesWithText("Группа №1 →").onFirst().performScrollTo().performClick()
        assertEquals(groupId, openedGroup)
        compose.onNodeWithText("Группа №1").assertExists()
        actionNode(OrderAction.WITHDRAWN).assertIsOff()
        actionNode(OrderAction.TRANSFERRED).assertIsOn()
        clickAction("Получены деньги от Дениса")
        waitAction(OrderAction.WITHDRAWN, true)
        compose.onNodeWithContentDescription("Назад").performClick()
        compose.onNodeWithText(longTitle).performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("order-actions").fetchSemanticsNodes().isNotEmpty() }
        OrderAction.entries.forEach { actionNode(it).assertIsOn() }
        scrollToEditorField("Комментарий")
        compose.onNodeWithText(draft).assertExists()
        scrollToEditorField("order-actions")
    }

    @Test fun orderTilesUseTheirOwnNextActionStatus() {
        runBlocking {
            repository.setOrderAction(orderIds[0], OrderAction.WITHDRAWN, true)
            repository.setOrderAction(orderIds[0], OrderAction.TRANSFERRED, true)
            repository.setOrderAction(orderIds[0], OrderAction.PAID, true)
            repository.setOrderAction(orderIds[1], OrderAction.WITHDRAWN, true)
            repository.setOrderAction(orderIds[1], OrderAction.TRANSFERRED, true)
        }
        showOrders = true
        showScreen(1.3f, 320f)
        listOf(1 to "Доставка", 2 to "На оплате", 3 to "Принят").forEach { (number, stage) ->
            compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasTestTag("order-card-$number"))
            compose.onNodeWithText(stage).assertExists()
            OrderAction.entries.forEach { action ->
                val layouts = mutableListOf<TextLayoutResult>()
                compose.onNodeWithTag("order-$number-$action-caption", useUnmergedTree = true)
                    .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
                val text = layouts.single()
                assertEquals(1, text.lineCount)
                org.junit.Assert.assertFalse(text.isLineEllipsized(0))
                org.junit.Assert.assertTrue(text.getLineRight(0) <= text.size.width + 1)
            }
        }
        compose.onNodeWithText("Тестовая позиция").assertDoesNotExist()
        val bar = compose.onNodeWithTag("main-bottom-bar").fetchSemanticsNode().boundsInRoot
        val viewport = compose.onNodeWithTag("group-screen").fetchSemanticsNode().boundsInRoot
        org.junit.Assert.assertTrue(bar.height <= 46f * viewport.width / 320f)
        capture("orders-compact-large-font.png")
        runBlocking { repository.setOrderAction(orderId, OrderAction.RECEIVED, true) }
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasTestTag("order-card-1"))
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Выполнен").fetchSemanticsNodes().isNotEmpty() }
        runBlocking { repository.setOrderAction(orderId, OrderAction.WITHDRAWN, false) }
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("order-card-1") and hasText("Принят")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasTestTag("orders-search"))
        compose.onNodeWithTag("orders-search").performTextReplacement("электроника")
        compose.onNodeWithTag("orders-search").performImeAction()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("order-card-3").fetchSemanticsNodes().isEmpty() &&
                compose.onAllNodesWithTag("order-card-2").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("order-card-2").assertExists()
        compose.onNodeWithTag("order-card-3").assertDoesNotExist()
        compose.onNodeWithContentDescription("Очистить поиск").performClick()
        compose.onNodeWithTag("orders-search").performImeAction()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("order-card-3").fetchSemanticsNodes().isNotEmpty() }
        listOf("Заказы", "Группы", "Приёмка", "Контроль", "История цен").forEachIndexed { index, title ->
            compose.onNodeWithTag("main-tab-$index").performClick().assertIsSelected()
            compose.onNodeWithTag("main-title").assertTextEquals(title)
        }
    }

    @Test fun receiptScreenAcceptsPartialQuantityAndOpensExactOrder() {
        val position = runBlocking {
            val id = repository.saveOrder(SaveOrderCommand(UUID.randomUUID(), date = LocalDate.parse("2026-11-12"),
                counterparty = "Тест частичного прихода", receivedPayment = BigDecimal.ZERO, costsConfirmed = false,
                lines = listOf(OrderLineDraft(productName = "Тест прихода", article = "TEST-123", quantity = BigDecimal("5"),
                    saleUnitPrice = BigDecimal.ONE, zeroSalePriceConfirmed = true,
                    deliveryWeight = BigDecimal("0.2"), deliveryTariff = BigDecimal("50"),
                    deliveryPlanDate = LocalDate.parse("2026-11-12"))), costs = emptyList(), orderRate = BigDecimal("13")))
            repository.finishGroup(FinishGroupCommand(UUID.randomUUID(), repository.observeOrder(id).first()!!.group.id))
            for (shippingOrder in listOf(orderIds[2], id)) {
                for (action in listOf(OrderAction.WITHDRAWN, OrderAction.TRANSFERRED, OrderAction.PAID)) {
                    repository.setOrderAction(shippingOrder, action, true)
                }
            }
            repository.setOrderAction(orderIds[1], OrderAction.WITHDRAWN, true)
            repository.setOrderAction(orderIds[1], OrderAction.TRANSFERRED, true)
            repository.observeReceiptPositions(id).first().single()
        }
        showReceipt = true
        showScreen(1f)
        compose.onNodeWithTag("receipt-total-positions").assertTextEquals("2 поз.")
        compose.onNodeWithTag("receipt-total-quantity").assertTextEquals("6 шт.")
        compose.onNodeWithTag("receipt-total-delivery").assertTextEquals("760 ₽")
        compose.onNodeWithTag("receipt-filter-in_delivery").performClick().assertIsSelected()
        compose.onNodeWithTag("receipt-search").performTextReplacement("электроника")
        compose.onNodeWithTag("receipt-search").performImeAction()
        compose.onNodeWithText("Товары не найдены").assertExists()
        compose.onNodeWithTag("receipt-filter-awaiting").performClick()
        compose.onNodeWithText("Заказ №2").assertExists()
        compose.onNodeWithTag("receipt-filter-in_delivery").performClick()
        compose.onNodeWithTag("receipt-search").performTextReplacement("ТЕSТ123")
        compose.onNodeWithTag("receipt-search").performImeAction()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("receive-${position.id}").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("receipt-total-positions").assertTextEquals("2 поз.")
        compose.onNodeWithTag("receipt-total-quantity").assertTextEquals("6 шт.")
        compose.onNodeWithTag("receipt-total-delivery").assertTextEquals("760 ₽")
        compose.onNodeWithTag("receive-${position.id}").performClick()
        compose.onNodeWithTag("receipt-quantity").performTextReplacement("2")
        compose.onNodeWithText("Приёмка товара").assertExists()
        compose.onNodeWithTag("receipt-quantity-confirm").performClick()
        compose.waitUntil(10_000) {
            runBlocking { repository.observeReceiptPositions(position.orderId).first().single().progress.received!!.compareTo(BigDecimal("2")) == 0 }
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Осталось 3 из 5 шт.", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("receipt-total-positions").assertTextEquals("2 поз.")
        compose.onNodeWithTag("receipt-total-quantity").assertTextEquals("4 шт.")
        compose.onNodeWithTag("receipt-total-delivery").assertTextEquals("500 ₽")
        compose.onNodeWithTag("receipt-filter-all").performClick()
        compose.onNodeWithTag("receipt-total-quantity").assertTextEquals("4 шт.")
        compose.onNodeWithTag("receipt-total-delivery").assertTextEquals("500 ₽")
        compose.onNodeWithTag("receipt-filter-in_delivery").performClick()
        capture("receipt-screen.png")
        compose.onNodeWithTag("receipt-position-${position.id}").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Получено 2 / 5", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(position.orderId, openedOrder)
        compose.onNodeWithTag("line-receipt-mark", useUnmergedTree = true)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))
        scrollToEditorField("order-actions")
        compose.onNodeWithTag("order-4-RECEIVED", useUnmergedTree = true)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, androidx.compose.ui.state.ToggleableState.Indeterminate))
        compose.onNodeWithTag("order-4-RECEIVED-square", useUnmergedTree = true).performTouchInput { click(center) }
        compose.onNodeWithText("Получение заказа").assertDoesNotExist()
        compose.onNodeWithTag("receipt-quantity").assertDoesNotExist()
        compose.onNodeWithContentDescription("Назад").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("receipt-search").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("receipt-filter-awaiting").performClick()
        compose.onNodeWithTag("receipt-search").performTextReplacement("TEST-123")
        compose.onNodeWithTag("receipt-search").performImeAction()
        compose.onNodeWithTag("receive-${position.id}").performClick()
        compose.onNodeWithTag("receipt-quantity").assertTextContains("3")
        compose.onNodeWithTag("receipt-quantity-confirm").performClick()
        compose.waitUntil(10_000) {
            runBlocking { repository.observeOrder(position.orderId).first()!!.order.fulfillment.received }
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("receive-${position.id}").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("receipt-filter-all").performClick()
        compose.onNodeWithTag("receive-${position.id}").performClick()
        compose.onNodeWithText("Исправить приёмку").assertExists()
        compose.onNodeWithTag("receipt-quantity").performTextReplacement("4")
        compose.onNodeWithTag("receipt-quantity-confirm").performClick()
        compose.waitUntil(10_000) {
            runBlocking { !repository.observeOrder(position.orderId).first()!!.order.fulfillment.received }
        }
        compose.onNodeWithTag("receipt-filter-in_delivery").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Осталось 1 из 5 шт.", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("receive-${position.id}").performClick()
        compose.onNodeWithTag("receipt-quantity").assertTextContains("1")
        compose.onNodeWithTag("receipt-quantity-confirm").performClick()
        compose.waitUntil(10_000) { runBlocking { repository.observeOrder(position.orderId).first()!!.order.fulfillment.received } }
        compose.onNodeWithTag("receipt-filter-all").performClick()
        compose.onNodeWithTag("receipt-position-${position.id}").performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("order-4-RECEIVED") and isOn(), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("order-4-RECEIVED", useUnmergedTree = true).assertIsOn()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))
    }

    @Test fun emptyFormedOrderCanBeAcceptedAndReopenedOnlyInReceiptScreen() {
        val id = runBlocking {
            val empty = repository.saveOrder(SaveOrderCommand(UUID.randomUUID(), date = LocalDate.parse("2026-11-12"),
                counterparty = "Пустой заказ для приёмки", receivedPayment = BigDecimal.ZERO,
                costsConfirmed = false, lines = emptyList(), costs = emptyList()))
            repository.finishGroup(FinishGroupCommand(UUID.randomUUID(), repository.observeOrder(empty).first()!!.group.id))
            empty
        }
        showReceipt = true
        showScreen(1f)
        compose.onNodeWithTag("receipt-search").performTextReplacement("Пустой заказ для приёмки")
        compose.onNodeWithTag("receipt-search").performImeAction()
        compose.onNodeWithTag("receive-empty-$id").performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("Получено всё") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Получено всё").performClick()
        compose.waitUntil(10_000) { runBlocking { repository.observeOrder(id).first()!!.order.fulfillment.received } }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("receive-empty-$id").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("receipt-filter-all").performClick()
        compose.onNodeWithTag("receive-empty-$id").performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("Снять отметки") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Снять отметки").performClick()
        compose.onNodeWithText("Сбросить").performClick()
        compose.waitUntil(10_000) { runBlocking { !repository.observeOrder(id).first()!!.order.fulfillment.received } }
    }

    @Test fun controlIssueCanBeOpenedEditedFollowedAndResolved() {
        showOrder = true
        showControl = true
        showScreen(1f)
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("control-open") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("control-open").performScrollTo().performClick()
        compose.onNodeWithTag("control-submit").assertIsNotEnabled()
        compose.onNodeWithTag("control-reason").performTextReplacement("Возврат товара")
        compose.onNodeWithTag("control-comment").performTextReplacement("Ожидаю ответ")
        compose.onNodeWithTag("control-submit").assertIsEnabled().performClick()
        compose.waitUntil(10_000) { runBlocking { repository.observeActiveProblemOrderIds().first().contains(orderId) } }
        val problem = runBlocking { repository.observeOrderProblems(orderId).first().single() }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("control-card-${problem.id}").fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithTag("control-submit").fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithTag("control-card-${problem.id}").assertExists()
        compose.onNodeWithContentDescription("Назад").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("control-list").fetchSemanticsNodes().isNotEmpty() }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("control-tab-badge", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("1", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("control-edit-${problem.id}").performClick()
        compose.onNodeWithTag("control-comment").performTextReplacement("Возврат отправлен")
        compose.onNodeWithTag("control-submit").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Возврат отправлен", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        capture("control-screen.png")
        compose.onNodeWithTag("control-card-${problem.id}").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("order-actions").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(orderId, openedOrder)
        compose.onNodeWithContentDescription("Назад").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("control-close-${problem.id}").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("control-close-${problem.id}").performClick()
        compose.onNodeWithTag("control-resolution").performTextReplacement("Деньги возвращены")
        compose.onNodeWithTag("control-confirm-close").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Нет заказов на контроле").fetchSemanticsNodes().isNotEmpty() }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("control-tab-badge", useUnmergedTree = true).fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("control-resolved").performClick()
        compose.onNodeWithText("Деньги возвращены").assertExists()
        capture("control-resolved.png")
        val restored = runBlocking { repository.observeOrderProblems(orderId).first().single() }
        org.junit.Assert.assertFalse(restored.active)
        assertEquals("Возврат товара", restored.reason)
        assertEquals("Возврат отправлен", restored.comment)
    }

    @Test fun compactOrderEditorSupportsDeletion() {
        orderId = runBlocking {
            val id = repository.saveOrder(SaveOrderCommand(UUID.randomUUID(), date = LocalDate.parse("2026-11-11"),
                counterparty = longTitle, receivedPayment = BigDecimal.ZERO, costsConfirmed = false,
                lines = listOf("Контактор" to "1000", "Датчик" to "500").map { (name, amount) ->
                    OrderLineDraft(productName = name, quantity = BigDecimal.ONE, saleUnitPrice = BigDecimal(amount), zeroSalePriceConfirmed = true)
                }, costs = listOf(CostDraft(kind = CostKind.PURCHASE, amount = BigDecimal("700"), date = LocalDate.parse("2026-11-11"))),
                manualDeliveryPrice = BigDecimal.ZERO, orderRate = BigDecimal("10")))
            repository.finishGroup(FinishGroupCommand(UUID.randomUUID(), repository.observeOrder(id).first()!!.group.id))
            id
        }
        val originalDate = runBlocking { repository.observeOrder(orderId).first()!!.order.date }
        showOrder = true
        showScreen(1f)
        compose.onNodeWithText("Название заказа").assertExists()
        capture("order-editor-compact.png")
        compose.onNodeWithContentDescription("Удалить позицию 1").performScrollTo().performClick()
        compose.onNodeWithText("Отмена").performClick()
        compose.onNodeWithText("Товары · 2").assertExists()
        compose.onNodeWithContentDescription("Удалить позицию 1").performClick()
        compose.onNodeWithText("Удалить", useUnmergedTree = true).performClick()
        compose.onNodeWithText("Товары · 1").assertExists()
        scrollToEditorField("Итого")
        capture("order-editor-summary.png")
        compose.onNodeWithText("Сохранить", useUnmergedTree = true).performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("order-card-4").fetchSemanticsNodes().isNotEmpty() }
        val saved = runBlocking { repository.observeOrder(orderId).first()!! }
        assertEquals(1, saved.lines.size)
        assertEquals(originalDate, saved.order.date)
        assertEquals(BigDecimal("10"), saved.order.orderRate)
        compose.onNodeWithTag("order-card-4").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("order-4-WITHDRAWN", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasContentDescription("Удалить заказ"))
        val delete = compose.onNodeWithContentDescription("Удалить заказ").assertIsDisplayed()
        val viewport = compose.onNodeWithTag("group-screen").fetchSemanticsNode().boundsInRoot
        org.junit.Assert.assertTrue(delete.fetchSemanticsNode().boundsInRoot.height >= 50f * viewport.width / 393f)
        capture("order-delete-button.png")
        delete.performClick()
        compose.onNodeWithText("Отмена").performClick()
        org.junit.Assert.assertNotNull(runBlocking { repository.observeOrder(orderId).first() })
        compose.onNodeWithContentDescription("Удалить заказ").performClick()
        compose.onNodeWithText("Удалить", useUnmergedTree = true).performClick()
        compose.waitUntil(10_000) { runBlocking { repository.observeOrder(orderId).first() == null } }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("order-card-4").fetchSemanticsNodes().isEmpty() }
    }

    @Test fun priceHistorySearchAcceptsMixedAlphabetsAndMissingSeparators() {
        val name = "Контроллер AT-120"
        val other = "Контроллер AT-121"
        val exactProduct = runBlocking {
            var exact: UUID? = null
            for ((title, article) in listOf(name to "TEST-120", other to "TEST-121")) {
                val id = repository.saveOrder(SaveOrderCommand(UUID.randomUUID(), date = LocalDate.parse("2026-11-12"),
                    counterparty = "Проверка поиска", receivedPayment = BigDecimal.ZERO, costsConfirmed = false,
                    lines = listOf(OrderLineDraft(productName = title, article = article, quantity = BigDecimal.ONE,
                        saleUnitPrice = BigDecimal("100"))), costs = emptyList()))
                if (title == name) exact = repository.observeOrder(id).first()!!.lines.single().productId
            }
            checkNotNull(exact)
        }
        showPrices = true
        showScreen(1f)
        compose.onNodeWithTag("prices-search").performTextReplacement("АТ")
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText(name).fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithText(other).fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithText("Тестовая позиция").fetchSemanticsNodes().isEmpty()
        }
        for (query in listOf("Ат120", "AT-120", "АТ 120", "контролер ат120")) {
            compose.onNodeWithTag("prices-search").performTextReplacement(query)
            compose.waitUntil(10_000) {
                compose.onAllNodesWithText(name).fetchSemanticsNodes().isNotEmpty() &&
                    compose.onAllNodesWithText(other).fetchSemanticsNodes().isEmpty()
            }
        }
        compose.onNodeWithTag("prices-search").performImeAction()
        compose.onNodeWithText(name).performClick()
        assertEquals(exactProduct, openedProduct)
    }

    @Test fun compactPriceHistoryCombinesPricesAndDoesNotNavigateToOrder() {
        showPrices = true
        showScreen(1f)
        compose.onNodeWithText("Тестовая позиция").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Денису за единицу").fetchSemanticsNodes().isNotEmpty() }
        val sourceLine = runBlocking { repository.observeOrder(orderIds.last()).first()!!.lines.single() }
        val tag = "history-line-${sourceLine.id}"
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasTestTag(tag))
        val card = compose.onNodeWithTag(tag).assertIsDisplayed()
        card.assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))
        compose.onNode(hasText("120000 ₽") and hasAnyAncestor(hasTestTag(tag))).assertExists()
        compose.onNode(hasText("800 ¥") and hasAnyAncestor(hasTestTag(tag))).assertExists()
        compose.onNode(hasText("Курс заказа: 10 ₽/¥") and hasAnyAncestor(hasTestTag(tag))).assertExists()
        compose.onNodeWithText("Тариф доставки: 55 ¥/кг").assertExists()
        compose.onAllNodesWithText("Комментарий к позиции: Примечание позиции").assertCountEquals(1)
        compose.onAllNodesWithText("Комментарий к заказу: Общий комментарий заказа").assertCountEquals(1)
        compose.onNodeWithText("Последние известные цены").assertDoesNotExist()
        capture("price-history.png")
        card.performTouchInput { click(center) }
        compose.onNodeWithText("История цен").assertExists()
        compose.onNodeWithText("Название заказа").assertDoesNotExist()
        org.junit.Assert.assertNull(openedOrder)
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Вес единицы: не указан"))
        compose.onAllNodesWithText("Вес единицы: не указан").onFirst().assertIsDisplayed()
    }

    @Test fun formingOrderActionsAreBlockedOnBothScreensUntilFormationFinishes() {
        orderId = runBlocking {
            repository.saveOrder(SaveOrderCommand(
                commandId = UUID.randomUUID(), date = LocalDate.parse("2026-11-11"), counterparty = longTitle,
                receivedPayment = BigDecimal.ZERO, costsConfirmed = false,
                lines = listOf(OrderLineDraft(productName = "Позиция", quantity = BigDecimal.ONE,
                    saleUnitPrice = BigDecimal("1000"), zeroSalePriceConfirmed = true)),
                costs = listOf(CostDraft(kind = CostKind.PURCHASE, amount = BigDecimal("500"),
                    date = LocalDate.parse("2026-11-11"))), manualDeliveryPrice = BigDecimal.ZERO,
            ))
        }
        showOrder = true
        showScreen(1f)
        val formingId = runBlocking { repository.observeOrder(orderId).first()!!.group.id }
        OrderAction.entries.forEach { action ->
            val node = compose.onNodeWithTag("order-4-$action", useUnmergedTree = true)
            if (action == OrderAction.RECEIVED) node.assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))
            else node.assertIsNotEnabled()
            node.assertIsOff()
            compose.onNodeWithTag("order-4-$action-square", useUnmergedTree = true).performTouchInput { click(center) }
            node.assertIsOff()
        }
        assertEquals(OrderFulfillment(), runBlocking { repository.observeOrder(orderId).first()!!.order.fulfillment })
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasContentDescription("Удалить заказ"))
        compose.onNodeWithContentDescription("Удалить заказ").assertIsEnabled()
        compose.onNodeWithContentDescription("Назад").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Группа №2 →").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Группа №2 →").performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Группа №2").fetchSemanticsNodes().isNotEmpty() }
        OrderAction.entries.forEach { action ->
            val node = compose.onNodeWithTag("order-4-$action", useUnmergedTree = true)
            if (action == OrderAction.RECEIVED) node.assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))
            else node.assertIsNotEnabled()
            node.assertIsOff()
            compose.onNodeWithTag("order-4-$action-square", useUnmergedTree = true).performTouchInput { click(center) }
        }
        assertEquals(OrderFulfillment(), runBlocking { repository.observeOrder(orderId).first()!!.order.fulfillment })
        compose.onNodeWithText("Завершить формирование").performScrollTo().performClick()
        compose.onNodeWithText("Завершить", useUnmergedTree = true).performClick()
        compose.waitUntil(10_000) { runBlocking { repository.observeGroup(formingId).first()!!.summary.group.state == GroupState.CALCULATING } }
        for (description in listOf("Получены деньги от Дениса", "Деньги за товар переданы посреднику", "Оплата товара подтверждена")) {
            clickAction(description, 4)
        }
        compose.onNodeWithTag("order-4-RECEIVED", useUnmergedTree = true)
            .assertIsOff().assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))
        updateReceiptThroughRepository(orderId, true)
        compose.waitUntil(10_000) { runBlocking { repository.observeGroup(formingId).first()!!.summary.group.state == GroupState.COMPLETED } }
        updateReceiptThroughRepository(orderId, false)
        compose.waitUntil(10_000) { runBlocking { repository.observeGroup(formingId).first()!!.summary.group.state == GroupState.IN_DELIVERY } }
    }

    @Test fun pencilEditsOnlyTheOpenedPositionAndUpdatesItsHistory() {
        showOrder = true
        showScreen(1f)
        val original = runBlocking { repository.observeOrder(orderId).first()!!.lines.single() }
        compose.onNodeWithText("Тестовая позиция").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Редактировать позицию").performClick()
        compose.onNodeWithContentDescription("Название товара").performTextReplacement("Тормоз ZT66")
        compose.onNodeWithContentDescription("ZIP-код").performScrollTo().performTextReplacement("ZIP-123")
        compose.onNodeWithContentDescription("Постоянная ссылка").performScrollTo()
            .performTextReplacement("https://example.org/123")
        compose.onNodeWithText("Сохранить правку").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("position-editor").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("Тормоз ZT66").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Редактировать позицию").assertIsDisplayed()
        compose.onNodeWithText("Готово").performClick()
        compose.onNodeWithText("Сохранить", useUnmergedTree = true).performClick()
        compose.waitUntil(10_000) {
            runBlocking { repository.observeOrder(orderId).first()!!.lines.single().articleSnapshot == "ZIP-123" }
        }
        val saved = runBlocking { repository.observeOrder(orderId).first()!! }
        val line = saved.lines.single()
        assertEquals(original.productId, line.productId)
        assertEquals(original.id, line.id)
        assertEquals("https://example.org/123", line.productUrl)
        val history = runBlocking { repository.observeProductHistory(line.productId).first()!! }
        assertEquals(1, history.lines.count { it.sourceLineId == original.id })
        val change = saved.history.first { it.changeType == "UPDATED" }
        org.junit.Assert.assertTrue(change.beforeJson!!.contains("Тестовая позиция"))
        org.junit.Assert.assertTrue(change.afterJson!!.contains("Тормоз ZT66"))
        org.junit.Assert.assertTrue(change.positionChanges().contains("Тестовая позиция → Тормоз ZT66"))
        assertEquals("Тестовая позиция", runBlocking {
            repository.observeOrder(orderIds[1]).first()!!.lines.single().productNameSnapshot
        })
    }

    @Test fun relinkNeedsConfirmationAndKeepsPositionFields() {
        val target = "Другой товар"
        val targetId = runBlocking {
            val id = repository.saveOrder(SaveOrderCommand(commandId = UUID.randomUUID(),
                date = LocalDate.parse("2026-11-12"), counterparty = "Поставщик", orderRate = BigDecimal.TEN,
                receivedPayment = BigDecimal.ZERO, costsConfirmed = false, costs = emptyList(),
                lines = listOf(OrderLineDraft(productName = target, quantity = BigDecimal.ONE,
                    saleUnitPrice = BigDecimal("800"), zeroSalePriceConfirmed = true,
                    purchaseUnitPrice = BigDecimal("300"), purchaseCurrency = Currency.CNY,
                    purchaseRate = BigDecimal.TEN, deliveryWeight = BigDecimal("42"), deliveryTariff = BigDecimal("25"),
                    deliveryPlanDate = LocalDate.parse("2026-11-12")))))
            repository.observeOrder(id).first()!!.lines.single().productId
        }
        fun current() = runBlocking { repository.observeOrder(orderId).first()!!.lines.single() }
        val original = current()
        showOrder = true
        showScreen(1f)
        compose.onNodeWithText("Тестовая позиция").performScrollTo().performClick()
        fun choose() {
            compose.onNodeWithText("Сменить товар в каталоге").performScrollTo().performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithText(target).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(target).performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Подтвердить смену").fetchSemanticsNodes().isNotEmpty() }
        }
        choose()
        compose.onNodeWithText("Отмена").performClick()
        assertEquals(original, current())
        choose()
        compose.onNodeWithText("Подтвердить смену").performClick()
        compose.waitUntil(10_000) { current().productId == targetId }
        val result = current()
        assertEquals(original.productNameSnapshot, result.productNameSnapshot)
        assertEquals(original.purchaseUnitPrice, result.purchaseUnitPrice)
        assertEquals(original.deliveryWeight, result.deliveryWeight)
        val event = runBlocking { repository.observeOrder(orderId).first()!!.history.first { it.changeType == "PRODUCT_RELINKED" } }
        org.junit.Assert.assertTrue(event.positionChanges().contains("Тестовая позиция → Другой товар"))
    }

    @Test fun lockedPositionAllowsSelectionAndCopy() {
        showOrder = true
        showScreen(1f)
        compose.onNodeWithText("Тестовая позиция").performScrollTo().performClick()
        val field = compose.onNodeWithContentDescription("Название товара").assertIsEnabled()
        field.performClick()
        field.performSemanticsAction(SemanticsActions.SetSelection) { it(0, 8, false) }
        field.performSemanticsAction(SemanticsActions.CopyText) { it() }
        assertEquals("Тестовая", clipboardText())
        field.assert(SemanticsMatcher.keyNotDefined(SemanticsActions.CutText))
    }

    @Test fun taobaoLinkCanBeCanonicalizedAndSavedFromPositionEditor() {
        showOrder = true
        newOrderPreview = true
        showScreen(1f)
        compose.onNodeWithText("Название заказа").performTextReplacement("Заказ Taobao UI")
        compose.onNodeWithText("Новая позиция").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Название товара").performTextReplacement("Товар \r\n  Taobao\n\nUI")
        compose.onNodeWithContentDescription("Название товара").assertTextEquals("Товар Taobao UI")
        compose.onNodeWithContentDescription("Денису, ₽/шт").performScrollTo().performTextReplacement("100")
        compose.onNodeWithContentDescription("Временная ссылка").performScrollTo().performTextReplacement(
            "https://item.taobao.com/item.htm?id=45184215152&spm=abc",
        )
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("https://item.taobao.com/item.htm?id=45184215152").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Готово").performClick()
        compose.onNodeWithText("Сохранить", useUnmergedTree = true).performClick()
        compose.waitUntil(10_000) {
            runBlocking { repository.observeOrders("", OrdersFilter.ALL, 50).first().any { it.order.counterparty == "Заказ Taobao UI" } }
        }
        val saved = runBlocking {
            val id = repository.observeOrders("", OrdersFilter.ALL, 50).first()
                .single { it.order.counterparty == "Заказ Taobao UI" }.order.id
            repository.observeOrder(id).first()!!
        }
        assertEquals("https://item.taobao.com/item.htm?id=45184215152&spm=abc", saved.lines.single().temporaryProductUrl)
        assertEquals("https://item.taobao.com/item.htm?id=45184215152", saved.lines.single().productUrl)
    }

    @Test fun positionEditorRevealsTheFocusedFieldAndKeepsTheHeaderStill() {
        configureKeyboardInsets()
        showOrder = true
        newOrderPreview = true
        showScreen(1f)
        compose.onNodeWithText("Новая позиция").performScrollTo().performClick()

        val name = compose.onNodeWithContentDescription("Название товара")
        val header = compose.onNodeWithText("Готово")
        val nameTop = name.fetchSemanticsNode().positionInRoot.y
        val headerTop = header.fetchSemanticsNode().positionInRoot.y
        name.performClick()
        waitForKeyboard()
        assertEquals(nameTop, name.fetchSemanticsNode().positionInRoot.y, 1f)
        val scroll = compose.onNodeWithTag("position-scroll")
        val purchase = compose.onNodeWithContentDescription("Закупка, ₽")
        scroll.swipePositionForm(up = true)
        waitForFieldAboveKeyboard(purchase)
        scroll.swipePositionForm(up = false)
        waitForFieldAboveKeyboard(name)
        androidx.test.espresso.Espresso.closeSoftKeyboard()
        compose.waitUntil(10_000) {
            compose.activity.window.decorView.rootWindowInsets?.isVisible(android.view.WindowInsets.Type.ime()) == false
        }

        purchase.performScrollTo()
        purchase.performClick()
        waitForKeyboard()
        waitForFieldAboveKeyboard(purchase)

        purchase.performTextReplacement("1050")
        purchase.assertTextContains("1050")
        header.assertIsDisplayed()
        assertEquals(headerTop, header.fetchSemanticsNode().positionInRoot.y, 1f)
        scroll.swipePositionForm(up = false)
        waitForFieldAboveKeyboard(name)
        header.assertIsDisplayed()
    }

    @Test fun savedGroupExpensesRemainReadableWithoutChangingTotals() {
        runBlocking {
            repository.saveGroupCosts(SaveGroupCostsCommand(
                groupId = groupId,
                costsConfirmed = true,
                costs = listOf(CostDraft(
                    kind = CostKind.COMMISSION,
                    amount = BigDecimal("125"),
                    date = LocalDate.parse("2026-11-11"),
                    comment = "Ранее учтённая комиссия",
                )),
            ))
        }

        showScreen(1f)
        val list = compose.onNode(hasScrollToIndexAction())
        list.performScrollToNode(hasText("Ранее внесённые расходы"))
        compose.onNodeWithText("Ранее внесённые расходы").performClick()
        list.performScrollToNode(hasText("Ранее учтённая комиссия"))
        compose.onNodeWithText("Комиссия · 125 ₽").assertIsDisplayed()
        compose.onNodeWithText("Ранее учтённая комиссия").assertIsDisplayed()
        compose.onNodeWithText("Добавить расход").assertDoesNotExist()
        compose.onNodeWithText("Сохранить расходы группы").assertDoesNotExist()
        list.performScrollToIndex(0)
        assertEquals("270 000 ₽", summaryText("К"))
        assertEquals("270 000 ₽", summaryText("∆"))
    }

    private fun waitForKeyboard() {
        compose.waitUntil(timeoutMillis = 10_000) { keyboardHasSettled() }
        compose.waitForIdle()
    }

    private fun configureKeyboardInsets() {
        compose.runOnUiThread {
            val window = compose.activity.window
            androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
            window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
    }

    private fun SemanticsNodeInteraction.swipePositionForm(up: Boolean) = performTouchInput {
        // Drag from the edge of the form so text-selection handles cannot consume the gesture.
        val nearTop = Offset(x = 4f, y = top + 8f)
        val nearBottom = Offset(x = 4f, y = bottom - 8f)
        if (up) swipe(nearBottom, nearTop, durationMillis = 400)
        else swipe(nearTop, nearBottom, durationMillis = 400)
    }

    private fun waitForFieldAboveKeyboard(field: SemanticsNodeInteraction) {
        val decor = compose.activity.window.decorView
        fun keyboardTop(): Int {
            val inset = decor.rootWindowInsets?.getInsets(android.view.WindowInsets.Type.ime())?.bottom ?: 0
            return decor.height - inset
        }
        try {
            compose.waitUntil(timeoutMillis = 10_000) {
                val node = field.fetchSemanticsNode()
                keyboardTop() < decor.height && node.boundsInRoot.height >= node.size.height - 1f &&
                    node.boundsInWindow.bottom <= keyboardTop() + 1f
            }
        } catch (timeout: ComposeTimeoutException) {
            val node = field.fetchSemanticsNode()
            val scroll = compose.onAllNodesWithTag("position-scroll").fetchSemanticsNodes().singleOrNull()
            val range = scroll?.config?.takeIf { it.contains(SemanticsProperties.VerticalScrollAxisRange) }
                ?.get(SemanticsProperties.VerticalScrollAxisRange)
            throw AssertionError(
                "Field bounds=${node.boundsInWindow}, size=${node.size}, keyboard top=${keyboardTop()}, " +
                    "scroll viewport=${scroll?.boundsInWindow}, position=${range?.value?.invoke()}/${range?.maxValue?.invoke()}",
                timeout,
            )
        }
    }

    @Test fun newOrderCannotSetMarksBeforeItsFirstSave() {
        showOrder = true
        newOrderPreview = true
        showScreen(1f)
        for (action in listOf(OrderAction.WITHDRAWN, OrderAction.TRANSFERRED)) {
            compose.onNodeWithTag("order-new-$action-square", useUnmergedTree = true).performTouchInput { click(center) }
            compose.onNodeWithTag("order-new-$action", useUnmergedTree = true).assertIsNotEnabled().assertIsOff()
        }
        compose.onNodeWithText("Название заказа").performTextReplacement("Заказ с отметками")
        compose.onNodeWithText("Курс, ₽/¥").performTextReplacement("10")
        compose.onNodeWithText("Новая позиция").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Название товара").performTextReplacement("Товар с отметками")
        compose.onNodeWithContentDescription("Денису, ₽/шт").performScrollTo().performTextReplacement("100")
        compose.onNodeWithContentDescription("Вес, кг").performScrollTo().performTextReplacement("0.2")
        compose.onNodeWithContentDescription("Тариф, ¥/кг").performTextReplacement("55")
        val positionComment = compose.onNodeWithContentDescription("Комментарий к позиции")
        positionComment.performScrollTo().performTextReplacement("Сверить маркировку\nОтдельная упаковка")
        androidx.test.espresso.Espresso.closeSoftKeyboard()
        compose.onNodeWithContentDescription("Название товара").performScrollTo()
        captureSheet("position-editor.png")
        compose.onNodeWithText("Готово").performClick()
        compose.onNodeWithText("Сохранить", useUnmergedTree = true).performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Заказ с отметками").fetchSemanticsNodes().isNotEmpty() }
        val saved = runBlocking { repository.observeOrders("", OrdersFilter.ALL, 50).first().single { it.order.counterparty == "Заказ с отметками" } }
        assertEquals(OrderFulfillment(), saved.order.fulfillment)
        assertEquals(GroupState.FORMING, saved.groupState)
        assertEquals("Сверить маркировку\nОтдельная упаковка", runBlocking {
            repository.observeOrder(saved.order.id).first()!!.lines.single().comment
        })
    }

    @Test fun catalogUsesLatestOrderFieldsAndKeepsEnteredQuantity() {
        val product = "Каталожный контактор"
        val lastOrder = SaveOrderCommand(
            commandId = UUID.randomUUID(),
            date = LocalDate.parse("2026-11-20"),
            counterparty = "Прежний заказ для каталога",
            receivedPayment = BigDecimal.ZERO,
            costsConfirmed = false,
            orderRate = BigDecimal("12"),
            lines = listOf(OrderLineDraft(
                productName = product, article = "ZIP-448", quantity = BigDecimal("23"),
                saleUnitPrice = BigDecimal("1850"), purchaseUnitPrice = BigDecimal("75"),
                purchaseCurrency = Currency.CNY, purchaseRate = BigDecimal("12"),
                productUrl = "https://item.taobao.com/item.htm?id=45184215152",
                temporaryProductUrl = "https://e.tb.cn/fixture",
                deliveryWeight = BigDecimal("0.25"), deliveryTariff = BigDecimal("40"),
                deliveryPlanDate = LocalDate.parse("2026-11-20"),
                actualWeight = BigDecimal("0.3"),
            )),
            costs = emptyList(),
        )
        runBlocking {
            val id = repository.saveOrder(lastOrder)
            val line = repository.observeOrder(id).first()!!.lines.single()
            repository.saveOrder(lastOrder.copy(
                commandId = UUID.randomUUID(), date = LocalDate.parse("2026-11-09"),
                counterparty = "Заказ, введённый позже задним числом",
                lines = listOf(lastOrder.lines.single().copy(productId = line.productId, saleUnitPrice = BigDecimal("9999"))),
            ))
        }

        showOrder = true
        newOrderPreview = true
        showScreen(1f)
        compose.onNodeWithText("Название заказа").performTextReplacement("Новый заказ из каталога")
        compose.onNodeWithText("Курс, ₽/¥").performTextReplacement("13")
        compose.onNodeWithText("Новая позиция").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Количество").performScrollTo().performTextReplacement("7")
        val note = compose.onNodeWithContentDescription("Комментарий к позиции")
        note.performScrollTo().performTextReplacement("Проверить упаковку")
        androidx.test.espresso.Espresso.closeSoftKeyboard()
        compose.onNodeWithText("Из каталога").performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText(product).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(product).performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Каталог товаров").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithContentDescription("Количество").performScrollTo().assertTextContains("7")
        note.performScrollTo().assertTextContains("Проверить упаковку\n\nПрошлый заказ от 20.11.2026: Прежний заказ для каталога")
        compose.onNodeWithText("Готово").performClick()
        compose.onNodeWithText("Сохранить", useUnmergedTree = true).performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Новый заказ из каталога").fetchSemanticsNodes().isNotEmpty() }
        val saved = runBlocking {
            val summary = repository.observeOrders("Новый заказ из каталога", OrdersFilter.ALL, 50).first().single()
            repository.observeOrder(summary.order.id).first()!!
        }
        val selected = saved.lines.single()
        val expected = lastOrder.lines.single()
        assertEquals(expected.article, selected.articleSnapshot)
        assertEquals(expected.saleUnitPrice?.let(Money::fromRubles), selected.saleUnitPrice)
        assertEquals(expected.purchaseUnitPrice, selected.purchaseUnitPrice)
        assertEquals(expected.purchaseCurrency, selected.purchaseCurrency)
        assertEquals(expected.productUrl, selected.productUrl)
        assertEquals(expected.temporaryProductUrl, selected.temporaryProductUrl)
        assertEquals(expected.deliveryWeight, selected.deliveryWeight)
        assertEquals(expected.deliveryTariff, selected.deliveryTariff)
        assertEquals(expected.actualWeight, selected.actualWeight)
        assertEquals(BigDecimal("7"), selected.quantity)
        assertEquals(BigDecimal("13"), saved.order.orderRate)
    }

    @Test fun approvedFormulaAndMissingPurchaseAreConsistentInOrderAndGroup() {
        val command = SaveOrderCommand(commandId = UUID.randomUUID(), date = LocalDate.parse("2026-11-11"),
            counterparty = longTitle, receivedPayment = BigDecimal.ZERO, costsConfirmed = false,
            lines = listOf(OrderLineDraft(productName = "Контактор", quantity = BigDecimal.ONE,
                saleUnitPrice = BigDecimal("13000"), zeroSalePriceConfirmed = true)),
            costs = listOf(CostDraft(kind = CostKind.PURCHASE, amount = BigDecimal("8000"), date = LocalDate.parse("2026-11-11"))),
            manualDeliveryPrice = BigDecimal("200"))
        orderId = runBlocking { repository.saveOrder(command) }
        showOrder = true
        showScreen(1f)
        scrollToEditorField("Итого")
        compose.onNodeWithTag("order-total-1").assertTextEquals(Money(1280000).format())
        compose.onNodeWithTag("order-total-2").assertTextEquals(Money(800000).format())
        compose.onNodeWithTag("order-total-3").assertTextEquals(Money(480000).format())
        capture("formula-order.png")
        compose.onNodeWithContentDescription("Назад").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Группа №2 →").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Группа №2 →").performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("group-total-Д").fetchSemanticsNodes().isNotEmpty() }
        assertEquals("12 800 ₽", summaryText("Д"))
        assertEquals("8 000 ₽", summaryText("К"))
        assertEquals("4 800 ₽", summaryText("∆"))
        capture("formula-group.png")
        runBlocking {
            val line = repository.observeOrder(orderId).first()!!.lines.single()
            repository.saveOrder(command.copy(commandId = UUID.randomUUID(), orderId = orderId, costs = emptyList(),
                lines = listOf(command.lines.single().copy(id = line.id, productId = line.productId))))
        }
        compose.waitUntil(10_000) { summaryText("К") == "—" && summaryText("∆") == "—" }
        assertEquals("12 800 ₽", summaryText("Д"))
    }

    private fun scrollToEditorField(text: String) {
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(if (text == "order-actions") hasTestTag(text) else hasText(text))
    }

    private fun actionNode(action: OrderAction) = compose.onNodeWithTag("order-1-$action", useUnmergedTree = true)

    private fun waitAction(action: OrderAction, checked: Boolean) {
        compose.waitUntil(10_000) {
            runBlocking {
                val progress = repository.observeOrder(orderId).first()!!.order.fulfillment
                when (action) {
                    OrderAction.WITHDRAWN -> progress.withdrawn
                    OrderAction.TRANSFERRED -> progress.transferred
                    OrderAction.PAID -> progress.paid
                    OrderAction.RECEIVED -> progress.received
                } == checked
            } && actionNode(action).fetchSemanticsNode().config[SemanticsProperties.ToggleableState] ==
                androidx.compose.ui.state.ToggleableState(checked)
        }
    }

    @Test fun largerFontKeepsTableAndActionsWithinScreen() {
        showScreen(1.3f, 320f)
        capture("group-large-font.png")
        assertFiveColumnActions()
        assertLongTitleAndValuesFit()
    }

    @Test fun phoneWidthKeepsFiveColumnsAndFullLongTitle() {
        showScreen(1.3f, 393f)
        compose.onNodeWithText("Действия").assertIsDisplayed()
        capture("group-inline-large-font.png")
        assertFiveColumnActions()
        assertLongTitleAndValuesFit()
    }

    private fun assertFiveColumnActions() {
        compose.onNodeWithText("Действия").assertIsDisplayed()
        val root = compose.onNodeWithTag("group-screen").fetchSemanticsNode().boundsInRoot
        val profit = compose.onNodeWithContentDescription("Прибыль: 120\u00a0000").fetchSemanticsNode().boundsInRoot
        val squares = OrderAction.entries.map { action ->
            val tag = "order-1-$action"
            val square = compose.onNodeWithTag("$tag-square", useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val caption = compose.onNodeWithTag("$tag-caption", useUnmergedTree = true).assertIsDisplayed()
            val bounds = caption.fetchSemanticsNode().boundsInRoot
            org.junit.Assert.assertTrue(bounds.top >= square.bottom)
            org.junit.Assert.assertTrue(bounds.right <= root.right && bounds.left >= profit.right)
            val layout = mutableListOf<TextLayoutResult>()
            caption.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layout) }
            assertEquals(1, layout.single().lineCount)
            val result = layout.single()
            org.junit.Assert.assertFalse("$tag: bounds=$bounds size=${result.size}, widthOverflow=${result.didOverflowWidth}, heightOverflow=${result.didOverflowHeight}, paragraph=${result.multiParagraph.width}x${result.multiParagraph.height}, intrinsic=${result.multiParagraph.maxIntrinsicWidth}, style=${result.layoutInput.style}", result.hasVisualOverflow)
            org.junit.Assert.assertTrue(square.left >= profit.right)
            square
        }
        val (firstRow, secondRow) = squares.chunked(2)
        for ((left, right) in listOf(firstRow, secondRow)) {
            org.junit.Assert.assertTrue(left.right < right.left)
            org.junit.Assert.assertEquals(left.top, right.top, 1f)
        }
        for ((top, bottom) in firstRow.zip(secondRow)) {
            org.junit.Assert.assertTrue(top.bottom < bottom.top)
            org.junit.Assert.assertEquals(top.left, bottom.left, 1f)
        }
    }

    private fun assertLongTitleAndValuesFit() {
        val root = compose.onNodeWithTag("group-screen").fetchSemanticsNode().boundsInRoot
        val title = compose.onNodeWithText(longTitle).assertIsDisplayed()
        val layouts = mutableListOf<TextLayoutResult>()
        title.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        org.junit.Assert.assertTrue(layouts.single().lineCount > 1)
        org.junit.Assert.assertFalse((0 until layouts.single().lineCount).any { layouts.single().isLineEllipsized(it) })
        for (description in listOf("Доход: 240 000", "Расход: 120 000", "Прибыль: 120 000")) {
            val exact = description.replace(' ', '\u00a0').replace(":\u00a0", ": ")
            val node = compose.onNodeWithContentDescription(exact).assertIsDisplayed()
            val bounds = node.fetchSemanticsNode().boundsInRoot
            org.junit.Assert.assertTrue(bounds.right <= root.right + 1 && bounds.left >= root.left)
            org.junit.Assert.assertTrue(title.fetchSemanticsNode().boundsInRoot.right <= bounds.left + 1)
            val values = mutableListOf<TextLayoutResult>()
            node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(values) }
            assertEquals(1, values.single().lineCount)
            org.junit.Assert.assertFalse(values.single().hasVisualOverflow)
        }
    }

    private fun summaryText(label: String): String = compose.onNodeWithTag("group-total-$label")
        .fetchSemanticsNode().config[SemanticsProperties.Text].joinToString("") { it.text }
        .replace('\u00a0', ' ').replace('\u202f', ' ')

    @OptIn(ExperimentalLayoutApi::class)
    private fun showScreen(fontScale: Float, width: Float = 393f) {
        compose.setContent {
            val density = LocalDensity.current
            val ime = WindowInsets.ime
            val target = WindowInsets.imeAnimationTarget
            SideEffect {
                keyboardHasSettled = {
                    val bottom = ime.getBottom(density)
                    bottom > 0 && bottom == target.getBottom(density)
                }
            }
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val viewportDensity = density.density * minOf(maxWidth.value / width, 1f)
                CompositionLocalProvider(LocalDensity provides Density(viewportDensity, fontScale)) {
                    OrdersTheme {
                        Box(Modifier.width(width.dp).testTag("group-screen")) {
                            if (openedProduct != null) ProductDetailScreen(repository, openedProduct!!,
                                onBack = { openedProduct = null })
                            else if (showReceipt && !showOrder) ReceiptScreen(repository, onOpenOrder = { openedOrder = it; orderId = it; showOrder = true })
                            else if (showControl && !showOrder) {
                                val controlled by remember { repository.observeActiveProblemOrderIds() }.collectAsState(initial = emptySet())
                                MainScreenScaffold(3, onSelectTab = {}, onSettings = {}, activeProblemCount = controlled.size) {
                                    OrderControlScreen(repository, onOpenOrder = { openedOrder = it; orderId = it; showOrder = true })
                                }
                            }
                            else if (showPrices) PricesScreen(repository, onOpenProduct = { openedProduct = it })
                            else if (showOrder) OrderEditorScreen(repository, ApplicationProvider.getApplicationContext<OrdersApplication>().settings, if (newOrderPreview) null else orderId, onBack = { showOrder = false; showOrders = true })
                            else if (showOrders) MainScreenScaffold(previewTab, onSelectTab = { previewTab = it }, onSettings = {}) {
                                OrdersScreen(repository,
                                    onOpenOrder = { openedOrder = it; showOrders = false; showOrder = true }, onNewOrder = {},
                                    onOpenGroup = { openedGroup = it; groupId = it; showOrders = false })
                            }
                            else if (showGroups) GroupsScreen(repository, onOpenGroup = {})
                            else GroupDetailScreen(repository, groupId, onBack = { showOrders = true }, onOpenOrder = { openedOrder = it })
                        }
                    }
                }
            }
        }
        try {
            compose.waitUntil(10_000) {
                if (newOrderPreview && showOrder) compose.onAllNodesWithTag("order-new-WITHDRAWN", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
                else if (showReceipt) compose.onAllNodesWithTag("receipt-list").fetchSemanticsNodes().isNotEmpty()
                else if (showPrices) compose.onAllNodesWithText("Тестовая позиция").fetchSemanticsNodes().isNotEmpty()
                else if (showOrders) compose.onAllNodesWithTag("order-card-3").fetchSemanticsNodes().isNotEmpty()
                else compose.onAllNodesWithText(longTitle).fetchSemanticsNodes().isNotEmpty()
            }
        } catch (error: ComposeTimeoutException) {
            compose.onRoot().printToLog("GroupScreenTest")
            runCatching { capture("group-timeout.png") }
            throw error
        }
    }

    private fun captureSheet(name: String) = saveImage(name, compose.onNodeWithTag("position-editor").captureToImage().asAndroidBitmap())

    private fun capture(name: String) = saveImage(name, compose.onNodeWithTag("group-screen").captureToImage().asAndroidBitmap())

    private fun saveImage(name: String, image: android.graphics.Bitmap) {
        val context: Context = ApplicationProvider.getApplicationContext()
        // AGP uninstalls the target after connected tests. Test images must outlive it.
        val output = if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/OrdersTest")
            }
            val uri = checkNotNull(context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
            checkNotNull(context.contentResolver.openOutputStream(uri))
        } else File(context.filesDir, name).outputStream()
        output.use {
            check(image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    private fun updateReceiptThroughRepository(id: UUID, complete: Boolean) = runBlocking {
        repository.observeReceiptPositions(id).first().forEach { position ->
            val target = if (complete) position.progress.receivedAll() else position.progress.withReceived(BigDecimal.ZERO)
            repository.setLineReceipt(position.id, position.progress, target)
        }
    }

    private fun clickAction(description: String, orderNumber: Int = 1) {
        val node = compose.onNodeWithContentDescription("Заказ №$orderNumber: $description")
        compose.waitUntil(10_000) { !node.fetchSemanticsNode().config.contains(SemanticsProperties.Disabled) }
        node.performScrollTo()
        val action = when (description) {
            "Получены деньги от Дениса" -> OrderAction.WITHDRAWN
            "Деньги за товар переданы посреднику" -> OrderAction.TRANSFERRED
            "Оплата товара подтверждена" -> OrderAction.PAID
            else -> error("Only financial actions are interactive in orders and groups")
        }
        compose.onNodeWithTag("order-$orderNumber-$action-square", useUnmergedTree = true).performTouchInput { click(center) }
    }
}

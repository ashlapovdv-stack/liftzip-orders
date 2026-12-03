package ru.liftzip.orders.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import ru.liftzip.orders.data.database.OrdersDatabase
import ru.liftzip.orders.data.repository.RoomOrdersRepository
import ru.liftzip.orders.domain.calculation.ReceiptCalculator
import ru.liftzip.orders.domain.model.*
import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class OrderFulfillmentTest {
    private lateinit var database: OrdersDatabase
    private lateinit var repository: RoomOrdersRepository

    @Before fun setUp() = runBlocking {
        database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), OrdersDatabase::class.java).build()
        repository = RoomOrdersRepository(database)
        repository.initialize()
    }
    @After fun tearDown() { database.close() }

    @Test fun allActionsOnEveryOrderCompleteGroupAndUncheckingReopensIt() = runBlocking {
        val first = repository.saveOrder(command())
        val second = repository.saveOrder(command())
        val group = repository.observeOrder(first).first()!!.group
        repository.finishGroup(FinishGroupCommand(UUID.randomUUID(), group.id))
        for (action in OrderAction.entries) repository.setOrderAction(first, action, true)
        assertEquals(GroupState.CALCULATING, repository.observeOrder(first).first()!!.group.state)
        repository.setOrderAction(second, OrderAction.RECEIVED, true)
        repository.setOrderAction(second, OrderAction.TRANSFERRED, true)
        assertEquals(GroupState.CALCULATING, repository.observeOrder(second).first()!!.group.state)
        repository.setOrderAction(second, OrderAction.WITHDRAWN, true)
        assertEquals(GroupState.AWAITING_PAYMENT, repository.observeOrder(first).first()!!.group.state)
        repository.setOrderAction(second, OrderAction.PAID, true)
        assertEquals(GroupState.COMPLETED, repository.observeOrder(first).first()!!.group.state)
        assertEquals(1, repository.observeGroups().first().count { it.group.state == GroupState.FORMING })
        repository.setOrderAction(first, OrderAction.PAID, false)
        assertEquals(GroupState.AWAITING_PAYMENT, repository.observeOrder(first).first()!!.group.state)
        assertTrue(repository.observeOrder(first).first()!!.order.fulfillment.received)
        repository.setOrderAction(first, OrderAction.TRANSFERRED, false)
        val reopened = repository.observeOrder(first).first()!!
        assertEquals(GroupState.CALCULATING, reopened.group.state)
        assertTrue(reopened.order.fulfillment.withdrawn)
        assertFalse(reopened.order.fulfillment.transferred)
        assertTrue(reopened.order.fulfillment.received)
    }

    @Test fun repeatedCheckIsIdempotentAndEditorSavePreservesFlagsAndMoney() = runBlocking {
        val original = command().copy(orderRate = BigDecimal("13.25"))
        val id = repository.saveOrder(original)
        val group = repository.observeOrder(id).first()!!.group
        repository.finishGroup(FinishGroupCommand(UUID.randomUUID(), group.id))
        repository.setOrderAction(id, OrderAction.WITHDRAWN, true)
        repository.setOrderAction(id, OrderAction.PAID, true)
        val checked = repository.observeOrder(id).first()!!
        repository.setOrderAction(id, OrderAction.PAID, true)
        val repeated = repository.observeOrder(id).first()!!
        assertEquals(checked.order.revision, repeated.order.revision)
        assertEquals(checked.history.size, repeated.history.size)
        val line = repeated.lines.single()
        repository.saveOrder(original.copy(
            commandId = UUID.randomUUID(), orderId = id, comment = "Уточнение",
            lines = listOf(original.lines.single().copy(id = line.id, productId = line.productId)),
        ))
        val saved = repository.observeOrder(id).first()!!
        assertTrue(saved.order.fulfillment.withdrawn)
        assertTrue(saved.order.fulfillment.paid)
        assertFalse(saved.order.fulfillment.transferred)
        assertEquals(Money(10000), saved.order.receivedPayment)
        assertEquals(checked.lines, saved.lines.map { it.copy(updatedAt = checked.lines.single().updatedAt, revision = checked.lines.single().revision) })
        assertEquals(0, saved.order.orderRate!!.compareTo(BigDecimal("13.25")))
    }

    @Test fun formingGroupRejectsAllActionsUntilFormationFinishes() = runBlocking {
        val id = repository.saveOrder(command())
        val before = repository.observeOrder(id).first()!!
        OrderAction.entries.forEach { action ->
            for (checked in listOf(true, false)) {
                var rejected = false
                try { repository.setOrderAction(id, action, checked) }
                catch (_: DomainValidationException) { rejected = true }
                assertTrue(rejected)
            }
        }
        val blocked = repository.observeOrder(id).first()!!
        assertEquals(before.order, blocked.order)
        assertEquals(before.history, blocked.history)
        assertEquals(GroupState.FORMING, blocked.group.state)
        val finish = FinishGroupCommand(UUID.randomUUID(), before.group.id)
        val result = repository.finishGroup(finish)
        assertEquals(GroupState.CALCULATING, repository.observeOrder(id).first()!!.group.state)
        OrderAction.entries.forEach { repository.setOrderAction(id, it, true) }
        assertEquals(GroupState.COMPLETED, repository.observeOrder(id).first()!!.group.state)
        assertEquals(result.nextGroupId, repository.finishGroup(finish).nextGroupId)
        repository.setOrderAction(id, OrderAction.RECEIVED, false)
        assertEquals(GroupState.IN_DELIVERY, repository.observeOrder(id).first()!!.group.state)

        val dao = database.ordersDao()
        val previous = dao.getGroup(before.group.id.toString())!!
        dao.updateGroup(previous.copy(state = GroupState.CALCULATING.name))
        repository.initialize()

        val reopened = repository.observeOrder(id).first()!!
        assertEquals(GroupState.IN_DELIVERY, reopened.group.state)
        assertEquals(OrderFulfillment(withdrawn = true, transferred = true, paid = true), reopened.order.fulfillment)
        assertEquals(GroupState.IN_DELIVERY, repository.observeGroups().first()
            .single { it.group.id == before.group.id }.group.state)
    }

    @Test fun partialReceiptsAcrossOrdersAndCorrectionsDriveFulfillment() = runBlocking {
        val order = command().let { it.copy(orderRate = BigDecimal("13"), lines = listOf(
            it.lines.single().copy(quantity = BigDecimal("5"), images = listOf(byteArrayOf(1, 2, 3)),
                deliveryWeight = BigDecimal("0.2"), deliveryTariff = BigDecimal("50"), deliveryPlanDate = it.date),
            it.lines.single().copy(productName = "Вторая позиция", quantity = BigDecimal("2"),
                deliveryWeight = BigDecimal("0.5"), deliveryTariff = BigDecimal("20"), deliveryPlanDate = it.date),
        )) }
        val first = repository.saveOrder(order)
        val another = repository.saveOrder(command())
        val initial = repository.observeOrder(first).first()!!
        val originalLine = initial.lines.first { it.productNameSnapshot == "Товар" }
        assertTrue(repository.observeReceiptPositions().first().isEmpty())
        val attempt = runCatching { repository.setLineReceipt(originalLine.id, originalLine.receipt, originalLine.receipt.receive(BigDecimal.ONE)) }
        assertTrue(attempt.exceptionOrNull() is DomainValidationException)
        repository.finishGroup(FinishGroupCommand(UUID.randomUUID(), initial.group.id))
        // The receipt list remains available for all formed orders; transit totals follow each order's stage.
        assertEquals(3, repository.observeReceiptPositions().first().size)
        assertEquals(0, ReceiptCalculator.summarize(repository.observeReceiptPositions().first()).positionCount)
        for (action in listOf(OrderAction.WITHDRAWN, OrderAction.TRANSFERRED, OrderAction.PAID)) repository.setOrderAction(first, action, true)
        assertEquals(GroupState.CALCULATING, repository.observeOrder(first).first()!!.group.state)
        val inTransit = ReceiptCalculator.summarize(repository.observeReceiptPositions().first())
        assertEquals(2, inTransit.positionCount)
        assertEquals(BigDecimal("7"), inTransit.knownQuantity)
        assertEquals(BigDecimal("910.00"), inTransit.knownDeliveryRubles)
        assertEquals(0, inTransit.unknownDeliveryCount)
        repository.setOrderAction(another, OrderAction.WITHDRAWN, true)
        repository.setOrderAction(another, OrderAction.TRANSFERRED, true)
        assertEquals(2, ReceiptCalculator.summarize(repository.observeReceiptPositions().first()).positionCount)
        repository.setOrderAction(another, OrderAction.PAID, true)
        val rows = repository.observeReceiptPositions().first()
        assertEquals(3, rows.size)
        val beforeSummary = ReceiptCalculator.summarize(rows)
        assertEquals(BigDecimal("8"), beforeSummary.knownQuantity)
        assertEquals(BigDecimal("910.00"), beforeSummary.knownDeliveryRubles)
        assertEquals(1, beforeSummary.unknownDeliveryCount)
        val row = rows.single { it.id == originalLine.id }
        assertArrayEquals(byteArrayOf(1, 2, 3), repository.receiptImage(row.imageId!!))
        val partial = row.progress.receive(BigDecimal("2"))
        repository.setLineReceipt(row.id, row.progress, partial)
        val partialSummary = ReceiptCalculator.summarize(repository.observeReceiptPositions().first())
        assertEquals(BigDecimal("6"), partialSummary.knownQuantity)
        assertEquals(BigDecimal("650.00"), partialSummary.knownDeliveryRubles)
        repository.setOrderAction(first, OrderAction.PAID, false)
        val afterUncheck = ReceiptCalculator.summarize(repository.observeReceiptPositions().first())
        assertEquals(1, afterUncheck.positionCount)
        assertEquals(BigDecimal.ONE, afterUncheck.knownQuantity)
        repository.setOrderAction(first, OrderAction.PAID, true)
        assertEquals(partialSummary, ReceiptCalculator.summarize(repository.observeReceiptPositions().first()))
        val received = repository.observeOrder(first).first()!!
        assertFalse(received.order.fulfillment.received)
        assertEquals(GroupState.IN_DELIVERY, received.group.state)
        assertEquals(ReceiptState.PARTIAL, repository.observeGroup(initial.group.id).first()!!.orders.single { it.order.id == first }.receiptState)
        assertEquals(0, partial.received!!.compareTo(received.lines.first { it.id == row.id }.receivedQuantity))
        repository.setLineReceipt(row.id, row.progress, partial)
        assertEquals(received.order.revision, repository.observeOrder(first).first()!!.order.revision)
        val stale = runCatching { repository.setLineReceipt(row.id, row.progress, row.progress.receive(BigDecimal.ONE)) }
        assertTrue(stale.exceptionOrNull() is DomainValidationException)
        val savedDrafts = order.lines.map { draft ->
            val line = received.lines.first { it.productNameSnapshot == draft.productName }
            draft.copy(id = line.id, productId = line.productId)
        }
        repository.saveOrder(order.copy(commandId = UUID.randomUUID(), orderId = first, comment = "Уточнение", lines = savedDrafts))
        assertTrue(repository.observeOrder(first).first()!!.lines.first { it.id == row.id }.receipt.sameValues(partial))
        repository.setLineReceipt(row.id, partial, partial.receive(BigDecimal("3")))
        val remainder = repository.observeReceiptPositions(first).first().single { it.id != row.id }
        assertFalse(repository.observeOrder(first).first()!!.order.fulfillment.received)
        repository.setLineReceipt(remainder.id, remainder.progress, remainder.progress.receivedAll())
        assertTrue(repository.observeOrder(first).first()!!.order.fulfillment.received)
        assertEquals(GroupState.IN_DELIVERY, repository.observeOrder(another).first()!!.group.state)
        repository.setOrderAction(another, OrderAction.RECEIVED, true)
        assertEquals(GroupState.COMPLETED, repository.observeOrder(first).first()!!.group.state)
        assertEquals(0, ReceiptCalculator.summarize(repository.observeReceiptPositions().first()).positionCount)
        val complete = repository.observeReceiptPositions(first).first().single { it.id == row.id }.progress
        repository.setLineReceipt(row.id, complete, complete.withReceived(BigDecimal.ONE))
        val correctedSummary = ReceiptCalculator.summarize(repository.observeReceiptPositions().first())
        assertEquals(BigDecimal("4"), correctedSummary.knownQuantity)
        assertEquals(BigDecimal("520.00"), correctedSummary.knownDeliveryRubles)
        assertEquals(0, correctedSummary.unknownDeliveryCount)
        assertEquals(GroupState.IN_DELIVERY, repository.observeOrder(first).first()!!.group.state)
        assertFalse(repository.observeOrder(first).first()!!.order.fulfillment.received)
        assertTrue(repository.observeOrder(another).first()!!.order.fulfillment.received)
    }

    private fun command() = SaveOrderCommand(
        commandId = UUID.randomUUID(), date = LocalDate.parse("2026-11-11"), counterparty = "Тест",
        receivedPayment = BigDecimal("100"), costsConfirmed = false,
        lines = listOf(OrderLineDraft(productName = "Товар", quantity = BigDecimal.ONE,
            saleUnitPrice = BigDecimal("100"), zeroSalePriceConfirmed = true)), costs = emptyList(),
    )
}

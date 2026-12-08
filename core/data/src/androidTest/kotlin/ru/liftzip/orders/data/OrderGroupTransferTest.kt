package ru.liftzip.orders.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import ru.liftzip.orders.data.database.OrdersDatabase
import ru.liftzip.orders.data.repository.RoomOrdersRepository
import ru.liftzip.orders.domain.model.*
import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class OrderGroupTransferTest {
    private lateinit var database: OrdersDatabase
    private lateinit var repository: RoomOrdersRepository

    @Before fun setUp() = runBlocking {
        database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), OrdersDatabase::class.java).build()
        repository = RoomOrdersRepository(database)
        repository.initialize()
    }

    @After fun tearDown() { database.close() }

    @Test fun partialOrderCanMoveToFormingGroupAndStayInReceiptWithItsData() = runBlocking {
        val complete = repository.saveOrder(command("Готовый"))
        val pending = repository.saveOrder(command("Ожидается"))
        val source = repository.observeOrder(complete).first()!!.group.id
        val destination = repository.finishGroup(FinishGroupCommand(UUID.randomUUID(), source)).nextGroupId
        val newOrder = repository.saveOrder(command("Новый"))
        OrderAction.entries.forEach { repository.setOrderAction(complete, it, true) }
        listOf(OrderAction.WITHDRAWN, OrderAction.TRANSFERRED, OrderAction.PAID).forEach { repository.setOrderAction(pending, it, true) }
        val line = repository.observeOrder(pending).first()!!.lines.single()
        repository.setLineReceipt(line.id, line.receipt, line.receipt.withReceived(BigDecimal.ONE))
        repository.saveOrderProblem(pending, UUID.randomUUID(), null, "Недостача", "Ожидаем остаток")
        val before = repository.observeOrder(pending).first()!!

        val moved = repository.transferOrders(source, setOf(pending), destination)
        assertEquals(destination, moved.id)
        val previousGroup = repository.observeGroup(source).first()!!
        assertEquals(GroupState.COMPLETED, previousGroup.summary.group.state)
        assertEquals(listOf(complete), previousGroup.orders.map { it.order.id })
        assertEquals(Money(19000), previousGroup.summary.income)
        assertEquals(Money(6000), previousGroup.summary.purchaseCost)
        assertEquals(Money(13000), previousGroup.summary.profit)
        val nextGroup = repository.observeGroup(destination).first()!!
        assertEquals(GroupState.FORMING, nextGroup.summary.group.state)
        assertEquals(setOf(newOrder, pending), nextGroup.orders.map { it.order.id }.toSet())
        assertEquals(Money(38000), nextGroup.summary.income)
        assertEquals(Money(12000), nextGroup.summary.purchaseCost)
        assertEquals(Money(26000), nextGroup.summary.profit)

        val after = repository.observeOrder(pending).first()!!
        assertEquals(before.order.copy(groupId = destination, carriedForward = true,
            revision = after.order.revision, updatedAt = after.order.updatedAt), after.order)
        assertEquals(before.costs, after.costs)
        assertEquals(before.lines.single().id, after.lines.single().id)
        assertEquals(before.lines.single().receipt, after.lines.single().receipt)
        assertArrayEquals(before.lines.single().images.single(), after.lines.single().images.single())
        assertTrue(after.history.any { it.changeType == "GROUP_TRANSFERRED" })
        assertEquals(moved.number, repository.observeOrderProblems(pending).first().single().groupNumber)
        assertEquals(setOf(pending, complete), repository.observeReceiptPositions().first().map { it.orderId }.toSet())
        val receipt = repository.observeReceiptPositions(pending).first().single()
        assertEquals(moved.number, receipt.groupNumber)
        assertEquals(BigDecimal.ONE, receipt.progress.received)
        assertTrue(receipt.inDelivery)
        assertTrue(after.order.isFormed(after.group.state))
        assertFalse(repository.observeOrder(newOrder).first()!!.order.isFormed(GroupState.FORMING))
        assertTrue(runCatching { repository.setOrderAction(newOrder, OrderAction.PAID, true) }.exceptionOrNull() is DomainValidationException)
        assertTrue(runCatching {
            repository.saveOrder(command("Изменённый заказ").copy(orderId = pending))
        }.exceptionOrNull() is DomainValidationException)
        repository.setLineReceipt(line.id, receipt.progress, receipt.progress.receivedAll())
        assertTrue(repository.observeOrder(pending).first()!!.order.fulfillment.isComplete)
        assertEquals(GroupState.FORMING, repository.observeGroup(destination).first()!!.summary.group.state)
        assertTrue(repository.observeOrderProblems(pending).first().single().active)
    }

    @Test fun finishFormationAndDeferSelectedOrdersIsAtomic() = runBlocking {
        val keep = repository.saveOrder(command("Оставить"))
        val first = repository.saveOrder(command("Перенести первый"))
        val second = repository.saveOrder(command("Перенести второй"))
        val source = repository.observeOrder(keep).first()!!.group.id
        assertTrue(runCatching { repository.transferOrders(source, setOf(keep, first, second), null) }.exceptionOrNull() is DomainValidationException)
        assertEquals(1, repository.observeGroups().first().size)
        val next = repository.transferOrders(source, setOf(first, second), null)
        assertEquals(2L, next.number)
        assertEquals(GroupState.FORMING, next.state)
        assertEquals(GroupState.CALCULATING, repository.observeGroup(source).first()!!.summary.group.state)
        assertEquals(listOf(keep), repository.observeGroup(source).first()!!.orders.map { it.order.id })
        val deferred = repository.observeGroup(next.id).first()!!.orders
        assertEquals(setOf(first, second), deferred.map { it.order.id }.toSet())
        assertTrue(deferred.none { it.order.carriedForward || it.order.fulfillment != OrderFulfillment() })
        assertTrue(runCatching { repository.transferOrders(source, setOf(first, second), null) }.exceptionOrNull() is DomainValidationException)
        assertEquals(2, repository.observeGroups().first().size)
        repository.setOrderAction(keep, OrderAction.WITHDRAWN, true)
        assertTrue(runCatching { repository.setOrderAction(first, OrderAction.WITHDRAWN, true) }.exceptionOrNull() is DomainValidationException)
    }

    @Test fun concurrentMovesToLaterFormedGroupDoNotDuplicateOrdersOrOverwriteGroupCosts() = runBlocking {
        val remaining = repository.saveOrder(command("Остался"))
        val pending = repository.saveOrder(command("Перенос"))
        val source = repository.observeOrder(remaining).first()!!.group.id
        val target = repository.finishGroup(FinishGroupCommand(UUID.randomUUID(), source)).nextGroupId
        val targetOrder = repository.saveOrder(command("Вторая группа"))
        val targetOther = repository.saveOrder(command("Ещё заказ"))
        val next = repository.finishGroup(FinishGroupCommand(UUID.randomUUID(), target)).nextGroupId
        repository.saveGroupCosts(SaveGroupCostsCommand(source, true, listOf(CostDraft(kind = CostKind.OTHER,
            amount = BigDecimal("25"), date = LocalDate.parse("2026-12-08")))))
        val costs = repository.observeGroup(source).first()!!.costs
        OrderAction.entries.forEach { repository.setOrderAction(remaining, it, true) }
        OrderAction.entries.filterNot { it == OrderAction.RECEIVED }.forEach { repository.setOrderAction(targetOrder, it, true) }
        OrderAction.entries.filterNot { it == OrderAction.RECEIVED }.forEach { repository.setOrderAction(targetOther, it, true) }

        assertTrue(runCatching { repository.transferOrders(source, setOf(remaining), target) }.exceptionOrNull() is DomainValidationException)
        assertTrue(runCatching { repository.transferOrders(target, setOf(targetOrder), source) }.exceptionOrNull() is DomainValidationException)
        val attempts = List(2) {
            async { runCatching { repository.transferOrders(source, setOf(pending), target) } }
        }.map { it.await() }
        assertEquals(1, attempts.count { it.isSuccess })
        val result = attempts.single { it.isSuccess }.getOrThrow()
        assertEquals(result.id, repository.observeOrder(pending).first()!!.group.id)
        assertEquals(GroupState.COMPLETED, repository.observeGroup(source).first()!!.summary.group.state)
        assertEquals(costs, repository.observeGroup(source).first()!!.costs)
        val destination = repository.observeGroup(target).first()!!
        assertEquals(GroupState.CALCULATING, destination.summary.group.state)
        assertEquals(setOf(targetOrder, targetOther, pending), destination.orders.map { it.order.id }.toSet())
        assertEquals(Money(57000), destination.summary.income)
        assertEquals(Money(18000), destination.summary.purchaseCost)
        assertEquals(GroupState.FORMING, repository.observeGroup(next).first()!!.summary.group.state)
        assertEquals(4, repository.observeOrders("", OrdersFilter.ALL, 20).first().size)
    }

    private fun command(title: String) = SaveOrderCommand(
        commandId = UUID.randomUUID(), date = LocalDate.parse("2026-12-08"), counterparty = title,
        receivedPayment = BigDecimal.ZERO, costsConfirmed = false, manualDeliveryPrice = BigDecimal.TEN,
        orderRate = BigDecimal("13.2"),
        lines = listOf(OrderLineDraft(productName = "Товар", quantity = BigDecimal("2"),
            saleUnitPrice = BigDecimal("100"), images = listOf(byteArrayOf(1, 2, 3)))),
        costs = listOf(CostDraft(kind = CostKind.PURCHASE, amount = BigDecimal("60"), date = LocalDate.parse("2026-12-08"))),
    )
}

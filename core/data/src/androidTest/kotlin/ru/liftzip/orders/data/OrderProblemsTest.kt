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
class OrderProblemsTest {
    private lateinit var database: OrdersDatabase
    private lateinit var repository: RoomOrdersRepository

    @Before fun setUp() = runBlocking {
        database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), OrdersDatabase::class.java).build()
        repository = RoomOrdersRepository(database)
        repository.initialize()
    }

    @After fun tearDown() { database.close() }

    @Test fun problemStaysActiveAfterDeliveryAndKeepsPreviousResolutionWhenOpenedAgain() = runBlocking {
        val orderId = repository.saveOrder(command())
        val initial = repository.observeOrder(orderId).first()!!
        val problemId = UUID.randomUUID()
        repository.saveOrderProblem(orderId, problemId, null, " Возврат ", "Ожидается ответ")
        repository.saveOrderProblem(orderId, problemId, null, "Возврат", "Ожидается ответ")
        assertEquals(setOf(orderId), repository.observeActiveProblemOrderIds().first())
        val opened = repository.observeOrderProblems(orderId).first().single()
        assertEquals("Возврат", opened.reason)
        assertTrue(opened.active)
        assertEquals(1L, opened.revision)
        assertEquals(initial.order, repository.observeOrder(orderId).first()!!.order)
        assertTrue(runCatching { repository.saveOrderProblem(orderId, UUID.randomUUID(), null, "Другое", "") }.exceptionOrNull() is DomainValidationException)

        repository.finishGroup(FinishGroupCommand(UUID.randomUUID(), initial.group.id))
        OrderAction.entries.forEach { repository.setOrderAction(orderId, it, true) }
        val completed = repository.observeOrder(orderId).first()!!
        assertTrue(completed.order.fulfillment.isComplete)
        assertEquals(GroupState.COMPLETED, completed.group.state)
        assertTrue(repository.observeOrderProblems(orderId).first().single().active)

        repository.saveOrderProblem(orderId, problemId, opened.revision, "Брак, возврат", "Отправлен продавцу")
        val edited = repository.observeOrderProblems(orderId).first().single()
        assertEquals("Брак, возврат", edited.reason)
        assertEquals(2L, edited.revision)
        assertTrue(runCatching { repository.saveOrderProblem(orderId, problemId, opened.revision, "Устаревшая правка", "") }.exceptionOrNull() is DomainValidationException)
        repository.resolveOrderProblem(problemId, edited.revision, "Деньги возвращены")
        repository.resolveOrderProblem(problemId, edited.revision, "Деньги возвращены")
        val resolved = repository.observeOrderProblems(orderId).first().single()
        assertFalse(resolved.active)
        assertEquals("Деньги возвращены", resolved.resolution)
        assertTrue(repository.observeActiveProblemOrderIds().first().isEmpty())
        assertEquals(completed.order, repository.observeOrder(orderId).first()!!.order)
        assertTrue(runCatching { repository.saveOrderProblem(orderId, problemId, resolved.revision, "Правка закрытой", "") }.exceptionOrNull() is DomainValidationException)

        repository.saveOrderProblem(orderId, UUID.randomUUID(), null, "Повторный возврат", "")
        val problems = repository.observeOrderProblems(orderId).first()
        assertEquals(2, problems.size)
        assertEquals("Повторный возврат", problems.first().reason)
        assertEquals(resolved, problems.last())
    }

    @Test fun concurrentCreationPreventsDuplicateActiveProblemsAndDeletionKeepsAudit() = runBlocking {
        val orderId = repository.saveOrder(command())
        assertTrue(runCatching { repository.saveOrderProblem(orderId, UUID.randomUUID(), null, "   ", "") }.exceptionOrNull() is DomainValidationException)
        val results = List(2) {
            async { runCatching { repository.saveOrderProblem(orderId, UUID.randomUUID(), null, "Недостача", "") } }
        }.map { it.await() }
        assertEquals(1, results.count { it.isSuccess })
        assertEquals(1, repository.observeOrderProblems().first().size)
        repository.deleteOrder(orderId)
        assertTrue(repository.observeOrderProblems().first().isEmpty())
        assertTrue(repository.observeActiveProblemOrderIds().first().isEmpty())
        val audit = database.ordersDao().getOrderHistory(orderId.toString()).first { it.changeType == "DELETED" }
        assertTrue(audit.beforeJson!!.contains("orderProblems"))
        assertTrue(audit.beforeJson!!.contains("Недостача"))
    }

    private fun command() = SaveOrderCommand(
        commandId = UUID.randomUUID(), date = LocalDate.parse("2026-12-07"), counterparty = "Тестовый заказ",
        receivedPayment = BigDecimal.ZERO, costsConfirmed = false,
        lines = listOf(OrderLineDraft(productName = "Товар", quantity = BigDecimal.ONE, saleUnitPrice = BigDecimal("100"))),
        costs = emptyList(),
    )
}

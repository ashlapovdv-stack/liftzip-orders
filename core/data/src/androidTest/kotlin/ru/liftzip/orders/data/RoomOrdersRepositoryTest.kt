package ru.liftzip.orders.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import ru.liftzip.orders.data.database.OrdersDatabase
import ru.liftzip.orders.data.repository.RoomOrdersRepository
import ru.liftzip.orders.domain.model.FinishGroupCommand
import ru.liftzip.orders.domain.model.GroupState
import ru.liftzip.orders.domain.model.OrderLineDraft
import ru.liftzip.orders.domain.model.SaveOrderCommand
import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID
import ru.liftzip.orders.domain.model.PositionText
import ru.liftzip.orders.domain.model.PositionEdit
import ru.liftzip.orders.domain.model.Currency

@RunWith(AndroidJUnit4::class)
class RoomOrdersRepositoryTest {
    private lateinit var database: OrdersDatabase
    private lateinit var repository: RoomOrdersRepository

    @Before fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(), OrdersDatabase::class.java,
        ).build()
        repository = RoomOrdersRepository(database)
        runBlocking { repository.initialize() }
    }

    @After fun tearDown() { database.close() }

    @Test fun taobaoUrlSurvivesSaveAndEditWithoutChangingOrderTotals() = runTest {
        val canonical = "https://item.taobao.com/item.htm?id=45184215152"
        val command = orderCommand().copy(lines = listOf(
            orderCommand().lines.single().copy(productUrl = canonical),
        ))
        val id = repository.saveOrder(command)
        val before = repository.observeOrder(id).first()!!
        assertEquals(canonical, before.lines.single().productUrl)
        val line = before.lines.single()
        repository.saveOrder(command.copy(
            commandId = UUID.randomUUID(), orderId = id,
            lines = listOf(command.lines.single().copy(id = line.id, productId = line.productId)),
        ))
        val after = repository.observeOrder(id).first()!!
        assertEquals(canonical, after.lines.single().productUrl)
        assertEquals(before.order.receivedPayment, after.order.receivedPayment)
        assertEquals(before.lines.single().saleUnitPrice, after.lines.single().saleUnitPrice)
    }

    @Test fun saveIsIdempotentAndPriceHistoryDoesNotDuplicate() = runTest {
        val command = orderCommand()
        val id = repository.saveOrder(command)
        assertEquals(id, repository.saveOrder(command))
        assertEquals(1, repository.observeOrders("", ru.liftzip.orders.domain.model.OrdersFilter.ALL, 50).first().size)

        val saved = repository.observeOrder(id).first()!!
        val productId = saved.lines.single().productId
        val lineId = saved.lines.single().id
        val update = command.copy(
            commandId = UUID.randomUUID(), orderId = id,
            lines = listOf(command.lines.single().copy(id = lineId, productId = productId, purchaseUnitPrice = BigDecimal("55"))),
        )
        repository.saveOrder(update)
        val history = repository.observeProductHistory(productId).first()!!
        assertEquals(2, history.records.size)
        assertEquals(1, history.records.count { it.record.type.name == "SALE" })
        assertEquals(BigDecimal("55"), history.records.single { it.record.type.name == "PURCHASE" }.record.price)
    }

    @Test fun priceHistoryUsesWeightOfItsSourceLineAndKeepsUnknownWeight() = runTest {
        val command = orderCommand()
        val ids = listOf("0.2", "1.35", null).map { weight ->
            repository.saveOrder(command.copy(commandId = UUID.randomUUID(), orderRate = BigDecimal("10"),
                lines = listOf(command.lines.single().copy(
                    deliveryWeight = weight?.let(::BigDecimal),
                    deliveryTariff = weight?.let { BigDecimal("55") },
                    deliveryPlanDate = weight?.let { LocalDate.parse("2026-11-11") },
                ))))
        }
        val productId = repository.observeOrder(ids.first()).first()!!.lines.single().productId
        val history = repository.observeProductHistory(productId).first()!!
        assertEquals(6, history.records.size)
        assertEquals(3, history.lines.size)
        assertTrue(history.lines.all { it.sale != null && it.purchase != null })
        listOf(BigDecimal("0.2"), BigDecimal("1.35"), null).forEachIndexed { index, expected ->
            val records = history.records.filter { it.record.orderId == ids[index] }
            assertEquals(2, records.size)
            records.forEach { assertEquals(expected, it.unitWeight) }
        }
        val saved = repository.observeOrder(ids.first()).first()!!
        val line = saved.lines.single()
        repository.saveOrder(command.copy(commandId = UUID.randomUUID(), orderId = ids.first(), orderRate = BigDecimal("10"),
            lines = listOf(command.lines.single().copy(id = line.id, productId = productId,
                deliveryWeight = BigDecimal("0.45"), deliveryTariff = BigDecimal("55"), deliveryPlanDate = LocalDate.parse("2026-11-11")))))
        val updated = repository.observeProductHistory(productId).first()!!
        assertTrue(updated.records.filter { it.record.orderId == ids.first() }.all { it.unitWeight == BigDecimal("0.45") })
        assertEquals(6, updated.records.size)
    }

    @Test fun positionCommentSurvivesEditingAFormedOrderAndAppearsInItsProductHistory() = runTest {
        val command = orderCommand()
        val line = command.lines.single()
        val notes = listOf("Проверить маркировку", "Упаковать отдельно")
        val ids = notes.map { note ->
            repository.saveOrder(command.copy(
                commandId = UUID.randomUUID(), comment = "Общий комментарий",
                lines = listOf(line.copy(comment = note)),
            ))
        }
        val saved = repository.observeOrder(ids.first()).first()!!
        val savedLine = saved.lines.single()
        assertEquals(notes.first(), savedLine.comment)
        repository.finishGroup(FinishGroupCommand(UUID.randomUUID(), saved.group.id))
        val edited = "Уточнить маркировку\nСверить упаковку"
        repository.saveOrder(command.copy(
            commandId = UUID.randomUUID(), orderId = saved.order.id, comment = saved.order.comment,
            lines = listOf(line.copy(id = savedLine.id, productId = savedLine.productId, comment = edited)),
        ))
        val history = repository.observeProductHistory(savedLine.productId).first()!!
        assertEquals(mapOf(ids[0] to edited, ids[1] to notes[1]), history.lines.associate { it.order.id to it.source.comment })
        assertTrue(history.lines.all { it.order.comment == "Общий комментарий" })
    }

    @Test fun finishIsAtomicAndRepeatedCommandDoesNotCreateThirdGroup() = runTest {
        repository.saveOrder(orderCommand())
        val first = repository.observeGroups().first().single()
        val command = FinishGroupCommand(UUID.randomUUID(), first.group.id)
        val completed = repository.finishGroup(command)
        val repeated = repository.finishGroup(command)
        assertTrue(repeated.wasRepeated)
        assertEquals(completed.nextGroupId, repeated.nextGroupId)
        val groups = repository.observeGroups().first()
        assertEquals(2, groups.size)
        assertEquals(1, groups.count { it.group.state == GroupState.FORMING })
        assertEquals(GroupState.CALCULATING, groups.first { it.group.id == first.group.id }.group.state)
    }

    @Test fun incompletePurchaseSurvivesAsIncomplete() = runTest {
        val id = repository.saveOrder(orderCommand().copy(
            lines = listOf(OrderLineDraft(
                productName = "Без закупки", quantity = BigDecimal.ONE, saleUnitPrice = BigDecimal("100"),
                zeroSalePriceConfirmed = true,
            )),
        ))
        val details = repository.observeOrder(id).first()!!
        assertFalse(details.order.costsConfirmed)
        assertEquals("INCOMPLETE", details.order.calculationState.name)
        assertEquals(null, details.lines.single().purchaseUnitPrice)
    }

    @Test fun paidOrderWithTwoLinesCanBeReadBack() = runTest {
        val command = orderCommand().copy(
            receivedPayment = BigDecimal("150"),
            lines = listOf(
                OrderLineDraft(productName = "Первый", article = "A-1", quantity = BigDecimal.ONE, saleUnitPrice = BigDecimal("100"), zeroSalePriceConfirmed = true),
                OrderLineDraft(productName = "Второй", article = "A-2", quantity = BigDecimal.ONE, saleUnitPrice = BigDecimal("50"), zeroSalePriceConfirmed = true),
            ),
        )
        val id = repository.saveOrder(command)
        val details = repository.observeOrder(id).first()!!
        assertEquals(2, details.lines.size)
        assertEquals(15000L, details.order.receivedPayment.minorUnits)
        assertNotEquals(details.lines[0].id, details.lines[1].id)
    }

    @Test fun closedPositionSurvivesReopenAndRelinksOnlyItsExistingRecords() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "position-${UUID.randomUUID()}.db"
        suspend fun reopen() {
            database.close()
            database = Room.databaseBuilder(context, OrdersDatabase::class.java, dbName).build()
            repository = RoomOrdersRepository(database)
            repository.initialize()
        }
        try {
            reopen()
            val draft = orderCommand()
            val source = draft.lines.single().copy(images = listOf(byteArrayOf(1,2,3)),
                deliveryWeight = BigDecimal("7"), deliveryTariff = BigDecimal("25"), deliveryPlanDate = draft.date,
                comment = "Оставить", productUrl = "https://example.org/1")
            val id = repository.saveOrder(draft.copy(lines = listOf(source), orderRate = BigDecimal.TEN))
            val other = repository.saveOrder(orderCommand().copy(orderRate = BigDecimal.TEN,
                lines = listOf(source.copy(productName = "Другой", article = "ZIP-999",
                    purchaseUnitPrice = BigDecimal("888"), purchaseCurrency = Currency.CNY,
                    purchaseRate = BigDecimal.TEN, deliveryWeight = BigDecimal("22"),
                    images = listOf(byteArrayOf(9,8))))))
            val target = repository.observeOrder(other).first()!!.lines.single().productId
            suspend fun details() = repository.observeOrder(id).first()!!
            val groupId = details().group.id
            repository.finishGroup(FinishGroupCommand(UUID.randomUUID(), groupId))
            val original = details().lines.single()
            repository.setLineReceipt(original.id, original.receipt, original.receipt.receivedAll())
            repository.setOrderAction(id, ru.liftzip.orders.domain.model.OrderAction.WITHDRAWN, true)
            val baseline = details()
            val line = baseline.lines.single()
            suspend fun totals() = repository.observeGroup(groupId).first()!!.orders.single { it.order.id == id }.calculation
            val beforeTotals = totals()
            suspend fun prices(product: UUID) = repository.observeProductHistory(product).first()!!
                .lines.single { it.sourceLineId == line.id }
            val initial = prices(line.productId)
            val productBefore = repository.catalogProduct(line.productId)
            suspend fun checkSaved(product: UUID) {
                val now = details()
                val saved = now.lines.single()
                assertEquals(line.id, saved.id)
                assertEquals(product, saved.productId)
                assertTrue(saved.images.single().contentEquals(byteArrayOf(1,2,3)))
                assertEquals(line.copy(images = emptyList()), saved.copy(images = emptyList(),
                    productId = line.productId, productNameSnapshot = line.productNameSnapshot,
                    articleSnapshot = line.articleSnapshot, productUrl = line.productUrl,
                    temporaryProductUrl = line.temporaryProductUrl, revision = line.revision, updatedAt = line.updatedAt))
                assertEquals(baseline.order.fulfillment, now.order.fulfillment)
                assertEquals(beforeTotals, totals())
                val row = prices(product)
                assertEquals(initial.sale!!.record.id, row.sale!!.record.id)
                assertEquals(initial.purchase!!.record.id, row.purchase!!.record.id)
                assertEquals(0, BigDecimal("100").compareTo(row.sale!!.record.price))
                assertEquals(0, BigDecimal("50").compareTo(row.purchase!!.record.price))
                assertEquals(Currency.RUB, row.purchase!!.record.currency)
                assertEquals(2, database.backupDao().allPriceRecords().count { it.sourceLineId == line.id.toString() })
                assertEquals(productBefore, repository.catalogProduct(line.productId))
            }
            var fields = PositionText("Товар", "TEST-1", "", "https://example.org/1")
            suspend fun correct(next: PositionText) {
                repository.editPosition(id, line.id, line.productId, PositionEdit.Correct(fields, next))
                fields = next
                reopen()
                checkSaved(line.productId)
                val saved = details().lines.single()
                assertEquals(fields, PositionText(saved.productNameSnapshot, saved.articleSnapshot.orEmpty(),
                    saved.temporaryProductUrl.orEmpty(), saved.productUrl.orEmpty()))
            }
            correct(fields.copy(name = "Новое имя"))
            correct(fields.copy(article = "ZIP-2"))
            correct(fields.copy(temporaryUrl = "https://e.tb.cn/test"))
            correct(fields.copy(url = "https://example.org/2"))
            assertEquals(4, details().history.count { it.changeType == "UPDATED" })
            try {
                repository.saveOrder(orderCommand().copy(orderId = id, orderRate = BigDecimal.TEN,
                    lines = listOf(source.copy(id = line.id, productId = target, purchaseUnitPrice = BigDecimal("1")))))
                throw AssertionError("Unexpected implicit relink")
            } catch (_: ru.liftzip.orders.domain.model.DomainValidationException) { }
            repository.editPosition(id, line.id, line.productId, PositionEdit.ConfirmRelink(target))
            reopen()
            checkSaved(target)
            assertEquals(fields.name, details().lines.single().productNameSnapshot)
            assertTrue(repository.observeProductHistory(line.productId).first()!!.lines.isEmpty())
            assertEquals(2, repository.observeProductHistory(target).first()!!.lines.size)
            assertEquals(1, details().history.count { it.changeType == "PRODUCT_RELINKED" })
        } finally {
            database.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test fun closedGroupRejectsHiddenSaleChanges() = runTest {
        val id = repository.saveOrder(orderCommand())
        val group = repository.observeGroups().first().single().group
        repository.finishGroup(FinishGroupCommand(UUID.randomUUID(), group.id))
        val details = repository.observeOrder(id).first()!!
        val line = details.lines.single()
        val changed = orderCommand().copy(
            commandId = UUID.randomUUID(), orderId = id, receivedPayment = BigDecimal("120"),
            lines = listOf(OrderLineDraft(
                id = line.id, productId = line.productId, productName = line.productNameSnapshot,
                article = line.articleSnapshot, quantity = BigDecimal.ONE, saleUnitPrice = BigDecimal("120"),
                zeroSalePriceConfirmed = true, purchaseUnitPrice = BigDecimal("50"),
                purchaseCurrency = ru.liftzip.orders.domain.model.Currency.RUB, purchaseRate = BigDecimal.ONE,
            )),
        )
        var rejected = false
        try { repository.saveOrder(changed) } catch (_: ru.liftzip.orders.domain.model.DomainValidationException) { rejected = true }
        assertTrue(rejected)
        assertEquals(10000L, repository.observeOrder(id).first()!!.order.receivedPayment.minorUnits)
    }

    @Test fun calculatingOrderAllowsPriceCorrectionUntilWithdrawal() = runTest {
        val command = orderCommand()
        val id = repository.saveOrder(command)
        val details = repository.observeOrder(id).first()!!
        repository.finishGroup(FinishGroupCommand(UUID.randomUUID(), details.group.id))
        val line = details.lines.single()
        fun correction(price: String) = command.copy(commandId = UUID.randomUUID(), orderId = id,
            lines = listOf(command.lines.single().copy(id = line.id, productId = line.productId, saleUnitPrice = BigDecimal(price))))
        repository.saveOrder(correction("120.45"))
        assertEquals(12045L, repository.observeOrder(id).first()!!.lines.single().saleUnitPrice!!.minorUnits)
        repository.setOrderAction(id, ru.liftzip.orders.domain.model.OrderAction.WITHDRAWN, true)
        try {
            repository.saveOrder(correction("121"))
            throw AssertionError("Price changed after withdrawal")
        } catch (_: ru.liftzip.orders.domain.model.DomainValidationException) { }
        assertEquals(12045L, repository.observeOrder(id).first()!!.lines.single().saleUnitPrice!!.minorUnits)
    }

    @Test fun formingGroupAllowsSaleCorrection() = runTest {
        val command = orderCommand()
        val id = repository.saveOrder(command)
        val line = repository.observeOrder(id).first()!!.lines.single()
        repository.saveOrder(command.copy(
            commandId = UUID.randomUUID(), orderId = id, receivedPayment = BigDecimal("120"),
            lines = listOf(command.lines.single().copy(id = line.id, productId = line.productId, saleUnitPrice = BigDecimal("120"))),
        ))
        assertEquals(12000L, repository.observeOrder(id).first()!!.order.receivedPayment.minorUnits)
    }

    @Test fun costChangesKeepAmountsInAudit() = runTest {
        val command = orderCommand().copy(costs = listOf(ru.liftzip.orders.domain.model.CostDraft(
            kind = ru.liftzip.orders.domain.model.CostKind.DELIVERY, amount = BigDecimal("350"),
            currency = ru.liftzip.orders.domain.model.Currency.RUB, rate = BigDecimal.ONE,
            isConfirmed = true, date = LocalDate.parse("2026-11-11"), comment = "Тест",
        )))
        val id = repository.saveOrder(command)
        val details = repository.observeOrder(id).first()!!
        val line = details.lines.single()
        repository.saveOrder(command.copy(
            commandId = UUID.randomUUID(), orderId = id,
            lines = listOf(command.lines.single().copy(id = line.id, productId = line.productId)),
            costs = listOf(command.costs.single().copy(id = details.costs.single().id, amount = BigDecimal("450"))),
        ))
        val audit = repository.observeOrder(id).first()!!.history.first { it.changeType == "UPDATED" }
        assertTrue(audit.beforeJson.orEmpty().contains("350"))
        assertTrue(audit.afterJson.orEmpty().contains("450"))
    }

    @Test fun deletingOrderCleansDependentsKeepsAuditAndRecomputesGroup() = runTest {
        val first = repository.saveOrder(orderCommand())
        val second = repository.saveOrder(orderCommand().copy(commandId = UUID.randomUUID(),
            costs = listOf(ru.liftzip.orders.domain.model.CostDraft(kind = ru.liftzip.orders.domain.model.CostKind.OTHER,
                amount = BigDecimal("7"), date = LocalDate.parse("2026-11-11")))))
        val groupId = repository.observeOrder(first).first()!!.group.id
        repository.finishGroup(FinishGroupCommand(UUID.randomUUID(), groupId))
        ru.liftzip.orders.domain.model.OrderAction.entries.forEach { repository.setOrderAction(first, it, true) }
        val removed = repository.observeOrder(second).first()!!
        repository.deleteOrder(second)
        repository.deleteOrder(second)
        assertEquals(null, repository.observeOrder(second).first())
        val group = repository.observeGroup(groupId).first()!!
        assertEquals(1, group.orders.size)
        assertEquals(GroupState.COMPLETED, group.summary.group.state)
        assertTrue(database.backupDao().allPriceRecords().none { it.orderId == second.toString() })
        assertTrue(database.backupDao().allCosts().none { it.ownerId == second.toString() || it.ownerId in removed.lines.map { line -> line.id.toString() } })
        val audit = database.ordersDao().getOrderHistory(second.toString())
        assertEquals(1, audit.count { it.changeType == "DELETED" })
        assertTrue(audit.single { it.changeType == "DELETED" }.beforeJson!!.contains("Тест"))
        val next = repository.saveOrder(orderCommand())
        assertEquals(3L, repository.observeOrder(next).first()!!.order.number)
        repository.deleteOrder(first)
        assertEquals(GroupState.CALCULATING, repository.observeGroup(groupId).first()!!.summary.group.state)
        database.openHelper.readableDatabase.query("PRAGMA foreign_key_check").use { assertFalse(it.moveToFirst()) }
    }

    @Test fun removingPositionFromFormedOrderKeepsRemainingPriceAndCosts() = runTest {
        val draft = orderCommand().copy(lines = listOf(
            OrderLineDraft(productName = "Первый", quantity = BigDecimal.ONE, saleUnitPrice = BigDecimal("100"), zeroSalePriceConfirmed = true,
                costs = listOf(ru.liftzip.orders.domain.model.CostDraft(kind = ru.liftzip.orders.domain.model.CostKind.OTHER,
                    amount = BigDecimal("5"), date = LocalDate.parse("2026-11-11")))),
            OrderLineDraft(productName = "Второй", quantity = BigDecimal.ONE, saleUnitPrice = BigDecimal("50"), zeroSalePriceConfirmed = true),
        ))
        val id = repository.saveOrder(draft)
        val before = repository.observeOrder(id).first()!!
        repository.finishGroup(FinishGroupCommand(UUID.randomUUID(), before.group.id))
        val remaining = before.lines.single { it.productNameSnapshot == "Второй" }
        repository.saveOrder(draft.copy(commandId = UUID.randomUUID(), orderId = id,
            lines = listOf(draft.lines[1].copy(id = remaining.id, productId = remaining.productId))))
        val after = repository.observeOrder(id).first()!!
        assertEquals(listOf(remaining.id), after.lines.map { it.id })
        assertEquals(5000L, repository.observeGroup(before.group.id).first()!!.orders.single().calculation.priceForDenis?.minorUnits)
        assertEquals(null, repository.observeGroup(before.group.id).first()!!.summary.income)
        assertTrue(after.costs.isEmpty())
        assertEquals(1, database.backupDao().allPriceRecords().count { it.orderId == id.toString() })
        assertTrue(after.history.any { it.changeType == "UPDATED" && it.beforeJson!!.contains("Первый") })
    }

    @Test fun unicodeSearchAndIncompleteHistoryShareOneProduct() = runTest {
        val source = orderCommand()
        val line = source.lines.single()
        val first = repository.saveOrder(source.copy(lines = listOf(line.copy(
            productName = "Контактор", quantity = null, saleUnitPrice = null,
            purchaseUnitPrice = null, purchaseCurrency = null, purchaseRate = null,
        ))))
        val second = repository.saveOrder(source.copy(commandId = UUID.randomUUID(), lines = listOf(line.copy(productName = "КОНТАКТОР"))))
        val history = repository.observeProducts("контактор").first().single().let { repository.observeProductHistory(it.id).first()!! }
        assertEquals(setOf(first, second), history.lines.map { it.order.id }.toSet())
        assertEquals(null, history.lines.single { it.order.id == first }.sale)
        assertEquals(2, repository.observeOrders("контактор", ru.liftzip.orders.domain.model.OrdersFilter.ALL, 10).first().size)
    }

    @Test fun priceAndOrderSearchFindEquivalentModelBeforePrefixWithoutMergingProducts() = runTest {
        val source = orderCommand()
        suspend fun saveModel(model: String, article: String): UUID = repository.saveOrder(source.copy(
            commandId = UUID.randomUUID(), counterparty = "Заказ $model",
            lines = listOf(source.lines.single().copy(productName = "Контроллер $model", article = article)),
        ))
        val exactOrder = saveModel("AT-120", "TEST-123")
        val otherOrder = saveModel("AT-121", "TEST-124")
        val longerOrder = saveModel("AT-1200", "TEST-125")
        val exactProduct = repository.observeOrder(exactOrder).first()!!.lines.single().productId
        val filter = ru.liftzip.orders.domain.model.OrdersFilter.ALL

        for (query in listOf("АТ", "AT", "Ат120", "AT-120", "AT 120", "ТЕSТ123")) {
            assertTrue(query, repository.observeProducts(query, 100).first().any { it.id == exactProduct })
            assertTrue(query, repository.observeOrders(query, filter, 100).first().any { it.order.id == exactOrder })
        }
        assertEquals(exactProduct, repository.observeProducts("Ат120", 1).first().single().id)
        assertEquals(exactOrder, repository.observeOrders("Ат120", filter, 1).first().single().order.id)
        assertEquals(setOf(exactOrder, longerOrder), repository.observeOrders("AT120", filter, 100).first().map { it.order.id }.toSet())
        assertEquals(otherOrder, repository.observeOrders("АТ121", filter, 100).first().single().order.id)
        assertEquals(exactOrder, repository.observeOrders("контролер ТЕSТ123", filter, 100).first().single().order.id)
        assertEquals(exactOrder, repository.observeProductHistory(exactProduct).first()!!.lines.single().order.id)
        assertEquals(3, repository.observeProducts("", 100).first().size)

        val equivalentOrder = saveModel("АТ120", "ТЕSТ123")
        val equivalentProduct = repository.observeOrder(equivalentOrder).first()!!.lines.single().productId
        assertNotEquals(exactProduct, equivalentProduct)
        assertEquals(setOf(exactProduct, equivalentProduct), repository.observeProducts("TEST123", 100).first().map { it.id }.toSet())
        assertEquals(exactOrder, repository.observeProductHistory(exactProduct).first()!!.lines.single().order.id)
        assertEquals(equivalentOrder, repository.observeProductHistory(equivalentProduct).first()!!.lines.single().order.id)
    }

    @Test fun deliveryUsesFilterBeforeLimit() = runTest {
        val old = repository.saveOrder(orderCommand())
        val groupId = repository.observeOrder(old).first()!!.group.id
        repository.finishGroup(FinishGroupCommand(UUID.randomUUID(), groupId))
        repository.setOrderAction(old, ru.liftzip.orders.domain.model.OrderAction.WITHDRAWN, true)
        repository.setOrderAction(old, ru.liftzip.orders.domain.model.OrderAction.TRANSFERRED, true)
        repository.saveOrder(orderCommand().copy(commandId = UUID.randomUUID()))
        assertTrue(repository.observeOrders("", ru.liftzip.orders.domain.model.OrdersFilter.IN_DELIVERY, 1).first().isEmpty())
        repository.setOrderAction(old, ru.liftzip.orders.domain.model.OrderAction.PAID, true)
        val results = repository.observeOrders("", ru.liftzip.orders.domain.model.OrdersFilter.IN_DELIVERY, 1).first()
        assertEquals(listOf(old), results.map { it.order.id })
    }

    @Test fun deletingOrderWithDeliveryFinancialRecordsIsRejectedAtomically() = runTest {
        val id = repository.saveOrder(orderCommand())
        database.deliveryDao().insertPayment(ru.liftzip.orders.data.database.DeliveryPaymentEntity(
            UUID.randomUUID().toString(), id.toString(), "CLIENT", 100L, "2026-11-11", "Оплата", null))
        try { repository.deleteOrder(id); throw AssertionError("Financial record must survive") }
        catch (_: ru.liftzip.orders.domain.model.DomainValidationException) { }
        assertTrue(repository.observeOrder(id).first() != null)
        assertEquals(1, database.deliveryDao().payments(id.toString()).size)
        assertTrue(database.ordersDao().getOrderHistory(id.toString()).none { it.changeType == "DELETED" })
    }

    @Test fun savedOrderAndGroupUseApprovedFormulaWithoutDeliveryInK() = runTest {
        val command = orderCommand().copy(manualDeliveryPrice = BigDecimal("200"),
            lines = listOf(orderCommand().lines.single().copy(saleUnitPrice = BigDecimal("13000"))),
            costs = listOf(ru.liftzip.orders.domain.model.CostDraft(kind = ru.liftzip.orders.domain.model.CostKind.PURCHASE,
                amount = BigDecimal("8000"), date = LocalDate.parse("2026-11-11"))))
        val id = repository.saveOrder(command)
        val saved = repository.observeOrder(id).first()!!
        val group = repository.observeGroup(saved.group.id).first()!!
        assertEquals(1280000L, group.orders.single().calculation.income!!.minorUnits)
        assertEquals(800000L, group.orders.single().calculation.purchaseCost!!.minorUnits)
        assertEquals(480000L, group.orders.single().calculation.profit!!.minorUnits)
        assertEquals(1280000L, group.summary.income!!.minorUnits)
        assertEquals(800000L, group.summary.purchaseCost!!.minorUnits)
        assertEquals(480000L, group.summary.profit!!.minorUnits)
        val line = saved.lines.single()
        repository.saveOrder(command.copy(commandId = UUID.randomUUID(), orderId = id, costs = emptyList(),
            lines = listOf(command.lines.single().copy(id = line.id, productId = line.productId))))
        val incomplete = repository.observeGroup(saved.group.id).first()!!
        assertEquals(1280000L, incomplete.summary.income!!.minorUnits)
        assertEquals(null, incomplete.summary.purchaseCost)
        assertEquals(null, incomplete.summary.profit)
    }

    private fun orderCommand() = SaveOrderCommand(
        commandId = UUID.randomUUID(), date = LocalDate.parse("2026-11-11"), counterparty = "Тест",
        receivedPayment = BigDecimal("100"), costsConfirmed = false,
        lines = listOf(OrderLineDraft(
            productName = "Товар", article = "TEST-1", quantity = BigDecimal.ONE,
            saleUnitPrice = BigDecimal("100"), zeroSalePriceConfirmed = true,
            purchaseUnitPrice = BigDecimal("50"), purchaseCurrency = ru.liftzip.orders.domain.model.Currency.RUB,
            purchaseRate = BigDecimal.ONE,
        )),
        costs = emptyList(),
    )
}

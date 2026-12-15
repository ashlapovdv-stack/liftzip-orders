package ru.liftzip.orders.data.repository

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import androidx.room.withTransaction
import kotlinx.serialization.json.Json
import ru.liftzip.orders.domain.delivery.*
import ru.liftzip.orders.data.database.DeliveryInvoiceEntity
import ru.liftzip.orders.data.database.DeliveryPaymentEntity
import kotlinx.serialization.encodeToString
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import ru.liftzip.orders.data.database.AppMetadataEntity
import ru.liftzip.orders.data.database.ChangeEventEntity
import ru.liftzip.orders.data.database.CostEntryEntity
import ru.liftzip.orders.data.database.GroupCommandEntity
import ru.liftzip.orders.data.database.OrderCommandEntity
import ru.liftzip.orders.data.database.OrderEntity
import ru.liftzip.orders.data.database.OrderLineImageEntity
import ru.liftzip.orders.data.database.OrderLineEntity
import ru.liftzip.orders.data.database.OrderProblemEntity
import ru.liftzip.orders.data.database.OrdersDao
import ru.liftzip.orders.data.database.OrdersDatabase
import ru.liftzip.orders.data.database.PriceRecordEntity
import ru.liftzip.orders.data.database.ProductEntity
import ru.liftzip.orders.data.database.SettlementGroupEntity
import ru.liftzip.orders.data.database.canonical
import ru.liftzip.orders.data.database.decimal
import ru.liftzip.orders.data.database.epoch
import ru.liftzip.orders.data.database.toDomain
import ru.liftzip.orders.data.database.uuid
import ru.liftzip.orders.domain.calculation.OrderCalculator
import ru.liftzip.orders.domain.calculation.OrderValidator
import ru.liftzip.orders.domain.calculation.normalizeArticle
import ru.liftzip.orders.domain.model.CalculationState
import ru.liftzip.orders.domain.model.CatalogPositionSource
import ru.liftzip.orders.domain.model.CostDraft
import ru.liftzip.orders.domain.model.CostKind
import ru.liftzip.orders.domain.model.CostOwnerType
import ru.liftzip.orders.domain.model.Currency
import ru.liftzip.orders.domain.model.DomainValidationException
import ru.liftzip.orders.domain.model.FinishGroupCommand
import ru.liftzip.orders.domain.model.FinishGroupResult
import ru.liftzip.orders.domain.model.GroupDetails
import ru.liftzip.orders.domain.model.groupProgressState
import ru.liftzip.orders.domain.model.GroupState
import ru.liftzip.orders.domain.model.GroupSummary
import ru.liftzip.orders.domain.model.Money
import ru.liftzip.orders.domain.model.OrderDetails
import ru.liftzip.orders.domain.model.OrderAction
import ru.liftzip.orders.domain.model.OrderFulfillment
import ru.liftzip.orders.domain.model.OrderProblem
import ru.liftzip.orders.domain.model.OrderLineDraft
import ru.liftzip.orders.domain.model.OrderSummary
import ru.liftzip.orders.domain.model.OrdersFilter
import ru.liftzip.orders.domain.model.PriceEventType
import ru.liftzip.orders.domain.model.PriceRecordView
import ru.liftzip.orders.domain.model.PositionEdit
import ru.liftzip.orders.domain.model.PositionText
import ru.liftzip.orders.domain.model.Product
import ru.liftzip.orders.domain.model.ProductPriceHistory
import ru.liftzip.orders.domain.model.ReceiptPosition
import ru.liftzip.orders.domain.model.ReceiptProgress
import ru.liftzip.orders.domain.model.orderReceiptState
import ru.liftzip.orders.domain.model.SaveGroupCostsCommand
import ru.liftzip.orders.domain.model.SaveOrderCommand
import ru.liftzip.orders.domain.model.SettlementGroup
import ru.liftzip.orders.domain.repository.OrdersRepository
import ru.liftzip.orders.domain.search.SearchQuery
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import java.util.Locale
import java.text.Normalizer

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class RoomOrdersRepository(
    private val database: OrdersDatabase,
    private val dao: OrdersDao = database.ordersDao(),
) : OrdersRepository {

    private val deliveryDao = database.deliveryDao()
    private val problemsDao = database.orderProblemsDao()
    private fun DeliveryInvoiceEntity.domain() = DeliveryInvoice(orderId.uuid(), amountMinor?.let(::Money), date?.let(java.time.LocalDate::parse), actualWeight?.decimal(), actualTariff?.decimal(), actualRate?.decimal(), note, revision)
    private fun DeliveryPaymentEntity.domain() = DeliveryPayment(id.uuid(), orderId.uuid(), DeliveryParty.valueOf(party), Money(amountMinor), java.time.LocalDate.parse(date), note, reversalOf?.uuid())
    override fun observeDelivery(orderId: UUID): Flow<DeliveryDetails?> = combine(
        observeOrder(orderId), deliveryDao.observeInvoice(orderId.toString()), deliveryDao.observePayments(orderId.toString()),
    ) { order, invoice, payments -> order?.let { DeliveryDetails(invoice?.domain() ?: DeliveryInvoice(orderId), payments.map { it.domain() }, it.lines) } }.flowOn(Dispatchers.IO)

    override suspend fun saveDeliveryInvoice(invoice: DeliveryInvoice) = withContext(Dispatchers.IO) {
        DeliveryCalculator.validateInvoice(invoice)
        database.withTransaction {
            val id=invoice.orderId.toString()
            require(dao.getOrder(id) != null) { "Заказ не найден" }
            val old=deliveryDao.invoice(id)
            require((old?.revision ?: 0)==invoice.revision) { "Счёт изменился. Откройте доставку заново" }
            val entity=DeliveryInvoiceEntity(id, invoice.amount?.minorUnits, invoice.date?.toString(), invoice.actualWeight?.canonical(), invoice.actualTariff?.canonical(), invoice.actualRate?.canonical(), invoice.note, invoice.revision+1)
            deliveryDao.saveInvoice(entity)
            dao.insertChangeEvent(ChangeEventEntity(UUID.randomUUID().toString(), "DELIVERY",id,"INVOICE_UPDATED",Instant.now().epoch(),"local",old?.let { Json.encodeToString(DeliveryInvoiceEntity.serializer(),it) },Json.encodeToString(DeliveryInvoiceEntity.serializer(),entity)))
        }
    }
    override suspend fun addDeliveryPayment(payment: DeliveryPayment) = withContext(Dispatchers.IO) {
        require(payment.amount > Money.ZERO && payment.reversalOf == null) { "Платёж должен быть больше нуля" }
        database.withTransaction {
            require(dao.getOrder(payment.orderId.toString()) != null) { "Заказ не найден" }
            val entity=DeliveryPaymentEntity(payment.id.toString(), payment.orderId.toString(),payment.party.name,payment.amount.minorUnits,payment.date.toString(),payment.note,null)
            val old=deliveryDao.payment(entity.id)
            if(old != null) { require(old==entity) { "Идентификатор операции уже использован" }; return@withTransaction }
            val total=DeliveryCalculator.sumPayments(deliveryDao.payments(entity.orderId).filter { it.party==entity.party }.map { Money(it.amountMinor) })
            total+payment.amount // Reject an overflow before committing the payment.
            deliveryDao.insertPayment(entity)
            dao.insertChangeEvent(ChangeEventEntity(UUID.randomUUID().toString(),"DELIVERY",entity.orderId,"PAYMENT_RECORDED",Instant.now().epoch(),"local",null,Json.encodeToString(DeliveryPaymentEntity.serializer(),entity)))
        }
    }
    override suspend fun reverseDeliveryPayment(id:UUID,commandId:UUID) = withContext(Dispatchers.IO) {
        database.withTransaction {
            val old=deliveryDao.payment(id.toString()) ?: error("Запись не найдена")
            require(old.reversalOf==null && old.amountMinor>0) { "Нельзя отменить сторно" }
            if(deliveryDao.reversal(old.id)!=null) return@withTransaction
            val reversal=old.copy(id=commandId.toString(),amountMinor=-old.amountMinor,reversalOf=old.id,note="Сторно: "+old.note,date=java.time.LocalDate.now().toString())
            deliveryDao.insertPayment(reversal)
            dao.insertChangeEvent(ChangeEventEntity(UUID.randomUUID().toString(),"DELIVERY",old.orderId,"PAYMENT_REVERSED",Instant.now().epoch(),"local",null,Json.encodeToString(DeliveryPaymentEntity.serializer(),reversal)))
        }
    }

    suspend fun initialize() = withContext(Dispatchers.IO) {
        database.withTransaction {
            if (dao.nextGroupNumber() == 1L && dao.getFormingGroup() == null) {
                val now = Instant.now()
                dao.insertGroup(
                    SettlementGroupEntity(
                        id = UUID.randomUUID().toString(), number = 1, state = GroupState.FORMING.name,
                        costsConfirmed = false, createdAt = now.epoch(), completedAt = null,
                        updatedAt = now.epoch(), revision = 1,
                    ),
                )
            }
            dao.markEmptyOrdersIncomplete()
            // Reconcile legacy display states without changing order flags.
            dao.getGroups().filter { it.state != GroupState.FORMING.name }.forEach { group ->
                val newState = groupProgressState(dao.getGroupOrders(group.id).map { it.toDomain().fulfillment })
                if (group.state != newState.name) dao.updateGroup(group.copy(state = newState.name))
            }
        }
    }

    override fun observeOrders(query: String, filter: OrdersFilter, limit: Int): Flow<List<OrderSummary>> {
        val search = SearchQuery(query)
        val maxResults = limit.coerceAtLeast(1)
        val source = if (search.isEmpty) dao.observeOrders(filter.name, maxResults)
        else combine(dao.observeOrders(filter.name, -1), dao.observeOrderSearchLines()) { orders, lines ->
            val linesByOrder = lines.groupBy { it.orderId }
            orders.mapNotNull { order ->
                val fields = buildList<String?> {
                    add(order.counterparty)
                    add(order.number.toString())
                    add("Заказ №${order.number}")
                    for (line in linesByOrder[order.id].orEmpty()) {
                        add(line.productNameSnapshot)
                        add(line.articleSnapshot)
                    }
                }
                search.rank(fields)?.let { order to it }
            }.sortedBy { it.second }.take(maxResults).map { it.first }
        }
        return source.map { orders ->
            database.withTransaction {
                val orderIds = orders.map { it.id }
                val groups = orders.map { it.groupId }.distinct().chunked(500).flatMap { dao.getGroupsByIds(it) }.associateBy { it.id }
                val lines = orderIds.chunked(500).flatMap { dao.getLinesForOrders(it) }.groupBy { it.orderId }
                val orderCosts = orderIds.chunked(500).flatMap { dao.getCostsForOwners("ORDER", it) }.groupBy { it.ownerId }
                val lineCosts = lines.values.flatten().map { it.id }.chunked(500)
                    .flatMap { dao.getCostsForOwners("LINE", it) }.groupBy { it.ownerId }
                orders.mapNotNull { order ->
                    groups[order.groupId]?.let { group ->
                        val orderLines = lines[order.id].orEmpty()
                        toSummary(order, group, orderLines, orderCosts[order.id].orEmpty() + orderLines.flatMap { lineCosts[it.id].orEmpty() })
                    }
                }
            }
        }.flowOn(Dispatchers.IO)
    }

    override fun observeOrder(orderId: UUID): Flow<OrderDetails?> =
        dao.observeOrder(orderId.toString()).flatMapLatest { order ->
            if (order == null) flowOf(null)
            else dao.observeGroup(order.groupId).map { loadOrderDetails(order.id) }
        }.flowOn(Dispatchers.IO)

    override fun observeGroups(): Flow<List<GroupSummary>> = combine(
        dao.observeGroups(), dao.observeAllOrders(), dao.observeAllLines(), dao.observeAllCosts(),
    ) { groups, orders, lines, costs ->
        val ordersByGroup = orders.groupBy { it.groupId }
        val linesByOrder = lines.groupBy { it.orderId }
        val costsByOwner = costs.groupBy { it.ownerType to it.ownerId }
        groups.map { group ->
            val members = ordersByGroup[group.id].orEmpty()
            val triples = members.map { order ->
                val ownLines = linesByOrder[order.id].orEmpty()
                val ownCosts = costsByOwner["ORDER" to order.id].orEmpty() +
                    ownLines.flatMap { costsByOwner["LINE" to it.id].orEmpty() }
                Triple(order.toDomain(), ownLines.map { it.toDomain() }, ownCosts.map { it.toDomain() })
            }
            OrderCalculator.summarizeGroup(group.toDomain(), triples, costsByOwner["GROUP" to group.id].orEmpty().map { it.toDomain() })
        }
    }.flowOn(Dispatchers.IO)

    override fun observeGroup(groupId: UUID): Flow<GroupDetails?> =
        combine(
            dao.observeGroup(groupId.toString()), dao.observeGroupOrders(groupId.toString()),
            dao.observeGroupLineCount(groupId.toString()), dao.observeGroupCostCount(groupId.toString()),
        ) { _, _, _, _ -> Unit }.map {
            database.withTransaction {
                val group = dao.getGroup(groupId.toString()) ?: return@withTransaction null
                val orders = dao.getGroupOrders(group.id)
                val ids = orders.map { it.id }
                val lines = ids.chunked(500).flatMap { dao.getLinesForOrders(it) }.groupBy { it.orderId }
                val costs = ids.chunked(500).flatMap { dao.getCostsForOwners("ORDER", it) }.groupBy { it.ownerId }
                val lineCosts = lines.values.flatten().map { it.id }.chunked(500)
                    .flatMap { dao.getCostsForOwners("LINE", it) }.groupBy { it.ownerId }
                val groupCosts = dao.getGroupCosts(group.id).map { it.toDomain() }
                val triples = orders.map { order ->
                    val ownLines = lines[order.id].orEmpty()
                    val ownCosts = costs[order.id].orEmpty() + ownLines.flatMap { lineCosts[it.id].orEmpty() }
                    Triple(order.toDomain(), ownLines.map { it.toDomain() }, ownCosts.map { it.toDomain() })
                }
                GroupDetails(
                    OrderCalculator.summarizeGroup(group.toDomain(), triples, groupCosts),
                    triples.map { (order, ownLines, ownCosts) ->
                        OrderSummary(order, group.number, GroupState.valueOf(group.state),
                            ownLines.joinToString(", ") { it.productNameSnapshot }.take(160),
                            OrderCalculator.calculate(order, ownLines, ownCosts),
                            orderReceiptState(order.fulfillment.received, ownLines.map { it.receipt }))
                    },
                    groupCosts,
                )
            }
        }.flowOn(Dispatchers.IO)

    override fun observeProducts(query: String, limit: Int): Flow<List<Product>> {
        val search = SearchQuery(query)
        val maxResults = limit.coerceAtLeast(1)
        return dao.observeProducts(if (search.isEmpty) maxResults else -1)
            .map { items ->
                val matches = if (search.isEmpty) items else items.mapNotNull { product ->
                    search.rank(listOf(product.name, product.article, product.normalizedArticle, product.aliasesJson, product.brand))
                        ?.let { product to it }
                }.sortedBy { it.second }.take(maxResults).map { it.first }
                matches.map { it.toDomain() }
            }
            .flowOn(Dispatchers.IO)
    }

    override suspend fun latestCatalogPosition(productId: UUID, excludeOrderId: UUID?): CatalogPositionSource? =
        database.withTransaction {
            val line = dao.getLatestCatalogLine(productId.toString(), excludeOrderId?.toString())
                ?: return@withTransaction null
            val order = checkNotNull(dao.getOrder(line.orderId))
            CatalogPositionSource(
                line = line.toDomain().copy(images = dao.getLineImages(line.id).map { it.jpeg }),
                orderDate = LocalDate.parse(order.date),
                orderTitle = order.counterparty,
            )
        }

    override fun observeProductHistory(productId: UUID): Flow<ProductPriceHistory?> = combine(
        dao.observeProduct(productId.toString()),
        dao.observePriceRecords(productId.toString()),
        dao.observeProductLines(productId.toString()),
        dao.observeProductImageCount(productId.toString()),
    ) { product, records, lines, _ ->
        if (product == null) null else {
            val orders = lines.map { it.orderId }.distinct().chunked(500)
                .flatMap { dao.getOrdersByIds(it) }.associateBy { it.id }
            val imagesByLine = lines.map { it.id }.chunked(500)
                .flatMap { dao.getImagesForLines(it) }.groupBy { it.lineId }
            val recordsByLine = records.groupBy { it.sourceLineId }
            ProductPriceHistory(product.toDomain(), lines.mapNotNull { line ->
                val order = orders[line.orderId] ?: return@mapNotNull null
                val source = line.toDomain().copy(images = imagesByLine[line.id].orEmpty().map { it.jpeg })
                val views = recordsByLine[line.id].orEmpty().map {
                    PriceRecordView(it.toDomain(), order.number, source.deliveryWeight, order.orderRate?.decimal(),
                        source.deliveryTariff, source.actualWeight, source.productUrl, source.temporaryProductUrl, source.images)
                }
                ru.liftzip.orders.domain.model.PriceHistoryLine(
                    source, order.toDomain(),
                    views.firstOrNull { it.record.type == PriceEventType.SALE },
                    views.firstOrNull { it.record.type == PriceEventType.PURCHASE },
                )
            }.sortedWith(compareByDescending<ru.liftzip.orders.domain.model.PriceHistoryLine> { it.order.date }
                .thenByDescending { it.order.number }.thenBy { it.sourceLineId }))
        }
    }.flowOn(Dispatchers.IO)

    override fun observeOrderProblems(orderId: UUID?): Flow<List<OrderProblem>> =
        problemsDao.observeProblems(orderId?.toString()).map { rows -> rows.map { it.toDomain() } }.flowOn(Dispatchers.IO)

    override fun observeActiveProblemOrderIds(): Flow<Set<UUID>> =
        problemsDao.observeActiveOrderIds().map { ids -> ids.map { it.uuid() }.toSet() }.flowOn(Dispatchers.IO)

    override suspend fun saveOrderProblem(orderId: UUID, problemId: UUID, expectedRevision: Long?, reason: String, comment: String) =
        withContext(Dispatchers.IO) {
            database.withTransaction {
                val cleanReason = reason.trim()
                val cleanComment = comment.trim()
                if (cleanReason.isEmpty()) throw DomainValidationException("Укажите причину")
                if (dao.getOrder(orderId.toString()) == null) throw DomainValidationException("Заказ не найден")
                val previous = problemsDao.get(problemId.toString())
                if (expectedRevision == null) {
                    if (previous != null) {
                        if (previous.orderId == orderId.toString() && previous.reason == cleanReason && previous.comment == cleanComment) return@withTransaction
                        throw DomainValidationException("Идентификатор проблемы уже используется")
                    }
                    if (problemsDao.activeForOrder(orderId.toString()) != null) throw DomainValidationException("Заказ уже на контроле")
                    val now = Instant.now().epoch()
                    problemsDao.insert(OrderProblemEntity(problemId.toString(), orderId.toString(), cleanReason, cleanComment,
                        now, now, null, "", 1))
                } else {
                    val old = previous?.takeIf { it.orderId == orderId.toString() && it.resolvedAt == null }
                        ?: throw DomainValidationException("Активная проблема не найдена")
                    if (old.reason == cleanReason && old.comment == cleanComment) return@withTransaction
                    if (old.revision != expectedRevision) throw DomainValidationException("Проблема изменилась. Откройте её заново")
                    problemsDao.update(old.copy(reason = cleanReason, comment = cleanComment,
                        updatedAt = maxOf(Instant.now().epoch(), old.updatedAt), revision = old.revision + 1))
                }
            }
        }

    override suspend fun resolveOrderProblem(problemId: UUID, expectedRevision: Long, resolution: String) = withContext(Dispatchers.IO) {
        database.withTransaction {
            val old = problemsDao.get(problemId.toString()) ?: throw DomainValidationException("Проблема не найдена")
            val result = resolution.trim()
            if (old.resolvedAt != null) {
                if (old.resolution == result) return@withTransaction
                throw DomainValidationException("Проблема уже решена")
            }
            if (old.revision != expectedRevision) throw DomainValidationException("Проблема изменилась. Откройте её заново")
            val now = maxOf(Instant.now().epoch(), old.updatedAt)
            problemsDao.update(old.copy(resolvedAt = now, resolution = result, updatedAt = now, revision = old.revision + 1))
        }
    }

    override fun observeReceiptPositions(orderId: UUID?): Flow<List<ReceiptPosition>> =
        dao.observeReceiptPositions(orderId?.toString()).map { rows ->
            rows.map { row ->
                ReceiptPosition(
                    row.id.uuid(), row.orderId.uuid(), row.orderNumber, row.orderTitle, row.groupNumber,
                    row.name, row.article,
                    ReceiptProgress(row.orderedQuantity?.decimal(), row.receivedQuantity?.decimal(), row.receiptComplete),
                    row.imageId?.uuid(),
                    orderStage = OrderFulfillment(withdrawn = row.withdrawn, transferred = row.transferred,
                        paid = row.paid, received = row.orderReceived).stage,
                    deliveryWeight = row.deliveryWeight?.decimal(),
                    deliveryTariff = row.deliveryTariff?.decimal(),
                    deliveryRate = row.deliveryRate?.decimal(),
                )
            }
        }.flowOn(Dispatchers.IO)

    override suspend fun receiptImage(imageId: UUID): ByteArray? = withContext(Dispatchers.IO) {
        dao.receiptImage(imageId.toString())
    }

    override fun observeEmptyReceiptOrders() = dao.observeEmptyReceiptOrders()
        .map { orders -> orders.map { it.toDomain() } }.flowOn(Dispatchers.IO)

    override suspend fun setLineReceipt(lineId: UUID, expected: ReceiptProgress, desired: ReceiptProgress) =
        withContext(Dispatchers.IO) {
            database.withTransaction {
                val line = dao.getOrderLine(lineId.toString()) ?: throw DomainValidationException("Позиция не найдена")
                val order = dao.getOrder(line.orderId) ?: throw DomainValidationException("Заказ не найден")
                val group = dao.getGroup(order.groupId) ?: throw DomainValidationException("Группа не найдена")
                if (!order.toDomain().isFormed(GroupState.valueOf(group.state))) throw DomainValidationException("Сначала завершите формирование группы")
                val current = line.toDomain().receipt
                val updated = current.withReceived(desired.received, desired.complete)
                if (!updated.sameValues(desired)) throw DomainValidationException("Некорректное количество приёмки")
                if (current.sameValues(updated)) return@withTransaction
                if (!current.sameValues(expected)) throw DomainValidationException("Количество уже изменилось. Откройте позицию снова")
                val now = Instant.now()
                updateLineReceipt(line, updated, now)
                val complete = dao.getOrderLines(order.id).all { it.receiptComplete }
                dao.updateOrder(order.copy(received = complete, updatedAt = now.epoch(), revision = order.revision + 1))
                updateGroupProgress(group, now)
            }
        }

    private suspend fun updateLineReceipt(line: OrderLineEntity, progress: ReceiptProgress, now: Instant): Boolean {
        if (line.toDomain().receipt.sameValues(progress)) return false
        val updated = line.copy(
            receivedQuantity = progress.received?.canonical(), receiptComplete = progress.complete,
            updatedAt = now.epoch(), revision = line.revision + 1,
        )
        dao.updateLine(updated)
        dao.insertChangeEvent(ChangeEventEntity(
            id = UUID.randomUUID().toString(), entityType = "ORDER", entityId = line.orderId,
            changeType = "LINE_RECEIPT_UPDATED", eventAt = now.epoch(), localUser = "local",
            beforeJson = Json.encodeToString(OrderLineEntity.serializer(), line),
            afterJson = Json.encodeToString(OrderLineEntity.serializer(), updated),
        ))
        return true
    }

    private suspend fun updateGroupProgress(group: SettlementGroupEntity, now: Instant, membershipChanged: Boolean = false) {
        val state = if (group.state == GroupState.FORMING.name) GroupState.FORMING
        else groupProgressState(dao.getGroupOrders(group.id).map { it.toDomain().fulfillment })
        if (state.name != group.state || membershipChanged) dao.updateGroup(group.copy(
            state = state.name, updatedAt = now.epoch(), revision = group.revision + 1,
        ))
    }

    override suspend fun setOrderAction(
        orderId: UUID,
        action: OrderAction,
        checked: Boolean,
    ) = withContext(Dispatchers.IO) {
        database.withTransaction {
            val old = dao.getOrder(orderId.toString()) ?: throw DomainValidationException("Заказ не найден")
            val group = dao.getGroup(old.groupId) ?: throw DomainValidationException("Группа не найдена")
            if (!old.toDomain().isFormed(GroupState.valueOf(group.state))) throw DomainValidationException("Сначала завершите формирование группы")
            val progress = old.toDomain().fulfillment.withAction(action, checked)
            val now = Instant.now()
            var linesChanged = false
            if (action == OrderAction.RECEIVED) {
                for (line in dao.getOrderLines(old.id)) {
                    val current = line.toDomain().receipt
                    val target = if (checked) current.receivedAll() else current.withReceived(BigDecimal.ZERO)
                    if (updateLineReceipt(line, target, now)) linesChanged = true
                }
            }
            if (progress == old.toDomain().fulfillment && !linesChanged) return@withTransaction
            val updated = old.copy(
                withdrawn = progress.withdrawn, transferred = progress.transferred, received = progress.received,
                paid = progress.paid,
                updatedAt = now.epoch(), revision = old.revision + 1,
            )
            dao.updateOrder(updated)
            updateGroupProgress(group, now)
            dao.insertChangeEvent(ChangeEventEntity(
                id = UUID.randomUUID().toString(), entityType = "ORDER", entityId = old.id,
                changeType = "FULFILLMENT_${action.name}", eventAt = now.epoch(), localUser = "local",
                beforeJson = Json.encodeToString(OrderEntity.serializer(), old),
                afterJson = Json.encodeToString(OrderEntity.serializer(), updated),
            ))
        }
    }

    override suspend fun deleteOrder(orderId: UUID) = withContext(Dispatchers.IO) {
        database.withTransaction {
            val old = dao.getOrder(orderId.toString()) ?: return@withTransaction
            val invoice = deliveryDao.invoice(old.id)
            if (invoice?.amountMinor != null || deliveryDao.payments(old.id).isNotEmpty()) {
                throw DomainValidationException("У заказа есть счёт или оплаты доставки. Удаление не должно стирать финансовые записи")
            }
            val group = dao.getGroup(old.groupId) ?: throw DomainValidationException("Группа не найдена")
            val lines = dao.getOrderLines(old.id)
            val costs = dao.getOrderCosts(old.id)
            val now = Instant.now()
            val before = JsonObject(mapOf(
                "orderData" to Json.parseToJsonElement(auditJson(old, lines, costs)),
                "deliveryDraft" to Json.encodeToJsonElement(DeliveryInvoiceEntity.serializer().nullable, invoice),
                "orderProblems" to Json.encodeToJsonElement(ListSerializer(OrderProblemEntity.serializer()), problemsDao.getForOrder(old.id)),
            ))
            // Preserve numbering even when the highest numbered order is removed.
            dao.putMetadata(AppMetadataEntity("order_number_high_water", (dao.nextOrderNumber() - 1).toString()))
            dao.insertChangeEvent(ChangeEventEntity(UUID.randomUUID().toString(), "ORDER", old.id,
                "DELETED", now.epoch(), "local", before.toString(), null))
            dao.deleteOrderCosts(old.id)
            dao.deleteOrder(old.id)
            if (group.state != GroupState.FORMING.name) {
                val remaining = dao.getGroupOrders(group.id)
                val state = groupProgressState(remaining.map { it.toDomain().fulfillment })
                dao.updateGroup(group.copy(state = state.name, updatedAt = now.epoch(), revision = group.revision + 1))
            }
        }
    }

    override suspend fun catalogProduct(id: UUID): Product = withContext(Dispatchers.IO) {
        dao.getProduct(id.toString())?.toDomain() ?: throw DomainValidationException("Товар не найден")
    }

    override suspend fun editPosition(orderId: UUID, lineId: UUID, expectedProductId: UUID, edit: PositionEdit) {
        withContext(Dispatchers.IO) {
            database.withTransaction {
                val order = dao.getOrder(orderId.toString()) ?: throw DomainValidationException("Заказ не найден")
                val group = dao.getGroup(order.groupId) ?: throw DomainValidationException("Группа не найдена")
                val old = dao.getOrderLine(lineId.toString()) ?: throw DomainValidationException("Позиция не найдена")
                if (!order.toDomain().isFormed(GroupState.valueOf(group.state)) ||
                    old.orderId != order.id || old.productId != expectedProductId.toString()
                ) throw DomainValidationException("Позиция изменилась. Откройте заказ снова")
                val changed = when (edit) {
                    is PositionEdit.Correct -> {
                        val before = PositionText(old.productNameSnapshot, old.articleSnapshot.orEmpty(),
                            old.temporaryProductUrl.orEmpty(), old.productUrl.orEmpty())
                        if (before != edit.expected) throw DomainValidationException("Позиция уже изменена")
                        val next = edit.replacement
                        if (next.name.isBlank()) throw DomainValidationException("Укажите название")
                        old.copy(
                            productNameSnapshot = if (next.name == before.name) old.productNameSnapshot else next.name.trim(),
                            articleSnapshot = if (next.article == before.article) old.articleSnapshot else next.article.trim().ifEmpty { null },
                            temporaryProductUrl = if (next.temporaryUrl == before.temporaryUrl) old.temporaryProductUrl else next.temporaryUrl.ifBlank { null },
                            productUrl = if (next.url == before.url) old.productUrl else next.url.ifBlank { null },
                        )
                    }
                    is PositionEdit.ConfirmRelink -> old.copy(productId = edit.targetId.toString())
                }
                if (old == changed) return@withTransaction
                val now = Instant.now().epoch()
                val updated = changed.copy(updatedAt = now, revision = old.revision + 1)
                val relink = old.productId != updated.productId
                suspend fun snapshot(line: OrderLineEntity): String {
                    val fields = Json.encodeToJsonElement(OrderLineEntity.serializer(), line) as JsonObject
                    val entry = if (!relink) fields else {
                        val product = dao.getProduct(line.productId) ?: throw DomainValidationException("Товар не найден")
                        val label = listOfNotNull(product.name, product.article).joinToString(" · ")
                        JsonObject(fields + ("catalogLabel" to JsonPrimitive(label)))
                    }
                    return JsonObject(mapOf("lines" to kotlinx.serialization.json.JsonArray(listOf(entry)))).toString()
                }
                val beforeJson = snapshot(old)
                val afterJson = snapshot(updated)
                dao.updateLine(updated)
                if (relink) {
                    for (type in listOf(PriceEventType.SALE, PriceEventType.PURCHASE)) {
                        val record = dao.getPriceRecord(old.id, type.name) ?: continue
                        dao.updatePriceRecord(record.copy(productId = updated.productId,
                            updatedAt = now, revision = record.revision + 1))
                    }
                }
                dao.updateOrder(order.copy(updatedAt = now, revision = order.revision + 1))
                dao.insertChangeEvent(ChangeEventEntity(id = UUID.randomUUID().toString(),
                    entityType = "ORDER", entityId = order.id,
                    changeType = if (relink) "PRODUCT_RELINKED" else "UPDATED",
                    eventAt = now, localUser = "local", beforeJson = beforeJson, afterJson = afterJson))
            }
        }
    }

    override suspend fun saveOrder(command: SaveOrderCommand): UUID = withContext(Dispatchers.IO) {
        database.withTransaction {
            dao.getOrderCommand(command.commandId.toString())?.let { return@withTransaction it.orderId.uuid() }
            OrderValidator.validate(command)
            val now = Instant.now()
            val existing = command.orderId?.let { dao.getOrder(it.toString()) }
                ?: throwIfMissingId(command.orderId)
            val group = if (existing == null) {
                dao.getFormingGroup() ?: createInitialGroupIfNeeded(now)
            } else {
                dao.getGroup(existing.groupId) ?: throw DomainValidationException("Группа заказа не найдена")
            }
            val formed = existing?.toDomain()?.isFormed(GroupState.valueOf(group.state)) == true
            if (existing != null && formed) {
                validateFormedOrderEdit(existing, command, GroupState.valueOf(group.state))
            }
            val orderId = existing?.id ?: (command.creationId ?: UUID.randomUUID()).toString()
            val orderNumber = existing?.number ?: dao.nextOrderNumber()
            val payment = Money.fromRubles(command.receivedPayment)
            var order = OrderEntity(
                id = orderId, number = orderNumber, date = command.date.toString(),
                counterparty = command.counterparty.trim(), groupId = group.id,
                receivedPaymentMinor = payment.minorUnits, comment = command.comment,
                costsConfirmed = command.costsConfirmed, calculationState = CalculationState.INCOMPLETE.name,
                createdAt = existing?.createdAt ?: now.epoch(), updatedAt = now.epoch(),
                revision = (existing?.revision ?: 0) + 1,
                manualDeliveryPriceMinor = command.manualDeliveryPrice?.let { Money.fromRubles(it).minorUnits },
                orderRate = command.orderRate?.canonical(),
                withdrawn = existing?.withdrawn ?: false,
                transferred = existing?.transferred ?: false,
                paid = existing?.paid ?: false,
                received = existing?.received ?: false,
                carriedForward = existing?.carriedForward ?: false,
            )
            if (existing == null) dao.insertOrder(order) else dao.updateOrder(order)

            val oldLines = if (existing == null) emptyList() else dao.getOrderLines(orderId)
            val oldCosts = if (existing == null) emptyList() else dao.getOrderCosts(orderId)
            val resolvedLines = command.lines.map { draft ->
                val old = draft.id?.let { id -> oldLines.firstOrNull { it.id == id.toString() } }
                if (formed && old != null) {
                    // Closed position data is owned by editPosition and receipt operations.
                    val sale = draft.saleUnitPrice?.let { Money.fromRubles(it).minorUnits }
                    val comment = draft.comment.ifBlank { null }
                    return@map if (sale == old.saleUnitPriceMinor && comment == old.comment) old else old.copy(
                        saleUnitPriceMinor = sale, comment = comment, revision = old.revision + 1, updatedAt = now.epoch())
                }
                val product = resolveProduct(draft, now)
                val receipt = ReceiptProgress(draft.quantity).let { initial ->
                    val previous = old?.toDomain()?.receipt ?: return@let initial
                    if (previous.received == null && previous.complete) initial.receivedAll()
                    else initial.withReceived(previous.received, previous.complete && draft.quantity == null)
                }
                OrderLineEntity(
                    id = old?.id ?: (draft.id ?: UUID.randomUUID()).toString(), orderId = orderId, productId = product.id,
                    productNameSnapshot = draft.productName.trim(), articleSnapshot = draft.article?.trim()?.ifEmpty { null },
                    quantity = draft.quantity?.stripTrailingZeros()?.toPlainString(),
                    saleUnitPriceMinor = draft.saleUnitPrice?.let { Money.fromRubles(it).minorUnits },
                    purchaseUnitPrice = draft.purchaseUnitPrice?.canonical(),
                    purchaseCurrency = draft.purchaseCurrency?.name, purchaseRate = draft.purchaseRate?.canonical(),
                    createdAt = old?.createdAt ?: now.epoch(), updatedAt = now.epoch(),
                    revision = (old?.revision ?: 0) + 1,
                    deliveryWeight = draft.deliveryWeight?.canonical(), deliveryTariff = draft.deliveryTariff?.canonical(),
                    deliveryRate = if (draft.deliveryWeight != null || draft.deliveryTariff != null || draft.deliveryPlanDate != null)
                        command.orderRate?.canonical() else null,
                    deliveryPlanDate = draft.deliveryPlanDate?.toString(), productUrl = draft.productUrl,
                    temporaryProductUrl = draft.temporaryProductUrl,
                    actualWeight = draft.actualWeight?.canonical(),
                    comment = draft.comment.ifBlank { null },
                    receivedQuantity = receipt.received?.canonical(), receiptComplete = receipt.complete,
                )
            }
            // Сначала удаляем полиморфные расходы, пока исходные позиции ещё доступны.
            dao.deleteOrderCosts(orderId)
            dao.deleteRemovedLines(orderId, resolvedLines.map { it.id })
            resolvedLines.forEach { line ->
                if (formed) {
                    val previous = oldLines.single { it.id == line.id }
                    if (line != previous) dao.updateLine(line)
                    if (line.saleUnitPriceMinor != previous.saleUnitPriceMinor) {
                        if (line.saleUnitPriceMinor != null && line.quantity != null)
                            upsertPriceRecord(order, line, PriceEventType.SALE, now)
                        else dao.deletePriceRecord(line.id, PriceEventType.SALE.name)
                    }
                    return@forEach
                }
                if (oldLines.any { it.id == line.id }) dao.updateLine(line) else dao.insertLine(line)
                dao.deleteLineImages(line.id)
                command.lines[resolvedLines.indexOf(line)].images.forEachIndexed { position, bytes ->
                    dao.insertLineImage(OrderLineImageEntity(UUID.randomUUID().toString(), line.id, position, bytes))
                }
                syncPriceRecords(order, line, now)
            }
            syncOrderCosts(orderId, command.costs, command.lines, resolvedLines, oldCosts, now)
            val domainOrder = order.toDomain()
            val domainLines = resolvedLines.map { it.toDomain() }
            val domainCosts = dao.getOrderCosts(orderId).map { it.toDomain() }
            val calculation = OrderCalculator.calculate(domainOrder, domainLines, domainCosts)
            order = order.copy(
                calculationState = if (calculation.isComplete) CalculationState.PRELIMINARY.name
                else CalculationState.INCOMPLETE.name,
                received = if (resolvedLines.isEmpty()) order.received else resolvedLines.all { it.receiptComplete },
            )
            dao.updateOrder(order)
            updateGroupProgress(group, now)
            dao.insertChangeEvent(
                ChangeEventEntity(
                    id = UUID.randomUUID().toString(), entityType = "ORDER", entityId = orderId,
                    changeType = if (existing == null) "CREATED" else "UPDATED", eventAt = now.epoch(),
                    localUser = "local", beforeJson = existing?.let { auditJson(it, oldLines, oldCosts) },
                    afterJson = auditJson(order, resolvedLines, dao.getOrderCosts(orderId)),
                ),
            )
            dao.insertOrderCommand(OrderCommandEntity(command.commandId.toString(), orderId, now.epoch()))
            orderId.uuid()
        }
    }

    override suspend fun saveGroupCosts(command: SaveGroupCostsCommand) = withContext(Dispatchers.IO) {
        database.withTransaction {
            val group = dao.getGroup(command.groupId.toString())
                ?: throw DomainValidationException("Группа не найдена")
            command.costs.forEach { OrderValidator.validateCost(it, "Группа") }
            val now = Instant.now()
            val oldCosts = dao.getGroupCosts(group.id)
            dao.deleteGroupCosts(group.id)
            command.costs.forEach { draft ->
                val old = draft.id?.let { id -> oldCosts.firstOrNull { it.id == id.toString() } }
                dao.insertCost(draft.toEntity(CostOwnerType.GROUP, group.id.uuid(), old, now))
            }
            dao.updateGroup(group.copy(
                costsConfirmed = command.costsConfirmed, updatedAt = now.epoch(), revision = group.revision + 1,
            ))
            dao.insertChangeEvent(
                ChangeEventEntity(
                    UUID.randomUUID().toString(), "GROUP", group.id, "COSTS_UPDATED", now.epoch(),
                    "local", groupAuditJson(group.costsConfirmed, oldCosts),
                    groupAuditJson(command.costsConfirmed, dao.getGroupCosts(group.id)),
                ),
            )
        }
    }

    override suspend fun finishGroup(command: FinishGroupCommand): FinishGroupResult = withContext(Dispatchers.IO) {
        database.withTransaction {
            dao.getGroupCommand(command.commandId.toString())?.let { previous ->
                return@withTransaction FinishGroupResult(
                    completedGroupId = previous.groupId.uuid(), nextGroupId = previous.nextGroupId.uuid(), wasRepeated = true,
                )
            }
            val group = dao.getGroup(command.groupId.toString())
                ?: throw DomainValidationException("Группа не найдена")
            if (group.state != GroupState.FORMING.name) {
                throw DomainValidationException("Формирование этой группы уже завершено")
            }
            val now = Instant.now()
            val next = finishFormation(group, dao.getGroupOrders(group.id), command.commandId, now)
            FinishGroupResult(group.id.uuid(), next.id.uuid(), false)
        }
    }

    override suspend fun transferOrders(sourceGroupId: UUID, orderIds: Set<UUID>, destinationGroupId: UUID?): SettlementGroup =
        withContext(Dispatchers.IO) {
            database.withTransaction {
                val source = dao.getGroup(sourceGroupId.toString()) ?: throw DomainValidationException("Группа не найдена")
                if (source.state == GroupState.COMPLETED.name) throw DomainValidationException("Группа уже выполнена")
                if (orderIds.isEmpty()) throw DomainValidationException("Выберите заказы для переноса")
                val members = dao.getGroupOrders(source.id)
                val selected = members.filter { it.id.uuid() in orderIds }
                if (selected.size != orderIds.size || selected.any { it.toDomain().fulfillment.isComplete }) {
                    throw DomainValidationException("Состав или отметки заказов изменились. Выберите заказы заново")
                }
                val remaining = members.filterNot { it.id.uuid() in orderIds }
                if (remaining.isEmpty()) throw DomainValidationException("Оставьте хотя бы один заказ в текущей группе")

                val now = Instant.now()
                val sourceForming = source.state == GroupState.FORMING.name
                val destination = if (sourceForming) {
                    if (destinationGroupId != null) throw DomainValidationException("Сначала завершите формирование текущей группы")
                    finishFormation(source, remaining, UUID.randomUUID(), now)
                } else {
                    val target = destinationGroupId?.let { dao.getGroup(it.toString()) }
                        ?: throw DomainValidationException("Выберите существующую следующую группу")
                    if (target.number <= source.number || target.state == GroupState.COMPLETED.name) {
                        throw DomainValidationException("Выберите более позднюю незавершённую группу")
                    }
                    target
                }
                for (order in selected) {
                    val updated = order.copy(
                        groupId = destination.id, carriedForward = order.toDomain().isFormed(GroupState.valueOf(source.state)),
                        updatedAt = now.epoch(), revision = order.revision + 1,
                    )
                    dao.updateOrder(updated)
                    dao.insertChangeEvent(ChangeEventEntity(
                        id = UUID.randomUUID().toString(), entityType = "ORDER", entityId = order.id,
                        changeType = "GROUP_TRANSFERRED", eventAt = now.epoch(), localUser = "local",
                        beforeJson = Json.encodeToString(OrderEntity.serializer(), order),
                        afterJson = Json.encodeToString(OrderEntity.serializer(), updated),
                    ))
                }
                if (!sourceForming) updateGroupProgress(source, now, membershipChanged = true)
                updateGroupProgress(destination, now, membershipChanged = true)
                checkNotNull(dao.getGroup(destination.id)).toDomain()
            }
        }

    /** Called inside the transaction after selecting the orders which stay in the current group. */
    private suspend fun finishFormation(
        group: SettlementGroupEntity, remaining: List<OrderEntity>, commandId: UUID, now: Instant,
    ): SettlementGroupEntity {
        if (remaining.isEmpty()) throw DomainValidationException("Пустую группу нельзя отправить на расчёт")
        dao.updateGroup(group.copy(
            state = groupProgressState(remaining.map { it.toDomain().fulfillment }).name,
            completedAt = now.epoch(), updatedAt = now.epoch(), revision = group.revision + 1,
        ))
        val next = SettlementGroupEntity(
            id = UUID.randomUUID().toString(), number = dao.nextGroupNumber(), state = GroupState.FORMING.name,
            costsConfirmed = false, createdAt = now.epoch(), completedAt = null,
            updatedAt = now.epoch(), revision = 1,
        )
        dao.insertGroup(next)
        dao.insertGroupCommand(GroupCommandEntity(commandId.toString(), group.id, next.id, now.epoch()))
        return next
    }

    private suspend fun loadOrderDetails(orderId: String): OrderDetails? =
        database.withTransaction {
            val order = dao.getOrder(orderId) ?: return@withTransaction null
            val group = dao.getGroup(order.groupId) ?: return@withTransaction null
            val lines = dao.getOrderLines(order.id)
            val photos = lines.map { it.id }.chunked(500).flatMap { dao.getImagesForLines(it) }.groupBy { it.lineId }
            OrderDetails(
                order = order.toDomain(), group = group.toDomain(),
                lines = lines.map { line -> line.toDomain().copy(images = photos[line.id].orEmpty().map { it.jpeg }) },
                costs = dao.getOrderCosts(order.id).map { it.toDomain() },
                history = dao.getOrderHistory(order.id).map { it.toDomain() },
            )
        }

    private fun toSummary(
        order: OrderEntity,
        group: SettlementGroupEntity,
        lines: List<OrderLineEntity>,
        costs: List<CostEntryEntity>,
    ): OrderSummary = OrderSummary(
        order = order.toDomain(), groupNumber = group.number, groupState = GroupState.valueOf(group.state),
        composition = lines.joinToString(", ") { it.productNameSnapshot }.take(160),
        calculation = OrderCalculator.calculate(order.toDomain(), lines.map { it.toDomain() }, costs.map { it.toDomain() }),
        receiptState = orderReceiptState(order.received, lines.map { it.toDomain().receipt }),
    )

    private suspend fun createInitialGroupIfNeeded(now: Instant): SettlementGroupEntity {
        if (dao.nextGroupNumber() != 1L) throw DomainValidationException("Нет формируемой группы")
        val group = SettlementGroupEntity(
            id = UUID.randomUUID().toString(), number = 1, state = GroupState.FORMING.name,
            costsConfirmed = false, createdAt = now.epoch(), completedAt = null,
            updatedAt = now.epoch(), revision = 1,
        )
        dao.insertGroup(group)
        return group
    }

    private suspend fun resolveProduct(draft: OrderLineDraft, now: Instant): ProductEntity {
        draft.productId?.let { id ->
            return dao.getProduct(id.toString()) ?: throw DomainValidationException("Выбранный товар не найден")
        }
        val normalized = normalizeArticle(draft.article)
        dao.reusableProducts(normalized).firstOrNull { it.name.productIdentityKey() == draft.productName.productIdentityKey() }?.let { return it }
        val product = ProductEntity(
            id = UUID.randomUUID().toString(), name = draft.productName.trim(), article = draft.article?.trim()?.ifEmpty { null },
            normalizedArticle = normalized, brand = null, aliasesJson = "[]", createdAt = now.epoch(),
            updatedAt = now.epoch(), revision = 1,
        )
        dao.insertProduct(product)
        return product
    }

    private suspend fun syncPriceRecords(order: OrderEntity, line: OrderLineEntity, now: Instant) {
        if (line.saleUnitPriceMinor != null && line.quantity != null) {
            upsertPriceRecord(order, line, PriceEventType.SALE, now)
        } else {
            dao.deletePriceRecord(line.id, PriceEventType.SALE.name)
        }
        if (line.quantity != null && line.purchaseUnitPrice != null && line.purchaseCurrency != null && line.purchaseRate != null) {
            upsertPriceRecord(order, line, PriceEventType.PURCHASE, now)
        } else {
            dao.deletePriceRecord(line.id, PriceEventType.PURCHASE.name)
        }
    }

    private suspend fun upsertPriceRecord(
        order: OrderEntity,
        line: OrderLineEntity,
        type: PriceEventType,
        now: Instant,
    ) {
        val old = dao.getPriceRecord(line.id, type.name)
        val isSale = type == PriceEventType.SALE
        val record = PriceRecordEntity(
            id = old?.id ?: UUID.randomUUID().toString(), productId = line.productId, sourceLineId = line.id,
            orderId = order.id, type = type.name,
            eventAt = java.time.LocalDate.parse(order.date).atStartOfDay().toInstant(ZoneOffset.UTC).epoch(),
            price = if (isSale) Money(requireNotNull(line.saleUnitPriceMinor)).toBigDecimal().canonical() else line.purchaseUnitPrice!!,
            currency = if (isSale) Currency.RUB.name else line.purchaseCurrency!!,
            rate = if (isSale) "1" else line.purchaseRate!!, quantity = requireNotNull(line.quantity),
            preliminary = !isSale, createdAt = old?.createdAt ?: now.epoch(), updatedAt = now.epoch(),
            revision = (old?.revision ?: 0) + 1,
        )
        if (old == null) dao.insertPriceRecord(record) else dao.updatePriceRecord(record)
    }

    private suspend fun syncOrderCosts(
        orderId: String,
        orderCosts: List<CostDraft>,
        lineDrafts: List<OrderLineDraft>,
        lines: List<OrderLineEntity>,
        oldCosts: List<CostEntryEntity>,
        now: Instant,
    ) {
        orderCosts.forEach { draft ->
            val old = draft.id?.let { id -> oldCosts.firstOrNull { it.id == id.toString() } }
            dao.insertCost(draft.toEntity(CostOwnerType.ORDER, orderId.uuid(), old, now))
        }
        lineDrafts.forEachIndexed { index, draft ->
            val line = lines[index]
            draft.costs.forEach { cost ->
                val old = cost.id?.let { id -> oldCosts.firstOrNull { it.id == id.toString() } }
                dao.insertCost(cost.toEntity(CostOwnerType.LINE, line.id.uuid(), old, now))
            }
        }
    }

    private fun CostDraft.toEntity(
        ownerType: CostOwnerType,
        ownerId: UUID,
        old: CostEntryEntity?,
        now: Instant,
    ) = CostEntryEntity(
        id = old?.id ?: UUID.randomUUID().toString(), ownerType = ownerType.name, ownerId = ownerId.toString(),
        kind = kind.name, amount = amount.canonical(), currency = currency.name, rate = rate.canonical(),
        isConfirmed = isConfirmed, date = date.toString(), comment = comment,
        createdAt = old?.createdAt ?: now.epoch(), updatedAt = now.epoch(), revision = (old?.revision ?: 0) + 1,
    )

    private suspend fun validateFormedOrderEdit(existing: OrderEntity, command: SaveOrderCommand, group: GroupState) {
        val canEditSalePrice = existing.toDomain().fulfillment.canEditSalePrice(group, existing.carriedForward)
        val oldLines = dao.getOrderLines(existing.id).sortedBy { it.id }
        val newLines = command.lines.sortedBy { it.id.toString() }
        val sameLines = newLines.isNotEmpty() && newLines.all { new ->
            val old = oldLines.firstOrNull { it.id == new.id?.toString() } ?: return@all false
            val sameProduct = old.productId == new.productId?.toString() &&
                old.productNameSnapshot == new.productName.trim() &&
                old.articleSnapshot == new.article?.trim()?.ifEmpty { null }
            val sameQuantity = old.quantity?.decimal()?.let { previous ->
                new.quantity?.compareTo(previous) == 0
            } ?: (new.quantity == null)
            sameProduct && sameQuantity &&
                old.productUrl.orEmpty() == new.productUrl.orEmpty() &&
                old.temporaryProductUrl.orEmpty() == new.temporaryProductUrl.orEmpty() &&
                (canEditSalePrice || old.saleUnitPriceMinor == new.saleUnitPrice?.let { Money.fromRubles(it).minorUnits })
        }
        if (existing.date != command.date.toString() || existing.counterparty != command.counterparty.trim() ||
            existing.receivedPaymentMinor != Money.fromRubles(command.receivedPayment).minorUnits || !sameLines
        ) {
            throw DomainValidationException(
                "Изменены поля, заблокированные на текущем этапе заказа",
            )
        }
    }

    private fun auditJson(order: OrderEntity, lines: List<OrderLineEntity>, costs: List<CostEntryEntity>): String = Json.encodeToString(
        JsonObject(
            mapOf(
                "order" to Json.encodeToJsonElement(OrderEntity.serializer(), order),
                "costs" to Json.encodeToJsonElement(kotlinx.serialization.builtins.ListSerializer(CostEntryEntity.serializer()), costs),
                "lines" to Json.encodeToJsonElement(kotlinx.serialization.builtins.ListSerializer(OrderLineEntity.serializer()), lines),
            ),
        ),
    )

    private fun groupAuditJson(confirmed: Boolean, costs: List<CostEntryEntity>): String = Json.encodeToString(
        JsonObject(mapOf(
            "costsConfirmed" to JsonPrimitive(confirmed),
            "costs" to Json.encodeToJsonElement(kotlinx.serialization.builtins.ListSerializer(CostEntryEntity.serializer()), costs),
        )),
    )

    private fun throwIfMissingId(id: UUID?): OrderEntity? = if (id == null) null
    else throw DomainValidationException("Заказ не найден")
}

private fun String.productIdentityKey(): String = Normalizer.normalize(trim(), Normalizer.Form.NFKC).lowercase(Locale.ROOT)

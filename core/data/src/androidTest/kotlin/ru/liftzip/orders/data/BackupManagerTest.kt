package ru.liftzip.orders.data

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import ru.liftzip.orders.data.backup.BackupException
import ru.liftzip.orders.data.backup.BackupManager
import ru.liftzip.orders.data.backup.BackupManifest
import ru.liftzip.orders.data.database.OrdersDatabase
import ru.liftzip.orders.data.repository.RoomOrdersRepository
import ru.liftzip.orders.domain.model.FinishGroupCommand
import ru.liftzip.orders.domain.model.OrderAction
import ru.liftzip.orders.domain.model.GroupState
import ru.liftzip.orders.domain.model.OrderLineDraft
import ru.liftzip.orders.domain.model.OrdersFilter
import ru.liftzip.orders.domain.model.SaveOrderCommand
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigDecimal
import java.security.MessageDigest
import java.time.LocalDate
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class BackupManagerTest {
    private lateinit var context: Context
    private lateinit var database: OrdersDatabase
    private lateinit var repository: RoomOrdersRepository
    private lateinit var manager: BackupManager

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, OrdersDatabase::class.java).build()
        repository = RoomOrdersRepository(database)
        manager = BackupManager(context, database)
        runBlocking { repository.initialize() }
    }

    @After fun tearDown() { database.close() }

    @Test fun exportRestorePreservesUuidAndReplacesNewerState() = runTest {
        val orderId = repository.saveOrder(orderCommand("Первый"))
        val group = repository.observeOrder(orderId).first()!!.group
        repository.finishGroup(FinishGroupCommand(UUID.randomUUID(), group.id))
        for (action in listOf(OrderAction.WITHDRAWN, OrderAction.TRANSFERRED, OrderAction.PAID)) {
            repository.setOrderAction(orderId, action, true)
        }
        val file = File(context.cacheDir, "roundtrip.zip")
        val uri = Uri.fromFile(file)
        manager.exportTo(uri)
        repository.saveOrder(orderCommand("Второй"))
        assertEquals(2, repository.observeOrders("", OrdersFilter.ALL, 50).first().size)

        manager.importFrom(uri)
        val restored = repository.observeOrders("", OrdersFilter.ALL, 50).first()
        assertEquals(1, restored.size)
        assertEquals(orderId, restored.single().order.id)
        assertEquals("Первый", restored.single().order.counterparty)
        assertTrue(restored.single().order.fulfillment.paid)
        assertEquals(GroupState.IN_DELIVERY, restored.single().groupState)
        assertTrue(File(context.filesDir, "recovery-backups").listFiles()?.isNotEmpty() == true)
    }

    @Test fun backupRoundTripRestoresPhotosDocumentsDraftAndEmptyOrderOnCleanDatabase() = runTest {
        val jpeg = byteArrayOf(1, 2, 3)
        val order = orderCommand("Товар с вложениями")
        val orderId = repository.saveOrder(order.copy(lines = order.lines.map { it.copy(images = listOf(jpeg), comment = "Комментарий позиции\nВторая строка") }))
        val details = repository.observeOrder(orderId).first()!!
        val groupId = details.group.id
        val lineId = details.lines.single().id
        val emptyId = repository.saveOrder(orderCommand("Пустой черновик").copy(lines = emptyList()))
        val document = File(context.filesDir, "order_documents/$orderId/$lineId/test.pdf").apply {
            parentFile!!.mkdirs()
            writeText("Тестовый документ")
        }
        val draft = File(context.filesDir, "mail_drafts/$groupId/$orderId.json").apply {
            parentFile!!.mkdirs()
            writeText("""{"orderId":"$orderId","subject":"Сохранённое письмо","body":"Правка"}""")
        }
        val archive = File.createTempFile("media-orders-", ".zip", context.cacheDir)
        val clean = Room.inMemoryDatabaseBuilder(context, OrdersDatabase::class.java).build()
        try {
            val inspection = manager.exportTo(Uri.fromFile(archive))
            assertTrue(inspection.includesAttachments)
            document.delete()
            draft.delete()
            val cleanRepository = RoomOrdersRepository(clean)
            cleanRepository.initialize()
            BackupManager(context, clean).importFrom(Uri.fromFile(archive))
            val restored = cleanRepository.observeOrder(orderId).first()!!
            assertTrue(restored.lines.single().images.single().contentEquals(jpeg))
            assertEquals("Комментарий позиции\nВторая строка", restored.lines.single().comment)
            assertEquals("Тестовый документ", document.readText())
            assertTrue(draft.readText().contains("Сохранённое письмо"))
            assertTrue(cleanRepository.observeOrder(emptyId).first()!!.lines.isEmpty())
        } finally {
            clean.close()
            archive.delete()
            document.delete()
            draft.delete()
        }
    }

    @Test fun legacyZipPreservesPhotosAlreadyPresentForMatchingLineIds() = runTest {
        val draft = orderCommand("Архив старого формата")
        val id = repository.saveOrder(draft.copy(lines = draft.lines.map { it.copy(images = listOf(byteArrayOf(7, 8))) }))
        repository.finishGroup(FinishGroupCommand(UUID.randomUUID(), repository.observeOrder(id).first()!!.group.id))
        OrderAction.entries.forEach { repository.setOrderAction(id, it, true) }
        val current = File.createTempFile("current-orders-", ".zip", context.cacheDir)
        val legacy = File.createTempFile("legacy-orders-", ".zip", context.cacheDir)
        try {
            manager.exportTo(Uri.fromFile(current))
            java.util.zip.ZipFile(current).use { source ->
                val manifest = source.getInputStream(source.getEntry("manifest.json")).bufferedReader()
                    .use { Json.decodeFromString(BackupManifest.serializer(), it.readText()) }
                val payload = source.getInputStream(source.getEntry("data.json")).bufferedReader()
                    .use { Json.parseToJsonElement(it.readText()).jsonObject }
                val legacyLines = payload.getValue("lines").jsonArray.map { JsonObject(it.jsonObject - setOf("comment", "receivedQuantity", "receiptComplete")) }
                val data = JsonObject((payload - "orderProblems") + ("lines" to JsonArray(legacyLines))).toString().toByteArray()
                val checksum = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
                ZipOutputStream(legacy.outputStream()).use { target ->
                    target.putNextEntry(ZipEntry("manifest.json"))
                    target.write(Json.encodeToString(BackupManifest.serializer(), manifest.copy(
                        formatVersion = 1, schemaVersion = 12, dataSha256 = checksum, images = emptyList(), media = emptyList(),
                        counts = manifest.counts - "orderProblems",
                    )).toByteArray())
                    target.closeEntry()
                    target.putNextEntry(ZipEntry("data.json"))
                    target.write(data)
                    target.closeEntry()
                }
            }
            val inspection = manager.importFrom(Uri.fromFile(legacy))
            assertEquals(false, inspection.includesAttachments)
            val restored = repository.observeOrder(id).first()!!.lines.single()
            assertEquals("", restored.comment)
            assertTrue(restored.images.single().contentEquals(byteArrayOf(7, 8)))
            assertTrue(restored.receipt.complete)
            assertEquals(0, restored.quantity!!.compareTo(restored.receivedQuantity))
        } finally {
            current.delete()
            legacy.delete()
        }
    }

    @Test fun transferredOrderRetainsItsSavedDraftAndReceiptEligibilityAfterRestore() = runTest {
        val remaining = repository.saveOrder(orderCommand("Остаётся"))
        val id = repository.saveOrder(orderCommand("Переносится"))
        val source = repository.observeOrder(remaining).first()!!.group.id
        val destination = repository.finishGroup(FinishGroupCommand(UUID.randomUUID(), source)).nextGroupId
        repository.setOrderAction(id, OrderAction.WITHDRAWN, true)
        val generation = "$id-${UUID.randomUUID()}"
        val draft = File(context.filesDir, "mail_drafts/$source/$id.json").apply {
            parentFile!!.mkdirs()
            writeText("""{"orderId":"$id","subject":"Сохранённая тема","recipient":"","body":"Ручная правка","count":1,"generation":"$generation"}""")
        }
        val photo = File(draft.parentFile, "$generation/1.jpg").apply {
            parentFile!!.mkdirs()
            writeBytes(byteArrayOf(1, 2, 3, 4))
        }
        val archive = File.createTempFile("transfer-orders-", ".zip", context.cacheDir)
        try {
            repository.transferOrders(source, setOf(id), destination)
            manager.exportTo(Uri.fromFile(archive))
            draft.delete()
            photo.delete()
            manager.importFrom(Uri.fromFile(archive))
            val restored = repository.observeOrder(id).first()!!
            assertEquals(destination, restored.group.id)
            assertTrue(restored.order.carriedForward)
            assertTrue(restored.order.fulfillment.withdrawn)
            assertEquals(GroupState.FORMING, restored.group.state)
            assertEquals(id, repository.observeReceiptPositions(id).first().single().orderId)
            assertTrue(draft.readText().contains("Ручная правка"))
            assertTrue(photo.readBytes().contentEquals(byteArrayOf(1, 2, 3, 4)))
        } finally {
            archive.delete()
            draft.delete()
            photo.parentFile?.deleteRecursively()
        }
    }

    @Test fun corruptAndNewerArchivesLeaveCurrentDataUntouched() = runTest {
        val orderId = repository.saveOrder(orderCommand("Сохранить"))
        val valid = File(context.cacheDir, "valid.zip")
        manager.exportTo(Uri.fromFile(valid))
        val corrupt = File(context.cacheDir, "corrupt.zip").apply { writeText("not a zip") }
        assertRejected(corrupt)
        val newer = newerArchive(valid)
        assertRejected(newer)
        assertEquals(orderId, repository.observeOrders("", OrdersFilter.ALL, 50).first().single().order.id)
    }

    @Test fun exportUsesActualSchemaAndRestoresRateAndFulfillment() = runTest {
        val id = repository.saveOrder(orderCommand("Готовый").copy(orderRate = BigDecimal("13.25"), receivedPayment = BigDecimal.ZERO))
        val group = repository.observeOrder(id).first()!!.group
        repository.finishGroup(ru.liftzip.orders.domain.model.FinishGroupCommand(UUID.randomUUID(), group.id))
        ru.liftzip.orders.domain.model.OrderAction.entries.forEach { repository.setOrderAction(id, it, true) }
        val file = File(context.cacheDir, "fulfillment-roundtrip.zip")
        val inspection = manager.exportTo(Uri.fromFile(file))
        assertEquals(database.openHelper.readableDatabase.version, inspection.schemaVersion)
        repository.setOrderAction(id, ru.liftzip.orders.domain.model.OrderAction.WITHDRAWN, false)
        manager.importFrom(Uri.fromFile(file))
        val restored = repository.observeOrder(id).first()!!
        assertTrue(restored.order.fulfillment.isComplete)
        assertEquals(ru.liftzip.orders.domain.model.GroupState.COMPLETED, restored.group.state)
        assertEquals(0, restored.order.orderRate!!.compareTo(BigDecimal("13.25")))
        assertEquals(0L, restored.order.receivedPayment.minorUnits)
    }

    @Test fun partialReceiptSurvivesBackupRestore() = runTest {
        val draft = orderCommand("Частичная поставка")
        val id = repository.saveOrder(draft.copy(lines = listOf(draft.lines.single().copy(quantity = BigDecimal("5")))))
        val group = repository.observeOrder(id).first()!!.group
        repository.finishGroup(FinishGroupCommand(UUID.randomUUID(), group.id))
        val position = repository.observeReceiptPositions(id).first().single()
        val partial = position.progress.receive(BigDecimal("2"))
        repository.setLineReceipt(position.id, position.progress, partial)
        val file = File.createTempFile("receipt-roundtrip-", ".zip", context.cacheDir)
        try {
            manager.exportTo(Uri.fromFile(file))
            repository.setOrderAction(id, OrderAction.RECEIVED, true)
            manager.importFrom(Uri.fromFile(file))
            assertTrue(repository.observeReceiptPositions(id).first().single().progress.sameValues(partial))
            assertFalse(repository.observeOrder(id).first()!!.order.fulfillment.received)
        } finally { file.delete() }
    }

    @Test fun controlHistorySurvivesBackupRestore() = runTest {
        val orderId = repository.saveOrder(orderCommand("Возврат товара"))
        val first = UUID.randomUUID()
        repository.saveOrderProblem(orderId, first, null, "Возврат", "Отправлен продавцу")
        repository.resolveOrderProblem(first, 1, "Деньги возвращены")
        val active = UUID.randomUUID()
        repository.saveOrderProblem(orderId, active, null, "Недостача", "Жду ответ")
        val expected = repository.observeOrderProblems(orderId).first()
        val file = File.createTempFile("problem-roundtrip-", ".zip", context.cacheDir)
        try {
            val inspection = manager.exportTo(Uri.fromFile(file))
            assertEquals(2, inspection.counts["orderProblems"])
            repository.resolveOrderProblem(active, 1, "Получено")
            manager.importFrom(Uri.fromFile(file))
            assertEquals(expected, repository.observeOrderProblems(orderId).first())
            assertEquals(setOf(orderId), repository.observeActiveProblemOrderIds().first())
        } finally { file.delete() }
    }

    @Test fun deliveryRoundtripPreservesLedgerAndDoesNotTouchGoods() = runTest {
        val id=repository.saveOrder(orderCommand("Доставка"))
        val day=LocalDate.parse("2026-11-11")
        repository.saveDeliveryInvoice(ru.liftzip.orders.domain.delivery.DeliveryInvoice(id,ru.liftzip.orders.domain.model.Money(443750),day))
        val payment=ru.liftzip.orders.domain.delivery.DeliveryPayment(UUID.randomUUID(),id,ru.liftzip.orders.domain.delivery.DeliveryParty.CLIENT,ru.liftzip.orders.domain.model.Money(200000),day,"test")
        repository.addDeliveryPayment(payment)
        repository.addDeliveryPayment(payment)
        val file=File(context.cacheDir,"delivery-roundtrip.zip")
        manager.exportTo(Uri.fromFile(file))
        repository.reverseDeliveryPayment(payment.id,UUID.randomUUID())
        manager.importFrom(Uri.fromFile(file))
        val details=repository.observeDelivery(id).first()!!
        assertEquals(1,details.payments.size)
        assertEquals(243750L,details.clientBalance!!.minorUnits)
        assertEquals(10000L,repository.observeOrder(id).first()!!.order.receivedPayment.minorUnits)
    }

    private suspend fun assertRejected(file: File) {
        var rejected = false
        try { manager.importFrom(Uri.fromFile(file)) } catch (_: BackupException) { rejected = true }
        assertTrue("Архив должен быть отклонён: ${file.name}", rejected)
    }

    private fun newerArchive(source: File): File {
        val entries = mutableMapOf<String, ByteArray>()
        ZipInputStream(source.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val output = ByteArrayOutputStream()
                zip.copyTo(output)
                entries[entry.name] = output.toByteArray()
            }
        }
        val json = Json
        val manifest = json.decodeFromString(BackupManifest.serializer(), entries.getValue("manifest.json").toString(Charsets.UTF_8))
        val updated = manifest.copy(schemaVersion = manifest.schemaVersion + 1)
        val target = File(context.cacheDir, "newer.zip")
        ZipOutputStream(target.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write(json.encodeToString(BackupManifest.serializer(), updated).toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("data.json"))
            zip.write(entries.getValue("data.json"))
            zip.closeEntry()
        }
        return target
    }

    @Test fun deletedOrderNumberAndAuditSurviveBackupRestore() = runTest {
        val id = repository.saveOrder(orderCommand("Удаляемый"))
        repository.deleteOrder(id)
        val file = File(context.cacheDir, "deleted-order.zip")
        val uri = Uri.fromFile(file)
        manager.exportTo(uri)
        manager.importFrom(uri)
        assertTrue(repository.observeOrders("", OrdersFilter.ALL, 50).first().isEmpty())
        assertTrue(database.ordersDao().getOrderHistory(id.toString()).any { it.changeType == "DELETED" })
        val next = repository.saveOrder(orderCommand("Следующий"))
        assertEquals(2L, repository.observeOrder(next).first()!!.order.number)
    }

    @Test fun formingGroupFulfillmentSurvivesBackupRestore() = runTest {
        val id = repository.saveOrder(orderCommand("Отметки"))
        // Build 72 allowed these flags. Preserve existing data without allowing new edits.
        val legacy = database.ordersDao().getOrder(id.toString())!!
        database.ordersDao().updateOrder(legacy.copy(withdrawn = true, transferred = true, received = true))
        database.ordersDao().getOrderLines(legacy.id).forEach { line ->
            database.ordersDao().updateLine(line.copy(receivedQuantity = line.quantity, receiptComplete = true))
        }
        val uri = Uri.fromFile(File(context.cacheDir, "forming-flags.zip"))
        manager.exportTo(uri)
        manager.importFrom(uri)
        val saved = repository.observeOrder(id).first()!!
        assertTrue(saved.order.fulfillment.withdrawn)
        assertTrue(saved.order.fulfillment.transferred)
        assertTrue(saved.order.fulfillment.received)
        assertFalse(saved.order.fulfillment.paid)
        assertEquals(GroupState.FORMING, saved.group.state)
        repository.finishGroup(FinishGroupCommand(UUID.randomUUID(), saved.group.id))
        assertEquals(GroupState.AWAITING_PAYMENT, repository.observeOrder(id).first()!!.group.state)
        repository.setOrderAction(id, OrderAction.PAID, true)
        assertEquals(GroupState.COMPLETED, repository.observeOrder(id).first()!!.group.state)
    }

    @Test fun backupPreservesManualDeliveryAndAggregatePurchaseForApprovedFormula() = runTest {
        val command = orderCommand("Формула")
        val id = repository.saveOrder(command.copy(manualDeliveryPrice = BigDecimal("200"),
            lines = listOf(command.lines.single().copy(saleUnitPrice = BigDecimal("13000"))),
            costs = listOf(ru.liftzip.orders.domain.model.CostDraft(kind = ru.liftzip.orders.domain.model.CostKind.PURCHASE,
                amount = BigDecimal("8000"), date = LocalDate.parse("2026-11-11")))))
        val before = repository.observeOrder(id).first()!!
        val uri = Uri.fromFile(File(context.cacheDir, "formula-roundtrip.zip"))
        manager.exportTo(uri)
        manager.importFrom(uri)
        val after = repository.observeOrder(id).first()!!
        assertEquals(before.order, after.order)
        assertEquals(before.lines, after.lines)
        assertEquals(before.costs, after.costs)
        val summary = repository.observeGroup(after.group.id).first()!!.summary
        assertEquals(1280000L, summary.income!!.minorUnits)
        assertEquals(800000L, summary.purchaseCost!!.minorUnits)
        assertEquals(480000L, summary.profit!!.minorUnits)
    }

    private fun orderCommand(counterparty: String) = SaveOrderCommand(
        commandId = UUID.randomUUID(), date = LocalDate.parse("2026-11-11"), counterparty = counterparty,
        receivedPayment = BigDecimal("100"), costsConfirmed = false,
        lines = listOf(OrderLineDraft(
            productName = "Товар $counterparty", quantity = BigDecimal.ONE,
            saleUnitPrice = BigDecimal("100"), zeroSalePriceConfirmed = true,
        )), costs = emptyList(),
    )
}

package ru.liftzip.orders.domain

import org.junit.Assert.assertEquals
import org.junit.Test
import ru.liftzip.orders.domain.calculation.ReceiptCalculator
import ru.liftzip.orders.domain.model.OrderStage
import ru.liftzip.orders.domain.model.ReceiptPosition
import ru.liftzip.orders.domain.model.ReceiptProgress
import java.math.BigDecimal
import java.util.UUID

class ReceiptCalculatorTest {
    @Test fun transitSummaryFollowsEachOrderStage() {
        val row = position("5", "2", weight = "0.2", tariff = "50", rate = "13")
        val pending = listOf(OrderStage.ACCEPTED, OrderStage.AWAITING_TRANSFER, OrderStage.AWAITING_PAYMENT)
            .map { stage -> position("100", weight = "1", tariff = "50", rate = "13").copy(orderStage = stage) }
        val summary = ReceiptCalculator.summarize(pending + row)
        assertEquals(1, summary.positionCount)
        assertEquals(BigDecimal("3"), summary.knownQuantity)
        assertEquals(BigDecimal("390.00"), summary.knownDeliveryRubles)
        assertEquals(0, ReceiptCalculator.summarize(pending).positionCount)
    }

    @Test fun summaryIncludesOnlyOutstandingUnitsAndTheirPlannedDelivery() {
        val partiallyReceived = position("5", "2", weight = "0.2", tariff = "50", rate = "13")
        val waiting = position("2", weight = "0.75", tariff = "20", rate = "10")
        val completed = position("4").let { it.copy(progress = it.progress.receivedAll()) }
        val legacyCompleted = position(null).let { it.copy(progress = it.progress.receivedAll()) }
        val rows = listOf(partiallyReceived, waiting, completed, legacyCompleted)

        val summary = ReceiptCalculator.summarize(rows)
        assertEquals(2, summary.positionCount)
        assertEquals(BigDecimal("5"), summary.knownQuantity)
        assertEquals(BigDecimal("690.00"), summary.knownDeliveryRubles)
        assertEquals(0, summary.unknownQuantityCount)
        assertEquals(0, summary.unknownDeliveryCount)

        val fullyReceived = partiallyReceived.copy(progress = partiallyReceived.progress.receive(BigDecimal("3")))
        val afterReceipt = ReceiptCalculator.summarize(listOf(fullyReceived, waiting, completed, legacyCompleted))
        assertEquals(BigDecimal("2"), afterReceipt.knownQuantity)
        assertEquals(BigDecimal("300.00"), afterReceipt.knownDeliveryRubles)
        val corrected = fullyReceived.copy(progress = fullyReceived.progress.withReceived(BigDecimal("1")))
        val afterCorrection = ReceiptCalculator.summarize(listOf(corrected, waiting))
        assertEquals(BigDecimal("6"), afterCorrection.knownQuantity)
        assertEquals(BigDecimal("820.00"), afterCorrection.knownDeliveryRubles)
    }

    @Test fun missingQuantityAndForecastAreTrackedSeparatelyFromKnownZero() {
        val rows = listOf(
            position("5"),
            position(null, weight = "1", tariff = "20", rate = "13"),
            position("2", weight = "0.5", tariff = "20", rate = "13"),
            position("1", weight = "0", tariff = "20", rate = "13"),
        )
        val summary = ReceiptCalculator.summarize(rows)
        assertEquals(4, summary.positionCount)
        assertEquals(BigDecimal("8"), summary.knownQuantity)
        assertEquals(BigDecimal("260.00"), summary.knownDeliveryRubles)
        assertEquals(1, summary.unknownQuantityCount)
        assertEquals(2, summary.unknownDeliveryCount)

        val empty = ReceiptCalculator.summarize(emptyList())
        assertEquals(0, empty.positionCount)
        assertEquals(BigDecimal.ZERO, empty.knownQuantity)
        assertEquals(BigDecimal.ZERO, empty.knownDeliveryRubles)
        assertEquals(0, empty.unknownQuantityCount)
        assertEquals(0, empty.unknownDeliveryCount)
    }

    @Test fun deliveryUsesTheExistingPerLineKopeckRoundingAndExactAggregate() {
        val fractional = position("3", weight = "0.135", tariff = "1", rate = "1")
        val halfKopeck = position("1", weight = "0.005", tariff = "1", rate = "1")
        assertEquals(BigDecimal("0.42"), ReceiptCalculator.summarize(listOf(fractional, halfKopeck)).knownDeliveryRubles)

        val largest = position("1", weight = "92233720368547758.07", tariff = "1", rate = "1")
        assertEquals(BigDecimal("184467440737095516.14"), ReceiptCalculator.summarize(listOf(largest, largest.copy(id = UUID.randomUUID()))).knownDeliveryRubles)
    }

    private fun position(
        ordered: String?, received: String = "0", weight: String? = null,
        tariff: String? = null, rate: String? = null,
    ) = ReceiptPosition(
        id = UUID.randomUUID(), orderId = UUID.randomUUID(), orderNumber = 1,
        orderTitle = "Тестовый заказ", groupNumber = 1, name = "Товар", article = null,
        progress = ReceiptProgress(ordered?.toBigDecimal(), received.toBigDecimal()), imageId = null,
        orderStage = OrderStage.IN_DELIVERY,
        deliveryWeight = weight?.toBigDecimal(), deliveryTariff = tariff?.toBigDecimal(), deliveryRate = rate?.toBigDecimal(),
    )
}

package ru.liftzip.orders.domain.calculation

import ru.liftzip.orders.domain.delivery.DeliveryCalculator
import ru.liftzip.orders.domain.model.Money
import ru.liftzip.orders.domain.model.ReceiptPosition
import java.math.BigDecimal

data class ReceiptSummary(
    val positionCount: Int,
    val knownQuantity: BigDecimal,
    val knownDeliveryRubles: BigDecimal,
    val unknownQuantityCount: Int,
    val unknownDeliveryCount: Int,
)

object ReceiptCalculator {
    fun summarize(positions: Iterable<ReceiptPosition>): ReceiptSummary {
        var positionCount = 0
        var quantity = BigDecimal.ZERO
        var delivery = BigDecimal.ZERO
        var unknownQuantity = 0
        var unknownDelivery = 0

        for (position in positions) {
            if (position.progress.complete) continue
            positionCount++
            val remaining = position.progress.remaining
            if (remaining == null) unknownQuantity++ else quantity = quantity.add(remaining)

            val planned = remainingDelivery(position, remaining)
            if (planned == null) unknownDelivery++ else delivery = delivery.add(planned.toBigDecimal())
        }
        return ReceiptSummary(positionCount, quantity, delivery, unknownQuantity, unknownDelivery)
    }

    private fun remainingDelivery(position: ReceiptPosition, remaining: BigDecimal?): Money? {
        val quantity = remaining ?: return null
        val weight = position.deliveryWeight ?: return null
        val tariff = position.deliveryTariff ?: return null
        val rate = position.deliveryRate ?: return null
        return try {
            DeliveryCalculator.amount(quantity.multiply(weight), tariff, rate)
        } catch (_: IllegalArgumentException) {
            // An invalid or out-of-range legacy forecast must not prevent opening receiving.
            null
        }
    }
}

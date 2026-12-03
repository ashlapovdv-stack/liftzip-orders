package ru.liftzip.orders.domain.model

import java.math.BigDecimal
import java.util.UUID

enum class ReceiptState { NONE, PARTIAL, COMPLETE }

/**
 * Actual receipt is independent of payment. A missing ordered quantity is
 * supported for older/incomplete positions; completion then requires explicit
 * confirmation. A null received amount means a confirmed receipt with unknown count.
 */
data class ReceiptProgress(
    val ordered: BigDecimal?,
    val received: BigDecimal? = BigDecimal.ZERO,
    val complete: Boolean = false,
) {
    val remaining: BigDecimal? get() = ordered?.subtract(received ?: BigDecimal.ZERO)
    val state: ReceiptState get() = when {
        complete -> ReceiptState.COMPLETE
        received != null && received.signum() > 0 -> ReceiptState.PARTIAL
        else -> ReceiptState.NONE
    }

    fun withReceived(total: BigDecimal?, completeUnknown: Boolean = false): ReceiptProgress {
        if (total != null && total.signum() < 0) invalid("Полученное количество не может быть отрицательным")
        if (ordered != null) {
            if (total == null || ordered.signum() <= 0 || total > ordered) {
                invalid("Полученное количество должно быть от нуля до заказанного")
            }
            return copy(received = total, complete = total.compareTo(ordered) == 0)
        }
        if (total == null && !completeUnknown) invalid("Укажите полученное количество")
        return copy(received = total, complete = completeUnknown)
    }

    fun receive(amount: BigDecimal, completeUnknown: Boolean = false): ReceiptProgress {
        if (amount.signum() <= 0) invalid("Количество прихода должно быть больше нуля")
        val previous = received ?: invalid("Сначала уточните уже полученное количество")
        return withReceived(previous.add(amount), completeUnknown)
    }

    fun receivedAll(): ReceiptProgress = when {
        complete -> this
        ordered != null -> withReceived(ordered)
        else -> withReceived(received?.takeIf { it.signum() > 0 }, completeUnknown = true)
    }

    fun sameValues(other: ReceiptProgress): Boolean =
        complete == other.complete && sameDecimal(ordered, other.ordered) && sameDecimal(received, other.received)

    fun validated(): ReceiptProgress {
        val valid = withReceived(received, complete)
        if (valid.complete != complete) invalid("Отметка получения не соответствует количеству")
        return valid
    }

    private fun invalid(message: String): Nothing = throw DomainValidationException(message)
}

private fun sameDecimal(first: BigDecimal?, second: BigDecimal?): Boolean =
    if (first == null || second == null) first == second else first.compareTo(second) == 0

fun orderReceiptState(received: Boolean, positions: Collection<ReceiptProgress>): ReceiptState = when {
    received -> ReceiptState.COMPLETE
    positions.any { it.state != ReceiptState.NONE } -> ReceiptState.PARTIAL
    else -> ReceiptState.NONE
}

data class ReceiptPosition(
    val id: UUID,
    val orderId: UUID,
    val orderNumber: Long,
    val orderTitle: String,
    val groupNumber: Long,
    val name: String,
    val article: String?,
    val progress: ReceiptProgress,
    val imageId: UUID?,
    val orderStage: OrderStage,
    val deliveryWeight: BigDecimal? = null,
    val deliveryTariff: BigDecimal? = null,
    val deliveryRate: BigDecimal? = null,
) {
    val inDelivery: Boolean get() = orderStage == OrderStage.IN_DELIVERY && !progress.complete
}

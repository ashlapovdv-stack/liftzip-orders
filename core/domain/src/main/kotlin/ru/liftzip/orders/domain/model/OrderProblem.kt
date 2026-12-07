package ru.liftzip.orders.domain.model

import java.time.Instant
import java.util.UUID

data class OrderProblem(
    val id: UUID,
    val orderId: UUID,
    val orderNumber: Long,
    val orderTitle: String,
    val groupNumber: Long,
    val reason: String,
    val comment: String,
    val openedAt: Instant,
    val updatedAt: Instant,
    val resolvedAt: Instant?,
    val resolution: String,
    val revision: Long,
) {
    val active: Boolean get() = resolvedAt == null
}

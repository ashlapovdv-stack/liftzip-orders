package ru.liftzip.orders.domain

import org.junit.Assert.*
import org.junit.Test
import ru.liftzip.orders.domain.model.DomainValidationException
import ru.liftzip.orders.domain.model.ReceiptProgress
import ru.liftzip.orders.domain.model.ReceiptState
import java.math.BigDecimal

class ReceiptProgressTest {
    @Test fun multipleDeliveriesAndCorrectionsUseExactQuantities() {
        val initial = ReceiptProgress(BigDecimal("5.5"))
        val partial = initial.receive(BigDecimal("2.25"))
        assertEquals(ReceiptState.PARTIAL, partial.state)
        assertEquals(BigDecimal("3.25"), partial.remaining)
        val complete = partial.receive(BigDecimal("3.25"))
        assertEquals(ReceiptState.COMPLETE, complete.state)
        assertTrue(complete.withReceived(BigDecimal("5.50")).sameValues(complete))
        assertEquals(ReceiptState.NONE, complete.withReceived(BigDecimal.ZERO).state)
        assertThrows(DomainValidationException::class.java) { partial.receive(BigDecimal("3.26")) }
        assertThrows(DomainValidationException::class.java) { initial.receive(BigDecimal.ZERO) }
        assertThrows(DomainValidationException::class.java) { initial.withReceived(BigDecimal("-1")) }
    }

    @Test fun unknownOrderedQuantityCanBeCountedAndExplicitlyCompleted() {
        val initial = ReceiptProgress(null)
        val partial = initial.receive(BigDecimal("3"))
        assertEquals(ReceiptState.PARTIAL, partial.state)
        assertNull(partial.remaining)
        val complete = partial.receivedAll()
        assertEquals(ReceiptState.COMPLETE, complete.state)
        assertEquals(BigDecimal("3"), complete.received)
        val legacy = initial.receivedAll()
        assertNull(legacy.received)
        assertEquals(ReceiptState.COMPLETE, legacy.state)
        assertEquals(ReceiptState.NONE, legacy.withReceived(BigDecimal.ZERO).state)
    }
}

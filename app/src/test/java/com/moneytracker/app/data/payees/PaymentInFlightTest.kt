package com.moneytracker.app.data.payees

import com.moneytracker.app.data.database.entity.AccountBalanceEntity
import com.moneytracker.app.data.database.entity.TransactionEntity
import com.moneytracker.app.data.database.entity.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

class PaymentInFlightTest {
    private fun at(day: Int, hour: Int = 12) = LocalDateTime.of(2026, 10, day, hour, 0)

    private fun stated(owed: String, day: Int, hour: Int = 12) = AccountBalanceEntity(
        bankName = "Bank C", accountLast4 = "3333", balance = BigDecimal(owed), timestamp = at(day, hour), isCreditCard = true, smsSource = "message"
    )

    private fun tx(id: Long, amount: String, day: Int, type: TransactionType = TransactionType.CREDIT) = TransactionEntity(
        id = id, amount = BigDecimal(amount), merchantName = "Shop", category = "Others", transactionType = type,
        dateTime = at(day), bankName = "Bank C", accountNumber = "3333", transactionHash = "h$id"
    )

    private val payment = tx(9, "9000", 5, TransactionType.INCOME)
    private val before = stated("10000", 4)

    private fun owed(history: List<AccountBalanceEntity>, spends: List<TransactionEntity> = emptyList(), now: LocalDateTime = at(7)) =
        PaymentInFlight.owed(history, spends, payment, now)?.toPlainString()

    @Test fun `with no figure since the payment it comes off the last one`() {
        assertEquals("1000", owed(listOf(before)))
    }

    @Test fun `a later figure that still includes the payment has it taken off`() {
        assertEquals("1200", owed(listOf(before, stated("10200", 6)), listOf(tx(1, "200", 6))))
    }

    @Test fun `once the bank's figure has fallen by the payment it stands`() {
        assertNull(owed(listOf(before, stated("1200", 6)), listOf(tx(1, "200", 6))))
        // Even when something unseen moved it a little.
        assertNull(owed(listOf(before, stated("1350", 6)), listOf(tx(1, "200", 6))))
    }

    @Test fun `a figure set by hand since, an old payment or nothing stated before it are left alone`() {
        val byHand = stated("500", 6).copy(sourceType = "MANUAL", smsSource = null)
        assertNull(owed(listOf(before, byHand)))
        assertNull(owed(listOf(before), now = at(20)))
        assertNull(owed(listOf(stated("10200", 6))))
    }
}

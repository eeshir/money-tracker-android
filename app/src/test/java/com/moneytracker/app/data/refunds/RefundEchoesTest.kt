package com.moneytracker.app.data.refunds

import com.moneytracker.app.data.database.entity.TransactionEntity
import com.moneytracker.app.data.database.entity.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

class RefundEchoesTest {
    private fun tx(
        id: Long, amount: String, merchant: String, day: Int, sms: String,
        type: TransactionType = TransactionType.INCOME, account: String = "1234"
    ) = TransactionEntity(
        id = id, amount = BigDecimal(amount), merchantName = merchant, category = "Others", transactionType = type,
        dateTime = LocalDateTime.of(2026, 8, day, 12, 0), transactionHash = "h$id", bankName = "HDFC Bank",
        accountNumber = account, smsBody = sms
    )

    private fun reversed(id: Long, amount: String, day: Int, account: String = "1234") =
        tx(id, amount, "Myntra", day, "Transaction Reversed!On HDFC Bank CREDIT Card xx1234 Amt: Rs.$amount By WWWMYNTR1000004 On 2026-08-0$day:12:00:00", account = account)

    private fun adjusted(id: Long, amount: String, day: Int) = tx(
        id, amount, "Myntra", day,
        "Alert! Rs. $amount refunded by MYNTRA VIA SMARTBUY    CITY      IND on 0$day/AUG/2026 & adjusted against HDFC Bank Credit Card 1234"
    )

    @Test fun `the adjusted message repeats the reversal, each pairing once`() {
        val rows = listOf(reversed(1, "500", 1), reversed(2, "900", 1), adjusted(3, "500", 3), adjusted(4, "900", 3))
        assertEquals(mapOf(3L to 1L, 4L to 2L), RefundEchoes.repeats(rows))
    }

    @Test fun `a second adjusted message with no second reversal is a refund of its own`() {
        val rows = listOf(reversed(1, "500", 1), adjusted(2, "500", 3), adjusted(3, "500", 4))
        assertEquals(mapOf(2L to 1L), RefundEchoes.repeats(rows))
    }

    @Test fun `whichever arrives second is the repeat`() {
        assertEquals(mapOf(2L to 1L), RefundEchoes.repeats(listOf(adjusted(1, "500", 1), reversed(2, "500", 2))))
    }

    @Test fun `another amount, card or a week apart is not a repeat`() {
        assertTrue(RefundEchoes.repeats(listOf(reversed(1, "500", 1), adjusted(2, "501", 2))).isEmpty())
        assertTrue(RefundEchoes.repeats(listOf(reversed(1, "500", 1, account = "9999"), adjusted(2, "500", 2))).isEmpty())
        assertTrue(RefundEchoes.repeats(listOf(reversed(1, "500", 1), adjusted(2, "500", 9))).isEmpty())
        // Two reversals are two refunds.
        assertTrue(RefundEchoes.repeats(listOf(reversed(1, "500", 1), reversed(2, "500", 2))).isEmpty())
    }

    @Test fun `a refund goes to the purchase made through the bank's cut-off Myntra name, ahead of an older one`() {
        val older = tx(1, "5000", "Myntra", 2, "Spent Rs.5000 On HDFC Bank Card 1234 At MYNTRA VIA SMARTBUY On 2026-08-02:10:00:00", TransactionType.CREDIT)
        val portal = tx(2, "9000", "Wwwmyntr1000004", 5, "Spent Rs.9000 On HDFC Bank Card 1234 At WWWMYNTR1000004 On 2026-08-05:10:00:00", TransactionType.CREDIT)
        val newer = tx(3, "7000", "Myntra", 6, "Spent Rs.7000 On HDFC Bank Card 1234 At MYNTRA DESIGNS PRIVATE On 2026-08-06:10:00:00", TransactionType.CREDIT)
        assertEquals(listOf(2L), CardRefundMatcher.plan(reversed(4, "800", 8), listOf(older, portal, newer)).map { it.expenseId })
        // Without a matching shop code the latest purchase still wins.
        assertEquals(listOf(3L), CardRefundMatcher.plan(adjusted(5, "800", 8), listOf(older, portal, newer)).map { it.expenseId })
    }
}

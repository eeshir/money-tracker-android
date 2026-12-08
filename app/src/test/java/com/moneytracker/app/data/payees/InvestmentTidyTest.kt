package com.moneytracker.app.data.payees

import com.moneytracker.app.data.database.entity.TransactionEntity
import com.moneytracker.app.data.database.entity.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

class InvestmentTidyTest {
    private fun row(
        id: Long, merchant: String, sms: String = "debited; $merchant credited", day: Int = 3, month: Int = 12,
        type: TransactionType = TransactionType.EXPENSE, sender: String? = "AX-ICICIT-S"
    ) = TransactionEntity(
        id = id, amount = BigDecimal("1000"), merchantName = merchant, category = "Others", transactionType = type,
        dateTime = LocalDateTime.of(2026, month, day, 12, 0), transactionHash = "h$id", smsBody = sms, smsSender = sender
    )

    @Test
    fun `a broker's payments become investments and keep nothing else changed`() {
        val done = InvestmentTidy.retyped(listOf(row(1, "Sample Zerodha Broking"))).single()
        assertEquals(TransactionType.INVESTMENT, done.transactionType)
        assertEquals("Investments", done.category)
        assertEquals("Sample Zerodha Broking", done.merchantName)
    }

    @Test
    fun `an autopay mandate takes the name the message gives`() {
        val sms = "Rs 1800.00 successfully debited from ICICI Bank XX1234 on 12-Nov-26 towards Indian Clearing via UPI AutoPay mandate . RRN: 1"
        val done = InvestmentTidy.retyped(listOf(row(2, "AutoPay Subscription", sms))).single()
        assertEquals("Indian Clearing", done.merchantName)
        assertEquals(TransactionType.INVESTMENT, done.transactionType)
    }

    @Test
    fun `older rows, statement rows, other payees, other types and deleted rows are left alone`() {
        val rows = listOf(
            row(3, "Sample Zerodha Broking", month = 9),
            row(4, "Sample Zerodha Broking", sender = "ICICI PDF"),
            row(5, "Corner Cafe"),
            row(6, "Sample Zerodha Broking", type = TransactionType.INCOME),
            row(7, "Sample Zerodha Broking").copy(isDeleted = true),
            row(8, "Sample Zerodha Broking", sender = null)
        )
        assertTrue(InvestmentTidy.retyped(rows).isEmpty())
    }
}

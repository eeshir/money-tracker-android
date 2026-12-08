package com.moneytracker.parser.core.bank

import com.moneytracker.parser.core.TransactionType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.math.BigDecimal

/** Money paid to a broker or an investing app is an investment; an autopay mandate names who it pays. */
class ICICIInvestmentTest {

    private val parser = ICICIBankParser()
    private val at = 1_793_000_000_000L

    @Test
    fun `a UPI payment to a broker is an investment`() {
        val sms = "ICICI Bank Acct XX1234 debited for Rs 2750.00 on 11-Nov-26; SAMPLE ZERODHA BROKING credited. UPI:123456789012. Call 18002662 for dispute. SMS BLOCK 1234 to 9215676766."
        val parsed = parser.parse(sms, "AX-ICICIT-S", at)!!
        assertEquals(TransactionType.INVESTMENT, parsed.type)
        assertEquals(BigDecimal("2750.00"), parsed.amount)
    }

    @Test
    fun `an autopay mandate to a clearing corporation is named and counted as an investment`() {
        val sms = "Rs 1800.00 successfully debited from ICICI Bank XX1234 on 12-Nov-26 towards Indian Clearing via UPI AutoPay mandate . RRN: 123456789012"
        val parsed = parser.parse(sms, "AD-ICICIT-S", at)!!
        assertEquals(TransactionType.INVESTMENT, parsed.type)
        assertEquals("Indian Clearing", parsed.merchant)
    }

    @Test
    fun `an autopay mandate to a shop keeps its name and stays spending`() {
        val sms = "Rs 199.00 successfully debited from ICICI Bank XX1234 on 12-Nov-26 towards Sample Streaming via UPI AutoPay mandate . RRN: 123456789012"
        val parsed = parser.parse(sms, "AD-ICICIT-S", at)!!
        assertEquals(TransactionType.EXPENSE, parsed.type)
        assertEquals("Sample Streaming", parsed.merchant)
    }

    @Test
    fun `money received from a broker is not an investment`() {
        val sms = "ICICI Bank Account XX1234 credited:Rs. 5,000.00 on 13-Nov-26. Info UPI-SAMPLE ZERODHA-REFUND. Available Balance is Rs. 20,000.00."
        assertEquals(TransactionType.INCOME, parser.parse(sms, "AD-ICICIT-S", at)!!.type)
    }
}

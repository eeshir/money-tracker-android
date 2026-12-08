package com.moneytracker.app.data.payees

import com.moneytracker.app.data.database.entity.TransactionEntity
import com.moneytracker.app.data.database.entity.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

class OwnPayeeMatcherTest {

    private fun tx(
        id: Long,
        type: TransactionType,
        amount: String,
        bank: String,
        account: String,
        payee: String = "Someone",
        at: LocalDateTime = LocalDateTime.of(2026, 10, 11, 12, 0)
    ) = TransactionEntity(
        id = id, amount = BigDecimal(amount), merchantName = payee, category = "Others", transactionType = type,
        dateTime = at, bankName = bank, accountNumber = account, transactionHash = "h$id"
    )

    private val self = OwnPayeeRule(payee = "sample person", sourceBank = "Bank A", sourceLast4 = "1111", targetBank = "Bank B", targetLast4 = "2222")
    private val cardBill = OwnPayeeRule(payee = "card bill svc", targetBank = "Bank C", targetLast4 = "3333")
    private val anyCard = OwnPayeeRule(payee = "pay hub")

    // --- which card a bill payment paid ---

    private fun due(card: String, total: String, bank: String = "Bank C") = com.moneytracker.app.data.statement.CardDue(
        bank, card, java.time.LocalDate.of(2026, 10, 1), java.time.LocalDate.of(2026, 10, 20), BigDecimal(total), null
    )

    @Test
    fun `a payment matching another card's statement total goes to that card`() {
        val dues = listOf(due("3333", "1500.00"), due("4444", "9000.00"))
        fun paid(amount: String, at: LocalDateTime = LocalDateTime.of(2026, 10, 11, 12, 0)) =
            OwnPayeeMatcher.cardPaid(cardBill, tx(1, TransactionType.EXPENSE, amount, "Bank A", "1111", payee = "Card Bill Svc", at = at), dues)
        assertEquals("4444", paid("9000.02"))
        assertEquals("3333", paid("1500"))
        assertNull(paid("700")) // no card asks for this: the rule stands
        assertNull(paid("9000", LocalDateTime.of(2026, 9, 30, 12, 0))) // before that statement
        assertNull(paid("9000", LocalDateTime.of(2026, 11, 15, 12, 0))) // long after its due date
    }

    @Test
    fun `two cards asking for the same amount, or a rule that pays no card, are left alone`() {
        val debit = tx(1, TransactionType.EXPENSE, "1500", "Bank A", "1111", payee = "Card Bill Svc")
        assertNull(OwnPayeeMatcher.cardPaid(cardBill, debit, listOf(due("3333", "1500"), due("4444", "1500"))))
        assertNull(OwnPayeeMatcher.cardPaid(self, debit, listOf(due("4444", "1500", bank = "Bank B")))) // target is not a card with a statement
        assertNull(OwnPayeeMatcher.cardPaid(anyCard, debit, listOf(due("3333", "1500"))))
    }

    @Test
    fun `with no statement due, the one card owing this amount is the one paid`() {
        fun card(last4: String, owed: String, at: LocalDateTime = LocalDateTime.of(2026, 10, 1, 9, 0)) =
            com.moneytracker.app.data.database.entity.AccountBalanceEntity(
                bankName = "Bank C", accountLast4 = last4, balance = BigDecimal(owed), timestamp = at, isCreditCard = true
            )
        val debit = tx(1, TransactionType.EXPENSE, "9000.02", "Bank A", "1111", payee = "Card Bill Svc")
        assertEquals("4444", OwnPayeeMatcher.cardOwing(cardBill, debit, listOf(card("3333", "120"), card("4444", "9000"))))
        // Two cards owing it, a balance recorded after the payment, or a rule's card that is not a card here: no guess.
        assertNull(OwnPayeeMatcher.cardOwing(cardBill, debit, listOf(card("3333", "9000"), card("4444", "9000"))))
        assertNull(OwnPayeeMatcher.cardOwing(cardBill, debit, listOf(card("3333", "120"), card("4444", "9000", LocalDateTime.of(2026, 10, 12, 9, 0)))))
        assertNull(OwnPayeeMatcher.cardOwing(cardBill, debit, listOf(card("4444", "9000"))))
    }

    @Test
    fun `a bill service pays the card whose statement bill it is, whatever the bank`() {
        val dues = listOf(due("3333", "1500.00"), due("7777", "15200.71", bank = "Bank D"))
        fun billed(amount: String, rule: OwnPayeeRule = anyCard) =
            OwnPayeeMatcher.cardBilled(rule, tx(1, TransactionType.EXPENSE, amount, "Bank A", "1111", payee = "Pay Hub"), dues)?.cardLast4
        assertEquals("7777", billed("15200.71"))
        assertNull(billed("18300")) // what the card owes today is not its bill
        assertNull(billed("1500", cardBill)) // a rule that names its card keeps it
    }

    // --- which rule applies ---

    @Test
    fun `a debit to a named payee from the named account matches, case-insensitively`() {
        val debit = tx(1, TransactionType.EXPENSE, "3000", "bank a", "1111", payee = "Sample Person")
        assertEquals(self, OwnPayeeMatcher.ruleFor(listOf(self), debit))
    }

    @Test
    fun `the same payee from a different account does not match a rule that names the source`() {
        val debit = tx(1, TransactionType.EXPENSE, "3000", "Bank A", "9999", payee = "Sample Person")
        assertNull(OwnPayeeMatcher.ruleFor(listOf(self), debit))
    }

    @Test
    fun `only money going out matches`() {
        assertNull(OwnPayeeMatcher.ruleFor(listOf(self), tx(1, TransactionType.INCOME, "3000", "Bank A", "1111", payee = "Sample Person")))
    }

    @Test
    fun `the rule naming the source account beats one for any account`() {
        val general = OwnPayeeRule(payee = "sample person", targetBank = "Bank X", targetLast4 = "0000")
        val debit = tx(1, TransactionType.EXPENSE, "10", "Bank A", "1111", payee = "Sample Person")
        assertEquals(self, OwnPayeeMatcher.ruleFor(listOf(general, self), debit))
    }

    @Test
    fun `a blank payee never matches everything`() {
        assertNull(OwnPayeeMatcher.ruleFor(listOf(OwnPayeeRule(payee = "")), tx(1, TransactionType.EXPENSE, "10", "Bank A", "1111")))
    }

    // --- the other side of the payment ---

    @Test
    fun `the credit of the same amount on the target account is the counterpart`() {
        val debit = tx(1, TransactionType.EXPENSE, "3000", "Bank A", "1111", payee = "Sample Person")
        val credit = tx(2, TransactionType.INCOME, "3000", "Bank B", "2222", at = debit.dateTime.plusHours(2))
        val other = tx(3, TransactionType.INCOME, "3000", "Bank B", "7777")
        assertEquals(credit, OwnPayeeMatcher.counterpartOf(debit, self, listOf(other, credit), emptySet()))
    }

    @Test
    fun `a rule with no target pairs with a matching credit on any other account`() {
        val debit = tx(1, TransactionType.EXPENSE, "4500.25", "Bank A", "1111", payee = "Pay Hub")
        val payment = tx(2, TransactionType.INCOME, "4500.25", "Card Bank", "3333", at = debit.dateTime.plusDays(1))
        assertEquals(payment, OwnPayeeMatcher.counterpartOf(debit, anyCard, listOf(payment), emptySet()))
    }

    @Test
    fun `a credit in the same account, of another amount, or too far away is not the counterpart`() {
        val debit = tx(1, TransactionType.EXPENSE, "3000", "Bank A", "1111", payee = "Sample Person")
        val candidates = listOf(
            tx(2, TransactionType.INCOME, "3000", "Bank A", "1111"),
            tx(3, TransactionType.INCOME, "2999.99", "Bank B", "2222"),
            tx(4, TransactionType.INCOME, "3000", "Bank B", "2222", at = debit.dateTime.plusDays(5)),
            tx(5, TransactionType.EXPENSE, "3000", "Bank B", "2222")
        )
        assertNull(OwnPayeeMatcher.counterpartOf(debit, self, candidates, emptySet()))
    }

    @Test
    fun `a credit already paired with another debit is not used twice`() {
        val debit = tx(1, TransactionType.EXPENSE, "3000", "Bank A", "1111", payee = "Sample Person")
        val credit = tx(2, TransactionType.INCOME, "3000", "Bank B", "2222")
        assertNull(OwnPayeeMatcher.counterpartOf(debit, self, listOf(credit), taken = setOf(2L)))
    }

    @Test
    fun `of two candidates the closest in time wins`() {
        val debit = tx(1, TransactionType.EXPENSE, "500", "Bank A", "1111", payee = "Card Bill Svc")
        val near = tx(2, TransactionType.INCOME, "500", "Bank C", "3333", at = debit.dateTime.plusHours(1))
        val far = tx(3, TransactionType.INCOME, "500", "Bank C", "3333", at = debit.dateTime.plusDays(2))
        assertEquals(near, OwnPayeeMatcher.counterpartOf(debit, cardBill, listOf(far, near), emptySet()))
    }
}

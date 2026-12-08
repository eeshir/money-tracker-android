package com.moneytracker.app.data.payees

import com.moneytracker.app.data.database.entity.AccountBalanceEntity
import com.moneytracker.app.data.database.entity.TransactionEntity
import com.moneytracker.app.data.database.entity.TransactionType
import java.math.BigDecimal
import java.time.Duration
import java.time.LocalDateTime

/**
 * A bill paid through a service such as CRED takes days to reach the card, and until then the card's own messages
 * keep stating an outstanding that still includes it. For a card whose messages state that figure, this says what it
 * should read meanwhile. Pure, no database.
 */
object PaymentInFlight {
    /** After this long a payment has reached the card, so its stated figure is taken as it is. */
    val LONGEST: Duration = Duration.ofDays(7)

    /**
     * What the card owes with [payment] taken off, or null when the bank's latest figure should stand: it already fell
     * by the payment, the person set a figure since, or the payment is old. [history] is the card's balance rows;
     * [cardTransactions] its transactions, without the credit recorded for the payment.
     *
     * Whether a later figure still includes the payment is read from the figures themselves: from the one before the
     * payment, add what was spent and take off what came back, and see whether the new one is nearer that, or that
     * less the payment.
     */
    fun owed(
        history: List<AccountBalanceEntity>,
        cardTransactions: List<TransactionEntity>,
        payment: TransactionEntity,
        now: LocalDateTime
    ): BigDecimal? {
        if (Duration.between(payment.dateTime, now) > LONGEST) return null
        if (history.any { it.sourceType == "MANUAL" && it.timestamp.isAfter(payment.dateTime) }) return null
        val stated = history.filter { it.smsSource != null }
        val before = stated.filter { !it.timestamp.isAfter(payment.dateTime) }.maxByOrNull { it.timestamp } ?: return null
        val after = stated.filter { it.timestamp.isAfter(payment.dateTime) }.maxByOrNull { it.timestamp }
            ?: return before.balance - payment.amount
        val moved = cardTransactions
            .filter { !it.isDeleted && it.dateTime.isAfter(before.timestamp) && !it.dateTime.isAfter(after.timestamp) }
            .fold(BigDecimal.ZERO) { total, t ->
                when (t.transactionType) {
                    TransactionType.CREDIT -> total + t.amount
                    TransactionType.INCOME -> total - t.amount
                    else -> total
                }
            }
        val withPayment = before.balance + moved
        val withoutPayment = withPayment - payment.amount
        if ((after.balance - withoutPayment).abs() < (after.balance - withPayment).abs()) return null
        return after.balance - payment.amount
    }
}

package com.moneytracker.app.data.refunds

import com.moneytracker.app.data.database.entity.TransactionEntity
import com.moneytracker.app.data.database.entity.TransactionType
import com.moneytracker.app.data.mapper.canonicalizeMerchantName
import java.time.Duration

/**
 * HDFC texts a card refund twice: "Transaction Reversed! … By SHOP" when the shop reverses it, and a day or two later
 * "Rs. N refunded by SHOP … & adjusted against HDFC Bank Credit Card" once it reaches the card. It is the same money,
 * so the second message to arrive must not count. Pure, no database.
 */
object RefundEchoes {
    /** The longest seen between the two messages is two days; a week leaves room for a weekend or holidays. */
    private val WINDOW: Duration = Duration.ofDays(7)

    private fun isReversalNotice(t: TransactionEntity) = t.smsBody?.contains("transaction reversed", ignoreCase = true) == true

    private fun isAdjustedNotice(t: TransactionEntity) =
        t.smsBody?.let { it.contains("refunded by", ignoreCase = true) && it.contains("adjusted against", ignoreCase = true) } == true

    private fun merchant(t: TransactionEntity) = canonicalizeMerchantName(t.merchantName).lowercase().filter { it.isLetterOrDigit() }

    private fun sameRefund(a: TransactionEntity, b: TransactionEntity) =
        a.bankName == b.bankName && a.accountNumber == b.accountNumber && a.currency == b.currency &&
            a.amount.compareTo(b.amount) == 0 &&
            merchant(a).let { x -> merchant(b).let { y -> x.isNotEmpty() && y.isNotEmpty() && (x.contains(y) || y.contains(x)) } } &&
            Duration.between(a.dateTime, b.dateTime).abs() <= WINDOW

    /**
     * Repeat id → the id of the message kept. Each reversal pairs with at most one "adjusted" message (two refunds of
     * the same amount send two of each), nearest in time first; of a pair the earlier one stays.
     */
    fun repeats(transactions: List<TransactionEntity>): Map<Long, Long> {
        val refunds = transactions.filter {
            !it.isDeleted && it.transactionType == TransactionType.INCOME && !it.accountNumber.isNullOrBlank() &&
                it.bankName?.contains("HDFC", ignoreCase = true) == true
        }
        val reversals = refunds.filter(::isReversalNotice)
        val taken = HashSet<Long>()
        val result = LinkedHashMap<Long, Long>()
        for (adjusted in refunds.filter(::isAdjustedNotice).sortedWith(compareBy({ it.dateTime }, { it.id }))) {
            val reversal = reversals.filter { it.id !in taken && sameRefund(it, adjusted) }
                .minWithOrNull(compareBy({ Duration.between(it.dateTime, adjusted.dateTime).abs() }, { it.id })) ?: continue
            taken += reversal.id
            val (kept, repeat) = if (adjusted.dateTime.isBefore(reversal.dateTime)) adjusted to reversal else reversal to adjusted
            result[repeat.id] = kept.id
        }
        return result
    }
}

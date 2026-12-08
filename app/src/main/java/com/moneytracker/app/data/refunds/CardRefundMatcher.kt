package com.moneytracker.app.data.refunds

import com.moneytracker.app.data.database.entity.BudgetImpactType
import com.moneytracker.app.data.database.entity.TransactionEntity
import com.moneytracker.app.data.database.entity.TransactionType
import com.moneytracker.app.data.mapper.canonicalizeMerchantName
import com.moneytracker.app.data.mapper.isCreditCardPayment
import java.math.BigDecimal
import java.time.Duration

/**
 * Finds the card purchases a merchant refund on a credit card pays back. Pure, no database.
 *
 * A card statement (or SMS) lists a refund as money coming in; on its own it is plain income and
 * lowers no spending. Only a refund linked to the purchase it reverses nets that purchase's month
 * (see docs/REFUND_LINKS.md), so this proposes the links.
 */
object CardRefundMatcher {
    /** How far before a refund its purchase can be. */
    private val LOOKBACK: Duration = Duration.ofDays(365)

    /** A refund can post a day before the purchase's own row is stamped (statement rows are date-only). */
    private val SLACK: Duration = Duration.ofDays(1)

    private val CASHBACK_WORDS = listOf("cashback", "reward", "payment", "bonus", "smartbuy", "emi", "aggregator", "interest", "fee")

    /**
     * Whether the person already recorded [refund] by hand (the same amount, within a month), typically because no
     * SMS came and they could not wait for the statement. Linking the bank's row too would take the money off the
     * purchase twice.
     */
    fun enteredByHand(refund: TransactionEntity, all: List<TransactionEntity>): Boolean = all.any {
        it.id != refund.id && !it.isDeleted && it.transactionType == TransactionType.INCOME &&
            it.budgetImpactType == BudgetImpactType.DEDUCT_SPENT && it.bankName == MANUAL_ENTRY &&
            it.currency == refund.currency && it.amount.compareTo(refund.amount) == 0 &&
            Duration.between(it.dateTime, refund.dateTime).abs() <= SAME_REFUND
    }

    private const val MANUAL_ENTRY = "Manual Entry"
    private val SAME_REFUND: Duration = Duration.ofDays(30)

    /** Whether [t] is a merchant refund still waiting to be linked: not a bill payment, cashback or reward. */
    fun isUnlinkedMerchantRefund(t: TransactionEntity): Boolean {
        if (t.isDeleted || t.transactionType != TransactionType.INCOME || t.excludedFromAnalytics) return false
        if (t.budgetImpactType != null || t.accountNumber.isNullOrBlank() || t.bankName.isNullOrBlank()) return false
        if (isCreditCardPayment(t.merchantName, t.smsBody, TransactionType.INCOME)) return false
        val text = "${t.merchantName} ${t.description.orEmpty()}".lowercase()
        return CASHBACK_WORDS.none { text.contains(it) } && key(t.merchantName).length >= MIN_KEY
    }

    /**
     * The links to make for [refund]: purchases on the same card from the same merchant, an exact-amount
     * one first, then the latest. [roomUsed] carries what earlier refunds of the same run already took.
     * Empty when nothing fits.
     */
    fun plan(
        refund: TransactionEntity,
        purchases: List<TransactionEntity>,
        roomUsed: MutableMap<Long, BigDecimal> = HashMap()
    ): List<RefundLinks.Request> {
        fun room(p: TransactionEntity) =
            p.amount - (p.refundedTotal ?: BigDecimal.ZERO) - (roomUsed[p.id] ?: BigDecimal.ZERO)

        val ordered = ranked(refund, purchases.filter { room(it) > BigDecimal.ZERO }, ::room)
        var left = refund.amount
        val requests = ArrayList<RefundLinks.Request>()
        for (p in ordered) {
            if (left <= BigDecimal.ZERO) break
            val take = room(p).min(left)
            if (take <= BigDecimal.ZERO) continue
            requests += RefundLinks.Request(p.id, null, take)
            roomUsed[p.id] = (roomUsed[p.id] ?: BigDecimal.ZERO) + take
            left -= take
        }
        return requests
    }

    /**
     * The purchases [refund] could be paying back, likeliest first: one of exactly its amount, then one the bank
     * names with the same shop code ("WWWMYNTR1000004" on both messages), then the latest.
     */
    fun ranked(
        refund: TransactionEntity,
        purchases: List<TransactionEntity>,
        room: (TransactionEntity) -> BigDecimal = { it.amount - (it.refundedTotal ?: BigDecimal.ZERO) }
    ): List<TransactionEntity> {
        val code = shopText(refund)
        return purchases.filter {
            it.transactionType == TransactionType.CREDIT && sameSource(refund, it) &&
                RefundLinks.canLink(refund.copy(budgetImpactType = BudgetImpactType.DEDUCT_SPENT), it) &&
                !it.dateTime.isAfter(refund.dateTime.plus(SLACK)) &&
                !it.dateTime.isBefore(refund.dateTime.minus(LOOKBACK))
        }.sortedWith(
            compareByDescending<TransactionEntity> { room(it).compareTo(refund.amount) >= 0 && it.amount.compareTo(refund.amount) == 0 }
                .thenByDescending { code != null && shopText(it) == code }
                .thenByDescending { it.dateTime }
        )
    }

    /** Whether [refund] and [purchase] are on the same account and from the same shop. */
    fun sameSource(refund: TransactionEntity, purchase: TransactionEntity): Boolean =
        purchase.bankName == refund.bankName && purchase.accountNumber == refund.accountNumber &&
            sameMerchant(key(refund.merchantName), key(purchase.merchantName))

    /**
     * The shop code in the bank's message, after "At", "By" or "refunded by". Only a text with a number in it tells
     * purchases apart; a plain shop name ("MYNTRA VIA SMARTBUY") is shared by too many.
     */
    private fun shopText(t: TransactionEntity): String? =
        t.smsBody?.let { SHOP_TEXT.find(it) }?.groupValues?.get(1)?.lowercase()?.filter { it.isLetterOrDigit() }
            ?.takeIf { text -> text.length >= MIN_KEY && text.any { it.isDigit() } }

    private val SHOP_TEXT = Regex("""(?i)\b(?:refunded by|at|by)\s+(.+?)(?:\s{2,}|\s+on\s+\d)""")

    private const val MIN_KEY = 4

    // The shop's usual name first, so a bank's cut-off or longer spelling of it still matches.
    private fun key(name: String?) = canonicalizeMerchantName(name.orEmpty()).lowercase().filter { it.isLetterOrDigit() }

    private fun sameMerchant(a: String, b: String) =
        a.length >= MIN_KEY && b.length >= MIN_KEY && (a == b || a.contains(b) || b.contains(a))
}

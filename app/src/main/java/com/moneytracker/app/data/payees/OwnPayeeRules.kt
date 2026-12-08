package com.moneytracker.app.data.payees

import android.content.Context
import com.moneytracker.app.data.database.entity.AccountBalanceEntity
import com.moneytracker.app.data.database.entity.TransactionEntity
import com.moneytracker.app.data.database.entity.TransactionType
import com.moneytracker.app.data.statement.CardDue
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.math.BigDecimal
import java.time.temporal.ChronoUnit
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/**
 * "This payee is one of my own accounts." A debit whose payee contains [payee],
 * from [sourceBank]/[sourceLast4] (any account when unset), is money moving
 * between the person's own accounts or paying their own card:
 *  - the credit on the other account is matched with it when that account's SMS
 *    announced one, and
 *  - when it didn't, and [targetBank]/[targetLast4] is set, the missing credit is
 *    recorded on that account.
 * With no target the rule only pairs (a card-bill service like CRED pays whichever
 * card the person picks, so the card is found by the matching payment).
 */
@Serializable
data class OwnPayeeRule(
    val id: String = UUID.randomUUID().toString(),
    /** Lower-cased text the payee name contains. */
    val payee: String,
    val sourceBank: String? = null,
    val sourceLast4: String? = null,
    val targetBank: String? = null,
    val targetLast4: String? = null
) {
    val hasTarget: Boolean get() = targetBank != null && targetLast4 != null
}

/** The person's own-account payee rules, kept on the device. */
@Singleton
class OwnPayeeRuleStore @Inject constructor(
    @ApplicationContext context: Context
) {
    private val prefs = context.getSharedPreferences("own_payee_rules", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    fun all(): List<OwnPayeeRule> =
        prefs.getString(KEY, null)?.let { runCatching { json.decodeFromString<List<OwnPayeeRule>>(it) }.getOrNull() }.orEmpty()

    fun add(rule: OwnPayeeRule) = write(all() + rule.copy(payee = rule.payee.trim().lowercase()))

    fun remove(id: String) = write(all().filterNot { it.id == id })

    /** Adds rules from a backup that aren't here yet (same payee, source and target); repeat-safe. */
    fun restore(rules: List<OwnPayeeRule>) {
        fun OwnPayeeRule.sameAs(other: OwnPayeeRule) =
            payee == other.payee && sourceBank == other.sourceBank && sourceLast4 == other.sourceLast4 &&
                targetBank == other.targetBank && targetLast4 == other.targetLast4
        val current = all()
        val added = rules.filter { incoming -> current.none { it.sameAs(incoming) } }
        if (added.isNotEmpty()) write(current + added)
    }

    private fun write(rules: List<OwnPayeeRule>) {
        prefs.edit().putString(KEY, json.encodeToString(rules)).apply()
    }

    private companion object {
        const val KEY = "rules"
    }
}

/** Which rule a debit falls under, and which credit on another account it pairs with. */
object OwnPayeeMatcher {

    /** A bill is often paid a little over or under its statement's rounded total. */
    private val DUE_TOLERANCE = BigDecimal.ONE

    /** Days after the due date that a payment can still be for that statement. */
    private const val LATE_DAYS = 7L

    /**
     * The card [debit] paid, when its amount says so. A bank can word the payee the same for all its cards
     * ("PZ HDFC CC BILL"), so one rule can not tell them apart: if the rule pays a card and exactly one card of that
     * bank has a statement asking for this amount, that card was paid. Null leaves the rule as it is.
     */
    fun cardPaid(rule: OwnPayeeRule, debit: TransactionEntity, dues: List<CardDue>): String? {
        val bank = rule.targetBank ?: return null
        val sameBank = dues.filter { it.bankName.trim().equals(bank.trim(), ignoreCase = true) }
        // Only for a rule that pays a card: a savings account of the same bank must not be swapped for a card.
        if (sameBank.none { it.cardLast4 == rule.targetLast4 }) return null
        val day = debit.dateTime.toLocalDate()
        return sameBank.filter {
            (it.totalDue - debit.amount).abs() <= DUE_TOLERANCE && day.isAfter(it.statementDate) && !day.isAfter(it.dueDate.plusDays(LATE_DAYS))
        }.singleOrNull()?.cardLast4
    }

    /** Days either side of a debit that its credit may be dated (bank value dates differ). */
    const val PAIR_WINDOW_DAYS = 3L

    /**
     * For a rule that names no account (a bill service such as CRED pays whichever card the person picks): the one
     * card, of any bank, whose statement bill is exactly this payment. Only the bill counts; what a card owes today
     * has later spends in it.
     */
    fun cardBilled(rule: OwnPayeeRule, debit: TransactionEntity, dues: List<CardDue>): CardDue? {
        if (rule.hasTarget) return null
        val day = debit.dateTime.toLocalDate()
        return dues.filter {
            (it.totalDue - debit.amount).abs() <= DUE_TOLERANCE && day.isAfter(it.statementDate) && !day.isAfter(it.dueDate.plusDays(LATE_DAYS))
        }.singleOrNull()
    }

    /** Whether [t] is a credit the app recorded itself for a payment between own accounts. */
    fun isRecordedCredit(t: TransactionEntity): Boolean = t.smsSender == null && t.smsBody?.endsWith("(own account)") == true

    /**
     * The same question answered from what the cards owe, for a phone with no statement due on record (a restore does
     * not carry them): exactly one card of the bank whose outstanding, recorded before the payment, is this amount.
     * [latest] is each account's newest balance row.
     */
    fun cardOwing(rule: OwnPayeeRule, debit: TransactionEntity, latest: List<AccountBalanceEntity>): String? {
        val bank = rule.targetBank ?: return null
        val cards = latest.filter { it.isCreditCard && it.bankName.trim().equals(bank.trim(), ignoreCase = true) }
        if (cards.none { it.accountLast4 == rule.targetLast4 }) return null
        return cards.filter {
            it.currency == debit.currency && (it.balance - debit.amount).abs() <= DUE_TOLERANCE && debit.dateTime.isAfter(it.timestamp)
        }.singleOrNull()?.accountLast4
    }

    /**
     * The rule for money going out of an account to [debit]'s payee: the most
     * specific match (one naming the source account beats one for any account).
     */
    fun ruleFor(rules: List<OwnPayeeRule>, debit: TransactionEntity): OwnPayeeRule? {
        if (debit.transactionType != TransactionType.EXPENSE) return null
        val payee = debit.merchantName.lowercase()
        return rules
            .filter { payee.contains(it.payee) && it.payee.isNotBlank() }
            .filter { rule ->
                (rule.sourceBank == null || rule.sourceBank.equals(debit.bankName, ignoreCase = true)) &&
                    (rule.sourceLast4 == null || rule.sourceLast4 == debit.accountNumber)
            }
            .maxByOrNull { listOf(it.sourceBank, it.sourceLast4, it.targetBank).count { field -> field != null } }
    }

    /**
     * The credit that is the other side of [debit]: an income of the same amount on a
     * different account (the rule's target, when it names one), dated within
     * [PAIR_WINDOW_DAYS], not already taken by another debit. The closest date wins.
     */
    fun counterpartOf(
        debit: TransactionEntity,
        rule: OwnPayeeRule,
        candidates: List<TransactionEntity>,
        taken: Set<Long>
    ): TransactionEntity? =
        candidates.asSequence()
            .filter { it.transactionType == TransactionType.INCOME && it.id !in taken && it.id != debit.id }
            .filter { it.amount.compareTo(debit.amount) == 0 }
            .filter { !(it.bankName.equals(debit.bankName, ignoreCase = true) && it.accountNumber == debit.accountNumber) }
            .filter {
                !rule.hasTarget || (it.bankName.equals(rule.targetBank, ignoreCase = true) && it.accountNumber == rule.targetLast4)
            }
            .filter { abs(ChronoUnit.DAYS.between(it.dateTime.toLocalDate(), debit.dateTime.toLocalDate())) <= PAIR_WINDOW_DAYS }
            .minByOrNull { abs(ChronoUnit.SECONDS.between(it.dateTime, debit.dateTime)) }
}

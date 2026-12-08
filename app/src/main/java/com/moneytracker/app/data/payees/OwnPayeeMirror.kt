package com.moneytracker.app.data.payees

import com.moneytracker.app.data.database.entity.TransactionEntity
import com.moneytracker.app.data.database.entity.TransactionType
import com.moneytracker.app.data.repository.AccountBalanceRepository
import com.moneytracker.app.data.repository.TransactionRepository
import com.moneytracker.app.data.statement.SavedStatementStore
import com.moneytracker.app.data.statement.StatementPasswordStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.time.LocalDate
import java.time.LocalDateTime
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Applies the person's [OwnPayeeRule]s to their transactions.
 *
 * A debit to one of their own accounts is not spending, and it has a credit on the
 * other side. That credit is either already there (the other account texted too)
 * — the two are paired and both left out of spending and income — or it is
 * recorded here and moved onto the target account's balance. Safe to run any
 * number of times: a credit that exists is found, never created twice.
 */
@Singleton
class OwnPayeeMirror @Inject constructor(
    private val rules: OwnPayeeRuleStore,
    private val transactionRepository: TransactionRepository,
    private val accountBalanceRepository: AccountBalanceRepository,
    private val savedStatements: SavedStatementStore,
    private val cardDues: com.moneytracker.app.data.statement.CardDueStore
) {
    data class Outcome(val paired: Int, val created: Int)

    private val lock = Mutex()

    /** Runs the rules over the last [sinceDays] days of transactions. */
    suspend fun applyAll(sinceDays: Long = 120): Outcome = lock.withLock {
        withContext(Dispatchers.IO) {
            val ruleList = rules.all()
            if (ruleList.isEmpty()) return@withContext Outcome(0, 0)
            val now = LocalDateTime.now()
            val transactions = transactionRepository.getTransactionsBetweenDatesList(now.minusDays(sinceDays), now.plusDays(1))
            val taken = HashSet<Long>()
            var paired = 0
            var created = 0
            // A payment already turned into a transfer keeps the credit recorded for it; only its card can be wrong.
            for (transfer in transactions.filter { it.transactionType == TransactionType.TRANSFER }) {
                val asDebit = transfer.copy(transactionType = TransactionType.EXPENSE)
                val rule = OwnPayeeMatcher.ruleFor(ruleList, asDebit) ?: continue
                val paidCard = cardFor(rule, asDebit) ?: continue
                moveRecordedCredit(transfer, rule.targetBank!!, paidCard)
            }
            for (debit in transactions.filter { it.transactionType == TransactionType.EXPENSE }.sortedBy { it.dateTime }) {
                val written = OwnPayeeMatcher.ruleFor(ruleList, debit) ?: continue
                // A payment matching another card's statement goes to that card, including one already recorded.
                val paidCard = cardFor(written, debit)
                val rule = if (paidCard != null) written.copy(targetLast4 = paidCard) else billedCard(written, debit) ?: written
                if (paidCard != null) moveRecordedCredit(debit, rule.targetBank!!, paidCard)
                dropRecordedCreditIfReal(debit, rule, transactions, taken)
                val credit = OwnPayeeMatcher.counterpartOf(debit, rule, transactions, taken)
                if (credit != null) {
                    taken += credit.id
                    if (!debit.excludedFromAnalytics || !credit.excludedFromAnalytics) paired++
                    exclude(debit)
                    exclude(credit)
                } else if (rule.hasTarget && mirror(debit, rule.targetBank!!, rule.targetLast4!!)) {
                    exclude(debit)
                    created++
                }
                if (rule.hasTarget) showPaymentInFlight(debit, now)
            }
            Outcome(paired, created)
        }
    }

    /** The card [debit]'s amount says it paid: by a statement's due, else by what the cards owe. */
    private suspend fun cardFor(rule: OwnPayeeRule, debit: TransactionEntity): String? =
        OwnPayeeMatcher.cardPaid(rule, debit, cardDues.dues.value)
            ?: OwnPayeeMatcher.cardOwing(rule, debit, accountBalanceRepository.getAllLatestBalancesOnce())

    /**
     * A card that states its own outstanding is not moved by a recorded payment, yet its messages keep including one
     * that has not arrived: while they do, a row with the payment taken off sits on top. Redone on every run, so the
     * bank's figure takes over as soon as it has fallen.
     */
    private suspend fun showPaymentInFlight(debit: TransactionEntity, now: LocalDateTime) {
        if (java.time.Duration.between(debit.dateTime, now) > PaymentInFlight.LONGEST) return
        val recorded = transactionRepository.getTransactionByHash(hashOf(debit))?.takeIf { !it.isDeleted } ?: return
        val bank = recorded.bankName ?: return
        val last4 = recorded.accountNumber ?: return
        if (accountBalanceRepository.getLatestBalance(bank, last4)?.isCreditCard != true) return
        if (!accountBalanceRepository.reportsAvailableLimit(bank, last4)) return
        accountBalanceRepository.deleteBalancesForTransaction(recorded.id)
        val history = accountBalanceRepository.getBalanceHistoryForAccount(bank, last4)
        val cardTransactions = transactionRepository.getTransactionsBetweenDatesList(debit.dateTime.minusDays(60), now.plusDays(1))
            .filter { it.bankName == bank && it.accountNumber == last4 && it.id != recorded.id }
        val owed = PaymentInFlight.owed(history, cardTransactions, recorded, now) ?: return
        val latest = accountBalanceRepository.getLatestBalance(bank, last4) ?: return
        if (latest.balance.compareTo(owed) == 0) return
        accountBalanceRepository.insertBalance(
            latest.copy(id = 0, balance = owed, timestamp = now, transactionId = recorded.id, sourceType = "TRANSACTION", smsSource = null)
        )
    }

    /** [rule] pointed at the card whose bill [debit] is, for a rule that names no card; null when none is. */
    private suspend fun billedCard(rule: OwnPayeeRule, debit: TransactionEntity): OwnPayeeRule? {
        val due = OwnPayeeMatcher.cardBilled(rule, debit, cardDues.dues.value) ?: return null
        // A statement and an SMS may spell the bank differently ("HSBC", "HSBC Bank").
        fun firstWord(bank: String) = bank.trim().lowercase().substringBefore(' ')
        val card = accountBalanceRepository.getAllLatestBalancesOnce().singleOrNull {
            it.isCreditCard && it.accountLast4 == due.cardLast4 && firstWord(it.bankName) == firstWord(due.bankName)
        } ?: return null
        return rule.copy(targetBank = card.bankName, targetLast4 = card.accountLast4)
    }

    /** The card's own message or statement row for [debit] turned up after a credit was recorded for it: keep theirs. */
    private suspend fun dropRecordedCreditIfReal(
        debit: TransactionEntity, rule: OwnPayeeRule, transactions: List<TransactionEntity>, taken: Set<Long>
    ) {
        if (!rule.hasTarget) return
        val recorded = transactionRepository.getTransactionByHash(hashOf(debit))?.takeIf { !it.isDeleted } ?: return
        OwnPayeeMatcher.counterpartOf(debit, rule, transactions.filterNot(OwnPayeeMatcher::isRecordedCredit), taken) ?: return
        // On a card that states its own figure the only rows under this credit are the in-flight ones.
        val card = recorded.accountNumber
        if (card != null && accountBalanceRepository.reportsAvailableLimit(recorded.bankName.orEmpty(), card)) {
            accountBalanceRepository.deleteBalancesForTransaction(recorded.id)
        } else undoBalance(recorded)
        transactionRepository.deleteTransaction(recorded)
    }

    /** Takes back what [recorded] did to its account: drop its balance row if nothing came after, else add it back on top. */
    private suspend fun undoBalance(recorded: TransactionEntity) {
        val bank = recorded.bankName ?: return
        val last4 = recorded.accountNumber ?: return
        val latest = accountBalanceRepository.getLatestBalance(bank, last4) ?: return
        if (latest.transactionId == recorded.id) accountBalanceRepository.deleteBalancesForTransaction(recorded.id)
        else if (movesBalance(bank, last4, recorded.dateTime)) {
            accountBalanceRepository.applyTransactionToBalance(bank, last4, recorded.amount, TransactionType.CREDIT, recorded.id)
        }
    }

    /** Moves the credit this class recorded for [debit] onto card [last4], if it sits on another one, with its balance. */
    private suspend fun moveRecordedCredit(debit: TransactionEntity, bank: String, last4: String) {
        val recorded = transactionRepository.getTransactionByHash(hashOf(debit)) ?: return
        val from = recorded.accountNumber ?: return
        if (recorded.isDeleted || recorded.bankName != bank || from == last4) return
        if (accountBalanceRepository.getLatestBalance(bank, last4) == null) return
        undoBalance(recorded)
        // A transfer also names the card it went to.
        fun renamed(account: String?) = account?.replace(from, last4)
        transactionRepository.updateTransaction(
            recorded.copy(accountNumber = last4, toAccount = renamed(recorded.toAccount), updatedAt = LocalDateTime.now())
        )
        if (renamed(debit.toAccount) != debit.toAccount) {
            transactionRepository.updateTransaction(debit.copy(toAccount = renamed(debit.toAccount), updatedAt = LocalDateTime.now()))
        }
        if (movesBalance(bank, last4, recorded.dateTime)) {
            accountBalanceRepository.applyTransactionToBalance(bank, last4, recorded.amount, TransactionType.INCOME, recorded.id)
        }
    }

    private suspend fun exclude(transaction: TransactionEntity) {
        if (!transaction.excludedFromAnalytics) transactionRepository.updateTransaction(transaction.copy(excludedFromAnalytics = true))
    }

    /** Records [debit]'s missing credit on the target account. False when it can't be (no such account). */
    private suspend fun mirror(debit: TransactionEntity, targetBank: String, targetLast4: String): Boolean {
        accountBalanceRepository.getLatestBalance(targetBank, targetLast4) ?: return false
        val from = "${debit.bankName} ••${debit.accountNumber}"
        val credit = TransactionEntity(
            amount = debit.amount,
            merchantName = from,
            category = debit.category,
            transactionType = TransactionType.INCOME,
            dateTime = debit.dateTime,
            smsBody = "Credit for the debit from $from to ${debit.merchantName} (own account)",
            bankName = targetBank,
            accountNumber = targetLast4,
            transactionHash = hashOf(debit),
            excludedFromAnalytics = true,
            currency = debit.currency
        )
        val id = transactionRepository.insertTransaction(credit)
        if (id == -1L) return true // already recorded
        if (movesBalance(targetBank, targetLast4, debit.dateTime)) {
            accountBalanceRepository.applyTransactionToBalance(targetBank, targetLast4, debit.amount, TransactionType.INCOME, id)
        }
        return true
    }

    /**
     * Whether a credit dated [at] still has to move the account's balance. Anything
     * before the account's last reconciliation is already inside it. A card whose
     * SMS state the available limit needs no help: that figure already reflects
     * every payment.
     */
    private suspend fun movesBalance(bank: String, last4: String, at: LocalDateTime): Boolean {
        val latest = accountBalanceRepository.getLatestBalance(bank, last4) ?: return false
        if (latest.isCreditCard) {
            if (accountBalanceRepository.reportsAvailableLimit(bank, last4)) return false
            // A figure set by hand after the payment already has it.
            val byHand = accountBalanceRepository.latestManualAnchor(bank, last4)
            if (byHand != null && at <= byHand) return false
            val key = StatementPasswordStore.entryKey(bank, last4)
            val appliedDay = savedStatements.list().filter { it.accountKey == key && it.appliedAt > 0 }.maxOfOrNull { it.statementDay }
            return appliedDay == null || at.toLocalDate() > LocalDate.ofEpochDay(appliedDay)
        }
        val anchor = accountBalanceRepository.latestManualAnchor(bank, last4)
        return anchor == null || at > anchor
    }

    private fun hashOf(debit: TransactionEntity): String =
        MessageDigest.getInstance("SHA-256").digest("own-payee|${debit.transactionHash}".toByteArray())
            .joinToString("") { "%02x".format(it) }
}

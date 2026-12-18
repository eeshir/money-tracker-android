package com.moneytracker.app.data.refunds

import com.moneytracker.app.data.repository.RefundLinkRepository
import com.moneytracker.app.data.statement.EmiConversions
import com.moneytracker.app.data.repository.TransactionRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import java.time.LocalDateTime
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Turns merchant refunds on credit cards into linked refunds, so they lower the spend of the
 * purchase they reverse instead of sitting as plain income. A refund with no matching purchase
 * is left as it is. Safe to run any number of times: a refund that is already handled is skipped.
 */
@Singleton
class CardRefundLinker @Inject constructor(
    private val transactionRepository: TransactionRepository,
    private val refundLinks: RefundLinkRepository,
    private val separateRows: com.moneytracker.app.data.statement.SeparateRowStore,
    private val accountBalances: com.moneytracker.app.data.repository.AccountBalanceRepository,
    private val investmentTidy: com.moneytracker.app.data.payees.InvestmentTidyRunner,
    private val routeAliasTidy: com.moneytracker.app.data.payees.RouteAliasTidyRunner
) {
    private val lock = Mutex()

    private suspend fun recent() = transactionRepository.getTransactionsBetweenDatesList(
        LocalDateTime.now().minusDays(400), LocalDateTime.now().plusDays(1)
    )

    /** A refund the bank texted twice counts once: the repeat is removed, with the balance it moved. */
    private suspend fun removeRepeatedRefunds() {
        val rows = recent()
        val byId = rows.associateBy { it.id }
        RefundEchoes.repeats(rows).keys.mapNotNull { byId[it] }
            .filterNot { it.transactionHash in separateRows.hashes.value }
            .forEach {
                transactionRepository.deleteTransaction(it)
                accountBalances.deleteBalancesForTransaction(it.id)
            }
    }

    /** Purchases saved under the bank's cut-off name for Myntra ("Wwwmyntr1000004") get the shop's name. */
    private suspend fun nameCutOffMyntra() {
        recent().filter { CUT_OFF_MYNTRA.matches(it.merchantName) && it.smsBody?.contains("wwwmyntr", ignoreCase = true) == true }
            .forEach { transactionRepository.updateTransaction(it.copy(merchantName = "Myntra", updatedAt = LocalDateTime.now())) }
    }

    private suspend fun excludeEmiConversions() {
        val rows = transactionRepository.getTransactionsBetweenDatesList(
            LocalDateTime.now().minusDays(400), LocalDateTime.now().plusDays(1)
        )
        EmiConversions.toExclude(rows).forEach {
            transactionRepository.updateTransaction(it.copy(excludedFromAnalytics = true, updatedAt = LocalDateTime.now()))
        }
    }

    private companion object {
        val CUT_OFF_MYNTRA = Regex("""(?i)wwwmyntr\d*""")
    }

    /** Links every waiting card refund; returns how many were linked. */
    suspend fun linkAll(): Int = lock.withLock {
        withContext(Dispatchers.IO) {
            // Before linking: a purchase turned into EMI, and refunds put against that loan, leave the totals.
            excludeEmiConversions()
            nameCutOffMyntra()
            runCatching { investmentTidy.runOnce() } // once: brokers' payments read as spending become investments
            runCatching { routeAliasTidy.runOnce() } // once: a name given to a voucher route no longer covers every voucher
            removeRepeatedRefunds()
            val all = recent()
            val waiting = all.filter(CardRefundMatcher::isUnlinkedMerchantRefund).sortedBy { it.dateTime }
            if (waiting.isEmpty()) return@withContext 0
            val roomUsed = HashMap<Long, BigDecimal>()
            var linked = 0
            for (refund in waiting) {
                if (CardRefundMatcher.enteredByHand(refund, all)) continue
                if (refund.transactionHash in separateRows.hashes.value) continue
                val requests = CardRefundMatcher.plan(refund, all, roomUsed)
                if (requests.isEmpty()) continue
                refundLinks.beginLinking(refund.id) ?: continue
                refundLinks.setLinks(refund.id, requests)
                linked++
            }
            linked
        }
    }
}

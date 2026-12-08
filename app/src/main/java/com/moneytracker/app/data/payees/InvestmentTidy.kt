package com.moneytracker.app.data.payees

import android.content.Context
import com.moneytracker.app.data.database.entity.TransactionEntity
import com.moneytracker.app.data.database.entity.TransactionType
import com.moneytracker.app.data.repository.TransactionRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.LocalDateTime
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Entries saved before the bank readers knew a broker's name are spending, though the money was invested. This
 * puts the ones from [SINCE] on as investments, once. New messages are read correctly by the parser.
 */
object InvestmentTidy {
    val SINCE: LocalDateTime = LocalDate.of(2026, 10, 1).atStartOfDay()

    private val payee = Regex(
        """\b(zerodha|groww|upstox|kuvera|etmoney|et money|paytm money|smallcase|indmoney|indian clearing|iccl|nsccl|nse clearing)\b"""
    )
    private val autopayName = Regex("""towards\s+(.+?)\s+via\s+UPI\s+AutoPay""", RegexOption.IGNORE_CASE)

    /** The rows to rewrite: spending read from a bank message that names an investing payee. */
    fun retyped(rows: List<TransactionEntity>): List<TransactionEntity> = rows.filter {
        !it.isDeleted && it.transactionType == TransactionType.EXPENSE && !it.dateTime.isBefore(SINCE) &&
            !it.smsSender.isNullOrBlank() && !it.smsSender!!.endsWith("PDF") &&
            payee.containsMatchIn("${it.merchantName} ${it.smsBody.orEmpty()}".lowercase())
    }.map { row ->
        // An autopay mandate message was once named "AutoPay Subscription"; the message says who it paid.
        val named = if (row.merchantName == "AutoPay Subscription") {
            row.smsBody?.let { autopayName.find(it) }?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }
        } else null
        row.copy(
            transactionType = TransactionType.INVESTMENT, category = "Investments",
            merchantName = named ?: row.merchantName, updatedAt = LocalDateTime.now()
        )
    }
}

@Singleton
class InvestmentTidyRunner @Inject constructor(
    @ApplicationContext context: Context,
    private val transactions: TransactionRepository
) {
    private val prefs = context.getSharedPreferences("investment_tidy", Context.MODE_PRIVATE)

    /** Rewrites the old entries, the first time only: a later change of type by the person is left alone. */
    suspend fun runOnce(): Int = withContext(Dispatchers.IO) {
        if (prefs.getBoolean(KEY, false)) return@withContext 0
        val rows = transactions.getTransactionsBetweenDatesList(InvestmentTidy.SINCE, LocalDateTime.now().plusDays(1))
        val changed = InvestmentTidy.retyped(rows)
        changed.forEach { transactions.updateTransaction(it) }
        prefs.edit().putBoolean(KEY, true).apply()
        changed.size
    }

    private companion object { const val KEY = "done_v1" }
}

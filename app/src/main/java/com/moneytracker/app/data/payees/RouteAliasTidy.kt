package com.moneytracker.app.data.payees

import android.content.Context
import com.moneytracker.app.data.database.entity.MerchantAliasEntity
import com.moneytracker.app.data.database.entity.TransactionEntity
import com.moneytracker.app.data.repository.MerchantAliasRepository
import com.moneytracker.app.data.repository.TransactionRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.time.LocalDateTime
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A display name given to a voucher route ("GYFTRVI…") showed on every voucher bought through it, whatever the shop.
 * The alias goes; the purchases that were there when it was typed keep that name as their own, and later ones go back
 * to the bank's wording until they are named one by one. Pure, no database.
 */
object RouteAliasTidy {
    private val route = Regex("""(?i)gyftr[a-z]*\d*""")

    class Plan(val removeAliasOf: List<String>, val renames: Map<Long, String>)

    fun plan(aliases: List<MerchantAliasEntity>, rows: List<TransactionEntity>): Plan {
        val routes = aliases.filter { route.matches(it.merchantName.trim()) && it.alias.isNotBlank() }
        val renames = LinkedHashMap<Long, String>()
        for (alias in routes) {
            rows.filter { !it.isDeleted && it.merchantName == alias.merchantName && !it.dateTime.isAfter(alias.createdAt) }
                .forEach { renames[it.id] = alias.alias.trim() }
        }
        return Plan(routes.map { it.merchantName }, renames)
    }
}

@Singleton
class RouteAliasTidyRunner @Inject constructor(
    @ApplicationContext context: Context,
    private val aliases: MerchantAliasRepository,
    private val transactions: TransactionRepository
) {
    private val prefs = context.getSharedPreferences("route_alias_tidy", Context.MODE_PRIVATE)

    /** Once: a name the person gives a purchase afterwards is theirs and is left alone. */
    suspend fun runOnce(): Int = withContext(Dispatchers.IO) {
        if (prefs.getBoolean(KEY, false)) return@withContext 0
        val rows = transactions.getTransactionsBetweenDatesList(LocalDateTime.now().minusDays(400), LocalDateTime.now().plusDays(1))
        val plan = RouteAliasTidy.plan(aliases.getAllAliases().first(), rows)
        val byId = rows.associateBy { it.id }
        plan.renames.forEach { (id, name) -> byId[id]?.let { transactions.updateTransaction(it.copy(merchantName = name, updatedAt = LocalDateTime.now())) } }
        plan.removeAliasOf.forEach { aliases.removeAlias(it) }
        prefs.edit().putBoolean(KEY, true).apply()
        plan.renames.size + plan.removeAliasOf.size
    }

    private companion object { const val KEY = "done_v1" }
}

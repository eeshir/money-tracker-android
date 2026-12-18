package com.moneytracker.app.data.payees

import com.moneytracker.app.data.database.entity.MerchantAliasEntity
import com.moneytracker.app.data.database.entity.TransactionEntity
import com.moneytracker.app.data.database.entity.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

class RouteAliasTidyTest {
    private fun row(id: Long, merchant: String, at: LocalDateTime) = TransactionEntity(
        id = id, amount = BigDecimal("500"), merchantName = merchant, category = "Others", transactionType = TransactionType.CREDIT,
        dateTime = at, transactionHash = "h$id"
    )

    private val typedAt = LocalDateTime.of(2026, 11, 10, 12, 0)

    @Test
    fun `the alias of a voucher route goes, and only the purchases that existed keep its name`() {
        val alias = MerchantAliasEntity("GyftrXY12345678", "sample cinema", createdAt = typedAt, updatedAt = typedAt)
        val rows = listOf(
            row(1, "GyftrXY12345678", typedAt.minusMinutes(5)),
            row(2, "GyftrXY12345678", typedAt.plusDays(3)),
            row(3, "Corner Cafe", typedAt.minusDays(1))
        )
        val plan = RouteAliasTidy.plan(listOf(alias), rows)
        assertEquals(listOf("GyftrXY12345678"), plan.removeAliasOf)
        assertEquals(mapOf(1L to "sample cinema"), plan.renames)
    }

    @Test
    fun `an alias on an ordinary merchant is left alone`() {
        val alias = MerchantAliasEntity("Corner Cafe Pvt", "cafe", createdAt = typedAt, updatedAt = typedAt)
        val plan = RouteAliasTidy.plan(listOf(alias), listOf(row(1, "Corner Cafe Pvt", typedAt.minusDays(1))))
        assertTrue(plan.removeAliasOf.isEmpty())
        assertTrue(plan.renames.isEmpty())
    }
}

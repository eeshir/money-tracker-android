package com.moneytracker.app.presentation.refunds

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.moneytracker.app.R
import com.moneytracker.app.data.refunds.RefundLinks
import com.moneytracker.app.utils.CurrencyFormatter
import java.time.format.DateTimeFormatter

private val DAY = DateTimeFormatter.ofPattern("d MMM yyyy")

/**
 * Chooses which expenses a refund pays back: tap a purchase to link it. What is not placed anywhere is the floater:
 * it counts for nothing until it is linked. Saving replaces the refund's links.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RefundLinkSheet(
    refundId: Long,
    onDismiss: () -> Unit,
    onSaved: () -> Unit,
    onReverted: (com.moneytracker.app.data.repository.RefundLinkRepository.Previous) -> Unit,
    viewModel: RefundLinkViewModel = hiltViewModel()
) {
    LaunchedEffect(refundId) { viewModel.load(refundId) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(state.saved) {
        if (state.saved) {
            viewModel.consumeSaved()
            onSaved()
        }
    }
    val refund = state.refund
    // Closing without saving links: undo making it a refund, if opening the sheet did that.
    fun close() = viewModel.dismiss { before -> before?.let(onReverted); onDismiss() }
    ModalBottomSheet(
        onDismissRequest = { close() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(Modifier.padding(horizontal = 16.dp).imePadding(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.refund_link_title), style = MaterialTheme.typography.titleLarge)
            if (refund == null) {
                Text(
                    stringResource(if (state.unavailable) R.string.refund_link_not_saved else R.string.refund_link_loading),
                    style = MaterialTheme.typography.bodyMedium
                )
                if (state.unavailable) {
                    Row(Modifier.fillMaxWidth().padding(bottom = 16.dp), horizontalArrangement = Arrangement.End) {
                        Button(onClick = { close() }) { Text(stringResource(R.string.refund_link_ok)) }
                    }
                }
                return@Column
            }
            val currency = refund.currency
            Text(
                "${refund.merchantName} · ${refund.dateTime.format(DAY)}",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            LinkProgress(state.linked, refund.amount, currency, over = state.overRefund)
            if (!state.overRefund && state.floater.signum() > 0) {
                Text(stringResource(R.string.refund_link_floater_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            state.notice?.let {
                Text(stringResource(R.string.refund_link_cut_notice), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            LinkSearchField(state.query, stringResource(R.string.refund_link_search), viewModel::setQuery)
            val shown = state.visibleTargets
            if (shown.isEmpty()) {
                Text(stringResource(R.string.refund_link_none), style = MaterialTheme.typography.bodyMedium)
            }
            val (best, others) = shown.partition { it.expense.id in state.suggested }
            LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(R.string.link_section_best to best, R.string.link_section_other to others).forEach { (title, rows) ->
                    if (rows.isEmpty()) return@forEach
                    item(key = title) { LinkSectionTitle(stringResource(title)) }
                    items(rows, key = { it.key }) { target ->
                        val e = target.expense
                        val typed = state.inputs[target.key].orEmpty()
                        val over = (typed.trim().toBigDecimalOrNull() ?: java.math.BigDecimal.ZERO) > target.room
                        LinkRow(
                            title = e.merchantName + (target.category?.let { " · $it" } ?: ""),
                            detail = listOfNotNull(
                                e.dateTime.format(DAY), e.accountNumber?.takeIf { it.isNotBlank() }?.let { "••$it" },
                                target.takenByOthers.takeIf { it.signum() > 0 }
                                    ?.let { stringResource(R.string.refund_link_already, CurrencyFormatter.formatCurrency(it, e.currency)) }
                            ).joinToString(" · "),
                            amountText = CurrencyFormatter.formatCurrency(target.cost, e.currency),
                            currency = e.currency,
                            typed = typed,
                            enabled = state.floater.signum() > 0 && target.room.signum() > 0,
                            error = if (over) stringResource(R.string.refund_link_room, CurrencyFormatter.formatCurrency(target.room, e.currency)) else null,
                            onToggle = { viewModel.toggle(target.key) },
                            onType = { viewModel.setAmount(target.key, it) }
                        )
                    }
                }
            }
            LinkSheetButtons(state.canSave, onCancel = { close() }, onSave = viewModel::save)
        }
    }
}

/** A plain-words line for a [RefundLinks.Problem], for places that list them. */
@Composable
fun refundProblemText(p: RefundLinks.Problem): String = when (p) {
    is RefundLinks.Problem.CutToRoom -> stringResource(R.string.refund_link_problem_cut)
    is RefundLinks.Problem.OverRefund -> stringResource(R.string.refund_link_over_refund)
    else -> stringResource(R.string.refund_link_problem_other)
}

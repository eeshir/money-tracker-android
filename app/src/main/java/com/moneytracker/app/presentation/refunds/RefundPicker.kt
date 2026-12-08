package com.moneytracker.app.presentation.refunds

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.moneytracker.app.R
import com.moneytracker.app.utils.CurrencyFormatter
import java.math.BigDecimal

// The pieces both linking sheets are made of: a refund's expenses and an expense's refunds look and work alike.

/** How much of [total] is linked, as figures and a bar. */
@Composable
fun LinkProgress(linked: BigDecimal, total: BigDecimal, currency: String, over: Boolean) {
    val left = total - linked
    val colour = if (over) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            Text(
                stringResource(R.string.link_progress_linked, CurrencyFormatter.formatCurrency(linked, currency), CurrencyFormatter.formatCurrency(total, currency)),
                style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f)
            )
            Text(
                if (over) stringResource(R.string.link_progress_over, CurrencyFormatter.formatCurrency(left.negate(), currency))
                else if (left.signum() == 0) stringResource(R.string.link_progress_done)
                else stringResource(R.string.link_progress_left, CurrencyFormatter.formatCurrency(left, currency)),
                style = MaterialTheme.typography.labelLarge, color = colour
            )
        }
        val share = if (total.signum() == 0) 0f else (linked.toFloat() / total.toFloat()).coerceIn(0f, 1f)
        LinearProgressIndicator(progress = { share }, color = colour, modifier = Modifier.fillMaxWidth().height(8.dp))
    }
}

@Composable
fun LinkSearchField(query: String, label: String, onQuery: (String) -> Unit) {
    OutlinedTextField(
        value = query, onValueChange = onQuery, singleLine = true,
        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
        placeholder = { Text(label) }, shape = MaterialTheme.shapes.extraLarge, modifier = Modifier.fillMaxWidth()
    )
}

@Composable
fun LinkSectionTitle(text: String) {
    Text(
        text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 8.dp, start = 4.dp)
    )
}

/**
 * One transaction that can be linked. Tapping it links as much as fits, tapping again takes it off; the amount can be
 * typed for a part of it.
 */
@Composable
fun LinkRow(
    title: String,
    detail: String,
    amountText: String,
    currency: String,
    typed: String,
    enabled: Boolean,
    error: String?,
    onToggle: () -> Unit,
    onType: (String) -> Unit
) {
    val checked = typed.isNotBlank()
    var editing by rememberSaveable { mutableStateOf(false) }
    Surface(
        onClick = onToggle,
        enabled = enabled || checked,
        shape = MaterialTheme.shapes.large,
        color = if (checked) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
        modifier = Modifier.fillMaxWidth()
    ) {
        val main = if (checked) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface
        val soft = if (checked) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
        Column(Modifier.padding(horizontal = 8.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Checkbox(checked = checked, onCheckedChange = { onToggle() }, enabled = enabled || checked)
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.bodyLarge, color = main, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(detail, style = MaterialTheme.typography.bodySmall, color = soft)
                }
                Column(horizontalAlignment = Alignment.End, modifier = Modifier.padding(end = 8.dp)) {
                    Text(amountText, style = MaterialTheme.typography.titleSmall, color = main)
                    if (checked) {
                        val linked = typed.trim().replace(",", "").toBigDecimalOrNull() ?: BigDecimal.ZERO
                        Text(
                            stringResource(R.string.link_row_linked, CurrencyFormatter.formatCurrency(linked, currency)),
                            style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = main
                        )
                    }
                }
            }
            if (checked) {
                if (editing || error != null) {
                    OutlinedTextField(
                        value = typed, onValueChange = onType, singleLine = true, isError = error != null,
                        supportingText = error?.let { { Text(it) } },
                        label = { Text(stringResource(R.string.refund_link_amount)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp)
                    )
                } else {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { editing = true }) { Text(stringResource(R.string.link_row_change)) }
                    }
                }
            }
        }
    }
}

/** Cancel and Save, kept at the foot of the sheet. */
@Composable
fun LinkSheetButtons(canSave: Boolean, onCancel: () -> Unit, onSave: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically
    ) {
        TextButton(onClick = onCancel) { Text(stringResource(R.string.card_rewards_cancel)) }
        Spacer(Modifier.weight(1f))
        Button(onClick = onSave, enabled = canSave) { Text(stringResource(R.string.refund_link_save)) }
    }
}

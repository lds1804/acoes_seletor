package com.lynchscreener.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.PieChart
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lynchscreener.data.local.entity.PortfolioPositionEntity
import com.lynchscreener.domain.model.Market
import com.lynchscreener.domain.model.RankedCompany
import com.lynchscreener.ui.components.IndicatorValue
import com.lynchscreener.ui.components.LynchScoreRing
import com.lynchscreener.ui.components.MiniSeal
import com.lynchscreener.ui.components.SegmentedPill
import com.lynchscreener.ui.components.SmoothProgressBar
import com.lynchscreener.ui.components.ambientTopGlow
import com.lynchscreener.ui.format.Formatters
import com.lynchscreener.ui.portfolio.PortfolioItem
import com.lynchscreener.ui.portfolio.PortfolioSummary
import com.lynchscreener.ui.portfolio.PortfolioViewModel
import com.lynchscreener.ui.theme.LocalLynchColors
import kotlin.math.abs

@Composable
fun PortfolioScreen(
    viewModel: PortfolioViewModel,
    onCompanyClick: (String) -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val colors = LocalLynchColors.current

    var editingItem by remember { mutableStateOf<PortfolioPositionEntity?>(null) }
    var showSheet by remember { mutableStateOf(false) }

    Column(
        Modifier
            .fillMaxSize()
            .background(colors.background)
            .ambientTopGlow()
            .statusBarsPadding(),
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "Carteira",
                        style = MaterialTheme.typography.titleLarge,
                        color = colors.textPrimary,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        if (state.market == Market.BR) "Posições e gatilhos · B3" else "Posições e gatilhos · S&P 500",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textMuted,
                    )
                }
                SegmentedPill(
                    options = listOf("B3", "S&P 500"),
                    selectedIndex = if (state.market == Market.BR) 0 else 1,
                    onSelect = { viewModel.setMarket(if (it == 0) Market.BR else Market.US) },
                    modifier = Modifier.width(156.dp).height(36.dp),
                )
                if (state.items.isNotEmpty()) {
                    Spacer(Modifier.width(8.dp))
                    IconButton(
                        onClick = {
                            editingItem = null
                            showSheet = true
                        },
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.accentPrimary),
                    ) {
                        Icon(Icons.Rounded.Add, "Nova posição", tint = colors.onAccent, modifier = Modifier.size(20.dp))
                    }
                }
            }
        }

        if (state.items.isEmpty()) {
            EmptyPortfolioState(
                market = state.market,
                onAdd = {
                    editingItem = null
                    showSheet = true
                },
            )
        } else {
            LazyColumn(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item { PortfolioSummaryCard(state.summary, state.market) }
                items(state.items, key = { it.position.id }) { item ->
                    PortfolioPositionCard(
                        item = item,
                        market = state.market,
                        onOpenDetail = { onCompanyClick(item.position.ticker) },
                        onEdit = {
                            editingItem = item.position
                            showSheet = true
                        },
                        onDelete = { viewModel.deletePosition(item.position.id) },
                    )
                }
            }
        }
    }

    if (showSheet) {
        PositionEditorSheet(
            initialTicker = editingItem?.ticker.orEmpty(),
            lockedTicker = editingItem != null,
            initialMarket = state.market,
            existing = editingItem,
            suggestedPrice = editingItem?.let { pos ->
                state.availableCompanies.firstOrNull { it.ticker.equals(pos.ticker, ignoreCase = true) }?.price
            },
            availableCompanies = state.availableCompanies,
            onDismiss = {
                showSheet = false
                editingItem = null
            },
            onSave = { id, ticker, mkt, qty, avgPrice, targetPct, exitPl, exitPvp, notes ->
                viewModel.savePosition(id, ticker, mkt, qty, avgPrice, targetPct, exitPl, exitPvp, notes)
                showSheet = false
                editingItem = null
            },
        )
    }
}

@Composable
private fun PortfolioSummaryCard(summary: PortfolioSummary, market: Market) {
    val colors = LocalLynchColors.current
    val pnlColor = when {
        summary.totalPnl > 0.0 -> colors.positive
        summary.totalPnl < 0.0 -> colors.negative
        else -> colors.textSecondary
    }
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = colors.surfaceCard,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, colors.borderSubtle, RoundedCornerShape(18.dp)),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Patrimônio atual", style = MaterialTheme.typography.labelMedium, color = colors.textMuted)
                    Spacer(Modifier.height(2.dp))
                    Text(
                        Formatters.price(summary.totalValue, market),
                        style = MaterialTheme.typography.headlineSmall,
                        color = colors.textPrimary,
                        fontWeight = FontWeight.Bold,
                    )
                }
                if (summary.alertCount > 0) {
                    MiniSeal(
                        text = "⚠ ${summary.alertCount} alerta${if (summary.alertCount > 1) "s" else ""} de saída",
                        color = colors.negative,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                IndicatorValue(
                    label = "Investido",
                    value = Formatters.price(summary.totalInvested, market),
                    modifier = Modifier.weight(1f),
                )
                IndicatorValue(
                    label = "Resultado",
                    value = "${Formatters.price(summary.totalPnl, market)} (${Formatters.signedPercent(summary.totalPnlFraction)})",
                    valueColor = pnlColor,
                    modifier = Modifier.weight(1.3f),
                )
                IndicatorValue(
                    label = "Alvo somado",
                    value = if (summary.targetWeightSum > 0.0) Formatters.percent(summary.targetWeightSum) else "—",
                    valueColor = if (summary.targetWeightSum > 1.005) colors.scoreNeutral else colors.textPrimary,
                    modifier = Modifier.weight(0.7f),
                )
            }
        }
    }
}

@Composable
private fun PortfolioPositionCard(
    item: PortfolioItem,
    market: Market,
    onOpenDetail: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = LocalLynchColors.current
    val pos = item.position
    val company = item.company
    val hasAlerts = item.exitAlerts.isNotEmpty()
    val pnlTone = when {
        item.pnlValue > 0.0 -> colors.positive
        item.pnlValue < 0.0 -> colors.negative
        else -> colors.textSecondary
    }

    Surface(
        onClick = onOpenDetail,
        shape = RoundedCornerShape(16.dp),
        color = colors.surfaceCard,
        modifier = Modifier
            .fillMaxWidth()
            .border(
                width = 1.dp,
                color = if (hasAlerts) colors.negative.copy(alpha = 0.55f) else colors.borderSubtle,
                shape = RoundedCornerShape(16.dp),
            ),
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            pos.ticker,
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.textPrimary,
                            fontWeight = FontWeight.Bold,
                        )
                        Spacer(Modifier.width(8.dp))
                        company?.lynchCategory?.takeIf { it != "Sem classificação" }?.let { cat ->
                            MiniSeal(
                                text = cat,
                                color = if (cat == "Value Trap") colors.negative else colors.textSecondary,
                            )
                        }
                    }
                    Text(
                        company?.name ?: "Toque para ver detalhes",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (company != null && company.lynchCategory != "Sem classificação") {
                    LynchScoreRing(score = company.lynchScore, size = 40.dp, strokeWidth = 4.dp)
                    Spacer(Modifier.width(4.dp))
                }
                IconButton(onClick = onEdit, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Rounded.Edit, "Editar", tint = colors.textSecondary, modifier = Modifier.size(18.dp))
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Rounded.DeleteOutline, "Remover", tint = colors.textMuted, modifier = Modifier.size(18.dp))
                }
            }

            if (hasAlerts) {
                Spacer(Modifier.height(8.dp))
                Surface(
                    color = colors.negative.copy(alpha = 0.12f),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                    ) {
                        Icon(Icons.Rounded.WarningAmber, null, tint = colors.negative, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            item.exitAlerts.joinToString(" · "),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.negative,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IndicatorValue("Posição", Formatters.price(item.currentValue, market), modifier = Modifier.weight(1.1f))
                IndicatorValue("PM → Atual", "${Formatters.ratio(pos.averagePrice)} → ${Formatters.ratio(item.currentPrice)}", modifier = Modifier.weight(1.2f))
                IndicatorValue("Retorno", Formatters.signedPercent(item.pnlFraction), valueColor = pnlTone, modifier = Modifier.weight(0.9f))
                IndicatorValue("Peso", Formatters.percent(item.actualWeight), modifier = Modifier.weight(0.7f))
            }

            if (pos.targetWeight != null && pos.targetWeight > 0.0) {
                Spacer(Modifier.height(10.dp))
                val target = pos.targetWeight
                val delta = item.weightDelta ?: 0.0
                val statusText = when {
                    abs(delta) <= 0.015 -> "No alvo (${Formatters.percent(target)})"
                    delta < 0.0 -> "Abaixo do alvo ${Formatters.percent(target)} (aportar ${Formatters.percent(-delta)})"
                    else -> "Acima do alvo ${Formatters.percent(target)} (+${Formatters.percent(delta)})"
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(statusText, style = MaterialTheme.typography.labelSmall, color = colors.textMuted, modifier = Modifier.weight(1f))
                }
                Spacer(Modifier.height(4.dp))
                SmoothProgressBar(
                    progress = (item.actualWeight / target).toFloat(),
                    color = if (delta > 0.03) colors.scoreNeutral else colors.accentPrimary,
                    trackColor = colors.surfaceElevated,
                    height = 5.dp,
                )
            }

            if (pos.exitPlTrigger != null || pos.exitPvpTrigger != null || !pos.notes.isNullOrBlank()) {
                Spacer(Modifier.height(8.dp))
                val triggers = buildList {
                    pos.exitPlTrigger?.let { add("Saída P/L > ${Formatters.ratio(it)} (atual ${Formatters.ratio(company?.pe)})") }
                    pos.exitPvpTrigger?.let { add("Saída P/VP > ${Formatters.ratio(it)} (atual ${Formatters.ratio(company?.pb)})") }
                    pos.notes?.let { add(it) }
                }.joinToString(" · ")
                Text(triggers, style = MaterialTheme.typography.labelSmall, color = colors.textMuted)
            }
        }
    }
}

@Composable
private fun EmptyPortfolioState(market: Market, onAdd: () -> Unit) {
    val colors = LocalLynchColors.current
    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 28.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(76.dp)
                .clip(CircleShape)
                .background(colors.surfaceCard)
                .border(1.dp, colors.borderSubtle, CircleShape),
        ) {
            Icon(Icons.Rounded.PieChart, null, tint = colors.accentPrimary, modifier = Modifier.size(34.dp))
        }
        Spacer(Modifier.height(16.dp))
        Text(
            "Sua carteira ${if (market == Market.BR) "B3" else "S&P 500"} está vazia",
            style = MaterialTheme.typography.titleMedium,
            color = colors.textPrimary,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            "Cadastre suas ações com preço médio, peso-alvo e gatilhos de saída (P/L e P/VP) para ser avisado quando uma tese esticar.",
            style = MaterialTheme.typography.bodySmall,
            color = colors.textSecondary,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(20.dp))

        // Feature preview card so the empty state feels tangible and informative
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(colors.surfaceCard)
                .border(1.dp, colors.borderSubtle, RoundedCornerShape(16.dp))
                .padding(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                MiniSeal("Peso-alvo", colors.accentPrimary)
                Spacer(Modifier.width(8.dp))
                Text("Saiba onde aportar para rebalancear", style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                MiniSeal("Gatilho P/L & P/VP", colors.scoreGood)
                Spacer(Modifier.width(8.dp))
                Text("Alerta visual quando o múltiplo esticar", style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                MiniSeal("Proteção Value Trap", colors.scoreNeutral)
                Spacer(Modifier.width(8.dp))
                Text("Aviso automático se os lucros deteriorarem", style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
            }
        }

        Spacer(Modifier.height(22.dp))
        Button(
            onClick = onAdd,
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(containerColor = colors.accentPrimary, contentColor = colors.onAccent),
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp),
        ) {
            Icon(Icons.Rounded.Add, null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Adicionar primeira posição", fontWeight = FontWeight.Bold)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PositionEditorSheet(
    initialTicker: String,
    lockedTicker: Boolean,
    initialMarket: Market,
    existing: PortfolioPositionEntity?,
    suggestedPrice: Double?,
    availableCompanies: List<RankedCompany> = emptyList(),
    onDismiss: () -> Unit,
    onSave: (
        id: Long,
        ticker: String,
        market: Market,
        quantity: Double,
        averagePrice: Double,
        targetWeightPct: Double?,
        exitPl: Double?,
        exitPvp: Double?,
        notes: String?,
    ) -> Unit,
) {
    val colors = LocalLynchColors.current

    var ticker by remember(existing, initialTicker) {
        mutableStateOf((existing?.ticker ?: initialTicker).uppercase())
    }
    var qtyText by remember(existing) {
        mutableStateOf(existing?.quantity?.let(::trimZeros).orEmpty())
    }
    var avgPriceText by remember(existing, suggestedPrice) {
        val seed = existing?.averagePrice ?: suggestedPrice
        mutableStateOf(seed?.let { "%.2f".format(it) }.orEmpty())
    }
    var targetWeightText by remember(existing) {
        mutableStateOf(existing?.targetWeight?.let { trimZeros(it * 100.0) }.orEmpty())
    }
    var exitPlText by remember(existing) {
        mutableStateOf(existing?.exitPlTrigger?.let(::trimZeros).orEmpty())
    }
    var exitPvpText by remember(existing) {
        mutableStateOf(existing?.exitPvpTrigger?.let(::trimZeros).orEmpty())
    }
    var notes by remember(existing) {
        mutableStateOf(existing?.notes.orEmpty())
    }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    val suggestions = remember(ticker, availableCompanies, lockedTicker) {
        if (lockedTicker || ticker.isBlank() || availableCompanies.isEmpty()) emptyList()
        else availableCompanies.filter {
            it.ticker.contains(ticker, ignoreCase = true) ||
                (it.name?.contains(ticker, ignoreCase = true) == true)
        }.take(6)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = colors.surfaceCard,
    ) {
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp),
        ) {
            Text(
                if (existing != null) "Editar posição (${existing.ticker})" else "Nova posição",
                style = MaterialTheme.typography.titleMedium,
                color = colors.textPrimary,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(12.dp))

            OutlinedTextField(
                value = ticker,
                onValueChange = { ticker = it.uppercase().trim() },
                enabled = !lockedTicker,
                label = { Text("Ticker (ex.: ${if (initialMarket == Market.BR) "PETR4" else "AAPL"})") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            if (suggestions.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(suggestions, key = { it.ticker }) { cand ->
                        FilterChip(
                            selected = cand.ticker.equals(ticker, ignoreCase = true),
                            onClick = {
                                ticker = cand.ticker
                                if (avgPriceText.isBlank() && cand.price != null) {
                                    avgPriceText = "%.2f".format(cand.price)
                                }
                            },
                            label = {
                                Text("${cand.ticker} · ${Formatters.price(cand.price, initialMarket)}")
                            },
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = qtyText,
                    onValueChange = { qtyText = it },
                    label = { Text("Quantidade") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = avgPriceText,
                    onValueChange = { avgPriceText = it },
                    label = { Text("Preço médio (${Formatters.currencySymbol(initialMarket)})") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
            }

            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = targetWeightText,
                    onValueChange = { targetWeightText = it },
                    label = { Text("Peso-alvo %") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = exitPlText,
                    onValueChange = { exitPlText = it },
                    label = { Text("Gatilho P/L >") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = exitPvpText,
                    onValueChange = { exitPvpText = it },
                    label = { Text("Gatilho P/VP >") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
            }

            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = notes,
                onValueChange = { notes = it },
                label = { Text("Tese / observações (opcional)") },
                maxLines = 2,
                modifier = Modifier.fillMaxWidth(),
            )

            errorMsg?.let { msg ->
                Spacer(Modifier.height(8.dp))
                Text(msg, style = MaterialTheme.typography.bodySmall, color = colors.negative)
            }

            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                TextButton(onClick = onDismiss) {
                    Text("Cancelar", color = colors.textSecondary)
                }
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = {
                        val cleanTicker = ticker.trim().uppercase()
                        val qty = parseInputDouble(qtyText)
                        val avg = parseInputDouble(avgPriceText)
                        val targetPct = parseInputDouble(targetWeightText)
                        val exitPl = parseInputDouble(exitPlText)
                        val exitPvp = parseInputDouble(exitPvpText)

                        when {
                            cleanTicker.isBlank() -> errorMsg = "Informe o ticker do ativo."
                            qty == null || qty <= 0.0 -> errorMsg = "Informe uma quantidade maior que zero."
                            avg == null || avg <= 0.0 -> errorMsg = "Informe um preço médio válido."
                            else -> onSave(
                                existing?.id ?: 0L,
                                cleanTicker,
                                existing?.market?.let(Market::fromCode) ?: initialMarket,
                                qty,
                                avg,
                                targetPct?.takeIf { it > 0.0 },
                                exitPl?.takeIf { it > 0.0 },
                                exitPvp?.takeIf { it > 0.0 },
                                notes,
                            )
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accentPrimary,
                        contentColor = colors.onAccent,
                    ),
                ) {
                    Text("Salvar", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

private fun parseInputDouble(raw: String): Double? =
    raw.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }

private fun trimZeros(v: Double): String {
    val asLong = v.toLong()
    return if (v == asLong.toDouble()) asLong.toString() else "%.2f".format(v)
}

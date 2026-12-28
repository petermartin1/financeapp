package com.financeapp.ui.investments

import com.financeapp.domain.time.toStoredMillis
import com.financeapp.ui.supervisedViewModelScope
import com.financeapp.ui.launchReporting

import com.financeapp.domain.model.AccountType
import com.financeapp.domain.model.AssetAllocation
import com.financeapp.domain.model.Holding
import com.financeapp.domain.model.HoldingLot
import com.financeapp.domain.model.HoldingWithPrice
import com.financeapp.domain.model.LotSale
import com.financeapp.domain.model.PortfolioSummary
import com.financeapp.domain.repository.AccountRepository
import com.financeapp.domain.repository.InvestmentRepository
import com.financeapp.domain.repository.TargetAllocationRepository
import com.financeapp.domain.investments.AssetClass
import com.financeapp.domain.investments.RebalancePlan
import com.financeapp.domain.investments.Rebalancing
import com.financeapp.domain.investments.TargetMode
import com.financeapp.domain.service.PriceRefreshService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlin.time.Clock
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn

data class InvestmentUiState(
    val portfolio: PortfolioSummary = PortfolioSummary(
        holdings = emptyList(),
        totalCostBasis = 0,
        totalMarketValue = 0,
        totalGainLoss = 0,
        totalGainLossPercent = 0.0
    ),
    val assetAllocation: List<AssetAllocation> = emptyList(),
    val investmentAccounts: List<Pair<Long, String>> = emptyList(),
    val isLoading: Boolean = true,
    val selectedTab: Int = 0,  // 0 = Holdings, 1 = Allocation
    /** Targets and suggested trades for the Allocation tab (TODO 3.4). */
    val rebalance: RebalancePlan = RebalancePlan()
)

class InvestmentViewModel(
    private val investmentRepository: InvestmentRepository,
    private val accountRepository: AccountRepository,
    private val priceRefreshService: PriceRefreshService,
    private val targetAllocationRepository: TargetAllocationRepository
) {
    private val scope = supervisedViewModelScope()
    private val _uiState = MutableStateFlow(InvestmentUiState())
    val uiState: StateFlow<InvestmentUiState> = _uiState.asStateFlow()

    val isRefreshing: StateFlow<Boolean> = priceRefreshService.isRefreshing
    val lastRefreshTime: StateFlow<Long?> = priceRefreshService.lastRefreshTime

    init {
        loadData()
    }

    /** Everything the rebalancing plan reads from the target repository. */
    private data class RebalanceInputs(
        val targets: Map<String, Int>,
        val minTradeCents: Long,
        val mode: TargetMode,
        val classTargets: Map<AssetClass, Int>,
        val assetClasses: Map<String, AssetClass>
    )

    private fun loadData() {
        val rebalanceInputs = combine(
            targetAllocationRepository.observeTargets(),
            targetAllocationRepository.observeMinTradeCents(),
            targetAllocationRepository.observeTargetMode(),
            targetAllocationRepository.observeClassTargets(),
            targetAllocationRepository.observeAssetClasses(),
            ::RebalanceInputs
        )
        scope.launch {
            combine(
                accountRepository.getAccountsWithBalances(),
                investmentRepository.getPortfolio(),
                rebalanceInputs
            ) { accounts, holdings, inputs ->
                val investment = accounts.filter { it.account.type == AccountType.INVESTMENT }
                val investmentAccounts = investment.map { it.account.id to it.account.name }
                // An investment account's register balance is its uninvested cash (TODO 3.8).
                val cashCents = investment.sumOf { it.balance }

                // Totals cover only holdings we can currently value; an unpriced
                // holding shows "—" in its row rather than contributing a fake $0.
                val pricedHoldings = holdings.filter { it.marketValue != null }
                val totalCostBasis = pricedHoldings.sumOf { it.adjustedCostBasis }
                val totalMarketValue = pricedHoldings.sumOf { it.marketValue ?: 0L }
                val totalGainLoss = totalMarketValue - totalCostBasis
                val totalGainLossPercent = if (totalCostBasis > 0) {
                    (totalGainLoss.toDouble() / totalCostBasis) * 100
                } else 0.0

                val portfolio = PortfolioSummary(
                    holdings = holdings,
                    totalCostBasis = totalCostBasis,
                    totalMarketValue = totalMarketValue,
                    totalGainLoss = totalGainLoss,
                    totalGainLossPercent = totalGainLossPercent
                )

                val allocation = if (totalMarketValue > 0) {
                    pricedHoldings.mapNotNull { h ->
                        val mv = h.marketValue ?: return@mapNotNull null
                        AssetAllocation(
                            symbol = h.holding.symbol,
                            name = h.holding.name,
                            marketValue = mv,
                            percentage = (mv.toDouble() / totalMarketValue) * 100
                        )
                    }.sortedByDescending { it.marketValue }
                } else emptyList()

                _uiState.value.copy(
                    portfolio = portfolio,
                    assetAllocation = allocation,
                    rebalance = when (inputs.mode) {
                        TargetMode.SYMBOL -> Rebalancing.plan(allocation, inputs.targets, cashCents, inputs.minTradeCents)
                        TargetMode.ASSET_CLASS -> Rebalancing.planByClass(
                            allocation, inputs.classTargets, inputs.assetClasses, cashCents, inputs.minTradeCents
                        )
                    },
                    investmentAccounts = investmentAccounts,
                    isLoading = false
                )
            }.collect { state ->
                _uiState.value = state
            }
        }
    }

    /** Sets [symbol]'s target share in basis points (60% = 6000), or clears it when null (TODO 3.4). */
    fun setTarget(symbol: String, basisPoints: Int?) {
        scope.launchReporting("save the target") {
            targetAllocationRepository.setTarget(symbol, basisPoints)
        }
    }

    /** Sets the smallest trade worth suggesting, in cents; 0 removes the minimum (TODO 3.8). */
    fun setMinTrade(cents: Long) {
        scope.launchReporting("save the minimum trade") {
            targetAllocationRepository.setMinTradeCents(cents)
        }
    }

    /** Switches the Allocation tab between targets per symbol and per asset class (TODO 3.8). */
    fun setTargetMode(mode: TargetMode) {
        scope.launchReporting("save the target mode") {
            targetAllocationRepository.setTargetMode(mode)
        }
    }

    /** Sets [assetClass]'s target share in basis points, or clears it when null (TODO 3.8). */
    fun setClassTarget(assetClass: AssetClass, basisPoints: Int?) {
        scope.launchReporting("save the target") {
            targetAllocationRepository.setClassTarget(assetClass, basisPoints)
        }
    }

    /** Puts [symbol] in [assetClass] for targets by asset class (TODO 3.8). */
    fun setAssetClass(symbol: String, assetClass: AssetClass) {
        scope.launchReporting("save the asset class") {
            targetAllocationRepository.setAssetClass(symbol, assetClass)
        }
    }

    fun setSelectedTab(tab: Int) {
        _uiState.value = _uiState.value.copy(selectedTab = tab)
    }

    fun addHolding(
        accountId: Long,
        symbol: String,
        name: String?,
        shares: Double,
        costBasis: Long,
        acquiredDate: LocalDate,
        purpose: String?,
        notes: String?,
        paidFromCash: Boolean = false
    ) {
        scope.launchReporting("add the holding") {
            // Adds a lot to an existing holding of this symbol, or creates it — atomically (H11).
            investmentRepository.addHoldingPurchase(
                accountId = accountId,
                symbol = symbol,
                name = name?.ifBlank { null },
                shares = shares,
                costBasis = costBasis,
                acquiredDate = acquiredDate.toStoredMillis(),
                purpose = purpose?.ifBlank { null },
                notes = notes?.ifBlank { null },
                paidFromCash = paidFromCash
            )
        }
    }

    fun updateHolding(holding: Holding) {
        scope.launch {
            investmentRepository.updateHolding(holding)
        }
    }

    fun deleteHolding(id: Long) {
        scope.launch {
            investmentRepository.deleteHolding(id)
        }
    }

    /** A price typed in by hand: it sticks, skipped by automatic quotes until [useQuotesAgain] (TODO 0.44a). */
    fun updatePrice(symbol: String, price: Long) {
        scope.launchReporting("save the price") {
            val now = Clock.System.now().toEpochMilliseconds()
            investmentRepository.setManualPrice(symbol, price, now)
        }
    }

    /** Lets automatic quotes price [symbol] again and fetches its quote now (TODO 0.44a). */
    fun useQuotesAgain(symbol: String) {
        scope.launchReporting("get a quote for $symbol") {
            priceRefreshService.useQuotesAgain(symbol).getOrThrow()
        }
    }

    fun observeLots(holdingId: Long): Flow<List<HoldingLot>> =
        investmentRepository.getLots(holdingId)

    fun addLot(
        holdingId: Long,
        acquiredDate: LocalDate,
        purpose: String?,
        shares: Double,
        costBasis: Long,
        notes: String?,
        paidFromCash: Boolean = false
    ) {
        scope.launch {
            val lot = HoldingLot(
                holdingId = holdingId,
                acquiredDate = acquiredDate.toStoredMillis(),
                purpose = purpose?.ifBlank { null },
                shares = shares,
                costBasis = costBasis,
                notes = notes?.ifBlank { null }
            )
            investmentRepository.insertHoldingLot(lot, paidFromCash)
        }
    }

    fun updateLot(lot: HoldingLot, acquiredDate: LocalDate, purpose: String?, shares: Double, costBasis: Long, notes: String?) {
        scope.launch {
            val updated = lot.copy(
                acquiredDate = acquiredDate.toStoredMillis(),
                purpose = purpose?.ifBlank { null },
                shares = shares,
                costBasis = costBasis,
                notes = notes?.ifBlank { null },
                // Saving the editor confirms the date shown (TODO 0.44b).
                dateUnknown = false
            )
            investmentRepository.updateHoldingLot(updated)
        }
    }

    fun observeSales(holdingId: Long): Flow<List<LotSale>> =
        investmentRepository.getSales(holdingId)

    /**
     * Records a sale of [shares] of the holding for [proceeds] cents on [saleDate]: FIFO, or from
     * [lotId] only. When [depositToCash], the proceeds are credited to the account's cash (TODO 3.1).
     */
    fun sellShares(holdingId: Long, saleDate: LocalDate, shares: Double, proceeds: Long, lotId: Long?, depositToCash: Boolean) {
        scope.launchReporting("record the sale") {
            investmentRepository.sellShares(holdingId, shares, proceeds, saleDate.toStoredMillis(), lotId, depositToCash)
        }
    }

    /** Undoes the sale [saleId] belongs to: lots, sale record and Sell deposit together (TODO 3.5). */
    fun undoSale(saleId: Long) {
        scope.launchReporting("undo the sale") {
            investmentRepository.undoSale(saleId)
        }
    }

    /** Marks a lot as having its basis reported to the IRS or not; later sales from it start with this (TODO 3.6). */
    fun setLotCovered(lotId: Long, covered: Boolean) {
        scope.launchReporting("change the lot") {
            investmentRepository.setLotCovered(lotId, covered)
        }
    }

    fun deleteLot(lotId: Long) {
        scope.launch {
            investmentRepository.deleteHoldingLot(lotId)
        }
    }

    fun refreshAllPrices() {
        scope.launch {
            priceRefreshService.refreshPrices()
        }
    }

    /** The wash-sale adjustment on each held lot that carries one, by lot id (TODO 3.6). */
    suspend fun washSaleAdjustments(): Map<Long, com.financeapp.domain.reporting.HeldLotWashAdjustment> =
        com.financeapp.domain.reporting.heldLotWashAdjustments(
            investmentRepository.getAllSales(),
            investmentRepository.getAllHeldLots()
        )
}

package com.financeapp.domain.model

import com.financeapp.domain.reporting.SpendingDetailLine
import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth

data class CategorySpending(
    val categoryId: Long,
    val categoryName: String,
    /** Money spent in cents, less refunds; negative when more was refunded than spent in the period. */
    val amount: Long,
    /** Share of the money spent (0-100); 0 for a net refund. */
    val percentage: Float
)

data class MonthlyTrend(
    val year: Int,
    val month: Int,
    val income: Long,
    val expenses: Long,
    val net: Long
)

data class NetWorthPoint(
    val year: Int,
    val month: Int,
    val netWorth: Long
)

data class SpendingReport(
    val categorySpending: List<CategorySpending>,
    val totalSpent: Long,
    /** Drill-down lines per category, keyed by `categoryId ?: 0L` (0L = Uncategorized). */
    val detailLinesByCategory: Map<Long, List<SpendingDetailLine>> = emptyMap(),
    /** Names of every category, so drill-down lines can show the subcategory they rolled up from. */
    val categoryNames: Map<Long, String> = emptyMap()
)

data class IncomeExpenseReport(
    val monthlyTrends: List<MonthlyTrend>,
    val totalIncome: Long,
    val totalExpenses: Long,
    /** Drill-down lines behind each month's bars (TODO 2.7). */
    val detailByMonth: Map<YearMonth, IncomeExpenseMonthDetail> = emptyMap(),
    /** Names of every category, so drill-down lines can say where they were filed. */
    val categoryNames: Map<Long, String> = emptyMap()
)

/**
 * One month's lines behind its income and expense bars (TODO 2.7), newest first, signs kept: a
 * clawback is a negative income line and a refund a positive expense line.
 */
data class IncomeExpenseMonthDetail(
    val income: List<SpendingDetailLine> = emptyList(),
    val expenses: List<SpendingDetailLine> = emptyList()
) {
    /** Equals the month's income bar. */
    val incomeTotal: Long get() = income.sumOf { it.lineAmountCents }

    /** Equals the month's expense bar (money spent, net of refunds). */
    val expenseTotal: Long get() = -expenses.sumOf { it.lineAmountCents }
}

data class NetWorthReport(
    val history: List<NetWorthPoint>,
    val currentNetWorth: Long
)

enum class ReportType(val displayName: String) {
    SPENDING_BY_CATEGORY("Spending by Category"),
    INCOME_VS_EXPENSES("Income vs Expenses"),
    NET_WORTH("Net Worth Trend"),
    TAX_SUMMARY("Tax Summary"),
    CAPITAL_GAINS("Capital Gains"),
    YEAR_OVER_YEAR("Year over Year"),
    CATEGORY_COMPARISON("Compare Categories")
}

/**
 * One picked category in a [CategoryComparisonReport] (TODO 2.7): its total for each of the
 * report's months, in the same order. Expense categories show money spent (refunds lower it, so a
 * month can be negative); income categories show money received.
 */
data class CategoryComparisonSeries(
    val categoryId: Long,
    /** "Parent: Child" for a subcategory. */
    val name: String,
    val type: CategoryType,
    val monthlyCents: List<Long>
) {
    val totalCents: Long get() = monthlyCents.sum()
}

/** Picked categories' monthly totals side by side (TODO 2.7); [months] are oldest first. */
data class CategoryComparisonReport(
    val months: List<YearMonth> = emptyList(),
    val series: List<CategoryComparisonSeries> = emptyList()
) {
    val isEmpty: Boolean get() = series.isEmpty() || months.isEmpty()

    /**
     * [series]' average over the finished months, those before [currentMonth], so a month that has
     * barely started doesn't pull it down. With no finished month it averages what there is.
     */
    fun monthlyAverageCents(series: CategoryComparisonSeries, currentMonth: YearMonth): Long {
        val finished = months.count { it < currentMonth }.takeIf { it > 0 } ?: months.size
        return series.monthlyCents.take(finished).sum() / finished
    }
}

/**
 * One tax-related category's lines in a [TaxSummaryReport] (TODO 2.4). [totalCents] keeps the sign:
 * income is positive, expenses negative, and a refund nets against its category.
 */
data class TaxCategoryTotal(
    val categoryId: Long,
    val categoryName: String,
    val type: CategoryType,
    val totalCents: Long,
    /** Oldest first; a subcategory's lines count under its tax-flagged parent. */
    val lines: List<SpendingDetailLine>
)

/** Totals of the tax-flagged categories over [range]; income categories first, then the rest by name. */
data class TaxSummaryReport(
    val range: ReportDateRange? = null,
    val categories: List<TaxCategoryTotal> = emptyList()
) {
    /** Sum of the income categories (positive when money came in). */
    val totalIncome: Long get() = categories.filter { it.type == CategoryType.INCOME }.sumOf { it.totalCents }

    /** Sum of the other categories as a positive amount spent (refunds subtracted). */
    val totalExpenses: Long get() = -categories.filter { it.type != CategoryType.INCOME }.sumOf { it.totalCents }
}

/** Whether a sale's gain is taxed as short-term or long-term (held more than one year). */
enum class GainTerm(val label: String) {
    SHORT("Short-term"),
    LONG("Long-term")
}

/**
 * The Form 8949 box a sale is reported in (TODO 3.6): A/D when the broker reported the basis to the
 * IRS (covered), B/E when it didn't, C/F when no Form 1099-B was issued at all.
 */
enum class Form8949Box(val label: String) {
    A("Box A: short-term, basis reported to the IRS"),
    B("Box B: short-term, basis not reported to the IRS"),
    C("Box C: short-term, no Form 1099-B"),
    D("Box D: long-term, basis reported to the IRS"),
    E("Box E: long-term, basis not reported to the IRS"),
    F("Box F: long-term, no Form 1099-B");

    companion object {
        fun of(term: GainTerm, covered: Boolean, noForm1099B: Boolean = false): Form8949Box = when (term) {
            GainTerm.SHORT -> if (noForm1099B) C else if (covered) A else B
            GainTerm.LONG -> if (noForm1099B) F else if (covered) D else E
        }
    }
}

/** Shares bought within 30 days of a loss sale that took (part of) its disallowed loss (TODO 3.6). */
data class WashSaleReplacement(
    val accountId: Long,
    val acquired: LocalDate,
    val shares: Double,
    /** The part of the loss disallowed by these shares and added to their basis, in cents. */
    val disallowed: Long,
    /**
     * The shares were bought in a tax-advantaged account (IRA/401k, TODO 3.6): [disallowed] is lost
     * for good, not added to their basis (Rev. Rul. 2008-5).
     */
    val permanent: Boolean = false,
    /** The shares' symbol when it isn't the one sold but one the user treats as substantially identical (TODO 3.6); else null. */
    val symbol: String? = null
)

/**
 * One recorded lot sale in a [CapitalGainsReport], with its calendar dates and holding term. A sale
 * of shares that took a wash-sale adjustment is split into a row per adjustment (TODO 3.6), so
 * [shares], [proceeds] and [costBasis] are this row's part of [sale].
 */
data class RealizedGain(
    val sale: LotSale,
    val accountName: String,
    /** Where the holding period starts: the purchase date, moved earlier by a wash sale's carried-over period. */
    val acquired: LocalDate,
    val sold: LocalDate,
    val term: GainTerm,
    val shares: Double = sale.shares,
    val proceeds: Long = sale.proceeds,
    /** Cost basis in cents, including [basisAdjustment]. */
    val costBasis: Long = sale.costBasis,
    /** When the shares were actually bought. */
    val purchased: LocalDate = acquired,
    /** Loss disallowed on an earlier wash sale and added to these shares' basis, in cents. */
    val basisAdjustment: Long = 0,
    /** This sale's loss disallowed as a wash sale (Form 8949 code W, column g), in cents; 0 when none. */
    val washSaleDisallowed: Long = 0,
    /** The purchases the disallowed loss went to. */
    val washReplacements: List<WashSaleReplacement> = emptyList(),
    /** Which row of [sale] this is, when it was split. */
    val piece: Int = 0,
    /**
     * Where the holding period starts isn't known (TODO 0.44b): the shares came from a lot whose
     * purchase date is unknown, or carry a holding period over from such shares by a wash sale. The
     * term may be wrong.
     */
    val dateUnknown: Boolean = sale.dateUnknown,
    /** What this is when it isn't a lot sale (TODO 3.7); [sale] then only carries its figures, under the [OtherGain]'s id negated. */
    val kind: OtherGainKind? = null,
    /** The day the shares were sold short, for a cover. */
    val shortSold: LocalDate? = null,
    /** Tax rules that may apply but aren't applied, to show with the row (TODO 3.7). */
    val notes: List<String> = emptyList()
) {
    /** Proceeds minus cost basis plus any disallowed loss, in cents (negative for a loss): Form 8949 column h. */
    val gainLoss: Long get() = proceeds - costBasis + washSaleDisallowed

    val box: Form8949Box get() = Form8949Box.of(term, sale.covered, sale.noForm1099B)

    /** The Form 8949 column f adjustment code: "W" for a wash sale. */
    val code: String get() = if (washSaleDisallowed > 0) "W" else ""

    /** The part of [washSaleDisallowed] lost for good because it was bought back in a tax-advantaged account (TODO 3.6). */
    val permanentlyDisallowed: Long get() = washReplacements.filter { it.permanent }.sumOf { it.disallowed }

    /** A key unique within the report. */
    val key: String get() = "sale-${sale.id}-$piece"
}

/** The sales of one tax year (the sale's calendar year), oldest first. */
data class CapitalGainsYear(
    val year: Int,
    val sales: List<RealizedGain>
) {
    val shortTermGain: Long get() = sales.filter { it.term == GainTerm.SHORT }.sumOf { it.gainLoss }
    val longTermGain: Long get() = sales.filter { it.term == GainTerm.LONG }.sumOf { it.gainLoss }
    val totalGain: Long get() = sales.sumOf { it.gainLoss }
    val proceeds: Long get() = sales.sumOf { it.proceeds }
    val costBasis: Long get() = sales.sumOf { it.costBasis }
    val washSaleDisallowed: Long get() = sales.sumOf { it.washSaleDisallowed }
    val washSalePermanentlyDisallowed: Long get() = sales.sumOf { it.permanentlyDisallowed }
    /** Rows whose holding period start is unknown, so their term may be wrong (TODO 0.44b). */
    val unknownDateSales: List<RealizedGain> get() = sales.filter { it.dateUnknown }
}

/** Realized gains and losses of the sales made in [range], newest tax year first (TODO 3.2). */
data class CapitalGainsReport(
    val range: ReportDateRange? = null,
    val years: List<CapitalGainsYear> = emptyList(),
    /** Sales in [range] made in tax-advantaged accounts (IRA/401k), which aren't taxable and so aren't listed (TODO 3.6). */
    val taxAdvantagedSalesLeftOut: Int = 0
) {
    val shortTermGain: Long get() = years.sumOf { it.shortTermGain }
    val longTermGain: Long get() = years.sumOf { it.longTermGain }
    val totalGain: Long get() = years.sumOf { it.totalGain }
    val washSaleDisallowed: Long get() = years.sumOf { it.washSaleDisallowed }
    val washSalePermanentlyDisallowed: Long get() = years.sumOf { it.washSalePermanentlyDisallowed }
    /** Rows whose holding period start is unknown, so their term may be wrong (TODO 0.44b). */
    val unknownDateSales: List<RealizedGain> get() = years.flatMap { it.unknownDateSales }
}

/**
 * One category in a [YearOverYearReport] (TODO 2.6): income received or money spent (refunds netted,
 * so positive normally) in the current period and in the same dates a year earlier.
 * [categoryId] 0 is Uncategorized.
 */
data class YearOverYearRow(
    val categoryId: Long,
    val categoryName: String,
    val type: CategoryType,
    val currentCents: Long,
    val previousCents: Long
) {
    val change: Long get() = currentCents - previousCents
    val changePercent: Double? get() = percentChange(currentCents, previousCents)
}

/**
 * The period's income and expenses by top-level category beside the same dates one year earlier
 * (TODO 2.6). [current] is null when there is nothing to compare (All Time).
 */
data class YearOverYearReport(
    val current: ReportDateRange? = null,
    val previous: ReportDateRange? = null,
    val income: List<YearOverYearRow> = emptyList(),
    val expenses: List<YearOverYearRow> = emptyList()
) {
    val currentIncome: Long get() = income.sumOf { it.currentCents }
    val previousIncome: Long get() = income.sumOf { it.previousCents }
    val currentExpenses: Long get() = expenses.sumOf { it.currentCents }
    val previousExpenses: Long get() = expenses.sumOf { it.previousCents }
    val currentNet: Long get() = currentIncome - currentExpenses
    val previousNet: Long get() = previousIncome - previousExpenses
    val isEmpty: Boolean get() = income.isEmpty() && expenses.isEmpty()
}

/** The change from [previous] to [current] in percent of |previous|; null when [previous] is 0. */
fun percentChange(current: Long, previous: Long): Double? =
    if (previous == 0L) null else (current - previous) * 100.0 / kotlin.math.abs(previous)

/** A report window. [months] is the rolling length; the others (-1) are computed from dates. */
enum class ReportPeriod(val displayName: String, val months: Int) {
    ONE_MONTH("1 Month", 1),
    THREE_MONTHS("3 Months", 3),
    SIX_MONTHS("6 Months", 6),
    ONE_YEAR("1 Year", 12),
    /** The previous calendar year, Jan 1 to Dec 31 (e.g. for taxes). */
    LAST_YEAR("Last Year", -1),
    ALL_TIME("All Time", -1),
    /** The user's own from/to dates ([ReportDateRange]). */
    CUSTOM("Custom", -1)
}

/** An inclusive report date range; [start] is never after [end]. */
data class ReportDateRange(val start: LocalDate, val end: LocalDate) {
    init {
        require(start <= end) { "start $start is after end $end" }
    }
}

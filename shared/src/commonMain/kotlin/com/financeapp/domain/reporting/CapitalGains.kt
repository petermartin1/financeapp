package com.financeapp.domain.reporting

import com.financeapp.domain.model.CapitalGainsReport
import com.financeapp.domain.model.CapitalGainsYear
import com.financeapp.domain.model.GainTerm
import com.financeapp.domain.model.LotSale
import com.financeapp.domain.model.RealizedGain
import com.financeapp.domain.model.ReportDateRange
import com.financeapp.domain.time.toCalendarDate
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import kotlin.math.roundToLong

/**
 * Long-term when the lot was held more than one year: the holding period starts the day after
 * [acquired], so a sale on the one-year anniversary is still short-term (TODO 3.2).
 */
fun gainTerm(acquired: LocalDate, sold: LocalDate): GainTerm =
    if (sold > acquired.plus(1, DateTimeUnit.YEAR)) GainTerm.LONG else GainTerm.SHORT

/**
 * The realized capital-gains report (TODO 3.2): every lot sale whose sale date is in [range], grouped
 * by tax year (the sale's calendar year, newest first), each sale oldest first and marked short- or
 * long-term. [accountNames] names each sale's account.
 */
fun buildCapitalGainsReport(range: ReportDateRange, sales: List<LotSale>, accountNames: Map<Long, String>): CapitalGainsReport {
    val gains = sales.mapNotNull { sale ->
        val sold = sale.saleDate.toCalendarDate()
        if (sold < range.start || sold > range.end) return@mapNotNull null
        val acquired = sale.acquiredDate.toCalendarDate()
        RealizedGain(
            sale = sale,
            accountName = accountNames[sale.accountId].orEmpty(),
            acquired = acquired,
            sold = sold,
            term = gainTerm(acquired, sold)
        )
    }
    val years = gains
        .groupBy { it.sold.year }
        .map { (year, yearSales) -> CapitalGainsYear(year, yearSales.sortedWith(compareBy({ it.sold }, { it.sale.id }))) }
        .sortedByDescending { it.year }
    return CapitalGainsReport(range = range, years = years)
}

/** Shares for CSV: up to 6 decimals, trailing zeros dropped ("2.5", "10"). */
private fun csvShares(shares: Double): String {
    val scaled = (shares * 1_000_000).roundToLong()
    val whole = scaled / 1_000_000
    val fraction = (scaled % 1_000_000).toString().padStart(6, '0').trimEnd('0')
    return if (fraction.isEmpty()) whole.toString() else "$whole.$fraction"
}

/**
 * The capital-gains report as CSV, laid out like Form 8949: one row per lot sale, then a total row
 * per tax year and term, then the overall short-term, long-term and net totals.
 */
fun capitalGainsCsv(report: CapitalGainsReport): String = buildString {
    fun amounts(sales: List<RealizedGain>) = listOf(
        csvAmount(sales.sumOf { it.sale.proceeds }),
        csvAmount(sales.sumOf { it.sale.costBasis }),
        csvAmount(sales.sumOf { it.gainLoss })
    ).joinToString(",")

    appendLine("Tax year,Term,Symbol,Account,Shares,Acquired,Sold,Proceeds,Cost basis,Gain or loss")
    report.years.sortedBy { it.year }.forEach { year ->
        year.sales.forEach { gain ->
            appendLine(
                listOf(
                    year.year.toString(), gain.term.label, csvField(gain.sale.symbol), csvField(gain.accountName),
                    csvShares(gain.sale.shares), gain.acquired.toString(), gain.sold.toString(), amounts(listOf(gain))
                ).joinToString(",")
            )
        }
        GainTerm.entries.forEach { term ->
            val ofTerm = year.sales.filter { it.term == term }
            if (ofTerm.isNotEmpty()) appendLine("${year.year},${term.label} total,,,,,,${amounts(ofTerm)}")
        }
    }
    val all = report.years.flatMap { it.sales }
    appendLine()
    appendLine("Total short-term,,,,,,,${amounts(all.filter { it.term == GainTerm.SHORT })}")
    appendLine("Total long-term,,,,,,,${amounts(all.filter { it.term == GainTerm.LONG })}")
    appendLine("Net gain or loss,,,,,,,${amounts(all)}")
}

/** "capital-gains-2025.csv" for a whole calendar year, else "capital-gains-<start>-to-<end>.csv". */
fun capitalGainsFileName(range: ReportDateRange): String {
    val wholeYear = range.start.year == range.end.year &&
        range.start.monthNumber == 1 && range.start.day == 1 &&
        range.end.monthNumber == 12 && range.end.day == 31
    return if (wholeYear) "capital-gains-${range.start.year}.csv" else "capital-gains-${range.start}-to-${range.end}.csv"
}

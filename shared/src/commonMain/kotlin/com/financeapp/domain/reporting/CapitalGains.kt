package com.financeapp.domain.reporting

import com.financeapp.domain.model.CapitalGainsReport
import com.financeapp.domain.model.CapitalGainsYear
import com.financeapp.domain.model.Form8949Box
import com.financeapp.domain.model.HeldLot
import com.financeapp.domain.model.GainTerm
import com.financeapp.domain.model.LotSale
import com.financeapp.domain.model.OtherGain
import com.financeapp.domain.model.OtherGainKind
import com.financeapp.domain.model.RealizedGain
import com.financeapp.domain.model.ReportDateRange
import com.financeapp.domain.model.ShortSale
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
 *
 * Wash sales are applied across all of [sales] and [heldLots] (the lots still held), not only the
 * ones in [range], since a loss in one year can adjust a sale in the next (TODO 3.6); see
 * [realizedGainsWithWashSales]. Sales in tax-advantaged accounts (IRA/401k) aren't taxable, so they
 * aren't listed; [CapitalGainsReport.taxAdvantagedSalesLeftOut] counts those in [range].
 *
 * [otherGains] are listed with the sales by the day of the gain, and rows [shortSales] may change the
 * tax on say so (TODO 3.7); see [otherRealizedGains]. [identicalSymbols] are the groups the user
 * declared substantially identical, for those notes; the sales already carry their own.
 */
fun buildCapitalGainsReport(
    range: ReportDateRange,
    sales: List<LotSale>,
    accountNames: Map<Long, String>,
    heldLots: List<HeldLot> = emptyList(),
    otherGains: List<OtherGain> = emptyList(),
    shortSales: List<ShortSale> = emptyList(),
    identicalSymbols: List<List<String>> = emptyList()
): CapitalGainsReport {
    val same = SameSecurity(identicalSymbols)
    val gains = realizedGainsWithWashSales(sales, heldLots, accountNames)
        .map { row -> shortSaleNotes(row, shortSales, otherGains, same).let { if (it.isEmpty()) row else row.copy(notes = it) } }
        .plus(otherRealizedGains(otherGains, shortSales, sales, heldLots, accountNames, same))
        .filter { it.sold >= range.start && it.sold <= range.end }
    val years = gains
        .groupBy { it.sold.year }
        .map { (year, yearSales) ->
            CapitalGainsYear(year, yearSales.sortedWith(compareBy({ it.sold }, { kotlin.math.abs(it.sale.id) }, { it.piece })))
        }
        .sortedByDescending { it.year }
    val leftOut = sales
        .filter { it.taxAdvantaged && it.saleDate.toCalendarDate().let { d -> d >= range.start && d <= range.end } }
        .distinctBy { it.saleGroupId ?: -it.id }
        .size + otherGains
        .filter { it.taxAdvantaged && it.gainDate.toCalendarDate().let { d -> d >= range.start && d <= range.end } }
        .distinctBy { it.groupId ?: -it.id }
        .size
    return CapitalGainsReport(range = range, years = years, taxAdvantagedSalesLeftOut = leftOut)
}

/** Shares for CSV: up to 6 decimals, trailing zeros dropped ("2.5", "10"). */
private fun csvShares(shares: Double): String {
    val scaled = (shares * 1_000_000).roundToLong()
    val whole = scaled / 1_000_000
    val fraction = (scaled % 1_000_000).toString().padStart(6, '0').trimEnd('0')
    return if (fraction.isEmpty()) whole.toString() else "$whole.$fraction"
}

/**
 * The capital-gains report as CSV, laid out like Form 8949: one row per lot sale with its box, code
 * (W for a wash sale) and adjustment (the disallowed loss), then a total row per tax year and term
 * and per tax year and box (the Schedule D lines), then the overall short-term, long-term and net
 * totals. Cost basis includes any wash-sale adjustment carried in, and "Acquired" is where the
 * holding period starts (TODO 3.6). The last column, "Permanently disallowed", is the part of the
 * adjustment lost for good because the shares were bought back in a tax-advantaged account; it is
 * not on Form 8949, where the whole adjustment is reported with code W. A "Note" column is added when
 * a row has notes ([RealizedGain.notes]) or isn't a lot sale (TODO 3.7).
 */
fun capitalGainsCsv(report: CapitalGainsReport): String = buildString {
    fun amounts(sales: List<RealizedGain>) = listOf(
        csvAmount(sales.sumOf { it.proceeds }),
        csvAmount(sales.sumOf { it.costBasis }),
        csvAmount(sales.sumOf { it.gainLoss })
    ).joinToString(",")
    fun adjustment(sales: List<RealizedGain>) =
        csvAmount(sales.sumOf { it.washSaleDisallowed }) + "," + csvAmount(sales.sumOf { it.permanentlyDisallowed })

    fun note(gain: RealizedGain) =
        (listOfNotNull(gain.shortSold?.let { "Sold short $it and covered ${gain.sold}." }) + gain.notes).joinToString(" ")
    val hasNotes = report.years.any { year -> year.sales.any { note(it).isNotEmpty() } }

    appendLine(
        "Tax year,Term,Symbol,Account,Shares,Acquired,Sold,Proceeds,Cost basis,Gain or loss,Form 8949 box,Code,Adjustment,Permanently disallowed" +
            if (hasNotes) ",Note" else ""
    )
    report.years.sortedBy { it.year }.forEach { year ->
        year.sales.forEach { gain ->
            appendLine(
                listOf(
                    year.year.toString(), gain.term.label, csvField(gain.sale.symbol), csvField(gain.accountName),
                    csvShares(gain.shares), gain.acquired.toString(), gain.sold.toString(), amounts(listOf(gain)),
                    gain.box.name, gain.code,
                    if (gain.washSaleDisallowed > 0) csvAmount(gain.washSaleDisallowed) else "",
                    if (gain.permanentlyDisallowed > 0) csvAmount(gain.permanentlyDisallowed) else ""
                ).plus(if (hasNotes) listOf(csvField(note(gain))) else emptyList()).joinToString(",")
            )
        }
        GainTerm.entries.forEach { term ->
            val ofTerm = year.sales.filter { it.term == term }
            if (ofTerm.isNotEmpty()) appendLine("${year.year},${term.label} total,,,,,,${amounts(ofTerm)},,,${adjustment(ofTerm)}")
        }
        Form8949Box.entries.forEach { box ->
            val inBox = year.sales.filter { it.box == box }
            if (inBox.isNotEmpty()) appendLine("${year.year},Box ${box.name} total,,,,,,${amounts(inBox)},${box.name},,${adjustment(inBox)}")
        }
    }
    val all = report.years.flatMap { it.sales }
    appendLine()
    val short = all.filter { it.term == GainTerm.SHORT }
    val long = all.filter { it.term == GainTerm.LONG }
    appendLine("Total short-term,,,,,,,${amounts(short)},,,${adjustment(short)}")
    appendLine("Total long-term,,,,,,,${amounts(long)},,,${adjustment(long)}")
    appendLine("Net gain or loss,,,,,,,${amounts(all)},,,${adjustment(all)}")
}

/**
 * The TXF reference number (Tax Exchange Format v042) of a Form 8949 detail record: 321/323 for
 * Copy A (box A/D, basis reported to the IRS), 711/713 for Copy B (box B/E, not reported), 712/714
 * for Copy C (box C/F, no Form 1099-B).
 */
fun txfReferenceNumber(box: Form8949Box): Int = when (box) {
    Form8949Box.A -> 321
    Form8949Box.B -> 711
    Form8949Box.C -> 712
    Form8949Box.D -> 323
    Form8949Box.E -> 713
    Form8949Box.F -> 714
}

private fun txfDate(date: LocalDate): String =
    "${date.monthNumber.toString().padStart(2, '0')}/${date.day.toString().padStart(2, '0')}/${date.year}"

/** TXF is plain ASCII, one field per line: anything else in a description becomes a space or "?". */
private fun txfText(raw: String): String = raw.map { c ->
    when {
        c == '\r' || c == '\n' || c == '\t' -> ' '
        c in ' '..'~' -> c
        else -> '?'
    }
}.joinToString("")

private fun txfKind(gain: RealizedGain): String = when (gain.kind) {
    null -> ""
    OtherGainKind.COVER -> " (short sale)"
    OtherGainKind.RETOFCAP -> " (return of capital)"
}

/**
 * The capital-gains report as a TXF v042 file for tax software (TODO 3.6): a header, then one
 * record-format-5 detail record per row, oldest first. Each record is the reference number of its
 * Form 8949 box ([txfReferenceNumber]), copy 1, line 1, a description ("10 VTI"), the date the
 * holding period starts, the sale date, the cost basis, the proceeds and, for a wash sale, the
 * disallowed loss. Dates are MM/DD/YYYY, amounts dollars and cents with no grouping, and lines end
 * with CR LF. [exportDate] goes in the header.
 */
fun capitalGainsTxf(report: CapitalGainsReport, exportDate: LocalDate): String {
    val lines = mutableListOf("V042", "AFinance App", "D${txfDate(exportDate)}", "^")
    report.years.sortedBy { it.year }.forEach { year ->
        year.sales.forEach { gain ->
            lines += listOf(
                "TD",
                "N${txfReferenceNumber(gain.box)}",
                "C1",
                "L1",
                "P${txfText("${csvShares(gain.shares)} ${gain.sale.symbol}${txfKind(gain)}")}",
                "D${txfDate(gain.acquired)}",
                "D${txfDate(gain.sold)}",
                "\$${csvAmount(gain.costBasis)}",
                "\$${csvAmount(gain.proceeds)}"
            )
            if (gain.washSaleDisallowed > 0) lines += "\$${csvAmount(gain.washSaleDisallowed)}"
            lines += "^"
        }
    }
    return lines.joinToString("\r\n", postfix = "\r\n")
}

/** [capitalGainsFileName] with the .txf extension. */
fun capitalGainsTxfFileName(range: ReportDateRange): String = capitalGainsFileName(range).removeSuffix(".csv") + ".txf"

/** "capital-gains-2025.csv" for a whole calendar year, else "capital-gains-<start>-to-<end>.csv". */
fun capitalGainsFileName(range: ReportDateRange): String {
    val wholeYear = range.start.year == range.end.year &&
        range.start.monthNumber == 1 && range.start.day == 1 &&
        range.end.monthNumber == 12 && range.end.day == 31
    return if (wholeYear) "capital-gains-${range.start.year}.csv" else "capital-gains-${range.start}-to-${range.end}.csv"
}

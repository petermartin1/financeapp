package com.financeapp.randomized

import com.financeapp.data.fileimport.ImportSummary
import com.financeapp.data.fileimport.SPLIT_TRANSFER_SUFFIX
import com.financeapp.data.repository.DuplicateImportIdException
import com.financeapp.data.repository.LoanRepositoryImpl
import com.financeapp.domain.model.AccountType
import com.financeapp.domain.model.Holding
import com.financeapp.domain.model.HoldingLot
import com.financeapp.domain.model.ImportedInvestmentTransaction
import com.financeapp.domain.model.InvestmentAction
import com.financeapp.domain.model.LoanTerms
import com.financeapp.domain.model.Payee
import com.financeapp.domain.model.SplitItem
import com.financeapp.domain.model.Transaction
import com.financeapp.domain.time.toStoredMillis
import com.financeapp.test.ImportTestStack
import com.financeapp.test.TestDataFactory
import com.financeapp.test.createTestDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import java.math.BigDecimal
import java.sql.DriverManager
import kotlin.math.floor
import kotlin.random.Random
import kotlin.time.Instant

/** A rule was broken. [message] starts with the rule's name and a colon. */
internal class BrokenRule(message: String) : Exception(message)

/**
 * A made-up ledger that random steps are applied to through the app's own repositories (TODO 7.6).
 *
 * Each step works out for itself what should change (which rows, by how much) and compares that
 * with the tables, so a step that quietly touches something else is caught too. A step the app
 * refuses must leave every row as it was.
 *
 * Step [i] draws only on (seed, i), so steps can be left out to find the few that cause a failure.
 */
internal class RandomLedger(private val seed: Long) {
    private val db = createTestDatabase()
    private val stack = ImportTestStack(db, Dispatchers.Unconfined)
    private val loans = LoanRepositoryImpl(db, Dispatchers.Unconfined)
    private val txns get() = stack.transactionRepository
    private val investments get() = stack.investmentRepository

    private class Acct(val id: Long, val name: String, val type: AccountType)
    private val accounts = mutableListOf<Acct>()
    private val categories = mutableListOf<Long>()
    private val payees = mutableListOf<Pair<Long, String>>()
    /** Account id to the cents it should hold. */
    private val expected = mutableMapOf<Long, Long>()

    private data class BankLine(val date: LocalDate, val amount: Long, val payee: String, val category: String?, val splits: List<Pair<String, Long>>, val mark: String)
    /** Everything each account's bank has ever listed; a statement is a date range of it. */
    private val bankLines = mutableMapOf<Long, MutableList<BankLine>>()
    private val brokerRows = mutableMapOf<Long, MutableList<ImportedInvestmentTransaction>>()

    /** What undoing a sale row must give back: shares in today's units, and the holding they came from. */
    private class SoldShares(var shares: Double, val holdingId: Long?, val cashImportId: String? = null)
    private val sold = mutableMapOf<Long, SoldShares>()
    /** Trades whose shares are in the ledger, as account and file id: deleting the cash row doesn't take them out. */
    private val tradesIn = mutableSetOf<Pair<Long, String>>()
    /** Splits recorded so far: older shares imported later must be converted to post-split shares. */
    private val splitsIn = mutableListOf<Pair<Long, ImportedInvestmentTransaction>>()

    private lateinit var rng: Random
    private var counter = 0
    private var step = 0

    /** How often each kind of step was applied, refused by the app, or had nothing to act on. */
    val tally = sortedMapOf<String, IntArray>()
    val history = mutableListOf<String>()

    suspend fun start() {
        rng = Random(seed)
        for ((name, type) in listOf(
            "Checking" to AccountType.CHECKING, "Savings" to AccountType.SAVINGS, "Visa" to AccountType.CREDIT_CARD,
            "Broker" to AccountType.INVESTMENT, "IRA" to AccountType.INVESTMENT, "Mortgage" to AccountType.LOAN
        )) openAccount(name, type)
        repeat(4) { newCategory() }
        for (name in PAYEES) payees += stack.payeeRepository.insertPayee(Payee(name = name)) to name
        // A holding from before lots existed: shares and cost, no lots.
        investments.insertHolding(Holding(accountId = account("Broker").id, symbol = SYMBOLS[0], name = null, shares = 12.5, costBasis = 100_001))
        checkAll("start")
    }

    fun close() {
        stack.accountRepository.cleanup()
        // Hundreds of these are made in a long run; each would otherwise stay in memory.
        val connection = DriverManager.getConnection(db.url)
        connection.createStatement().execute("SHUTDOWN")
        TransactionManager.closeAndUnregister(db)
    }

    private class Kind(val name: String, val weight: Int, val run: suspend () -> Boolean?)

    /** Steps return true when applied, false when the app refused, null when there was nothing to act on. */
    private val kinds = listOf(
        Kind("add", 10, ::add),
        Kind("edit", 14, ::edit),
        Kind("delete", 8, ::delete),
        Kind("transfer", 8, ::transfer),
        Kind("clear or reconcile", 6, ::mark),
        Kind("categorize", 3, ::categorize),
        Kind("delete category", 1, ::deleteCategory),
        Kind("import bank file", 12, ::importBank),
        Kind("loan payment", 4, ::loanPayment),
        Kind("scheduled loan payment", 3, ::scheduledLoanPayment),
        Kind("bank row as loan payment", 2, ::bankRowAsLoanPayment),
        Kind("scheduled bill", 3, ::scheduledBill),
        Kind("buy", 6, ::buy),
        Kind("add lot", 3, ::addLot),
        Kind("edit lot", 2, ::editLot),
        Kind("delete lot", 1, ::deleteLot),
        Kind("sell", 8, ::sell),
        Kind("undo sale", 5, ::undoSale),
        Kind("undo short trade", 5, ::undoShortTrade),
        Kind("rename holding", 1, ::renameHolding),
        Kind("delete holding", 1, ::deleteHolding),
        Kind("import broker file", 10, ::importBroker),
        Kind("delete account", 1, ::deleteAccount)
    )

    suspend fun step(i: Int) {
        rng = Random(seed * 1_000_003 + i)
        step = i
        var pick = rng.nextInt(kinds.sumOf { it.weight })
        val kind = kinds.first { pick -= it.weight; pick < 0 }
        history += "$i. ${kind.name}"
        val outcome = kind.run()
        tally.getOrPut(kind.name) { IntArray(3) }[when (outcome) { true -> 0; false -> 1; null -> 2 }]++
        if (outcome == false) say("refused")
        checkAll(kind.name)
    }

    // ---- shared checks ----

    private fun fail(rule: String, details: String): Nothing = throw BrokenRule("$rule: $details")

    private fun say(text: String) { history[history.lastIndex] += " | $text" }

    private suspend fun checkAll(after: String) {
        val s = db.ledgerSnapshot()
        brokenRules(s, expected).firstOrNull()?.let { throw BrokenRule("$it (after $after)") }
        val shown = stack.accountRepository.getAccountsWithBalances().first().associateBy { it.account.id }
        for ((id, cents) in expected) {
            if (stack.accountRepository.getAccountBalance(id) != cents) fail("SHOWN_BALANCE", "getAccountBalance of account $id isn't $cents")
            if (shown[id]?.balance != cents) fail("SHOWN_BALANCE", "the account list shows ${shown[id]?.balance} for account $id, expected $cents")
            val cleared = s.txns.values.filter { it.accountId == id && it.isCleared }.sumOf { it.amount }
            if (shown[id]?.clearedBalance != cleared) fail("SHOWN_BALANCE", "cleared balance of account $id is ${shown[id]?.clearedBalance}, expected $cleared")
        }
    }

    /** Runs [action]; false if the app refused it, in which case nothing may have changed. */
    private suspend fun attempt(action: suspend () -> Unit): Boolean {
        val before = db.ledgerSnapshot()
        try {
            action()
            return true
        } catch (e: IllegalArgumentException) {
            say(e.message.orEmpty())
        } catch (e: DuplicateImportIdException) {
            say(e.message.orEmpty())
        }
        if (db.ledgerSnapshot() != before) fail("REFUSED_BUT_CHANGED", history.last())
        return false
    }

    /** The ledger's rows changed exactly as given, and [expected] is moved on to match. */
    private fun expectRows(before: LedgerSnapshot, after: LedgerSnapshot, addedCents: Map<Long, List<Long>> = emptyMap(), removed: Set<Long> = emptySet(), amounts: Map<Long, Long> = emptyMap()) {
        val added = (after.txns.keys - before.txns.keys).map(after.txns::getValue).groupBy({ it.accountId }, { it.amount }).mapValues { it.value.sorted() }
        val wantAdded = addedCents.filterValues { it.isNotEmpty() }.mapValues { it.value.sorted() }
        if (added != wantAdded) fail("ROWS_ADDED", "$added, expected $wantAdded")
        val gone = before.txns.keys - after.txns.keys
        if (gone != removed) fail("ROWS_REMOVED", "${gone.map(before.txns::get)}, expected ids $removed")
        val changed = after.txns.values.filter { t -> before.txns[t.id]?.let { it.amount != t.amount || it.accountId != t.accountId } == true }.associate { it.id to it.amount }
        val wantChanged = amounts.filter { (id, cents) -> before.txns[id]?.amount != cents }
        if (changed != wantChanged) fail("ROWS_CHANGED", "$changed, expected $wantChanged")
        moveExpected(before, after)
    }

    private fun moveExpected(before: LedgerSnapshot, after: LedgerSnapshot) {
        for (id in expected.keys.toList()) expected[id] = expected.getValue(id) + after.balance(id) - before.balance(id)
    }

    private fun LedgerSnapshot.held(): Map<Pair<Long, String>, Pair<Double, Long>> =
        holdings.values.associate { (it.accountId to it.symbol) to (it.shares to it.cost) }

    /** Only the given (account, symbol) positions changed, by the given shares and cents of cost. */
    private fun expectHoldings(
        before: LedgerSnapshot, after: LedgerSnapshot, changes: Map<Pair<Long, String>, Pair<Double, Long>> = emptyMap(), shortsToo: Boolean = true
    ) {
        if (shortsToo && (before.shorts != after.shorts || before.gains != after.gains)) fail("SHORTS_MOVED", "short sales or gains changed")
        val was = before.held()
        val now = after.held()
        for (key in was.keys + now.keys + changes.keys) {
            val (shares0, cost0) = was[key] ?: (0.0 to 0L)
            val (shares1, cost1) = now[key] ?: (0.0 to 0L)
            val (shares, cost) = changes[key] ?: (0.0 to 0L)
            if (!sameShares(shares0 + shares, shares1)) fail("SHARES_MOVED", "${key.second} went from $shares0 to $shares1, expected a change of $shares")
            if (cost0 + cost != cost1) fail("COST_MOVED", "${key.second} went from $cost0 to $cost1, expected a change of $cost")
        }
    }

    private fun expectNoMoneyMoved(before: LedgerSnapshot, after: LedgerSnapshot) {
        expectRows(before, after)
        expectHoldings(before, after)
    }

    // ---- choices ----

    private fun account(name: String) = accounts.first { it.name == name }
    private fun date(): LocalDate = LocalDate(2026, 3, 1).plus(rng.nextInt(30), DateTimeUnit.DAY)
    private fun day() = date().toStoredMillis()
    /** Often from a short list, so that unrelated rows look alike to the matching code. */
    private fun cents(): Long = if (rng.nextInt(3) > 0) AMOUNTS.random(rng) else rng.nextLong(1, 300_000)
    private fun signed() = if (rng.nextInt(3) == 0) cents() else -cents()
    private fun shareCount() = if (rng.nextBoolean()) rng.nextInt(1, 40).toDouble() else rng.nextInt(1, 40_000) / 1000.0
    private fun category(): Long? = if (rng.nextInt(4) == 0) null else categories.random(rng)
    private fun <T> Collection<T>.pick(): T? = if (isEmpty()) null else random(rng)
    private fun bankAccounts() = accounts.filter { it.type != AccountType.INVESTMENT && it.type != AccountType.LOAN }
    private fun brokerAccounts() = accounts.filter { it.type == AccountType.INVESTMENT }

    private fun splitUp(total: Long): List<Long> {
        val first = if (rng.nextInt(5) == 0) total + cents() else total * rng.nextInt(1, 100) / 100
        val rest = total - first
        return if (rng.nextBoolean()) listOf(first, rest) else listOf(first, rest / 3, rest - rest / 3)
    }

    private fun lines(total: Long) = splitUp(total).map { SplitItem(transactionId = 0, categoryId = category(), amount = it) }

    private suspend fun openAccount(name: String, type: AccountType) {
        val opening = when (type) { AccountType.LOAN -> -rng.nextLong(500_000, 20_000_000); AccountType.CREDIT_CARD -> 0L; else -> rng.nextLong(0, 1_000_000) }
        val id = stack.accountRepository.insertAccountWithOpeningBalance(TestDataFactory.createTestAccount(name = name, type = type), opening, LocalDate(2026, 1, 1))
        accounts += Acct(id, name, type)
        expected[id] = opening
        if (type == AccountType.LOAN) loans.saveTerms(LoanTerms(id, rng.nextInt(0, 9_000), rng.nextLong(50_000, 300_000), 1, if (rng.nextBoolean()) 12_345 else 0))
    }

    private suspend fun newCategory() {
        categories += stack.categoryRepository.insertCategory(TestDataFactory.createTestCategory(name = "Category ${++counter}"))
    }

    // ---- register ----

    private suspend fun add(): Boolean {
        val a = accounts.random(rng)
        val amount = signed()
        val splits = if (rng.nextInt(3) == 0) lines(amount) else emptyList()
        say("$amount in ${a.name}, lines ${splits.map { it.amount }}")
        val before = db.ledgerSnapshot()
        txns.insertTransactionWithDetails(newTxn(a.id, amount), emptyList(), splits)
        expectRows(before, db.ledgerSnapshot(), mapOf(a.id to listOf(amount)))
        return true
    }

    private fun newTxn(accountId: Long, amount: Long, importId: String? = null) = Transaction(
        accountId = accountId, date = date(), amount = amount, payeeId = payees.random(rng).first, categoryId = category(),
        isCleared = rng.nextBoolean(), importId = importId, createdAt = Instant.fromEpochMilliseconds(0), updatedAt = Instant.fromEpochMilliseconds(0)
    )

    private suspend fun edit(): Boolean? {
        val before = db.ledgerSnapshot()
        val row = before.txns.values.pick() ?: return null
        val stored = txns.getTransactionById(row.id)!!
        val oldLines = txns.getSplitsByTransactionIds(listOf(row.id))[row.id].orEmpty()
        val amount = if (rng.nextInt(3) == 0) row.amount else signed()
        val newDate = if (rng.nextBoolean()) row.date else date()
        // The dialog sends the lines it shows, new ones, none (split cleared), or null (left alone).
        val newLines = when (rng.nextInt(4)) { 0 -> null; 1 -> emptyList(); 2 -> lines(amount); else -> oldLines }
        say("#${row.id} ${row.amount}->$amount, ${row.date}->$newDate, transfer ${row.transferId}, lines ${oldLines.map { it.amount }}->${newLines?.map { it.amount }}")
        val locked = txns.getAmountEditContext(row.id).lockedReason
        val done = attempt { txns.saveTransactionEdit(stored.copy(amount = amount, date = newDate, categoryId = category()), emptyList(), newLines) }
        val linesFit = if (newLines == null) oldLines.isEmpty() || amount == row.amount else newLines.isEmpty() || newLines.sumOf { it.amount } == amount
        val allowed = (amount == row.amount || locked == null) && linesFit
        if (done != allowed) fail("EDIT_ALLOWED", "app ${if (done) "accepted" else "refused"} an edit it should ${if (allowed) "accept" else "refuse"}: ${history.last()}")
        if (!done) return false
        val after = db.ledgerSnapshot()
        expectRows(before, after, amounts = buildMap { put(row.id, amount); row.transferId?.let { if (amount != row.amount) put(it, -amount) } })
        expectHoldings(before, after)
        val moved = listOfNotNull(row.id, row.transferId)
        if (moved.any { after.txns.getValue(it).date != newDate }) fail("TRANSFER_DATE", "both sides should be on $newDate")
        if (row.transferId != null) after.txns.values.filter { it.loanPaymentId in moved && it.date != newDate }
            .forEach { fail("LOAN_CHARGE_DATE", "interest or escrow #${it.id} stayed on ${it.date}") }
        if (amount != row.amount && moved.any { after.txns.getValue(it).isReconciled }) fail("STILL_RECONCILED", "#${row.id} changed amount but is still reconciled")
        return true
    }

    private suspend fun delete(): Boolean? {
        val before = db.ledgerSnapshot()
        val row = before.txns.values.pick() ?: return null
        say("#${row.id} ${row.amount} ${row.type.orEmpty()} transfer ${row.transferId}")
        txns.deleteTransaction(row.id)
        val legs = listOfNotNull(row.id, row.transferId)
        val charges = before.txns.values.filter { it.loanPaymentId in legs && it.transferId == null }.map { it.id }
        val after = db.ledgerSnapshot()
        expectRows(before, after, removed = (legs + charges).toSet())
        expectHoldings(before, after)
        return true
    }

    private suspend fun transfer(): Boolean {
        val (from, to) = accounts.shuffled(rng).take(2)
        val amount = cents()
        say("$amount ${from.name} to ${to.name}")
        val before = db.ledgerSnapshot()
        txns.createTransfer(from.id, to.id, amount, date(), null, from.name, to.name)
        expectRows(before, db.ledgerSnapshot(), mapOf(from.id to listOf(-amount), to.id to listOf(amount)))
        return true
    }

    private suspend fun mark(): Boolean? {
        val before = db.ledgerSnapshot()
        val row = before.txns.values.pick() ?: return null
        when (rng.nextInt(3)) {
            0 -> { say("reconcile #${row.id}"); txns.markTransactionReconciled(row.id, true) }
            1 -> { say("unreconcile #${row.id}"); txns.markTransactionReconciled(row.id, false) }
            else -> { say("toggle cleared #${row.id}"); txns.updateTransaction(txns.getTransactionById(row.id)!!.copy(isCleared = !row.isCleared)) }
        }
        expectNoMoneyMoved(before, db.ledgerSnapshot())
        return true
    }

    private suspend fun categorize(): Boolean {
        val before = db.ledgerSnapshot()
        val ids = before.txns.keys.shuffled(rng).take(5)
        txns.setCategory(ids, category())
        expectNoMoneyMoved(before, db.ledgerSnapshot())
        return true
    }

    private suspend fun deleteCategory(): Boolean {
        val before = db.ledgerSnapshot()
        val gone = categories.random(rng)
        categories -= gone
        stack.categoryRepository.deleteCategory(gone, if (rng.nextBoolean()) categories.random(rng) else null)
        newCategory()
        expectNoMoneyMoved(before, db.ledgerSnapshot())
        return true
    }

    private suspend fun deleteAccount(): Boolean {
        val a = accounts.random(rng)
        say(a.name)
        val before = db.ledgerSnapshot()
        stack.accountRepository.deleteAccount(a.id)
        val after = db.ledgerSnapshot()
        accounts -= a
        expected -= a.id
        bankLines -= a.id
        brokerRows -= a.id
        expectRows(before, after, removed = before.txns.values.filter { it.accountId == a.id }.map { it.id }.toSet())
        openAccount(a.name, a.type)
        return true
    }

    // ---- bank files ----

    private suspend fun importBank(): Boolean {
        val a = bankAccounts().random(rng)
        val lines = bankLines.getOrPut(a.id) { mutableListOf() }
        repeat(rng.nextInt(0, 4)) { lines += bankLine(a) }
        // A statement covers whole days, and often overlaps one imported before.
        val (from, to) = if (rng.nextBoolean()) listOf(LocalDate(2026, 1, 1), LocalDate(2027, 1, 1)) else listOf(date(), date()).sorted()
        val file = lines.filter { it.date in from..to }
        if (file.isEmpty()) return true
        val text = "!Type:Bank\n" + file.joinToString("") { it.qif() }
        say("into ${a.name}: ${file.map { "${it.date} ${it.amount} ${it.payee} ${it.category.orEmpty()} ${it.splits}" }}")

        val read = stack.importRepository.previewQifFile(text).getOrThrow().transactions
        if (read.map { it.amount } != file.map { it.amount }) fail("FILE_READ", "read ${read.map { it.amount }} from ${file.map { it.amount }}")
        val before = db.ledgerSnapshot()
        val summary = importOnce("BANK") { stack.importRepository.importQifFile(text, a.id) }
        val after = db.ledgerSnapshot()

        fun LedgerSnapshot.rowsOf(fitId: String) = txns.values.filter { it.accountId == a.id && (it.importId == fitId || it.importId?.startsWith(fitId + SPLIT_TRANSFER_SUFFIX) == true) }
        for (r in read) {
            val old = before.rowsOf(r.fitId)
            val now = after.rowsOf(r.fitId)
            if (old.isNotEmpty()) {
                if (old != now) fail("IMPORTED_AGAIN", "a line already imported changed $old to $now")
            } else if (now.sumOf { it.amount } != r.amount) {
                fail("IMPORT_AMOUNT", "the file's ${r.amount} was stored as ${now.map { it.amount }}")
            }
        }
        val merged = summary.merges.associate { it.transactionId to it.bankAmount }
        val fitIds = read.map { it.fitId }
        val added = (after.txns.keys - before.txns.keys).map(after.txns::getValue)
        val (own, others) = added.partition { it.accountId == a.id }
        own.firstOrNull { row -> fitIds.none { row.importId?.startsWith(it) == true } }?.let { fail("IMPORT_EXTRA_ROW", "$it isn't in the file") }
        others.firstOrNull { side -> own.none { it.id == side.transferId } }?.let { fail("IMPORT_EXTRA_ROW", "$it isn't the other side of a line in the file") }
        if (others.size != summary.transfersCreated) fail("IMPORT_SUMMARY", "${others.size} sides created, summary says ${summary.transfersCreated}")
        expectRows(before, after, added.groupBy({ it.accountId }, { it.amount }), amounts = merged)

        val again = importOnce("BANK") { stack.importRepository.importQifFile(text, a.id) }
        if (again.imported != 0 || db.ledgerSnapshot() != after) fail("BANK_IMPORTED_TWICE", "importing the same file again added ${again.imported}")
        return true
    }

    private suspend fun importOnce(kind: String, import: suspend () -> Result<ImportSummary>): ImportSummary =
        import().getOrElse { fail("${kind}_IMPORT_FAILED", "${it::class.simpleName} ${it.message?.lineSequence()?.first()}") }

    private suspend fun bankLine(a: Acct): BankLine {
        val s = db.ledgerSnapshot()
        val other = accounts.filter { it.id != a.id && it.type != AccountType.INVESTMENT }.random(rng)
        val mark = listOf("", "", "*", "X").random(rng)
        // Half the lines echo something already in a register, to exercise the matching.
        val posted = s.txns.values.filter { it.accountId == a.id && it.importId?.startsWith("SCHEDULED_") == true }.pick()
        val echo = if (posted != null && rng.nextBoolean()) posted else if (rng.nextBoolean()) s.txns.values.filter { it.accountId == a.id || (it.accountId == other.id && it.transferId == null) }.pick() else null
        if (echo != null) {
            val near = echo.date.plus(rng.nextInt(-3, 4), DateTimeUnit.DAY)
            if (echo.accountId == other.id) return BankLine(near, -echo.amount, "Transfer", "[${other.name}]", emptyList(), mark)
            val payee = payees.firstOrNull { it.first == echo.payeeId }?.second ?: "Transfer"
            val otherSide = echo.transferId?.let { s.txns[it] }?.let { o -> accounts.first { it.id == o.accountId }.name }
            val amount = if (rng.nextInt(3) == 0) echo.amount * 21 / 20 else echo.amount
            return BankLine(near, if (amount == 0L) 1 else amount, payee, otherSide?.let { "[$it]" }, emptyList(), mark)
        }
        val amount = signed()
        return when (rng.nextInt(4)) {
            0 -> BankLine(date(), amount, "Transfer", "[${other.name}]", emptyList(), mark)
            1 -> {
                val names = listOf("[${other.name}]", "Food", "[Nowhere]", "Fuel").shuffled(rng)
                BankLine(date(), amount, PAYEES.random(rng), null, splitUp(amount).filter { it != 0L }.mapIndexed { i, c -> names[i] to c }, mark)
            }
            else -> BankLine(date(), amount, PAYEES.random(rng), if (rng.nextBoolean()) "Food" else null, emptyList(), mark)
        }
    }

    private fun BankLine.qif(): String {
        fun money(c: Long) = BigDecimal.valueOf(c, 2).toPlainString()
        return buildString {
            appendLine("D${date.month.ordinal + 1}/${date.day}/${date.year}")
            appendLine("T${money(amount)}")
            appendLine("P$payee")
            if (mark.isNotEmpty()) appendLine("C$mark")
            category?.let { appendLine("L$it") }
            for ((name, cents) in splits) { appendLine("S$name"); appendLine("$${money(cents)}") }
            appendLine("^")
        }
    }

    /** What "Enter due" posts for a bill, which a later bank line may be the real record of. */
    private suspend fun scheduledBill(): Boolean {
        val a = bankAccounts().random(rng)
        val amount = -cents()
        say("$amount in ${a.name}")
        val before = db.ledgerSnapshot()
        // Sometimes split by hand since, and the lines must then follow the bank's amount.
        val splits = if (rng.nextBoolean()) lines(amount) else emptyList()
        txns.insertTransactionWithDetails(newTxn(a.id, amount, importId = "SCHEDULED_${++counter}"), emptyList(), splits)
        expectRows(before, db.ledgerSnapshot(), mapOf(a.id to listOf(amount)))
        return true
    }

    // ---- loans ----

    private suspend fun loanPayment(): Boolean {
        val loan = accounts.first { it.type == AccountType.LOAN }
        val from = bankAccounts().random(rng)
        val payment = cents()
        val interest = rng.nextLong(0, payment + 1)
        val escrow = if (rng.nextBoolean()) 0L else cents()
        say("$payment incl. $interest interest, $escrow escrow, from ${from.name}")
        val before = db.ledgerSnapshot()
        if (!attempt { loans.recordPayment(loan.id, from.id, date(), payment, interest, escrow) }) return false
        expectLoanPayment(before, loan, mapOf(from.id to listOf(-payment - escrow)), payment, interest, escrow)
        return true
    }

    private fun expectLoanPayment(before: LedgerSnapshot, loan: Acct, paid: Map<Long, List<Long>>, payment: Long, interest: Long, escrow: Long) {
        val inLoan = listOf(payment + escrow) + listOf(-interest, -escrow).filter { it != 0L }
        expectRows(before, db.ledgerSnapshot(), paid + (loan.id to inLoan))
    }

    private suspend fun scheduledLoanPayment(): Boolean {
        val loan = accounts.first { it.type == AccountType.LOAN }
        val from = bankAccounts().random(rng)
        val before = db.ledgerSnapshot()
        val done = loans.recordScheduledPayment(loan.id, from.id, date(), "SCHEDULED_${++counter}")
        say("from ${from.name}: $done")
        if (done == null) { expectNoMoneyMoved(before, db.ledgerSnapshot()); return false }
        val payment = done.split.totalCents
        expectLoanPayment(before, loan, mapOf(from.id to listOf(-payment - done.escrowCents)), payment, done.split.interestCents, done.escrowCents)
        return true
    }

    private suspend fun bankRowAsLoanPayment(): Boolean? {
        val loan = accounts.first { it.type == AccountType.LOAN }
        val before = db.ledgerSnapshot()
        val bank = bankAccounts().map { it.id }
        val row = before.txns.values.filter { it.accountId in bank && it.importId != null && it.amount < 0 }.pick() ?: return null
        val done = loans.recordImportedPayment(loan.id, row.id)
        say("#${row.id} ${row.amount}: $done")
        if (done == null) { expectNoMoneyMoved(before, db.ledgerSnapshot()); return false }
        expectLoanPayment(before, loan, emptyMap(), done.split.totalCents, done.split.interestCents, done.escrowCents)
        if (done.split.totalCents + done.escrowCents != -row.amount) fail("LOAN_AMOUNT", "$done doesn't add up to ${row.amount}")
        return true
    }

    // ---- investments ----

    private suspend fun buy(): Boolean {
        val a = brokerAccounts().random(rng)
        val symbol = SYMBOLS.random(rng)
        val shares = shareCount()
        val cost = if (rng.nextInt(8) == 0) 0L else cents()
        val cash = rng.nextBoolean()
        say("$shares $symbol for $cost in ${a.name}, cash $cash")
        val before = db.ledgerSnapshot()
        investments.addHoldingPurchase(a.id, symbol, null, shares, cost, day(), null, null, paidFromCash = cash)
        val after = db.ledgerSnapshot()
        expectRows(before, after, if (cash && cost != 0L) mapOf(a.id to listOf(-cost)) else emptyMap())
        expectHoldings(before, after, mapOf((a.id to symbol) to (shares to cost)))
        return true
    }

    /** A holding as its detail screen shows it: opening the screen reads the lots first. */
    private suspend fun openHolding(): Pair<HoldingRow, List<HoldingLot>>? {
        val h = db.ledgerSnapshot().holdings.values.pick() ?: return null
        return h to investments.getLots(h.id).first()
    }

    private suspend fun addLot(): Boolean? {
        val (h, _) = openHolding() ?: return null
        val shares = shareCount()
        val cost = cents()
        say("$shares ${h.symbol} for $cost")
        val before = db.ledgerSnapshot()
        investments.insertHoldingLot(HoldingLot(holdingId = h.id, acquiredDate = day(), purpose = null, shares = shares, costBasis = cost, notes = null), paidFromCash = true)
        val after = db.ledgerSnapshot()
        expectRows(before, after, mapOf(h.accountId to listOf(-cost)))
        expectHoldings(before, after, mapOf((h.accountId to h.symbol) to (shares to cost)))
        return true
    }

    private suspend fun editLot(): Boolean? {
        val (h, lots) = openHolding() ?: return null
        val lot = lots.pick() ?: return null
        val shares = shareCount()
        val cost = cents()
        say("${h.symbol} lot #${lot.id} ${lot.shares}->$shares, ${lot.costBasis}->$cost")
        val before = db.ledgerSnapshot()
        investments.updateHoldingLot(lot.copy(shares = shares, costBasis = cost, acquiredDate = day(), dateUnknown = false))
        val after = db.ledgerSnapshot()
        expectRows(before, after)
        expectHoldings(before, after, mapOf((h.accountId to h.symbol) to (shares - lot.shares to cost - lot.costBasis)), shortsToo = false)
        // The date entered for a lot also dates the gains on it.
        if (before.shorts != after.shorts || before.gains != after.gains.mapValues { (id, g) -> if (g.isCover) g else g.copy(start = before.gains.getValue(id).start) }) {
            fail("SHORTS_MOVED", "editing a lot changed more than its gains' purchase date")
        }
        return true
    }

    private suspend fun deleteLot(): Boolean? {
        val (h, lots) = openHolding() ?: return null
        val lot = lots.pick() ?: return null
        say("${h.symbol} lot #${lot.id}")
        val before = db.ledgerSnapshot()
        investments.deleteHoldingLot(lot.id)
        val after = db.ledgerSnapshot()
        expectRows(before, after)
        expectHoldings(before, after, mapOf((h.accountId to h.symbol) to (-lot.shares to -lot.costBasis)))
        return true
    }

    private suspend fun sell(): Boolean? {
        val (h, lots) = openHolding() ?: return null
        if (lots.isEmpty()) return null
        val lot = if (rng.nextInt(3) == 0) lots.random(rng) else null
        val held = lot?.shares ?: lots.sumOf { it.shares }
        val shares = when (rng.nextInt(4)) { 0 -> held; 1 -> held + 1; 2 -> held / 3; else -> held * rng.nextInt(1, 100) / 100 }
        val proceeds = if (rng.nextInt(10) == 0) rng.nextLong(0, 4) else cents()
        val cash = rng.nextBoolean()
        val on = date()
        say("$shares ${h.symbol} for $proceeds on $on, lot ${lot?.id}, cash $cash")
        val before = db.ledgerSnapshot()
        if (!attempt { investments.sellShares(h.id, shares, proceeds, on.toStoredMillis(), lot?.id, cash) }) return false
        val after = db.ledgerSnapshot()
        val rows = (after.sales.keys - before.sales.keys).map(after.sales::getValue)
        if (!sameShares(rows.sumOf { it.shares }, shares)) fail("SALE_SHARES", "sold $shares but recorded ${rows.map { it.shares }}")
        if (rows.sumOf { it.proceeds } != proceeds) fail("SALE_PROCEEDS", "sold for $proceeds but recorded ${rows.map { it.proceeds }}")
        rows.forEach { sold[it.id] = SoldShares(it.shares, h.id) }
        expectRows(before, after, if (cash) mapOf(h.accountId to listOf(proceeds)) else emptyMap())
        expectHoldings(before, after, mapOf((h.accountId to h.symbol) to (-shares to -rows.sumOf { it.cost })))
        return true
    }

    private suspend fun undoSale(): Boolean? {
        val before = db.ledgerSnapshot()
        val sale = before.sales.values.pick() ?: return null
        val rows = if (sale.groupId == null) listOf(sale) else before.sales.values.filter { it.groupId == sale.groupId }
        say("${rows.sumOf { it.shares }} ${sale.symbol} sold")
        if (!attempt { investments.undoSale(sale.id) }) return false
        val after = db.ledgerSnapshot()
        val back = rows.map { sold.getValue(it.id) }
        back.forEach { b -> b.cashImportId?.let { tradesIn -= sale.accountId to it } }
        expectRows(before, after, removed = rows.mapNotNull { it.cashId }.filter { it in before.txns }.toSet())
        // They belong in the holding they were sold from, whatever it is called now, if it is still there.
        val home = back.first().holdingId?.let { after.holdings[it] }
        val key = sale.accountId to (home?.symbol ?: sale.symbol)
        if (home != null && home.symbol != sale.symbol && before.held()[sale.accountId to sale.symbol] != after.held()[sale.accountId to sale.symbol]) {
            fail("UNDO_WRONG_HOLDING", "shares sold from what is now ${home.symbol} went to ${sale.symbol}")
        }
        val shares = back.sumOf { it.shares }
        val got = (after.held()[key]?.first ?: 0.0) - (before.held()[key]?.first ?: 0.0)
        if (!sameShares(got, shares)) fail("UNDO_SHARES", "undoing gave back $got ${key.second}, expected $shares")
        expectHoldings(before, after, mapOf(key to (shares to rows.sumOf { it.cost })))
        return true
    }

    /** Today's shares per share of [symbol] on [date] (stored form), by the splits entered. */
    private fun splitFactor(account: Long, symbol: String, date: Long) = splitsIn
        .filter { (a, split) -> a == account && split.symbol == symbol && split.date.toStoredMillis() > date }
        .fold(1.0) { n, (_, split) -> n * split.splitRatio!! }

    private suspend fun undoShortTrade(): Boolean? {
        val before = db.ledgerSnapshot()
        val cover = if (rng.nextInt(3) > 0) before.gains.values.filter { it.isCover }.pick() else null
        if (cover == null) {
            val short = before.shorts.values.pick() ?: return null
            say("$short")
            val allowed = before.gains.values.none { it.isCover && it.sourceId == short.id } && canGo(before, short.cashId)
            if (attempt { investments.undoShortSale(short.id) } != allowed) fail("SHORT_UNDO_ALLOWED", "should be ${if (allowed) "allowed" else "refused"}")
            if (!allowed) return false
            val after = db.ledgerSnapshot()
            tradesIn -= short.accountId to short.importId!!
            expectRows(before, after, removed = setOfNotNull(short.cashId?.takeIf { it in before.txns }))
            expectHoldings(before, after, shortsToo = false)
            if (after.shorts != before.shorts - short.id || after.gains != before.gains) fail("SHORT_UNDO", "changed more than the short sale")
            return true
        }
        say("$cover")
        val rows = before.gains.values.filter { it.isCover && it.groupId == cover.groupId }
        val later = before.gains.values.any {
            it.isCover && it.accountId == cover.accountId && it.symbol == cover.symbol && it.groupId != cover.groupId &&
                (it.date > cover.date || (it.date == cover.date && it.id > cover.id))
        }
        val allowed = !later && canGo(before, cover.cashId)
        if (attempt { investments.undoShortCover(cover.id) } != allowed) fail("COVER_UNDO_ALLOWED", "should be ${if (allowed) "allowed" else "refused"}")
        if (!allowed) return false
        val after = db.ledgerSnapshot()
        tradesIn -= cover.accountId to cover.importId!!
        expectRows(before, after, removed = setOfNotNull(cover.cashId?.takeIf { it in before.txns }))
        expectHoldings(before, after, shortsToo = false)
        if (after.gains != before.gains - rows.map { it.id }.toSet()) fail("COVER_UNDO", "removed other gains")
        val factor = splitFactor(cover.accountId, cover.symbol, cover.date)
        for ((id, short) in before.shorts) {
            val back = rows.filter { it.sourceId == id }
            val now = after.shorts[id] ?: fail("COVER_UNDO", "short sale $id is gone")
            if (!sameShares(now.shares, short.shares + back.sumOf { it.shares } * factor) || now.proceeds != short.proceeds + back.sumOf { it.proceeds }) {
                fail("COVER_UNDO", "$short became $now after giving back $back")
            }
        }
        return true
    }

    /** A trade's register row lets it be undone: gone already, or neither reconciled nor half of a transfer. */
    private fun canGo(s: LedgerSnapshot, cashId: Long?) = s.txns[cashId]?.let { !it.isReconciled && it.transferId == null } ?: true

    private suspend fun renameHolding(): Boolean? {
        val before = db.ledgerSnapshot()
        val h = before.holdings.values.pick() ?: return null
        val to = "NEW${++counter}"
        say("${h.symbol} to $to")
        investments.updateHolding(investments.getHoldingById(h.id)!!.copy(symbol = to))
        val after = db.ledgerSnapshot()
        expectRows(before, after)
        if (after.holdings - h.id != before.holdings - h.id || after.holdings[h.id] != h.copy(symbol = to)) fail("RENAME", "changed more than the symbol")
        fun moves(account: Long, symbol: String) = account == h.accountId && symbol == h.symbol
        if (after.shorts != before.shorts.mapValues { (_, r) -> if (moves(r.accountId, r.symbol)) r.copy(symbol = to) else r } ||
            after.gains != before.gains.mapValues { (_, r) -> if (moves(r.accountId, r.symbol)) r.copy(symbol = to) else r }
        ) fail("RENAME", "its short sales and gains should follow the symbol, and no others")
        // Its splits are the renamed holding's now, so older shares of the old symbol imported later aren't converted by them.
        splitsIn.replaceAll { (account, split) -> account to if (account == h.accountId && split.symbol == h.symbol) split.copy(symbol = to) else split }
        return true
    }

    private suspend fun deleteHolding(): Boolean? {
        val before = db.ledgerSnapshot()
        val h = before.holdings.values.pick() ?: return null
        say(h.symbol)
        investments.deleteHolding(h.id)
        val after = db.ledgerSnapshot()
        expectRows(before, after)
        expectHoldings(before, after, mapOf((h.accountId to h.symbol) to (-h.shares to -h.cost)))
        return true
    }

    // ---- brokerage files ----

    private fun brokerRow(accountId: Long): ImportedInvestmentTransaction {
        val action = listOf(
            InvestmentAction.BUY, InvestmentAction.BUY, InvestmentAction.SELL, InvestmentAction.SELL, InvestmentAction.INCOME,
            InvestmentAction.REINVEST, InvestmentAction.CASH, InvestmentAction.SPLIT, InvestmentAction.RETURN_OF_CAPITAL,
            InvestmentAction.SHARES_IN, InvestmentAction.SHARES_OUT, InvestmentAction.JOURNAL,
            InvestmentAction.SELL_SHORT, InvestmentAction.SELL_SHORT, InvestmentAction.BUY_TO_COVER, InvestmentAction.BUY_TO_COVER
        ).random(rng)
        val symbol = SYMBOLS.random(rng)
        // Covers are mostly of what is owed, all of it or a part.
        val owed = db.ledgerSnapshot().shorts.values.filter { it.accountId == accountId && it.symbol == symbol }.sumOf { it.shares }
        val covered = if (action != InvestmentAction.BUY_TO_COVER || owed <= 0.0) null
        else when (rng.nextInt(4)) { 0 -> owed; 1 -> owed / 3; 2 -> owed * rng.nextInt(1, 100) / 100; else -> null }
        val ratio = if (action == InvestmentAction.SPLIT) listOf(2.0, 3.0, 1.5, 0.5, 0.1).random(rng) else null
        // Some splits pay cash for the fraction of a share left over.
        val held = db.ledgerSnapshot().held()[accountId to symbol]?.first ?: 0.0
        val whole = if (ratio != null && rng.nextBoolean()) floor(held * ratio) else 0.0
        return ImportedInvestmentTransaction(
            fitId = "T${++counter}-$step", date = date(), action = action, symbol = symbol, securityName = null,
            shares = if (ratio != null) whole else covered ?: shareCount(),
            amount = when (action) {
                InvestmentAction.SPLIT -> if (whole > 0.0) cents() else 0L
                InvestmentAction.JOURNAL -> 0L
                InvestmentAction.CASH -> signed()
                else -> cents()
            },
            incomeType = if (rng.nextBoolean()) "DIV" else "INTEREST", splitRatio = ratio
        )
    }

    private suspend fun importBroker(): Boolean {
        val a = brokerAccounts().random(rng)
        val all = brokerRows.getOrPut(a.id) { mutableListOf() }
        val earlier = if (rng.nextBoolean()) all.toList() else emptyList()
        val file = earlier + List(rng.nextInt(1, 5)) { brokerRow(a.id) }.also { all += it }
        say("into ${a.name}: ${file.map { "${it.fitId} ${it.date} ${it.action} ${it.symbol} ${it.shares} ${it.amount} ${it.splitRatio ?: ""}" }}")
        val before = db.ledgerSnapshot()
        val summary = importOnce("BROKER") { stack.importRepository.importInvestmentTransactions(file, a.id) }
        val after = db.ledgerSnapshot()

        fun LedgerSnapshot.has(fitId: String) = txns.values.any { it.accountId == a.id && it.importId == fitId }
        // A holding deleted along with its rows is forgotten, so the file may build it again.
        // Short trades stay recorded, and so do splits of a symbol that was sold short.
        fun shorted(symbol: String?) = before.shorts.values.any { it.accountId == a.id && it.symbol == symbol }
        val forgotten = all.filter { r ->
            !before.has(r.fitId) && before.holdings.values.none { it.accountId == a.id && it.symbol == r.symbol } && r.action !in SHORT_TRADES &&
                !(r.action == InvestmentAction.SPLIT && shorted(r.symbol) && splitsIn.any { (account, split) -> account == a.id && split.fitId == r.fitId && split.symbol == r.symbol })
        }
        splitsIn.removeAll { (account, split) -> account == a.id && forgotten.any { it.fitId == split.fitId } }
        forgotten.filter { r -> before.sales.values.none { sold[it.id]?.cashImportId == r.fitId } }.forEach { tradesIn -= a.id to it.fitId }
        val applied = file.filter { !before.has(it.fitId) && after.has(it.fitId) }
        applied.firstOrNull { r -> (a.id to r.fitId) in tradesIn && (r.action in SHORT_TRADES || before.holdings.values.any { it.accountId == a.id && it.symbol == r.symbol }) }
            ?.let { fail("TRADE_APPLIED_TWICE", "$it was already in the ledger") }
        tradesIn += applied.filter { it.action !in NO_SHARES }.map { a.id to it.fitId }
        if (applied.size != summary.imported) fail("IMPORT_SUMMARY", "${applied.size} rows applied, summary says ${summary.imported}")
        val cash = applied.flatMap { r ->
            when (r.action) {
                InvestmentAction.BUY, InvestmentAction.BUY_TO_COVER -> listOf(-r.amount)
                InvestmentAction.REINVEST -> listOf(r.amount, -r.amount)
                InvestmentAction.SPLIT -> listOf(0L) + listOf(r.amount).filter { it != 0L }
                InvestmentAction.JOURNAL, InvestmentAction.SHARES_IN, InvestmentAction.SHARES_OUT -> listOf(0L)
                else -> listOf(r.amount)
            }
        }
        expectRows(before, after, mapOf(a.id to cash))

        val sales = (after.sales.keys - before.sales.keys).map(after.sales::getValue)
        for (split in applied.filter { it.action == InvestmentAction.SPLIT }) {
            // Shares sold before the split was entered come back in post-split units.
            before.sales.values.filter { it.accountId == a.id && it.symbol == split.symbol && (it.dateUnknown || it.acquired < split.date.toStoredMillis()) }
                .forEach { sold.getValue(it.id).shares *= split.splitRatio!! }
        }
        for (sale in sales) sold[sale.id] = SoldShares(cashImportId = after.txns[sale.cashId]?.importId, shares = sale.shares, holdingId = after.holdings.values.firstOrNull { it.accountId == a.id && it.symbol == sale.symbol }?.id)
        val (was, now) = before.held() to after.held()
        for (symbol in SYMBOLS) {
            val rows = applied.filter { it.symbol == symbol }
            val key = a.id to symbol
            if (rows.none { it.action == InvestmentAction.SPLIT }) {
                val splits = splitsIn.filter { (account, split) -> account == a.id && split.symbol == symbol }.map { it.second }
                val shares = rows.sumOf { when (it.action) {
                    InvestmentAction.BUY, InvestmentAction.REINVEST, InvestmentAction.SHARES_IN ->
                        splits.filter { split -> split.date > it.date }.fold(it.shares) { n, split -> n * split.splitRatio!! }
                    InvestmentAction.SELL, InvestmentAction.SHARES_OUT -> -it.shares
                    else -> 0.0
                } }
                val change = (now[key]?.first ?: 0.0) - (was[key]?.first ?: 0.0)
                if (!sameShares(change, shares)) fail("IMPORT_SHARES", "$symbol changed by $change, the file says $shares")
            }
            if (rows.none { it.action == InvestmentAction.SHARES_OUT }) {
                val cost = rows.sumOf { when (it.action) {
                    InvestmentAction.BUY, InvestmentAction.REINVEST, InvestmentAction.SHARES_IN -> it.amount
                    InvestmentAction.RETURN_OF_CAPITAL -> -it.amount
                    else -> 0L
                } } - sales.filter { it.symbol == symbol }.sumOf { it.cost } +
                    // What a return of capital paid above a lot's cost is a gain, not a cut.
                    (after.gains - before.gains.keys).values.filter { !it.isCover && it.accountId == a.id && it.symbol == symbol }.sumOf { it.proceeds }
                val change = (now[key]?.second ?: 0L) - (was[key]?.second ?: 0L)
                if (change != cost) fail("IMPORT_COST", "$symbol cost changed by $change, expected $cost")
            }
        }

        for (symbol in SYMBOLS) expectShorts(a.id, symbol, applied.filter { it.symbol == symbol }, before, after)
        if (after.shorts.filterValues { it.accountId != a.id || it.symbol !in SYMBOLS } != before.shorts.filterValues { it.accountId != a.id || it.symbol !in SYMBOLS }) {
            fail("SHORTS_MOVED", "the import changed other short sales")
        }

        splitsIn += applied.filter { it.action == InvestmentAction.SPLIT }.map { a.id to it }

        val again = importOnce("BROKER") { stack.importRepository.importInvestmentTransactions(file, a.id) }
        if (again.imported != 0 || db.ledgerSnapshot() != after) fail("BROKER_IMPORTED_TWICE", "importing the same brokerage file again applied ${again.imported} rows")
        return true
    }

    /** What is owed on [symbol] after the [applied] rows, worked out here; an import that also splits it is only checked when it has no short trades. */
    private fun expectShorts(account: Long, symbol: String, applied: List<ImportedInvestmentTransaction>, before: LedgerSnapshot, after: LedgerSnapshot) {
        fun LedgerSnapshot.open() = shorts.values.filter { it.accountId == account && it.symbol == symbol }
        val trades = applied.filter { it.action in SHORT_TRADES }
        val splits = applied.filter { it.action == InvestmentAction.SPLIT }
        val sold = trades.filter { it.action == InvestmentAction.SELL_SHORT }.sumOf { it.amount }
        val newCovers = (after.gains - before.gains.keys).values.filter { it.isCover && it.accountId == account && it.symbol == symbol }
        val paid = trades.filter { it.action == InvestmentAction.BUY_TO_COVER }.sumOf { it.amount }
        if (newCovers.sumOf { it.cost } != paid) fail("COVER_COST", "$symbol covers cost ${newCovers.sumOf { it.cost }}, the file says $paid")
        val proceeds = before.open().sumOf { it.proceeds } + sold - newCovers.sumOf { it.proceeds }
        if (after.open().sumOf { it.proceeds } != proceeds) fail("SHORT_PROCEEDS", "$symbol has ${after.open().sumOf { it.proceeds }} open, expected $proceeds")
        val owed = when {
            splits.isEmpty() -> before.open().sumOf { it.shares } + trades.sumOf {
                it.shares * splitFactor(account, symbol, it.date.toStoredMillis()) * (if (it.action == InvestmentAction.SELL_SHORT) 1 else -1)
            }
            trades.isEmpty() -> before.open().sumOf { short ->
                splits.filter { it.date.toStoredMillis() > short.opened }.fold(short.shares) { n, split -> n * split.splitRatio!! }
            }
            else -> return
        }
        if (!sameShares(after.open().sumOf { it.shares }, owed)) fail("SHORT_SHARES", "${after.open().sumOf { it.shares }} $symbol are owed, expected $owed")
    }

    private companion object {
        val SHORT_TRADES = setOf(InvestmentAction.SELL_SHORT, InvestmentAction.BUY_TO_COVER)
        val NO_SHARES = setOf(InvestmentAction.INCOME, InvestmentAction.CASH, InvestmentAction.JOURNAL)
        val SYMBOLS = listOf("AAA", "BBB", "CCC")
        val PAYEES = listOf("Grocer", "Landlord", "Power Co", "Cafe")
        val AMOUNTS = listOf(500L, 1_000L, 1_234L, 3_333L, 10_000L, 50_000L)
    }
}

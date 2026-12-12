# TODO

The single list of open work. It was consolidated on 2026-10-15 from every TODO, roadmap and
follow-up list in the repo, and each item was checked against the code. Closed findings (R1–R34,
N1–N10, and C1–L25 from the 2026-09-26 review) and their regression tests are in git history.

Each item is rated by how much it helps this app's goal (a correct, local-first, private Quicken
replacement for desktop), weighed against the effort. Items are sorted best-first within each
section.

- **High**: fixes wrong money or a misleading number, or fills a real gap vs. Quicken.
- **Med**: clearly useful, but you can live without it.
- **Low**: nice to have. Do it only when it's cheap or you're already in that code.

Finished items are removed (see git history). Item numbers are never reused, so gaps are expected.
Section 0 holds the findings of the 2026-12-06 full-app audit; each was confirmed by reading the code path.
Items marked *(test ready)* already have a failing regression test checked in under
`@Ignore("BUG <id>: …")`. To fix one, remove the `@Ignore`, watch it fail, then fix the code
(`rg '@Ignore\("BUG' shared` lists them all).

Workflow: fix bugs TDD-style. Write the failing regression test first, then the minimal fix.

## Suggested next five

1. 2.3 Loan and mortgage accounts, 2.4 Tax summary (in progress)
2. 3.1 Record sales, then 3.2 Realized capital-gains report
3. 2.5 Report export, 2.6 Year-over-year comparison
4. Waiting on Peter: 0.13 (QIF `L[Account]` transfers), the rest of 0.44, 1.1 (one real Chase CSV), 1.5 (security contact email)
5. 4.1 Budget rollover, 4.2 Alerts

---

## 0. Audit findings (2026-12-06)

Paths are under `shared/src/commonMain/kotlin/com/financeapp/` unless noted. Line numbers are as of
commit 7769afd. Fix each one with a failing regression test first.

### Wrong money or misleading numbers

- [ ] **0.13 Low — QIF `L[Account]` transfers import as plain amounts.** Categories (`L`, lone splits) are
      now applied; a `[Account]` category is left uncategorized. Making it a real linked transfer needs a
      decision: create the other side (doubles if that account's QIF is imported too) or match it later.

### Data integrity and broken flows



- [ ] **0.44 Low — Misc (remaining; each needs a product decision).** Manual prices are overwritten by the
      next auto-refresh (`InvestmentRepositoryImpl.updatePrice`; needs a "manual" flag on the price row, i.e. a
      schema change, and a rule for when a quote may replace it); legacy holdings converted to lots get today as the
      acquired date (`ensureLotsExist`; there is no stored purchase date to use, so pick a fallback or ask the user);
      a transaction's amount can't be edited (delete and re-add loses reconcile state; needs rules for splits,
      transfers' other side and reconciled rows). The $10M "1.0E7" input bug and the opening-balance field are fixed.

- [ ] **0.71 Low — `VaultViewModelAutoLockTest` is still flaky after the 0.69 fix.** It failed once in a
      full run on 2026-12-12 (after 0.69 merged) and passed on rerun; the failure detail was overwritten by the rerun.
      Earlier failures were a 5 s virtual-time `withTimeout`. Check it uses `setTestMain` and real-time waits for IO. `AccountsViewModelTest` also failed once the same way (passed on rerun).

### Security, backup and export


### Found by the 2026-12 coverage tests

Each one has a failing regression test checked in under `@Ignore("BUG NEW: …")`; the test file is named.


## 1. Bugs and small fixes

- [ ] **1.1 High — The Chase CSV preset probably flips every amount.** Chase's credit-card CSV
      (`Transaction Date,Post Date,Description,Category,Type,Amount,Memo`) already signs purchases
      negative and payments positive, which is this app's convention. `CsvPresets.CHASE_CREDIT`
      sets `invertAmount = true`, so purchases would import as income and payments as charges
      (`CsvParser.kt:180-187`). Confirm with one real export, then set `invertAmount = false` and add a
      regression test using that sample's header and rows.
- [ ] **1.5 Med — Fill in the security contact email.** `SECURITY.md` still says
      "[Add contact email]". Matters because the repo is public and invites reports.

## 2. Reports and planning

- [ ] **2.5 Low — PDF export of reports.** CSV export is done (Export CSV in the Reports top bar for
      spending, income/expense and net worth; the tax summary has its own). PDF takes much more work for
      little extra benefit.
- [ ] **2.7 Low — More drill-down (remaining).** Income vs Expenses drill-down is done (click a month
      row to list its income and expense lines; a line opens the edit dialog). Not done: clicking a bar in
      the chart itself (GroupedBarChart has no tap handling), clickable legend entries, and comparing two
      categories side by side.
- [ ] **2.8 Low — Net worth trend sparkline on the dashboard (remaining).** The goals tile, subscriptions
      card, spending mini-bars and budget pace markers are done. A net-worth sparkline needs a history source:
      only portfolio snapshots are stored, so either add daily net-worth snapshots or rebuild balances from
      transactions (holdings' past prices aren't kept, so that would value them at cost).
      Note: ReportsViewModel's Net Worth Trend (0.26) already rebuilds month-end net worth from balances plus portfolio snapshots; the sparkline could reuse it.
- [ ] **2.9 Low — Loan follow-ups (after 2.3).** Loan accounts, terms, the
      amortization schedule, payoff projections and "Record payment" (transfer + "Loan Interest"
      charge) exist under Accounts > Loan details. Not done: an escrow (tax/insurance) part of the
      payment, a scheduled loan payment that splits itself when entered, adjustable-rate (ARM)
      rate changes, and OFX export of loan accounts (they export as a CHECKING bank account).

## 3. Investments

- [ ] **3.5 Low — Undo or edit a recorded sale.** 3.1 records sales but a mistaken one
      can't be reversed: it would need to restore the lot shares/cost, delete the `LotSale` rows and
      the "Sell SYMBOL" cash credit together. Also decide whether a fully sold holding (0 shares)
      should be hidden from the portfolio list; today it stays, keeping its sales history reachable.
- [ ] **3.6 Low — Capital-gains report follow-ups (after 3.2).** Reports > Capital Gains
      lists each lot sale as short- or long-term by tax year, with a CSV export. Not done: wash-sale
      adjustments (a loss disallowed by a repurchase within 30 days), the Form 8949 box
      (covered/noncovered basis) and a TXF export for tax software.
- [ ] **3.7 Low — Brokerage import follow-ups (after 3.3).** Import &gt; OFX/QFX now reads
      `INVSTMTRS` statements: buys add lots, sells draw lots down FIFO (a sale of shares not held is listed
      and skipped until the purchase is entered), income and reinvestments credit "Dividend/Interest Income",
      cash rows go to the register, all deduped by FITID. Not done: bank sync (OFX Direct Connect) of an
      investment connection still goes through `importOfxFileUnattended`, which reads only the cash
      (`INVBANKTRAN`) rows; transfers in kind, stock splits, return of capital, options and journal rows are
      counted as skipped; QIF `!Type:Invst` sections are still skipped (0.14); per-lot sale selection from the
      file (`<SELLTYPE>`/specific-lot instructions) is ignored in favour of FIFO.
- [ ] **3.8 Low — Rebalancing follow-ups (after 3.4).** Investments &gt; Allocation now
      stores a target % per symbol and lists each symbol's drift and the buy/sell (in dollars) that
      brings it to target once the targets total 100%. Not done: targets by asset class (stocks/bonds/
      cash) instead of symbol, counting the accounts' uninvested cash, and a minimum-trade threshold.

## 4. Budgets, goals and subscriptions

- [ ] **4.6 Low — Copy budgets into the next month.** Budgets are entered per month, so
      rollover (done in 4.1) only shows once next month's budget for the category exists. A
      "Copy last month's budgets" action (amounts and rollover flags) would make envelopes practical.
      Annual budgets are still open too.
- [ ] **4.7 Low — Alert settings.** Dashboard alerts (done in 4.2) use fixed rules: a
      $100 low-balance threshold for every checking/savings/cash account, a 7-day bill window, and
      no way to dismiss an alert. Add per-account thresholds and a dismiss/snooze if they get noisy.
- [ ] **4.4 Low — "Possible" subscriptions tier** for near-misses (two charges, or a cadence just
      outside ±25%). Manual add already covers a missed subscription.
- [ ] **4.5 Low — Use merchant/MCC data to boost subscription detection confidence.**

## 5. Transactions, import and search

- [ ] **5.1 Med — Auto-categorize existing transactions in bulk** with the category predictor.
      Today it only suggests during import, so old history stays uncategorized.
- [ ] **5.3 Low — Drag and drop files onto the window to import.** Small convenience. It was
      deferred because the Compose APIs were experimental; check whether they're stable now.
- [ ] **5.4 Low — Advanced search** (amount and date ranges, filters, saved searches).
- [ ] **5.5 Low — Transaction attachments** (receipts). Large files make the database and backups
      bigger. Linking to a file path is cheaper.

## 6. Security

- [ ] **6.1 Low — Touch ID / Windows Hello unlock.** Saves typing the master password on every
      launch, but it needs native code on each OS, and the key still has to come from somewhere
      (a keystore-wrapped copy weakens the password-only design). `BiometricAuth.desktop.kt` is a
      stub.

## 7. Quality, polish and docs

- [ ] **7.1 Med — Performance check on a large ledger.** Seed 20+ years of transactions and time
      startup, the register, reports and import. A Quicken replacement has to stay fast with
      decades of history.
- [ ] **7.2 Med — UI tests for critical flows** (add transaction, split editor, import, unlock).
      There's no Compose UI-test setup yet, so this starts with setting one up.
- [ ] **7.3 Low — Onboarding for first launch:** create a password, add an account, import a file.
- [ ] **7.4 Low — User guide.** A short README section or help page.
- [ ] **7.5 Low — UI polish:** error messages that suggest a fix, a spacing/typography pass on
      older screens.

---

## Decided against (kept so they aren't re-proposed)

- **M14, closing the DB when locked:** won't fix (recommended 2026-09-27; confirm). It only
  helps against same-user malware while the app is locked, which could capture the password at the
  next unlock anyway. Also, the JVM can't reliably wipe the key from memory.
- **Plaid bank sync:** sends your data through a third party and needs a paid server-side key,
  which conflicts with the local-first privacy design. Stay on OFX and file import.
- **Sync between devices:** a lot of effort and data-conflict risk for a single-user desktop app.
  Moving to a new machine is covered by full backup and restore.
- **Field-level encryption of account numbers:** the whole database is already encrypted, so it
  adds nothing against any threat in the threat model.
- **Hardware-bound keys (Secure Enclave/TPM/HSM) and a second unlock factor:** out of scope in
  the vault spec; the JVM can't reach these easily, and they add little for a local app.
- **Auto-creating a scheduled transaction when a subscription is confirmed:** the explicit choice
  is deliberate. Silent creation brings back the double-counting fixed in H12.
- **Envelope-splitting one account across goals:** goals count the whole balance by design (L24).
  Revisit only if 4.1 lands and you want goals to use envelopes too.
- **Drag transactions between accounts:** editing the account field does the same thing with
  fewer mistakes.
- **QIF export:** CSV/OFX export and full backups already cover getting data out. QIF matters
  only for moving back to Quicken.
- **Natural-language search:** high effort for a gimmick; 5.4 covers the real need.
- **Payee prediction:** payee alias matching already handles it.
- **Empty-state illustrations, icon caching:** no measurable benefit.
- **Architecture decision records:** the design specs in `docs/superpowers/specs/` already serve
  as ADRs.

## Known limitations (accepted)

- L23: prices are stored in whole cents, so sub-cent NAV precision is lost. The error is under half
  a cent per share; fixing it would mean migrating every stored price.
- Full backups (`.fabackup`) don't include OS-keystore bank logins or `preferences.properties`.
- Single currency (decided in 5.2, 2026-12): every account is USD. `Account.currency` is not
  editable in the UI (new accounts are always USD), and there are no exchange rates, so totals
  never mix currencies. The one way a foreign amount could get in, an OFX statement whose
  `CURDEF` differs from the account's currency, is refused (file import and bank sync), so EUR is
  never stored or summed as USD. Real multi-currency (manual rates, a base currency, converted
  net worth and reports) is not planned; re-open only if a foreign account is actually needed.

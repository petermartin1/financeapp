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

1. 0.67 Bank logins can't be saved on Linux (credentials dir loses its exec bit), plus 0.45, 0.31, 0.3
2. 0.5, 0.8, 0.9, 0.11, 0.24, 0.25, 0.53: wrong or misleading money with tests ready
3. 0.59, 0.61, 0.62, 0.64, 0.65: broken UI flows found by the 2026-12 UI tests
4. 1.1 Confirm the Chase CSV sign with one real export
5. 0.4 Investment net worth double count (needs a design choice)

---

## 0. Audit findings (2026-12-06)

Paths are under `shared/src/commonMain/kotlin/com/financeapp/` unless noted. Line numbers are as of
commit 7769afd. Fix each one with a failing regression test first.

### Wrong money or misleading numbers

- [ ] **0.3 High — Schedule-posted entries are duplicated by the later bank import.** Import dedups only
      by `importId`, and scheduled entries carry `SCHEDULED_…` ids (`data/fileimport/ImportRepository.kt:166,314`).
      Rent posted by "Enter due" on the 1st plus the bank's rent row on the 5th = -$4,000. Match incoming
      rows to unmatched schedule-posted entries (same account/payee, amount ±15%, date ±5 days, as
      `ScheduledEntryPlanner` does) and replace or link instead of inserting.
- [ ] **0.4 High — Investment account cash and holdings can double count in net worth.** Adding a
      holding/lot writes no cash debit (`data/repository/InvestmentRepositoryImpl.kt:134-175`), and net worth
      is cash balance + holdings (`domain/reporting/NetWorth.kt:15-20`). Fund the brokerage by transfer,
      add the lot, and the $10k counts twice. Offer a matching "Buy" cash debit in the same DB
      transaction (or at least warn in the dialog). Interacts with 3.1.
- [ ] **0.5 High — Performance returns count new/removed positions and cost-basis edits as gains.** *(test ready)*
      Period return is `(Δvalue − ΔcostBasis) / prevValue` (`data/repository/PerformanceRepositoryImpl.kt:226-238`).
      Entering an existing position (cost $2k, value $6k) shows +80% on a flat day; deleting one (the
      only way to "sell") shows a loss. Compute per-holding returns from `HoldingSnapshots` over holdings
      present in both snapshots.
- [ ] **0.6 High — Deleting a category is one click, no confirmation.** *(test ready)* It uncategorizes every
      transaction/split, clears payee defaults, schedules and templates, and deletes its budgets
      (`ui/categories/CategoriesScreen.kt:178`, `CategoryRepositoryImpl.kt:100-141`). Confirm with
      affected counts and offer to reassign. Same for tags, templates and bank connections (Low).

- [ ] **0.8 Med — Refunds don't reduce budget "spent".** *(test ready)* Only negative lines are summed
      (`BudgetRepositoryImpl.kt:101`); buy and return $200 of clothes and the budget shows 100% used,
      while Income vs Expenses nets it to $0. Net signed lines per category, clamp at 0.
- [ ] **0.9 Med — Deleting an account turns its transfers' other legs into income/expense.** *(test ready)* The
      surviving legs get `transferId = null` and have no category (`data/repository/AccountRepositoryImpl.kt:167-175`),
      so reports classify them by sign. Historical income/expense changes. Mark surviving legs as
      transfers (TRANSFER-type category), or steer users to deactivate instead of delete.
- [ ] **0.10 Med — Dates are stored as local midnight and read in the current zone.**
      `atStartOfDayIn(TimeZone.currentSystemDefault())` on write and read (`TransactionRepositoryImpl.kt:196,230,262,476,533-535`,
      `AccountRepositoryImpl.kt:278,300`). Change the OS timezone westward (travel, move) and every date
      shifts back a day; the 1st moves into the prior month. Store UTC midnight or epoch days, with a
      one-time migration.
- [ ] **0.11 Med — A comma decimal separator inflates amounts 100x.** *(test ready)* `parseDecimalToCents` strips every
      comma (`ui/components/CurrencyText.kt:273`): "12,50" → $1,250.00 in Budget, Scheduled, Templates,
      Reconcile, cost basis and price fields. Accept commas only in thousands positions. Also guard
      `wholePart * 100` overflow (line 295) and `formatCurrency(Long.MIN_VALUE)` (line 225).

- [ ] **0.13 Med — QIF `L` category (and lone splits) are dropped.** `QifTransaction.category` is parsed
      (`QifParser.kt:80`) but never passed on, and a single split equal to the total is discarded. A
      Quicken export imports 100% uncategorized; `L[Account]` transfers come in as plain amounts.
- [ ] **0.14 Med — QIF investment sections import as bank deposits.** `!Type:Invst` isn't in
      `NON_TRANSACTION_TYPES` (`QifParser.kt:9`): "Buy AAPL 1,500" becomes a +$1,500 deposit with check
      number "Buy". Skip or reject the section until investment import exists (3.3).
- [ ] **0.15 Med — Multi-account OFX/QIF files are merged into one account.** OFX takes the first
      `ACCTID` but every `STMTTRN` (`OfxParser.kt:21,101-107`); QIF walks every `!Account` block. Parse per
      statement and make the user pick, or refuse; warn when ACCTID doesn't match the target account.
- [ ] **0.16 Med — Bank sync always fetches only the last 30 days.** `ConnectionsViewModel.kt:70-73`
      ignores `lastSynced`; sync after a 45-day gap and 15 days are silently missing. Start at
      `min(lastSynced − overlap, now − 30)`; fitId dedup handles the overlap.
- [ ] **0.17 Med — Bank sync ignores payee aliases and categories.** Sync goes through the legacy
      `ImportRepository.importTransactions` path (`:330-366`), creating a payee per raw bank string with no
      category. Route it through the alias/predictor logic `importWithMappings` uses, and do its payee,
      transaction and split writes in one DB transaction (today they are three, `:333-381`).
- [ ] **0.18 Med — Duplicate check isn't atomic and has no DB backstop.** Existing import ids are read
      outside the write transaction and there's no unique index on `(accountId, importId)`
      (`ImportRepository.kt:166/314`, `db/schema/Tables.kt:61`). A file import racing a sync can double-insert.
      Re-check inside the transaction and add the unique index.
- [ ] **0.19 Med — Confirming a stale subscription as a schedule can post months of phantom charges.** *(test ready)*
      The schedule starts at `nextExpectedDate`, possibly far in the past, and Confirm is offered on
      "(looks cancelled)" rows (`SubscriptionRepositoryImpl.kt:170`, `SubscriptionsScreen.kt:159`). Start at the
      first occurrence ≥ today; don't offer scheduling for inactive subscriptions.
- [ ] **0.20 Med — Subscription detection never ages out.** `SubscriptionDetector.detect()` has no "today"
      (`domain/subscriptions/SubscriptionDetector.kt:52-108`), so a gym cancelled two years ago stays active
      in the ~$/mo total. Mark inactive once `nextExpectedDate` is more than one cadence + tolerance past.
- [ ] **0.21 Med — Income vs Expenses draws partial months as full ones.** *(test ready)* The window is rolling (today −
      N months) but bars are calendar months (`ReportsViewModel.kt:120`, `IncomeExpense.kt:26`), so "1M" on
      Dec 6 shows "Nov" = Nov 6–30. Align to month starts (fits with 2.1). Bars also lack the year
      ("Dec" twice in 1Y) and negative-expense months draw downward over labels (`BarChart.kt:150,203`).
- [ ] **0.22 Med — Goals linked to an investment account ignore its holdings.** `GoalRepositoryImpl.kt:55-63`
      uses cash balance only; a $50k brokerage with $49k in stock shows ~2%. Add holdings value as net
      worth does, or hide investment accounts from the picker.
- [ ] **0.23 Med — "Today's Change" compares against whatever price row came before.** `priceHistory[1]`
      (`PerformanceRepositoryImpl.kt:314-315`) can be a week old, or an intraday price. Store and use
      Yahoo's `previousClose`.
- [ ] **0.24 Low — Dashboard spending widget merges same-named categories.** *(test ready)* `getSpendingByCategory`
      `.toMap()` is keyed by name (`TransactionRepositoryImpl.kt` ~393-430); "Auto > Insurance" or
      "Home > Insurance" disappears. Key by id (root id to match reports).
- [ ] **0.25 Low — Gain/loss dollar amounts lose their minus sign.** *(test ready)* `ui/investments/InvestmentScreen.kt:715`
      (`abs()`, no "-"), used for total and per-holding gain/loss; only color shows a loss.
- [ ] **0.26 Low — "Net Worth Trend" is a single point.** *(test ready)* `ReportsViewModel.kt:247-268` builds only the
      current month. Rebuild month-end history from transactions + snapshots, or rename it.
- [ ] **0.27 Low — Schedule's "already imported" check can reuse an old real charge.** Across runs a Dec 3
      charge can also suppress a weekly Dec 8 occurrence (`ui/scheduled/ScheduledEntryPlanner.kt:103-116`).
      Only consider charges after the previous occurrence.
- [ ] **0.28 Low — Goal is "past deadline" all of its deadline day** (`GoalProgressCalculator.kt:47`,
      `nowMs >= deadlineMs` at local midnight). Compare local dates.

### Data integrity and broken flows

- [ ] **0.31 High — Imported mixed-sign splits can't be edited, and the escape deletes them.** *(test ready)* The split
      editor only takes positive amounts and one sign (`ui/transactions/SplitDraft.kt:33-57`), but QIF
      splits are signed (salary +2000 / taxes −400). Save stays disabled, even for a memo change, unless
      the user turns Split off, which silently deletes the splits. Support signed lines, or keep
      mixed-sign splits read-only and pass `splits = null`.
- [ ] **0.32 Med — Transaction edits and adds aren't atomic.** *(test ready)* Update, tags and splits are three DB
      transactions (`TransactionsViewModel.kt:219-227,282-296`, `SearchViewModel.kt:113-125`,
      `ReportsViewModel.kt:217-228`). A split failure leaves a half-applied edit. One repository method,
      one transaction. Search also never calls `notifyTransactionsChanged()` after splits/tags, so other
      screens show stale splits.
- [ ] **0.33 Med — Transactions get silently un-reconciled.** *(test ready)* `updateTransaction` saves
      `isReconciled && isCleared` (`TransactionRepositoryImpl.kt:284`). The row toggle confirms (M13), but the
      Edit dialog's Cleared checkbox and bulk "Mark Uncleared" (`TransactionsScreen.kt:187-193`) don't.
- [ ] **0.34 Med — Payee names differing only by case break adding transactions.** *(test ready)* The unique index is
      case-sensitive and rename has no case-insensitive check; `getPayeeByName` then matches two rows,
      `singleOrNull()` gives null, and the insert hits the unique index → "Couldn't save the
      transaction" after the dialog has closed (`PayeeRepositoryImpl.kt:85-90`). Reject case/whitespace
      duplicates on rename; resolve multiple matches deterministically.
- [ ] **0.35 Med — Scheduled-transaction dialog can't set category, payee, start or end date.** *(test ready)*
      `selectedCategoryId` is never changed, payee is hard-coded null, start = today, end = null
      (`ui/scheduled/ScheduledScreen.kt:141,242,248,350-351`). Every posted entry is uncategorized (invisible
      to budgets), and H12's already-imported protection never applies without a payee.
- [ ] **0.36 Med — Cancelling "Analyzing…" doesn't stop the import.** `cancelMapping()` resets state but
      not the running job, which may go on to `importWithMappings` (`ui/fileimport/ImportViewModel.kt:155-206`).
      Keep and cancel the `Job`.
- [ ] **0.37 Med — Performance tab is stale for the whole session.** *(test ready)* `PerformanceTabViewModel` loads only
      in `init` and is a Koin `single` (`PerformanceTabViewModel.kt:50`, `di/Modules.kt:168`). Reload on tab
      select or on holdings/price changes.
- [ ] **0.38 Med — "Use" on a template does nothing but switch screens** (`App.kt:390-396`). Open
      `AddTransactionDialog` pre-filled, or hide the action.
- [ ] **0.39 Low–Med — Post-commit failures make a successful import look failed.** The subscription
      rescan and notifies run inside the import's `try` (`ImportRepository.kt:283-286,384-385`); a retry
      then reports "0 imported, N duplicates". Wrap post-commit steps separately.
- [ ] **0.40 Low — Saving a holding's name rewrites its shares and cost basis** *(test ready)* from the copy the dialog
      opened with (`InvestmentRepositoryImpl.updateHolding`, :177-187). Update only symbol/name.
- [ ] **0.41 Low — "Prices updated" is stamped even when every quote failed** *(test ready)*
      (`domain/service/PriceRefreshService.kt:82-84`). Only when `successCount > 0`.
- [ ] **0.42 Low — Credit-card reconcile sign trap.** Card balances are negative but the dialog asks for
      the statement balance, which banks show positive (`ui/reconcile/ReconcileScreen.kt:249-271`). The
      statement date is also fixed to today. Flip/label the sign for cards; wire up the date picker.
- [ ] **0.43 Low — Import parser edge cases.** *(test ready)* One bad `DTPOSTED` fails the whole OFX file
      (`OfxParser.kt:121,156-168`); SGML escapes (`&amp;`) aren't decoded (`:151-154`); the payee-mapping
      dialog forgets earlier choices on Previous (`PayeeMappingDialog.kt:52-71`).
- [ ] **0.44 Low — Misc.** *(test ready)* Goal editor and filter sheet format ≥ $10M as "1.0E7" and then fail to parse
      (`GoalsScreen.kt:233`, `TransactionFilterSheet.kt:32,35`); manual prices are overwritten by the next
      auto-refresh (`InvestmentRepositoryImpl.kt:262-289`); legacy holdings converted to lots get today as
      the acquired date (`:354`); no opening-balance field when adding an account; a transaction's
      amount can't be edited (delete and re-add loses reconcile state).

### Security, backup and export

- [ ] **0.45 High — A failed keystore lookup leads to Setup over an existing database.** *(test ready)* Any keystore
      failure (Keychain "Deny", missing `secret-tool`) makes `needsMigration()` false, so Setup writes a
      new `vault.json` with a random key that can't open `finance.mv.db`. Migration is then closed for
      good (`ui/VaultViewModel.kt:79-83`, `security/vault/LegacyKeyMigration.kt:13-14`,
      `desktopMain/.../EncryptionKeyManager.desktop.kt:101-115`). Refuse Setup when the DB file exists;
      distinguish "lookup failed" from "no key".
- [ ] **0.46 Med — Pre-unlock errors are invisible; a bad `vault.json` spins forever.** *(test ready)* `AppErrorBus` is
      only collected after unlock (`VaultViewModel.kt:77-106`, `App.kt:125-129`). Show errors on the
      Setup/Migrate/Loading screens.
- [ ] **0.47 Med — `vault.json` is replaced without fsync** (`desktopMain/.../DesktopVaultStore.kt:30-41`). A
      power cut after setup or recovery reset can leave it empty → lockout. `fd.sync()` before the
      atomic move, fsync the directory, keep a `.bak`. Same for `finance.config` and preferences.
- [ ] **0.48 Med — Closing the window before unlock throws.** `Main.kt:32-37` resolves
      `PriceRefreshService` (→ DB) on quit. Use `getOrNull` + `runCatching`; always `exitApplication()`.
- [ ] **0.49 Med — Transaction export drops splits and transfer info** *(test ready)* (`data/backup/ExportRepository.kt:32-65,103-122`).
      Write one row per split and a transfer-account column.
- [ ] **0.50 Med — CSV export allows formula injection** *(test ready)* and doesn't quote `\r` (`ExportRepository.kt:261-267`).
      Prefix `= + - @ \t \r` text values with `'`.
- [ ] **0.51 Med — "Exported N transactions" shows even if the save was cancelled or failed**
      (`ui/backup/BackupViewModel.kt:54-63`, `App.kt:368-370`).
- [ ] **0.52 Low — Security odds and ends.** *(test ready)* Argon2 runs on the UI thread (`KeyVault.kt` via
      `VaultViewModel`); bank passwords are passed to `security … -w <value>`, visible in `ps`
      (`SecureCredentialStore.desktop.kt:99-107`); `.fabackup` is written 0644 and a failed one leaves
      `.partial` behind (`FullBackupService.kt:59-81`); Setup has no double-submit guard; default categories
      are re-seeded after the user deletes them all (`DatabaseSeeder.kt:18-27`); the passphrase strength
      check accepts "abc abc abc abc"; exported OFX lacks required 1.02 elements and claims CP1252 while
      writing UTF-8.

### Found by the 2026-12 coverage tests

Each one has a failing regression test checked in under `@Ignore("BUG NEW: …")`; the test file is named.

- [ ] **0.53 Med — The register's category filter skips split transactions** that have a line in
      that category (`TransactionsViewModelBehaviorTest`). Filtering by Groceries hides a split
      Costco run.
- [ ] **0.54 Low — Register, Reports and Dashboard format amounts without thousands separators**
      ("-$1234.56", "$1234.56 of $2000.00"). Each has its own `formatCurrency`. Use the shared one
      (`TransactionsScreenUiTest`, `ReportsScreenUiTest`, `DashboardScreenUiTest`).
- [ ] **0.55 Low–Med — AmountRangeFilter drops the minus sign,** so a -$500.00 bound reads $500.00
      (`AdvancedFiltersUiTest`).
- [ ] **0.56 Med — Holding detail doesn't reload performance after a lot change,** so shares,
      cost and gain go stale (`HoldingDetailViewModelIntegrationTest`). Related to 0.37.
- [ ] **0.57 Low — Unpriced holdings:** the detail title stays "Loading..." forever, and the row shows
      "@ $0.00" instead of "—" (`HoldingDetailScreenUiTest`, `InvestmentScreenUiTest`).
- [ ] **0.58 Low — A tiny negative percentage is shown as "-0.0%"** (`CurrencyFormattingEdgeTest`).
- [ ] **0.59 Med — The dashboard layout can't be customized or saved.** `DashboardScreen` never
      calls `onCustomize`, so the dialog can't open (`AppUiTest`), and `DashboardConfig`/`DashboardWidget`
      aren't `@Serializable`, so every toggle or reorder throws and shows an error
      (`DashboardViewModelWidgetsTest`).
- [ ] **0.60 Low — Bulk "Mark Uncleared" is unreachable.** `BulkActionToolbarExtended` takes
      `onMarkUncleared` but renders no control (`BulkActionToolbarUiTest`). Needs the 0.33 confirm.
- [ ] **0.61 Med — PayeePicker's "Create" never fires with no matching payee.** Pressing it moves
      focus off the field, the list hides, and `onNewPayee` is never called (`PayeePickerUiTest`).
- [ ] **0.62 Med — AmountFieldCents fights the user's typing.** It resets its text to the formatted
      value whenever the parent feeds the cents back, so "1" becomes "1.00" and a typed "." is refused
      (`ComponentsUiTest`).
- [ ] **0.63 Low — ValidatedTextField only "blurs" on dispose,** so with `validateOnChange=false`
      leaving the field never shows its error (`ValidatedTextFieldUiTest`).
- [ ] **0.64 Med — The navigation rail doesn't scroll.** In a 768px-tall window Investments, Import,
      Connections, Backup and Settings are clipped off and can't be clicked (`AppNavigationRailUiTest`).
- [ ] **0.65 Med — `optimizedItems`/`optimizedItemsIndexed` key by `hashCode()`,** so two equal items
      (two identical rows) crash LazyColumn with a duplicate key (`LazyListOptimizationsUiTest`).
- [ ] **0.66 Low — `Modifier.shake` and `Modifier.hoverElevation` do nothing** (shake animates toward
      an offset that starts at 0; hover is never detected) (`AnimationsUiTest`).
- [ ] **0.67 High — Bank logins can't be saved on Linux/POSIX.** `setRestrictedPermissions()` strips
      the owner's execute bit from the credentials directory, so no credential file can be created
      (`SecureCredentialStoreBackendsTest`).
- [ ] **0.68 Med — On Windows a login saved by the encrypted-file fallback can't be read back.**
      `retrieveWithDpapi` returns null for the binary file instead of falling back
      (`SecureCredentialStoreBackendsTest`).
- [ ] **0.69 Low — Flaky tests.** `AppViewModelTest` and `VaultViewModelAutoLockTest` sometimes fail
      with "Dispatchers.Main is used concurrently with setting it" (a coroutine leaking from an
      earlier test); `AccountRepositoryTest` races `AccountRepositoryImpl`'s init refresh on
      `Dispatchers.IO`; `TransactionsViewModelTest` has an `@Ignore("Timing issue")` test.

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

- [ ] **2.1 High — Custom report date ranges.** Today the only periods are 1M, 3M, 6M, 1Y and
      All, so you can't run "last calendar year" for taxes. Cheap to add, and 2.4–2.6 build on it.
- [ ] **2.2 High — Cash-flow forecasting.** Project account balances forward from scheduled
      transactions and confirmed subscriptions ("you go negative on the 14th"). The data is
      already captured.
- [ ] **2.3 High — Loan and mortgage accounts.** There's no liability account type, so a mortgage
      or car loan can't count against net worth. Needs a new account type, an amortization
      schedule, the principal/interest split, and payoff projections. Large job.
- [ ] **2.4 Med — Tax summary.** Mark categories as tax-related, then show an annual summary and
      export it. Needs 2.1.
- [ ] **2.5 Med — Report export (CSV first, PDF later).** For the spending, income/expense and
      net-worth reports. CSV is cheap. PDF takes much more work for little extra benefit.
- [ ] **2.6 Med — Year-over-year comparison.**
- [ ] **2.7 Low — More drill-down.** Drill into Income vs Expenses (most useful of these),
      clickable legend entries, compare two categories.
- [ ] **2.8 Low — Dashboard and Budget screen visuals.** Mini-charts in widgets, a goals tile, a
      subscriptions card, better budget charts.

## 3. Investments

- [ ] **3.1 High — Record sales.** There's no sell action today, only editing or deleting lots. A
      sale should take shares from lots (FIFO by default, or choose specific lots), record the
      proceeds, and keep the sold lots with their sale date and price. You can't track
      investments properly without it, and 3.2 depends on it.
- [ ] **3.2 High — Realized capital-gains report.** Short-term vs. long-term gain or loss per sale,
      by tax year. Needs 3.1. This is the most important tax report for anyone with a brokerage
      account.
- [ ] **3.3 Med — Import brokerage statements** (OFX `INVSTMTRS`: buys, sells, dividends).
      Removes hand-entry of trades. Large job; do it after 3.1.
- [ ] **3.4 Low — Rebalancing suggestions** against a target allocation. The allocation view
      already shows the drift.

## 4. Budgets, goals and subscriptions

- [ ] **4.1 Med — Budget rollover.** Carry unspent or overspent amounts into the next month
      (envelope style). Best fit for irregular expenses; annual budgets can come later.
- [ ] **4.2 Med — Alerts:** bills coming due, budget overspend, low balance, subscription price
      increases. They only show while the app is open, so make them a list on the dashboard
      rather than OS notifications.
- [ ] **4.3 Low — Projected goal completion date** from the trailing 3-month contribution rate.
- [ ] **4.4 Low — "Possible" subscriptions tier** for near-misses (two charges, or a cadence just
      outside ±25%). Manual add already covers a missed subscription.
- [ ] **4.5 Low — Use merchant/MCC data to boost subscription detection confidence.**

## 5. Transactions, import and search

- [ ] **5.1 Med — Auto-categorize existing transactions in bulk** with the category predictor.
      Today it only suggests during import, so old history stays uncategorized.
- [ ] **5.2 Med — Multi-currency: decide.** `Account.currency` exists but there are no exchange
      rates, so net worth adds EUR to USD as if they were the same. If you have no foreign
      accounts, hide the field (cheap). Otherwise add manual rates and convert to a base currency.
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
- Net worth adds different currencies without conversion (until 5.2).

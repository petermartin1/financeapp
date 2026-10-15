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

`[x]` = done (2026-10-15); left in place so the numbering stays stable.

Workflow: fix bugs TDD-style. Write the failing regression test first, then the minimal fix.

## Suggested next five

1. 1.1 Verify the Chase CSV sign
2. 1.5 Fill in the security contact email
3. 2.1 Custom report date ranges
4. 2.2 Cash-flow forecasting
5. 3.1 Record sales, then 3.2 the capital-gains report

---

## 1. Bugs and small fixes

- [ ] **1.1 High — Verify the Chase CSV preset's amount sign.** `invertAmount` was never checked
      against a real Chase export (left open from C6). If it's wrong, every imported Chase
      transaction has the wrong sign. It takes one sample file to check.
- [x] **1.2 High — The spending list stops at the top 10.** `take(10)` cuts the list, but the pie
      draws every slice. Categories ranked below 10 have no row to click, and their selection
      highlight is invisible (`ReportsScreen.kt`). It's a one-line cause, and it hides spending.
- [x] **1.3 Med — Past-deadline goals say "need $X/mo".** The amount (the full remainder) is right
      but "/mo" is wrong (`GoalsScreen.kt`). Trivial fix for a misleading label.
- [x] **1.4 Med — Goals linked to a closed account.** The editor shows "(deleted account)" and the
      card says "Needs an account — edit to relink" even though the goal is still linked
      (`GoalsScreen.kt`). Decide how closed accounts should behave (probably show the name with
      "(closed)"), then fix the wording.
- [ ] **1.5 Med — Fill in the security contact email.** `SECURITY.md` still says
      "[Add contact email]". Matters because the repo is public and invites reports.
- [x] **1.6 Low — The drill-down header counts split lines as transactions.** Count distinct
      transaction ids, or say "items" (`ReportsScreen.kt` `DrillDownHeader`).
- [x] **1.7 Low — Latent stale closure in `PieChart`.** Add `onSliceClick` to the `pointerInput`
      keys, or use `rememberUpdatedState` (`PieChart.kt`). There's no visible bug today, but it's a
      one-line fix.
- [x] **1.8 Low — Test gap.** Cover the null-payee/null-category join and the id-DESC tie-breaker
      in `getTransactionsWithDetailsByDateRange`.
- [x] **1.9 Low — The import preview doesn't list QIF split lines** (left open from M20). Splits
      import correctly; you just can't preview them.
- [x] **1.10 Low — `SecurityAuditLogger` keeps events in memory only.** Errors already go to
      `CrashLog`. Simplest option: delete the `TODO: persist` comment. Only write audit events to
      disk if you actually want to review them.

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

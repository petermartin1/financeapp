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
4. Small follow-ups: 2.7 category comparison, 3.6/3.7 remaining items
5. 4.1 Budget rollover, 4.2 Alerts

---

## 0. Audit findings (2026-12-06)

Paths are under `shared/src/commonMain/kotlin/com/financeapp/` unless noted. Line numbers are as of
commit 7769afd. Fix each one with a failing regression test first.

### Wrong money or misleading numbers


### Data integrity and broken flows




### Security, backup and export


### Found by the 2026-12 coverage tests

Each one has a failing regression test checked in under `@Ignore("BUG NEW: …")`; the test file is named.

- [ ] **0.72 Low — Flaky UI test.** `PerformanceTabContentUiTest.whenTheSummaryCannotLoadCreateSnapshotRecoversTheTab`
      failed once in a full run on 2026-12-14 with `IndexOutOfBoundsException: Index 3, size 3` inside
      LazyColumn measuring (the list shrank between key lookup and compose), then passed 4/4 alone and in
      the next full run. Likely the tab's item list changes while a frame is measuring; find the race.
      Also `InvestmentScreenUiTest` (a different test each time, e.g. `noHoldingsShowsTheEmptyState`,
      `lotsCanBeAddedFromTheEditDialog`) hit its 30 s `waitUntil` timeout in 2 full runs and 2 of 3
      runs alone on 2026-12-14 while the machine was loaded (load average ~9); 6/6 runs passed (base and
      branch alike) once the load dropped. Look for a wait that depends on wall-clock speed.


## 1. Bugs and small fixes

- [x] **1.1 High — The Chase CSV preset probably flips every amount.** Replaced: CSV presets are
      gone. A CSV is mapped from its own header row (a column dropdown per field, with an example
      value), with a live preview, a "Flip signs" switch and the hint that purchases should be
      negative. The mapping is saved per account and header row in the encrypted database
      (`CsvLayouts`), reused next time, and offered (to confirm) for another account with the same
      headers. Chase's names are only a suggestion and it is never inverted by default; regression
      test with Chase's header and rows in `CsvMappingTest`.

## 2. Reports and planning

- [ ] **2.5 Low — PDF export of reports.** CSV export is done (Export CSV in the Reports top bar for
      spending, income/expense and net worth; the tax summary has its own). PDF takes much more work for
      little extra benefit.
- [ ] **2.7 Low — More drill-down (remaining).** Done: Income vs Expenses drill-down from a month row
      or a tap on that month's bars in the chart (the chart shades the open month and scrolls its lines
      into view; a line opens the edit dialog), and clicking a chart legend entry hides/shows its series.
      Not done: comparing two categories side by side.
- [x] **2.9 Low — Loan follow-ups (after 2.3).** Done: an escrow part of the payment (charged to
      "Loan Escrow"), a scheduled loan payment that splits itself by the amortization when entered,
      dated adjustable-rate (ARM) changes with an optional new payment, and OFX export of loans as
      CREDITLINE (OFX 1.02 has no loan statement).

## 3. Investments

- [ ] **3.6 Low — Capital-gains report follow-ups (after 3.2).** Reports > Capital Gains
      lists each lot sale by tax year with wash-sale adjustments (code W, same symbol bought within
      30 days in any account), its Form 8949 box (A/B/D/E from a per-sale "basis reported" flag,
      off by default), and CSV and TXF v042 exports. A held replacement lot shows its adjusted
      basis, the adjustment and the carried-over holding period in Manage Lots, and holding cost and
      gain everywhere (Lots totals, the Investments list, portfolio totals, Performance and new
      snapshots; older snapshots keep the cost they recorded) use that adjusted basis. Not done: the
      covered flag is per sale, not set on the lot or read from an imported 1099-B; boxes C/F (no
      1099-B); IRA repurchases (loss permanently disallowed) and "substantially identical" beyond
      the same symbol.
- [ ] **3.7 Low — Brokerage import follow-ups (after 3.3).** Done: bank sync (OFX Direct Connect)
      of an investment connection now runs the same `INVSTMTRS` import as Import > OFX/QFX; OFX `SPLIT`
      (lot shares scaled, cost kept, cash in lieu sold as the fraction), `RETOFCAP` (lot cost lowered by
      shares, cash credited as a transfer), `TRANSFER` in/out (lot added at AVGCOSTBASIS x units and
      DTPURCHASE / oldest lots removed, no sale), `INVEXPENSE`/`MARGININTEREST` (cash out, whatever
      sign TOTAL has) and `JRNLFUND`/`JRNLSEC` (a zero-amount, amount-locked "JOURNAL" register row;
      sub-accounts aren't modelled, so no cash or shares change) are applied; QIF `!Type:Invst` imports
      (Buy, Sell, Div, IntInc, CGLong/CGShort/CGMid, MiscInc, Reinv* incl. ReinvMd, ShrsIn/ShrsOut,
      StkSplit as Q/10, RtrnCap, XIn/XOut, ContribX/WithdrwX, Cash, MiscExp, MargInt, and the X variants'
      offsetting cash) with tickers from `!Type:Security`. Imported sales stay FIFO: OFX has no lot
      identifiers (`SELLTYPE` is only SELL/SELLSHORT), so there is nothing to select lots from. Fixed:
      `BUYOPT`/`SELLOPT` were read as share buys/sells; they are now skipped. Not done (counted as
      skipped and listed): options (`BUYOPT`/`SELLOPT`/`CLOSUREOPT`, QIF Grant/Vest/Exercise/Expire,
      which are employee stock options), and short sales (OFX `SELLTYPE` SELLSHORT / `BUYTYPE`
      BUYTOCOVER, QIF ShtSell/CvrShrt), since a holding can't go below zero shares. Still refused
      (listed) rather than booked: a return of capital above a lot's cost (the excess is a capital gain
      with no shares sold, which the sales model can't hold) and cash in lieu that doesn't match the
      file's post-split share count.
- [x] **3.8 Low — Rebalancing follow-ups (after 3.4).** Done: Investments &gt; Allocation stores a
      target % per symbol, counts the investment accounts' uninvested cash (register balance) as a
      "Cash" row that takes its own target (no target = invest it all), and holds trades under a
      stored minimum-trade amount (the cash row shows the change after the trades actually made).
      Targets can instead be set by asset class (Stocks/Bonds/Cash/Other; each symbol defaults to
      Stocks and can be reassigned; uninvested cash is in Cash): drift and trades per class, each
      class's trade split across its holdings in proportion to current value (largest remainder to
      the cent; a class with no holdings leaves its buy in cash).

## 4. Budgets, goals and subscriptions

- [x] **4.6 Low — Annual budgets.** Done: "Copy last month's budgets" (amounts and rollover
      flags, never overwriting budgets already set; says how many were copied or that there was
      nothing to copy). A category can have a yearly amount instead of monthly budgets (not both
      in one year); the Budget screen and dashboard budget tile show spent year to date against
      the annual amount, the monthly pace (a twelfth) and an even pace by day. An annual budget
      is alerted as overspent once spending this year passes the annual amount (running ahead
      of pace is shown, not alerted). Budget CSV export gains a Period column.
- [x] **4.7 Low — Alert settings.** Done: per-account low-balance thresholds (Settings > Alert
      settings, default $100) and Snooze 7d / Dismiss on each dashboard alert, stored in the
      encrypted database, plus how many days ahead bills coming due are shown (1–60, default 7).

## 5. Transactions, import and search

- [ ] **5.1 Low — Attachment follow-ups** (after 5.5). The register now shows a paperclip on rows
      with attachments, and images (png/jpg/gif/bmp/webp) preview in the app. Not done: in-app PDF
      preview (needs a PDF renderer dependency; a PDF is still saved out as a copy to view) and drag
      and drop onto the dialog.

## 6. Security

- [ ] **6.1 Low — Touch ID / Windows Hello unlock.** Saves typing the master password on every
      launch, but it needs native code on each OS, and the key still has to come from somewhere
      (a keystore-wrapped copy weakens the password-only design). `BiometricAuth.desktop.kt` is a
      stub.

## 7. Quality, polish and docs

- [x] **7.4 Low — User guide.** Done: `docs/USER_GUIDE.md`, linked from the README. Update it when a user-visible feature changes.
- [x] **7.5 Low — UI polish.** Done: user-facing errors go through `ErrorMessages.describe`
      (what happened plus a suggested fix; no raw exception text, SQL or paths). Typography audit
      found no hard-coded font sizes outside the theme and chart axis labels. A broader
      per-screen spacing pass is not done; raise specific screens as separate items.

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

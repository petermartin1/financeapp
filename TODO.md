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

1. 7.7 to 7.10, found by the random-sequence tests (7.6), once Peter has decided on them
2. 5.7 check the category guesses against real data
3. 3.6 remaining: covered flag per lot or from a 1099-B, boxes C/F, "substantially identical"
4. 3.7 remaining: options, short sales, chosen-lot sales (see the item)
5. 5.1 drag and drop onto the attachment dialog (no new dependency)

---

## 0. Audit findings (2026-12-06)

Paths are under `shared/src/commonMain/kotlin/com/financeapp/` unless noted. Line numbers are as of
commit 7769afd. Fix each one with a failing regression test first.

Nothing open (0.73 and 0.74 closed on 2026-12-18). The 2026-12-26 whole-app review (112 findings, nits
included) is fixed; what it left open is in 1.11 and 5.9.

## 1. Bugs and small fixes

- [ ] **1.11 Low — Loan forecast follow-up (2026-12-26 review).** The forecast uses one amount per loan
      schedule, so a rate change inside the forecast window shows only once the schedule reaches it.

## 2. Reports and planning

- [ ] **2.5 Low — PDF export of reports.** CSV export is done (Export CSV in the Reports top bar for
      spending, income/expense and net worth; the tax summary has its own). PDF takes much more work for
      little extra benefit. Deferred by Peter on 2026-12-14 (no PDF library for now).

## 3. Investments

- [ ] **3.6 Low — Capital-gains report follow-ups (after 3.2).** Reports > Capital Gains
      lists each lot sale by tax year with wash-sale adjustments (code W, same symbol bought within
      30 days in any account), its Form 8949 box (A/B/D/E from a per-sale "basis reported" flag,
      off by default), and CSV and TXF v042 exports. A held replacement lot shows its adjusted
      basis, the adjustment and the carried-over holding period in Manage Lots, and holding cost and
      gain everywhere (Lots totals, the Investments list, portfolio totals, Performance and new
      snapshots; older snapshots keep the cost they recorded) use that adjusted basis. Investment
      accounts can be marked "Tax-advantaged (IRA/401k)" (add or Edit dialog): a taxable loss bought
      back in one within 30 days is code W but disallowed for good (no basis or holding period
      carried over; shown on the row, in the summary and a CSV "Permanently disallowed" column), and
      sales inside one are left out of the report (counted in a note) and never make a wash sale.
      Not done: the covered flag is per sale, not set on the lot or read from an imported 1099-B;
      boxes C/F (no 1099-B); "substantially identical" beyond the same symbol.
- [ ] **3.7 Low — Brokerage import follow-ups (after 3.3).** Done: OFX `SPLIT`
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

## 4. Budgets, goals and subscriptions

Nothing open.

## 5. Transactions, import and search

- [ ] **5.1 Low — Attachment follow-ups** (after 5.5). The register now shows a paperclip on rows
      with attachments, and images (png/jpg/gif/bmp/webp) preview in the app. Not done: in-app PDF
      preview (needs a PDF renderer dependency; a PDF is still saved out as a copy to view) and drag
      and drop onto the dialog. Deferred by Peter on 2026-12-14 (no PDF library for now).
- [ ] **5.9 Low — Import follow-ups (2026-12-26 review).** OFX and brokerage rows always import as
      uncleared.
- [ ] **5.7 Low — Category guess follow-ups.** `NewPayeeAccuracyTest` measures guesses for new
      payees (precision 1.00 without an MCC, 0.97 with one, on 94 sample merchants). Left: a few MCCs
      are too generic for the bundled table (6300 is only "Insurance", so GEICO isn't Auto Insurance;
      5734 "software" makes TurboTax Electronics), and a brand keyword only refines an MCC within the
      same parent category. Local merchants with no telling word ("UWAJIMAYA") get no guess, by design.
      Not yet checked against real data; if guesses look wrong, add the bank strings to the benchmark.

## 6. Security

Nothing open (6.1 Touch ID moved to "Decided against" on 2026-12-14).

## 7. Quality, polish and docs

- [ ] **7.6 High — Random-sequence tests.** Built 2026-12-27 (`RandomSequenceTest` and its helpers in
      `shared/src/desktopTest/.../randomized/`); stays open until Peter has decided on the findings below.
      The normal suite runs 20 fixed sequences of 60 steps. New ones:
      `./gradlew :shared:desktopTest --rerun -PrandomRuns=500 --tests '*RandomSequenceTest'`; replay one with
      `-PrandomSeed=<seed>`. Open findings are steered around through `KnownIssue`, and each reachable one has a
      skipped test in `RandomFindingsTest`.
- [ ] **7.7 High — Deleting one row of a multi-row import line blocks later imports.** A reinvested dividend
      (income row deleted) or a QIF split with a transfer (first part deleted): any later file that lists the
      line again fails with a database error, and none of its new rows come in.
- [ ] **7.8 High — Deleting an imported trade's cash row, then importing the file again, applies the trade twice.**
      The shares stay when the row is deleted, and the next import adds them again.
- [ ] **7.9 Medium — A refused brokerage sale is applied by a second import of the same file** when a later
      split in the file has raised the share count. It takes post-split shares for a pre-split sale.
- [ ] **7.10 Medium — Undoing a sale entered before an earlier-dated split was imported** gives back the
      pre-split number of shares.
- [ ] **7.11 Low — Undoing a sale after the holding's symbol changed** puts the shares in a new holding under the
      old symbol. No screen changes a symbol today, so this can't be reached yet.

---

## Decided against (kept so they aren't re-proposed)

- **M14, closing the DB when locked:** won't fix (recommended 2026-09-27; confirm). It only
  helps against same-user malware while the app is locked, which could capture the password at the
  next unlock anyway. Also, the JVM can't reliably wipe the key from memory.
- **Plaid bank sync:** sends your data through a third party and needs a paid server-side key,
  which conflicts with the local-first privacy design. Stay on file import.
- **OFX Direct Connect (the Connections screen, removed 2026-12-26):** neither supported bank offers it
  any more: ofx.fidelity.com no longer exists, and Alliant's OFX address answers with an HTTP 403 page.
  It could never sync anyway, because accounts couldn't be linked.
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

- **6.1 Touch ID / Windows Hello unlock (decided 2026-12-14):** it needs native code on each OS
  and a keystore- or Keychain-held copy of the database key, so the master password would no longer
  be the only way in. Keep the password-only design; `BiometricAuth.desktop.kt` stays a stub.

## Known limitations (accepted)

- L23: prices are stored in whole cents, so sub-cent NAV precision is lost. The error is under half
  a cent per share; fixing it would mean migrating every stored price.
- Prices saved from a foreign-currency quote before 2026-12-26 stay wrong until a price is entered by hand.
- An unrelated debit of exactly the loan payment's amount, in the same account within 5 days of the due
  date, can be taken for the loan payment.
- Wash-sale matching across a stock split needs the imported "Split" register row; a split entered by
  editing lots isn't seen.
- Full backups (`.fabackup`) don't include `preferences.properties`.
- Single currency (decided in 5.2, 2026-12): every account is USD. `Account.currency` is not
  editable in the UI (new accounts are always USD), and there are no exchange rates, so totals
  never mix currencies. The one way a foreign amount could get in, an OFX statement whose
  `CURDEF` differs from the account's currency, is refused, so EUR is
  never stored or summed as USD. Real multi-currency (manual rates, a base currency, converted
  net worth and reports) is not planned; re-open only if a foreign account is actually needed.

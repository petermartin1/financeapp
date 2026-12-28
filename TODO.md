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

1. 5.7 check the category guesses against real data
2. Try the 2026-12-27/28 work in the real app: watched folder, a real drag onto the attachments area, Identical Symbols
3. 3.6 remaining: covered flag from an imported 1099-B (needs a sample file)

---

## 0. Audit findings (2026-12-06)

Paths are under `shared/src/commonMain/kotlin/com/financeapp/` unless noted. Line numbers are as of
commit 7769afd. Fix each one with a failing regression test first.

Nothing open (0.73 and 0.74 closed on 2026-12-18). The 2026-12-26 whole-app review (112 findings, nits
included) is fixed.

## 1. Bugs and small fixes

Nothing open.

## 2. Reports and planning

- [ ] **2.5 Low — PDF export of reports.** CSV export is done (Export CSV in the Reports top bar for
      spending, income/expense and net worth; the tax summary has its own). PDF takes much more work for
      little extra benefit. Deferred by Peter on 2026-12-14 (no PDF library for now).

## 3. Investments

- [ ] **3.6 Low — Import Form 1099-B (rest of the capital-gains follow-ups).** Done: covered flag per
      lot (Manage Lots; sales start with it, per-sale override), Form 8949 boxes C/F ("No Form 1099-B"
      per sale; TXF 712/714), and symbols the user declares substantially identical for wash sales
      (Identical Symbols on the report; all accounts and years, matched share for share). Not done:
      reading covered/not covered from an imported 1099-B (no sample file to build against). The TXF
      export hasn't been tried in real tax software.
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
      which are employee stock options; Peter chose on 2026-12-14 to leave them skipped), and short
      positions transferred between brokers (the file lacks the sale proceeds). Done 2026-12-28: short
      sales and covers (`ShortSale`/`OtherGain` tables, oldest first, undo, what is owed off net worth,
      Capital Gains rows with notes for the tax rules not applied: also held, wash sales, late
      December) and returns of capital above a lot's cost, booked as a gain. Not handled: payments in
      lieu of dividends on shorts open 45 days or less. Still refused (listed): cash in lieu that
      doesn't match the file's post-split share count, and a return of capital above a cost of $0 or
      one raised by a wash sale.

## 4. Budgets, goals and subscriptions

Nothing open.

## 5. Transactions, import and search

- [ ] **5.1 Low — Attachment follow-ups** (after 5.5). The register now shows a paperclip on rows
      with attachments, images (png/jpg/gif/bmp/webp) preview in the app, and files can be dragged onto
      the Edit Transaction dialog's Attachments area (a real drag from Finder hasn't been tried yet).
      Not done: in-app PDF preview (needs a PDF renderer dependency; a PDF is still saved out as a copy
      to view). Deferred by Peter on 2026-12-14 (no PDF library for now).
- [ ] **5.7 Low — Category guess follow-ups.** `NewPayeeAccuracyTest` measures guesses for new payees (precision
      1.00 with and without an MCC, on 94 sample merchants). Local merchants with no telling word ("UWAJIMAYA")
      get no guess, by design. Not yet checked against real data: `CategoryGuessCheckTest` does it from a
      Transactions CSV export (steps in `docs/COMMANDS.md`; Peter runs it). If guesses look wrong, add the bank
      strings to the benchmark.

## 6. Security

Nothing open (6.1 Touch ID moved to "Decided against" on 2026-12-14).

## 7. Quality, polish and docs

Nothing open.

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

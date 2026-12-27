# FinanceApp User Guide

A short tour of what the app does and where to find it. Navigation is the rail on the left: Dashboard, Accounts, Budget, Reports, Scheduled, Subscriptions, Goals, Templates, Categories, Payees, Tags, Investments, Import, Backup and Settings. The magnifier at the top of the rail opens a global transaction search.

## 1. First launch: master password and recovery key

1. On first launch you create a **master password**. It needs at least 12 characters (or a 4-word passphrase); the form tells you if it is too weak. It seals your encrypted database, and there is no way to read your data without it.
2. The app then shows a **recovery key** exactly once. Copy it (the app clears it from the clipboard after a minute) and store it somewhere safe and separate (a password manager or paper). You must tick "I've saved my recovery key" to continue.
3. On every later launch you enter the master password to unlock. If you forget it, choose **Forgot password?**, enter the recovery key and pick a new master password.

If you lose both the password and the recovery key, the data cannot be recovered. See [SECURITY.md](../SECURITY.md) for the design and its limits. Also consider turning on full-disk encryption (FileVault or BitLocker).

## 2. First-run onboarding

With an empty database a short welcome screen asks you to add your first account (with its current balance as the opening balance), then offers to import its past transactions from a file. Both steps can be skipped; Accounts and Import are always available later.

## 3. Accounts

Accounts are Checking, Savings, Credit Card, Investment, Cash and Loan / Mortgage. Add one from the Accounts screen with a name, type and opening balance. Enter money owed (a credit card balance, an overdraft) as a negative amount. **Edit** (the pencil on an account) renames it. Deleting an account first lists what goes with it: its transactions, holdings, purchase lots, recorded sales, schedules and bank links.

**Tax-advantaged accounts:** tick **Tax-advantaged (IRA/401k)** when adding an Investment account, or later in its **Edit** dialog, for an IRA, 401(k) or similar account. It is off by default. Sales in such an account aren't taxable, so the Capital Gains report leaves them out, and a loss sold in a taxable account and bought back in it within 30 days is disallowed for good (see Capital Gains under Reports).

**Loans:** a Loan account's opening balance is the principal you still owe. Open its **Loan details** to enter the interest rate and the monthly payment (or the months left, which calculates the payment) plus the payment day. The dialog then shows the next payment split into interest and principal, the payoff date, interest remaining and the full amortization schedule. Months left replaces the payment, so typing in one clears the other. Try an "extra principal each month" amount to see the payoff date and interest saved. **Record payment** posts a payment from a checking or savings account. Deleting either side of a loan payment also deletes its interest and escrow entries, and changing its date moves them.

Add an **escrow** amount with the terms (property tax and insurance paid with the payment): it is added to each payment, charged to the "Loan Escrow" expense category and doesn't reduce what you owe. For an adjustable-rate loan, add each **rate change** with the date it starts (YYYY-MM-DD), the new rate and, optionally, the new payment (blank keeps the current one); payments dated on or after that date use it, and the schedule and payoff date update. **Schedule monthly payment** creates a monthly entry in Scheduled from the chosen account, starting at the next payment day after today. Each time it is entered it splits itself by the amortization on its own date (interest on what was owed then, at the rate then, the rest to principal, plus escrow), and it stops by itself once the loan is paid off. Don't also use Record payment for a month the schedule enters, or that month is paid twice. If you import the bank's debit first, **Enter Due** turns it into the loan payment (same account, exactly the payment amount, within 5 days) and splits it into interest and principal instead of adding a second one. The schedule follows changes to the payment, escrow, payment day and rate.

## 4. Importing transactions

Open **Import**, pick the account, then choose a file. Supported formats:

- **OFX / QFX** (the standard bank export, including brokerage statements)
- **QIF**
- **CSV** from any bank, mapped from the file's own column names (see below)

You can also **drag a file onto the window** from anywhere in the app. It opens Import with that file already previewed.

**Watched folder:** in **Settings > Watched folder**, choose the folder your bank downloads land in, such as Downloads. While the app is open and unlocked it checks that folder every few seconds, and when it is unlocked it catches up on what arrived meanwhile. A new OFX, QFX, QIF or CSV file shows a notice at the top of the window:

- **Import** opens the usual preview. Nothing is saved until you import it there. The account is filled in when the app recognizes the file: by the account number in an OFX or QFX file, or by a name such as `Chase1234_Activity20260131.csv` that you have imported before. Otherwise you choose the account.
- **Ignore** stops offering that file.

Files already in the folder when you choose it aren't offered, and subfolders aren't checked. The app goes by a file's contents, not its name: a renamed copy of an imported or ignored file isn't offered again, and a new download that reuses an old name is. A file you cancel, or whose import fails, is offered again. So is one with rows that couldn't be applied, or with accounts you haven't imported yet; choose **Ignore** when you are done with it. The app never moves, renames or deletes your files. On a Mac, the system may ask you to let the app open the folder. The folder and the list of files are kept in the encrypted database.

You always get a preview before anything is saved. Rows that can't be read are counted and skipped, including amounts with letters that aren't a currency ("5.00 DR"). Duplicates (by the file's own transaction IDs) are skipped, so re-importing an overlapping statement is safe. If a line was stored as several rows (a split with a transfer, a reinvested dividend) and you deleted some of them, they stay deleted. Imported rows are categorized from your past choices, and you can review how payee names map before importing (**Skip** keeps the bank's name, and uses that payee's default category if you already have the payee). When it finishes you get a summary of imported rows, duplicates skipped and any that were matched to scheduled entries.

**Category guesses:** a payee you have categorized before gets its category from that history. For a payee the app hasn't seen, it guesses from, in order: your own history for a merchant whose name it fully recognises, the card network's merchant category code (when the file has one), merchants in your history whose names share a telling word, and a built-in list of common merchants and words such as "pizza", "pharmacy" or "parking". Only a confident guess for a name it fully recognises is applied by itself. Any other guess is pre-filled in the payee review for you to confirm, with the reason shown ("Merchant category code 5812 is usually Restaurants"). If nothing tells it the category, it leaves the row uncategorized rather than guess. City and state names, store numbers and words like "POS" or "PURCHASE" are ignored. The categories you choose teach it for next time. To get suggestions for older, uncategorized transactions, use **Auto-categorize** on the Categories screen: it shows each suggestion with its reason, and nothing changes until you apply them.

**Cleared marks:** rows from an OFX or QFX download import as cleared, because the bank or broker has already posted them. They still wait for you to reconcile them. QIF files carry their own marks: cleared and reconciled bank rows import as cleared and reconciled, and brokerage rows with either mark import as cleared. CSV rows import as uncleared, since a CSV file doesn't say.

**QIF transfers:** a QIF row whose category is another account in brackets, such as `[Savings]`, imports as a transfer to that account (matched by name, ignoring capitals and spaces). If that account already has an unlinked entry for the opposite amount within 5 days (uncategorized or in a transfer category, not split), the two are linked; otherwise the other side is created in that account on the same date. A split line naming an account (`S[Savings]`) becomes its own transfer row, and the rest of the transaction keeps its other split lines, so the account's balance is unchanged. Importing the other account's own file later matches the side already there instead of adding it twice, and so does a transfer you entered by hand. Transfers are never counted as income or expense. The summary says how many transfers were matched and created. Transfers to an account that doesn't exist, whose name more than one account has, that is in another currency or that is the account you're importing into are left uncategorized, and the summary lists them, e.g. "3 transfers to unknown account 'Savings' left uncategorized".

**CSV files:** choose **CSV (choose columns)** and pick the file. For each field (Date, Description, Amount, and an optional Memo) pick the file's column from a list that shows each column's name and an example from the first row, such as "Amount — e.g. -42.17". If your bank uses separate columns for money out and money in, choose **Separate debit and credit columns** and pick both. The date format is detected from the dates in the file; change it if the preview shows the wrong dates.

The first rows are shown as they will import. **Purchases should show as negative.** If they don't, turn on **Flip signs**.

When the import finishes, the columns you chose are saved for that account and that set of column names. Next time a file with the same columns is imported into that account, they are filled in for you and you only check the preview. If the same columns were saved for a different account, that layout is offered ("Using the layout saved for ...") and you confirm it with **Use this layout** (or by changing anything) before importing. If your bank changes its columns, you choose them again; any column whose name matches the account's last layout, or a common name such as Date, Description, Payee, Amount, Debit, Credit or Memo, is filled in for you.

A file whose first row is data rather than column names can't be recognised: its columns are shown as "Column 1", "Column 2" and so on, you choose them every time, and that layout isn't saved.

Saved layouts are listed in **Settings > Saved CSV layouts**, where you can delete one. Deleting an account deletes its layouts. They are kept in the encrypted database.

**Brokerage OFX and QIF:** buys, sells, reinvested dividends, income, cash rows, expenses, margin interest, stock splits, returns of capital and shares transferred in or out update the account's holdings, lots and cash. The preview shows each row as "Buy 10 AAPL", "Dividend", "Split AAPL 2-for-1" and so on.

- A **split** multiplies the shares of the lots held before it and keeps their cost. Cash paid for a fractional share is recorded as a sale of that fraction.
- A **return of capital** lowers the cost of the lots held (by their shares) and is deposited to the cash, not counted as income.
- **Shares transferred in** become a lot at the cost basis and original purchase date the file gives. **Shares transferred out** leave the oldest lots first and are not a sale.
- An imported **sale** sells the oldest lots first (FIFO): brokerage files don't say which lots were sold. To sell specific lots, enter the sale by hand with Sell Shares instead.
- **Investment expenses** and **margin interest** are taken from the cash.
- A **journal** row (cash or shares moved between the cash, margin and short sub-accounts of the same account) appears in the register with no amount and changes nothing: the app keeps one cash balance and one holding per security for the account.
- Splits, share transfers and journals appear in the register with no amount. Deleting or re-dating one of these rows changes only the register: the shares stay as they are, and the app still knows about the split.
- Rows that can't be applied are listed and skipped, for example a sale or split of shares you haven't entered, or a return of capital larger than their cost. Import the file again once the earlier history is entered and they apply. A return of capital dated before a sale or shares moved out that are already recorded is also refused, because part of it belongs to those shares: lower the cost of the lots by hand. A split dated on or before a sale that is already recorded is refused too, because that sale's shares were counted after the split: undo the later sales in Manage Lots, import the split, then import or enter the sales again. Purchases dated before a split that has already been applied come in at their share count after the split, at the same cost. The exception is a sale or shares moved out dated before a split that has already been applied: the message gives the share count after the split to enter by hand.
- Deleting a trade's row from the register removes only its cash. The shares stay, and importing the file again doesn't add them twice. To start over, delete the holding as well, then import again.
- A **Quicken QIF** export of an investment account (`!Type:Invst`) imports the same way. Securities get the ticker from the file's security list, or keep their name when it has none (a long name is shortened to a symbol ending in `~` and a code). An account with both bank and brokerage rows imports both, after the payee review. Actions that move cash from or to another account (BuyX, SellX, DivX, XIn, XOut and so on) also add that transfer to the cash. ContribX and WithdrwX (retirement account contributions and withdrawals) add or take the cash once. Mid-term gains (CGMid, ReinvMd) are filed as long-term gains.
- Options (including employee stock options: Grant, Vest, Exercise, Expire), short sales and buys to cover aren't imported and are counted as skipped.

## 5. The register

Open an account to see its transactions.

- **Add / edit:** the + button (Ctrl+N) adds an Expense, Income or Transfer. A transfer creates the matching entry in the other account. Fields: amount, payee (with suggestions), category, memo, date, tags and a Cleared checkbox.
- **Changing an amount:** the Edit Transaction dialog lets you change the amount (it stays an expense or a deposit; delete and re-add to switch). The transaction keeps its place, attachments, tags and import match. If it is reconciled, the app asks first and then marks it cleared but not reconciled, so your next reconcile picks up the difference. On a transfer, the other account's side changes to the matching amount in the same save, with the same reconciled check for that side. On a split transaction, the split lines show the difference as unassigned and Save stays off until they add up to the new total. The cash side of an investment trade (Buy, Sell, split, return of capital, shares in or out, or a reinvested dividend) is locked, because its lots and sales set that amount; change the trade in Investments instead. A transfer whose other side is split is changed from that other account.
- **Splits:** in the Add dialog, turn on the split option to divide one expense or income across several categories. The lines must add up to the total, and the dialog tells you if they don't.
- **Search and filters:** the search box filters the open register. The filter sheet narrows by cleared status, category, amount range and dates. Search also finds the categories of split lines and the bank's original text, and amounts can be typed with commas. Use **Save search** to name the current filter and bring it back later from "Saved searches". The rail's magnifier searches all accounts by payee, memo, category, account or amount.
- **Bulk actions:** select several transactions to categorize, tag, mark uncleared or delete them together. Categorize leaves split transactions as they are and says how many. Deleting warns you when a transaction, or the other side of a transfer, is reconciled. The Delete key (the "delete" key on a Mac too) deletes the selected rows after asking.
- **Attachments:** in the Edit Transaction dialog, **Attach file** stores a receipt or statement (up to 10 MB each) inside the encrypted database, so it is included in backups. Images (PNG, JPEG, GIF, BMP, WebP) can be viewed in the app with the eye (Preview) button; other files, such as PDFs, are saved out as a copy to view. A paperclip in the register marks transactions that have attachments.
- **Reconcile:** from the register's menu choose **Reconcile**. Enter the statement date and ending balance (balance owed for a credit card), tick the transactions that appear on the statement, and finish when the difference reaches zero. If the account changed while you were ticking, the app says so and reloads the list with your ticks kept. Reconciled transactions are marked, and editing one asks you to confirm because it changes your reconciled balance.

## 6. Budgets

On **Budget**, add a monthly amount for a category. Each budget shows the amount budgeted, spent and remaining, a progress bar and a marker for how much of the month has passed. Turn on **Roll over to next month** for a budget and any unspent amount (or overspend) carries into the next month, shown as "Carried over". The pencil on a budget changes its amount and keeps its rollover.

**Credit Card Payment** is a transfer category, so paying a card isn't counted as spending on top of its purchases and doesn't use up a Debt Payments budget. Deleting a category into another one moves its budgets there: amounts for the same period are added, except between a category and its own parent, whose budget already covers it.

To start a new month quickly, **Copy last month's budgets** copies the previous month's amounts and rollover settings into the month you are viewing. Categories already budgeted in that month are left as they are. A note then says how many budgets were copied, or that there was nothing to copy.

For spending that doesn't come every month (gifts, travel, car repairs), choose **Annual** when adding a budget and enter one amount for the year you are viewing. Annual budgets are listed under **Annual budgets** with what was spent from January 1 through the month you are viewing, the monthly pace (the annual amount divided by 12), and how much an even pace through the year would have spent by now, shown as a marker on the bar. A budget spending faster than that says "Ahead of pace by", and one past its amount says "Over budget by". A category can be budgeted by month or by the year, not both in the same year: delete one to use the other. Annual budgets don't roll over, and they aren't part of the monthly totals above them. The dashboard's budget tile shows them on their own line, and an alert appears once a category's spending for the year passes its annual amount.

## 7. Savings goals

On **Goals**, create a goal with a name, target amount, the account it tracks and an optional target date. Progress is that account's balance against the target. With a date, the goal shows whether you are on pace. Based on your recent contributions it also projects a completion date. Only money you add counts (not dividends, returned capital or trades), measured from your first contribution when that is recent. Completed goals can be archived.

## 8. Subscriptions

**Subscriptions** lists recurring charges the app detects from your payee history, with cadence, the next expected date and an estimated monthly total. Confirm or dismiss each one, or mark a payee as a subscription yourself. A confirmed one can still be dismissed, and **Show dismissed** lets you **Restore** one. A confirmed subscription can be tracked as a scheduled transaction, and the Forecast uses it.

## 9. Dashboard and alerts

The **Dashboard** shows net worth with a 12-month trend, accounts, recent transactions, monthly budget, spending, goals and subscriptions. **Customize** chooses which tiles appear. An alerts panel lists things that need attention: overdue or upcoming bills, accounts running low, overspent budgets and subscription price increases. Low-balance alerts open the account. Each alert can be **snoozed** for 7 days or **dismissed** until it next comes up (a bill's next due date, next month for budgets and balances, the next charge for a price increase). The low-balance level defaults to $100 and can be set per account under **Settings > Alert settings**, which also sets how many days ahead upcoming bills are shown (1 to 60 days, 7 by default).

## 10. Scheduled transactions and forecast

**Scheduled** holds recurring bills and income (daily, weekly, every 2 weeks, monthly or yearly, with an optional end date). **Enter Due** posts everything that has come due. When you import a bank file, a transaction that matches a scheduled one is merged with it instead of being entered twice, and the import summary lists each merge.

The **Forecast** tab projects each account's balance over the next 30, 60 or 90 days from your scheduled transactions and confirmed subscriptions. A scheduled loan payment follows the loan's rate changes, so a new payment shows from the date it starts.

## 11. Reports

**Reports** has tabs for Spending by Category, Income vs Expenses, Net Worth Trend, Tax Summary, Capital Gains, Year over Year and Compare Categories. Pick a period of 1, 3 or 6 months, 1 year, Last Year, All Time, or a Custom From/To range.

- **Spending by Category** subtracts refunds, so its total matches the expenses in Income vs Expenses. A category refunded more than it spent is listed last as a negative amount, with no slice in the pie.
- **Year over Year** compares the chosen period with the same dates a year earlier, by category.
- **Compare Categories** puts two or more categories side by side, month by month. Click **Add category** to pick each one (click a picked category's chip to remove it). You see each category's total and monthly average, a bar chart with one bar per category each month, and a row per month. A category includes its subcategories, a split purchase counts each split under its own category, and transfers are left out. Expense categories show what was spent less refunds; income categories show what was received. Your picks stay while the app is open.
- **Tax Summary** totals income and expenses in categories you've marked tax-related.
- **Capital Gains** lists realized gains from recorded sales by tax year, split into short- and long-term.
  - **Purchase date unknown:** a sale drawn from a lot whose purchase date is unknown is marked "Purchase date unknown: short- or long-term may be wrong", and a note at the top of the report counts such sales. Enter the real date in the holding's **Manage Lots**; if the sale used up the lot, undo the sale, enter the date, then record the sale again.
  - **Wash sales:** a loss is disallowed when you bought the same symbol within 30 days before or after the sale, in any of your accounts. The sale shows code W and the disallowed amount, and its gain or loss is adjusted. The disallowed loss is added to the cost of the shares you bought back, and their holding period includes the time you held the shares you sold. While you still hold those shares, their lot in **Manage Lots** shows the adjusted cost basis with a note giving the adjustment and where the holding period starts, and the lot's gain is measured from that adjusted basis. The holding's cost and gain on the Investments screen, the portfolio totals and Performance use the adjusted basis too (performance snapshots taken before the wash sale keep the cost they recorded). Shares left over from the same purchase, and shares sold on or before the loss sale's date, don't count as bought back.
  - **IRA/401k repurchases:** when a loss sold in a taxable account is bought back within 30 days in an account marked **Tax-advantaged (IRA/401k)**, the loss is still disallowed (code W), but for good: nothing is added to the cost of the shares in the IRA and their holding period doesn't change. The sale says "disallowed for good: bought back in a tax-advantaged account", the summary shows the total **Disallowed for good**, and the CSV has a **Permanently disallowed** column. On Form 8949 and in the TXF export the whole disallowed loss is reported with code W, as for any wash sale.
  - **Sales in IRA/401k accounts** aren't taxable, so they aren't listed and don't count in the totals; a note says how many were left out. A loss in such an account is never a wash sale.
  - **Form 8949 box:** each sale shows its box (A or D when the broker reported the cost basis to the IRS, B or E when it didn't). Sales start as **not reported** (B or E). Check your Form 1099-B and tick **Basis reported to the IRS** for sales it lists as covered.
  - **Export TXF** saves the sales as a TXF file (version 042) that tax software such as TurboTax can import. A TXF file holds one tax year, so pick Last Year or dates within one year first. **Export CSV** adds each sale's Form 8949 box, code and adjustment, with totals by box.
  - Check the report against your Form 1099-B. It treats only the same symbol as "substantially identical", knows an account is an IRA/401k only if you marked it **Tax-advantaged**, and doesn't know about shares you never entered.
- **Drill down:** on Income vs Expenses, click a month's row or its bars in the chart to list the transactions behind it. Click a legend entry to hide or show that series.
- **Export CSV** saves the report you are viewing as a CSV file.

## 12. Investments

On **Investments**, add holdings by hand (symbol, shares, total cost basis, acquisition date) or import a brokerage OFX file. The tabs are Holdings, Allocation and Performance. **Refresh Prices** fetches quotes from Yahoo Finance, the only feature that goes online. Quotes in another currency are refused, because the app keeps US dollars only: enter the price in dollars yourself. You can also set a price by hand with **Update Price**. A price you enter by hand sticks: the holding shows a **Manual price** label (on its row and on its detail screen), and Refresh Prices, including the automatic refresh, leaves that symbol alone in every account until you choose **Use quotes again** (in the holding's menu, or on its detail screen). That turns quotes back on for the symbol and fetches its price straight away; if you're offline it gets the price on the next refresh. Deleting the last holding of a symbol forgets its manual price, so if you buy it again it gets quotes.

- **Lots:** each holding is a set of purchase lots (**Manage Lots**). Edit a lot's shares (up to 8 decimals), cost basis and date, or add one. The cost can be $0, for a gift. Deleting a lot or holding asks first.
  - **Purchase date unknown:** a holding entered before lots existed becomes one lot the first time it is opened, but there is no record of when those shares were bought, so the lot gets a placeholder date and is marked **Purchase date unknown**. The holding shows "Purchase date unknown: enter it in Manage Lots" on the Investments screen, and the lot asks you to enter the real date. Edit the lot, set the date you bought the shares and save: saving confirms the date and clears the mark. Sales already made from that lot take the new date too (any sale dated before it keeps its warning). Until the date is entered, a lot with an unknown date is never treated as a purchase that makes a nearby loss a wash sale.
- **Sells:** **Sell Shares** records a sale with the date, shares sold and proceeds after fees. It sells the oldest lots first (FIFO) or from a lot you choose, and can deposit the proceeds to the account's cash. The realized gain is stored and appears in the Capital Gains report. A mistaken sale can be reversed with **Undo** on its row in Manage Lots: the shares and cost go back into their lots and the "Sell" deposit is removed. A sale whose deposit has been reconciled must be unreconciled first, and one whose deposit was moved to another account can't be undone until it is moved back or deleted. A sale followed by an imported split or return of capital of the same security can't be undone, and neither can one entered before an earlier-dated split was imported (older versions allowed that).
- **Allocation and rebalancing:** the Allocation tab shows your mix. Set a **target %** for each holding. When the targets total 100% it shows each holding's drift and the buy or sell amount that would restore your targets. Uninvested cash in your investment accounts is counted as a **Cash** row with its own target (with no cash target, the plan suggests investing it). Set a **Minimum trade** to hold back suggestions smaller than that amount. To target a mix of asset classes instead of individual holdings, choose **By asset class**: give each holding an asset class (Stocks, Bonds, Cash or Other; holdings start as Stocks, and uninvested cash is always Cash), then set a target % per class. Each class shows its drift and trade, and the trade is split across the class's holdings in proportion to their current value. If a class has a target but no holdings yet, its buy is shown with a note and the money stays in cash until you add one. Choose **By symbol** to go back; targets set in either mode are kept.
- **Performance:** create snapshots to track portfolio value over time, with the best and worst performers. A sale counts at what it brought in. Sales recorded before December 2026 have no entry time, so returns around them are estimates.

## 13. Backup and export

**Backup** has two parts:

- **Full backup:** Create Backup writes a `.fabackup` file containing your encrypted database. Restore from Backup asks for the master password (or recovery key) that was in use when the backup was made. The restore happens at the next start, and your current data is kept in a pre-restore folder under `~/.financeapp`, not deleted. If the restore fails, the app says why, opens your current data and offers to cancel the restore or try again next time. App preferences are not part of a backup.
- **Export:** write Transactions, Accounts, Categories or Budgets as CSV or OFX for use in other tools. Exports are plain, unencrypted files, so keep them safe. In OFX, loan accounts are written as a credit line (CREDITLINE), because the OFX 1.02 format the export uses has no loan account type.

Your data lives in `~/.financeapp`. Back up regularly and keep a copy off the machine.

## 14. Auto-lock

After 10 minutes with no mouse or keyboard use (in dialogs too) the app locks itself and asks for the master password again. Long tasks such as an import's payee review pause the timer. Closing and reopening the app also requires the password.

## 15. Settings

**Settings** lets you pick a Light, Dark or System theme and shows version information. **Watched folder** chooses where new bank files are looked for (see Importing transactions). **Alert settings** sets how far ahead bills coming due are shown and each account's low-balance alert level. The keyboard shortcut help opens with Ctrl+Shift+/ (Cmd+Shift+/ on macOS).

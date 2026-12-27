# Commands

Run these in a terminal from the project folder. None of them open your real data except the category check,
which reads only the file you give it.

## Check the category guesses against your own transactions

Shows how often the app would guess the category you chose, for a payee it had never seen. It changes nothing,
and everything stays on your computer.

1. In the app, open **Backup** and export **Transactions** as **CSV**, for all accounts. Save it outside the
   project folder, such as in Downloads.
2. Run this with your file's path:

   ```bash
   ./gradlew :shared:desktopTest --rerun -PguessCsv="$HOME/Downloads/transactions.csv" --tests '*CategoryGuessCheckTest'
   ```

3. Read the result. The first line has the totals, then come the payees guessed wrong or not at all:

   ```bash
   open shared/build/reports/category-guesses.txt
   ```

4. Delete both files. The export isn't encrypted, and the report has your payee names:

   ```bash
   rm "$HOME/Downloads/transactions.csv" shared/build/reports/category-guesses.txt
   ```

The export has payee names but not the bank's own text or merchant codes, so this checks guesses made from names.

## Run the tests

```bash
./gradlew :shared:desktopTest
```

## Look for new bugs with random transactions

Tries random adds, edits, imports, sales and so on with made-up data, and checks the books after each step.
500 sequences is a quick run; use more for a longer search.

```bash
./gradlew :shared:desktopTest --rerun -PrandomRuns=500 --tests '*RandomSequenceTest'
open shared/build/reports/random-sequences.txt
```

To repeat one failure, use the seed from that report:

```bash
./gradlew :shared:desktopTest --rerun -PrandomSeed=1234 --tests '*RandomSequenceTest'
```

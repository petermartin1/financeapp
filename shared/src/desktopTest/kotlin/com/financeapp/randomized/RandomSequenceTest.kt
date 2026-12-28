package com.financeapp.randomized

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assume
import java.io.File
import kotlin.test.Test
import kotlin.test.fail

/**
 * TODO 7.6: random sequences of adds, edits, deletes, transfers, splits, imports, loan payments,
 * buys, sells and short trades on made-up data, checking the whole ledger after every step (see [RandomLedger]).
 *
 * The normal suite runs a few fixed seeds. For new ones, or to replay a failure:
 *   ./gradlew :shared:desktopTest --rerun -PrandomRuns=500 --tests '*RandomSequenceTest'
 *   ./gradlew :shared:desktopTest --rerun -PrandomSeed=1234 --tests '*RandomSequenceTest'
 * The long run writes every kind of failure, cut down to the steps that matter, to
 * shared/build/reports/random-sequences.txt.
 */
class RandomSequenceTest {

    private class Failure(val seed: Long, val steps: List<Int>, val message: String, val history: List<String>) {
        val rule: String get() = message.substringBefore(':')
        override fun toString() = "seed $seed, ${steps.size} steps: $message\n" + history.joinToString("\n") { "    $it" }
    }

    private val tally = sortedMapOf<String, IntArray>()

    /** Runs [steps] of the sequence [seed]; the first failure, or null. */
    private fun run(seed: Long, steps: List<Int>, count: Boolean = false): Failure? = runBlocking {
        val ledger = RandomLedger(seed)
        var done = 0
        try {
            ledger.start()
            for (i in steps) { done++; ledger.step(i) }
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val message = if (e is BrokenRule) e.message!! else "CRASH ${e::class.simpleName}: ${e.message?.lineSequence()?.first()}"
            Failure(seed, steps.take(done), message, ledger.history.toList())
        } finally {
            if (count) ledger.tally.forEach { (k, v) -> tally.getOrPut(k) { IntArray(3) }.let { t -> v.forEachIndexed { i, n -> t[i] += n } } }
            ledger.close()
        }
    }

    /** Leaves out steps while the same rule still breaks. */
    private fun shrink(failure: Failure): Failure {
        var best = failure
        var chunk = best.steps.size / 2
        while (chunk >= 1) {
            var start = 0
            while (start < best.steps.size) {
                val fewer = best.steps.filterIndexed { i, _ -> i !in start until start + chunk }
                val again = run(best.seed, fewer)
                if (again != null && again.rule == best.rule) best = again else start += chunk
            }
            chunk /= 2
        }
        return best
    }

    @Test
    fun `random sequences keep the ledger sound`() {
        val failure = SEEDS.firstNotNullOfOrNull { run(it, (1..STEPS).toList()) } ?: return
        fail("Replay with -PrandomSeed=${failure.seed}\n${shrink(failure)}")
    }

    @Test
    fun `replay one seed`() {
        val seed = System.getProperty("financeapp.randomSeed")?.toLongOrNull()
        Assume.assumeTrue("set -PrandomSeed to run", seed != null)
        run(seed!!, (1..STEPS).toList())?.let { fail(shrink(it).toString()) }
    }

    @Test
    fun `long run over new seeds`() {
        val runs = System.getProperty("financeapp.randomRuns")?.toIntOrNull()
        Assume.assumeTrue("set -PrandomRuns to run", runs != null)
        val first = System.currentTimeMillis()
        val failures = (first until first + runs!!).mapNotNull { run(it, (1..STEPS).toList(), count = true) }
        val byRule = failures.groupBy { it.rule }
        val report = buildString {
            appendLine("$runs sequences of $STEPS steps, seeds from $first: ${failures.size} failed")
            appendLine("step: applied / refused / nothing to do")
            tally.forEach { (k, v) -> appendLine("  $k: ${v.joinToString(" / ")}") }
            for ((rule, found) in byRule) {
                appendLine("\n== $rule: ${found.size} sequences")
                found.sortedBy { it.steps.size }.take(4).forEach { appendLine(shrink(it)) }
            }
        }
        File("build/reports").mkdirs()
        File("build/reports/random-sequences.txt").writeText(report)
        println(report)
        if (failures.isNotEmpty()) fail(report)
    }

    private companion object {
        const val STEPS = 60
        val SEEDS = 1L..20L
    }
}

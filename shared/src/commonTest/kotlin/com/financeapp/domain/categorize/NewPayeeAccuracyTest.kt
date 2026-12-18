package com.financeapp.domain.categorize

import com.financeapp.data.categorize.ColdStartKnowledge
import com.financeapp.data.seed.DefaultCategories
import com.financeapp.domain.model.Category
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Measures how well categories are guessed for payees the user has never categorized (TODO: the
 * "it does a horrible job on new payees" review). Each merchant below is held out in turn: the
 * model is trained on every *other* merchant, then asked about the held-out one, through the real
 * cascade with the bundled cold-start data and the default category tree.
 *
 * A guess counts as right if it is the expected category or that category's parent (less specific,
 * not wrong). No guess (or only the amount-sign placeholder) is an abstention, which is fine: the
 * user picks. What matters most is that guesses are rarely wrong and wrong ones are never applied
 * silently. The thresholds are a ratchet: raise them when the predictor improves.
 *
 * The bank strings are written the way US card and bank statements show them (store numbers,
 * city/state, processor prefixes). The merchant list was written before the keyword lexicon was
 * extended, and many merchants (local names) are deliberately absent from it.
 */
class NewPayeeAccuracyTest {

    private class Merchant(val expected: String, val name: String, val sic: String? = null, val weight: Int = 4, val amount: Long = -2500)

    private val merchants = listOf(
        Merchant("Coffee Shops", "STARBUCKS STORE 01234 SEATTLE WA", "5814", weight = 100),
        Merchant("Coffee Shops", "SQ *VIVACE ESPRESSO SEATTLE WA", "5814"),
        Merchant("Coffee Shops", "TST* LIGHTHOUSE ROASTERS SEATTLE", "5814"),
        Merchant("Coffee Shops", "PEET'S COFFEE #0123 BELLEVUE WA", "5814"),
        Merchant("Coffee Shops", "DUTCH BROS COFFEE PORTLAND OR", "5814"),
        Merchant("Restaurants", "JOES PIZZA SEATTLE WA", "5812"),
        Merchant("Restaurants", "TST* TAQUERIA EL SOL SEATTLE", "5812"),
        Merchant("Restaurants", "OLIVE GARDEN 0012 TACOMA WA", "5812"),
        Merchant("Restaurants", "THAI TOM SEATTLE WA", "5812"),
        Merchant("Restaurants", "SQ *PHO BAC SEATTLE", "5812"),
        Merchant("Restaurants", "THE CHEESECAKE FACTORY BELLEVUE", "5812"),
        Merchant("Restaurants", "SUSHI KASHIBA SEATTLE WA", "5812"),
        Merchant("Fast Food", "MCDONALD'S F12345 SEATTLE WA", "5814"),
        Merchant("Fast Food", "WENDY'S #123 KIRKLAND WA", "5814"),
        Merchant("Fast Food", "CHIPOTLE 1234 SEATTLE", "5814"),
        Merchant("Fast Food", "TACO BELL #3321 TACOMA WA", "5814"),
        Merchant("Fast Food", "DICK'S DRIVE IN SEATTLE WA", "5814"),
        Merchant("Groceries", "SAFEWAY #1234 SEATTLE WA", "5411", weight = 60),
        Merchant("Groceries", "QFC #5678 SEATTLE WA", "5411", weight = 30),
        Merchant("Groceries", "PCC NATURAL MARKETS SEATTLE", "5411"),
        Merchant("Groceries", "TRADER JOE'S #130 SEATTLE WA", "5411"),
        Merchant("Groceries", "WHOLE FOODS MKT 10123 BELLEVUE", "5411"),
        Merchant("Groceries", "UWAJIMAYA SEATTLE WA", "5411"),
        Merchant("Alcohol & Bars", "THE PINE BOX BAR SEATTLE", "5813"),
        Merchant("Alcohol & Bars", "FREMONT BREWING SEATTLE WA", "5813"),
        Merchant("Alcohol & Bars", "TOTAL WINE & MORE BELLEVUE", "5921"),
        Merchant("Gas & Fuel", "SHELL OIL 57444 SEATTLE WA", "5541", weight = 20),
        Merchant("Gas & Fuel", "CHEVRON 0098765 BELLEVUE WA", "5541"),
        Merchant("Gas & Fuel", "ARCO #82345 AMPM TACOMA WA", "5541"),
        Merchant("Gas & Fuel", "COSTCO GAS #0001 KIRKLAND WA", "5542"),
        Merchant("Parking", "UWMC PARKING SEATTLE WA", "7523"),
        Merchant("Parking", "PAYBYPHONE SEATTLE PARKING", "7523"),
        Merchant("Parking", "IMPARK 00123 SEATTLE", "7523"),
        Merchant("Public Transit", "KING COUNTY METRO TRANSIT", "4111"),
        Merchant("Rideshare/Taxi", "UBER *TRIP HELP.UBER.COM", "4121"),
        Merchant("Rideshare/Taxi", "LYFT *RIDE SUN 4PM", "4121"),
        Merchant("Tolls", "GOOD TO GO TOLL WSDOT", "4784"),
        Merchant("Auto Maintenance", "JIFFY LUBE #1234 SEATTLE", "7542"),
        Merchant("Auto Maintenance", "LES SCHWAB TIRES BELLEVUE", "5532"),
        Merchant("Pharmacy/Prescriptions", "CVS/PHARMACY #01234 SEATTLE", "5912"),
        Merchant("Pharmacy/Prescriptions", "WALGREENS #1234 BELLEVUE WA", "5912"),
        Merchant("Pharmacy/Prescriptions", "BARTELL DRUGS #12 SEATTLE", "5912"),
        Merchant("Doctor/Medical", "SEATTLE CHILDRENS HOSPITAL", "8062"),
        Merchant("Doctor/Medical", "SWEDISH MEDICAL CENTER SEATTLE", "8062"),
        Merchant("Doctor/Medical", "ZOOMCARE CLINIC SEATTLE", "8011"),
        Merchant("Dentist", "BELLEVUE FAMILY DENTAL", "8021"),
        Merchant("Haircuts", "GREAT CLIPS #1234 SEATTLE", "7230"),
        Merchant("Haircuts", "ROOSEVELT BARBER SHOP SEATTLE", "7230"),
        Merchant("Gym/Fitness", "24 HOUR FITNESS USA", "7997"),
        Merchant("Gym/Fitness", "PLANET FITNESS CLUB FEES", "7997"),
        Merchant("Gym/Fitness", "ORANGETHEORY FITNESS SEATTLE", "7997"),
        Merchant("Electric", "SEATTLE CITY LIGHT", "4900", weight = 24),
        Merchant("Electric", "PUGET SOUND ENERGY BILL PAY", "4900", weight = 24),
        Merchant("Internet", "COMCAST CABLE COMM 800-COMCAST", "4899", weight = 24),
        Merchant("Internet", "CENTURYLINK LUMEN", "4814"),
        Merchant("Phone/Mobile", "T-MOBILE AUTO PAY", "4814", weight = 24),
        Merchant("Phone/Mobile", "VERIZON WRLS P1234", "4814"),
        Merchant("Cable/Streaming", "NETFLIX.COM", "4899", weight = 24),
        Merchant("Cable/Streaming", "HULU 877-8244858", "4899"),
        Merchant("Cable/Streaming", "DISNEYPLUS", "4899"),
        Merchant("Music", "SPOTIFY USA", "5735"),
        Merchant("Household Items", "TARGET 00012345 SEATTLE WA", "5310", weight = 20),
        Merchant("Household Items", "IKEA RENTON", "5712"),
        Merchant("Household Items", "DOLLAR TREE #1234", "5331"),
        Merchant("Home Improvement", "THE HOME DEPOT #4712 SEATTLE", "5200"),
        Merchant("Home Improvement", "LOWE'S #1234 TACOMA WA", "5200"),
        Merchant("Home Improvement", "ACE HARDWARE BALLARD", "5251"),
        Merchant("Clothing", "NORDSTROM #0001 SEATTLE", "5651"),
        Merchant("Clothing", "UNIQLO SEATTLE", "5651"),
        Merchant("Clothing", "OLD NAVY US 1234", "5651"),
        Merchant("Electronics", "BEST BUY 00001234 BELLEVUE", "5732"),
        Merchant("Electronics", "MICRO CENTER #0123", "5732"),
        Merchant("Books", "ELLIOTT BAY BOOK CO SEATTLE", "5942"),
        Merchant("Books", "BARNES & NOBLE #2345", "5942"),
        Merchant("Movies & Shows", "AMC SEATTLE 10", "7832"),
        Merchant("Movies & Shows", "REGAL THORNTON PLACE", "7832"),
        Merchant("Movies & Shows", "SIFF CINEMA SEATTLE", "7832"),
        Merchant("Hotels", "MARRIOTT SEATTLE WATERFRONT", "7011"),
        Merchant("Hotels", "HAMPTON INN PORTLAND", "7011"),
        Merchant("Hotels", "AIRBNB * HMABC123", "7011"),
        Merchant("Airfare", "ALASKA AIR 0271234567890", "4511"),
        Merchant("Airfare", "DELTA AIR LINES 006123", "4511"),
        Merchant("Airfare", "SOUTHWEST AIR 5261234", "4511"),
        Merchant("Car Rental", "HERTZ RENT-A-CAR SEA", "7512"),
        Merchant("Car Rental", "ENTERPRISE RENT-A-CAR", "7512"),
        Merchant("Pet Supplies", "PETCO 1234 SEATTLE", "5995"),
        Merchant("Vet Bills", "BANFIELD PET HOSPITAL #123", "0742"),
        Merchant("Donations & Charity", "AMERICAN RED CROSS", "8398"),
        Merchant("Salary & Wages", "ACME CORP PAYROLL", weight = 48, amount = 400_000),
        Merchant("Salary & Wages", "GUSTO PAYROLL DIRECT DEP", amount = 300_000),
        Merchant("Auto Insurance", "GEICO *AUTO", "6300"),
        Merchant("Auto Insurance", "PROGRESSIVE INS", "6300"),
        Merchant("Tax Preparation", "INTUIT *TURBOTAX", "5734"),
        Merchant("Federal Tax", "IRS USATAXPYMT", "9311"),
    )

    private val categories: List<Category> = buildList {
        var id = 1L
        for (def in DefaultCategories.allCategories) {
            val parent = Category(id = id++, name = def.name, parentId = null, type = def.type)
            add(parent)
            for (sub in def.subcategories) add(Category(id = id++, name = sub.name, parentId = parent.id, type = def.type))
        }
    }
    private val byName = categories.associateBy { it.name }
    private val resolver = CategoryNameResolver(categories)
    private val coldStart = ColdStartKnowledge.bundled()

    /** A merchant's transactions as history: the same name with a different store number each time. */
    private fun historyOf(m: Merchant, withSic: Boolean): List<TrainingSample> =
        List(m.weight) { i ->
            val name = m.name.replace(Regex("\\d+")) { d -> ((d.value.toLong() + i * 7) % 10_000).toString() }
            TrainingSample(name, if (withSic) m.sic else null, m.amount, byName.getValue(m.expected).id)
        }

    data class Score(val right: Int, val wrong: Int, val abstained: Int, val wrongAutoApplied: Int, val mistakes: List<String>) {
        val guessed get() = right + wrong
        val precision get() = if (guessed == 0) 1.0 else right.toDouble() / guessed
        val coverage get() = guessed.toDouble() / (guessed + abstained)
        override fun toString() =
            "right=$right wrong=$wrong abstained=$abstained precision=${"%.2f".format(precision)} " +
                "coverage=${"%.2f".format(coverage)} wrongAutoApplied=$wrongAutoApplied\n  " + mistakes.joinToString("\n  ")
    }

    private fun isRight(predicted: Long, expected: Category) = predicted == expected.id || predicted == expected.parentId

    private fun score(withSic: Boolean, heldOut: Boolean): Score {
        var right = 0; var wrong = 0; var abstained = 0; var wrongAuto = 0
        val mistakes = mutableListOf<String>()
        val allHistory = if (heldOut) null else merchants.flatMap { historyOf(it, withSic) }
        for (m in merchants) {
            val history = allHistory ?: merchants.filter { it !== m }.flatMap { historyOf(it, withSic) }
            val predictor = runBlocking {
                CategoryPredictionService(CategoryModelStore({ history }), coldStart).newBatch(categories)
            }
            // A held-out merchant is predicted as first seen; a known one at a new store number.
            val name = if (heldOut) m.name else m.name.replace(Regex("\\d+")) { "9" + it.value }
            val p = predictor.predict(PredictionInput(name, if (withSic) m.sic else null, m.amount))
            val expected = byName.getValue(m.expected)
            when {
                p == null || p.source == PredictionSource.AMOUNT_SIGN -> abstained++
                isRight(p.categoryId, expected) -> right++
                else -> {
                    wrong++
                    if (p.autoApply) wrongAuto++
                    mistakes += "${m.name}: expected ${m.expected}, got ${resolver.nameOf(p.categoryId)} (${p.source}, ${"%.2f".format(p.confidence)})"
                }
            }
        }
        return Score(right, wrong, abstained, wrongAuto, mistakes)
    }

    @Test
    fun `new payees without an MCC (CSV and most bank downloads)`() {
        val s = score(withSic = false, heldOut = true)
        println("ACCURACY new payees, no MCC: $s")
        assertEquals(0, s.wrongAutoApplied, "a wrong guess for a new payee was applied silently")
        assertTrue(s.precision >= NO_MCC_MIN_PRECISION, "too many wrong guesses: $s")
        assertTrue(s.coverage >= NO_MCC_MIN_COVERAGE, "too few guesses: $s")
    }

    @Test
    fun `new payees with an MCC (card downloads)`() {
        val s = score(withSic = true, heldOut = true)
        println("ACCURACY new payees, with MCC: $s")
        assertEquals(0, s.wrongAutoApplied, "a wrong guess for a new payee was applied silently")
        assertTrue(s.precision >= MCC_MIN_PRECISION, "too many wrong guesses: $s")
        assertTrue(s.coverage >= MCC_MIN_COVERAGE, "too few guesses: $s")
    }

    @Test
    fun `known payees at a new store number`() {
        val s = score(withSic = false, heldOut = false)
        println("ACCURACY known payees, new store number: $s")
        assertEquals(0, s.wrong, "a payee the user already categorized was guessed wrong: $s")
        assertTrue(s.coverage >= 0.95, "known payees should nearly always be recognised: $s")
    }

    private companion object {
        // Ratchet: raise these when the predictor improves.
        // Measured 2026-12-18: no MCC 87 right / 0 wrong / 7 no guess; with MCC 91 / 3 / 0.
        // About a third of these merchants are national brands in the keyword list, so coverage on
        // real, local merchants is lower; precision is the number to protect.
        const val NO_MCC_MIN_PRECISION = 0.95
        const val NO_MCC_MIN_COVERAGE = 0.90
        const val MCC_MIN_PRECISION = 0.95
        const val MCC_MIN_COVERAGE = 0.95
    }
}

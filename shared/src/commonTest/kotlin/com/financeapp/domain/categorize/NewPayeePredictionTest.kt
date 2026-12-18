package com.financeapp.domain.categorize

import com.financeapp.data.categorize.ColdStartKnowledge
import com.financeapp.domain.model.Category
import com.financeapp.domain.model.CategoryType
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Predictions for payees the user has never categorized, through the real cascade
 * ([CategoryPredictionService.newBatch]). Regression for "it does a horrible job on new payees": with
 * a realistic history (payee names carrying the city and state, frequent payees repeated), every new
 * name containing "SEATTLE" or "WA" was guessed as Food & Dining, because the 120 Starbucks rows made
 * "seattle" look like coffee, and the learned model ran ahead of the card network's MCC.
 */
class NewPayeePredictionTest {

    private val food = Category(1, "Food & Dining", null, CategoryType.EXPENSE)
    private val restaurants = Category(2, "Restaurants", 1, CategoryType.EXPENSE)
    private val groceries = Category(3, "Groceries", 1, CategoryType.EXPENSE)
    private val coffee = Category(4, "Coffee Shops", 1, CategoryType.EXPENSE)
    private val transport = Category(10, "Transportation", null, CategoryType.EXPENSE)
    private val gas = Category(11, "Gas & Fuel", 10, CategoryType.EXPENSE)
    private val parking = Category(12, "Parking", 10, CategoryType.EXPENSE)
    private val shopping = Category(20, "Shopping", null, CategoryType.EXPENSE)
    private val household = Category(21, "Household Items", 20, CategoryType.EXPENSE)
    private val clothing = Category(22, "Clothing", 20, CategoryType.EXPENSE)
    private val utilities = Category(30, "Utilities", null, CategoryType.EXPENSE)
    private val electric = Category(31, "Electric", 30, CategoryType.EXPENSE)
    private val internet = Category(32, "Internet", 30, CategoryType.EXPENSE)
    private val health = Category(40, "Healthcare", null, CategoryType.EXPENSE)
    private val doctor = Category(41, "Doctor/Medical", 40, CategoryType.EXPENSE)
    private val pharmacy = Category(42, "Pharmacy/Prescriptions", 40, CategoryType.EXPENSE)
    private val salary = Category(50, "Salary & Wages", null, CategoryType.INCOME)
    private val homeImprovement = Category(60, "Home Improvement", null, CategoryType.EXPENSE)
    private val misc = Category(98, "Miscellaneous", null, CategoryType.EXPENSE)
    private val otherIncome = Category(99, "Other Income", null, CategoryType.INCOME)
    private val categories = listOf(
        food, restaurants, groceries, coffee, transport, gas, parking, shopping, household, clothing,
        utilities, electric, internet, health, doctor, pharmacy, salary, homeImprovement, misc, otherIncome
    )

    private val coldStart = ColdStartKnowledge(
        sicCsv = "sicCode,categoryName\n5812,Restaurants\n8062,Doctor/Medical\n5300,Groceries",
        keywordCsv = "keyword,categoryName\narco,Gas & Fuel"
    )

    private fun s(name: String, category: Category, times: Int, amount: Long = -2000, sic: String? = null) =
        List(times) { TrainingSample(name, sic, amount, category.id) }

    private val history = buildList {
        addAll(s("STARBUCKS STORE SEATTLE WA", coffee, 120))
        addAll(s("SAFEWAY STORE SEATTLE WA", groceries, 80))
        addAll(s("QFC SEATTLE WA", groceries, 40))
        addAll(s("THE HOME DEPOT SEATTLE WA", homeImprovement, 15))
        addAll(s("SHELL OIL SEATTLE WA", gas, 30))
        addAll(s("SEATTLE CITY LIGHT", electric, 24))
        addAll(s("COMCAST CABLE COMM", internet, 24))
        addAll(s("CVS PHARMACY SEATTLE WA", pharmacy, 10))
        addAll(s("NORDSTROM SEATTLE WA", clothing, 6))
        addAll(s("ACME CORP PAYROLL", salary, 48, amount = 400_000))
        addAll(s("THE CHEESECAKE FACTORY", restaurants, 3))
        addAll(s("TARGET STORE BELLEVUE WA", household, 20))
        addAll(s("COSTCO WHOLESALE", household, 10, sic = "5300"))
    }

    private suspend fun predict(name: String, sic: String? = null, amount: Long = -1500): CategoryPrediction {
        val service = CategoryPredictionService(CategoryModelStore({ history }), coldStart)
        return service.newBatch(categories).predict(PredictionInput(name, sic, amount))!!
    }

    @Test
    fun `a new restaurant with a restaurant MCC is a restaurant, not coffee from the city name`() = runTest {
        val p = predict("JOES PIZZA SEATTLE WA", sic = "5812")
        assertEquals(restaurants.id, p.categoryId, "source was ${p.source}")
        assertEquals(PredictionSource.SIC, p.source)
    }

    @Test
    fun `a hospital MCC wins over a guess from the shared city name`() = runTest {
        val p = predict("SEATTLE CHILDRENS HOSPITAL", sic = "8062")
        assertEquals(doctor.id, p.categoryId, "source was ${p.source}")
    }

    @Test
    fun `a city name alone is not evidence for the learned model`() = runTest {
        val hospital = predict("SEATTLE CHILDRENS HOSPITAL")
        val parkingLot = predict("UWMC PARKING SEATTLE WA")
        val market = predict("PCC NATURAL MARKETS SEATTLE WA")
        for (p in listOf(hospital, parkingLot, market)) {
            assertNotEquals(PredictionSource.LEARNED_MODEL, p.source, "guessed ${p.categoryId} from the city")
        }
    }

    @Test
    fun `filler words like THE and STORE are not evidence`() = runTest {
        val p = predict("THE UPS STORE")
        assertNotEquals(PredictionSource.LEARNED_MODEL, p.source, "guessed ${p.categoryId}")
    }

    @Test
    fun `the keyword lexicon still gets its turn when the learned model has nothing`() = runTest {
        val p = predict("ARCO AMPM SEATTLE WA")
        assertEquals(gas.id, p.categoryId, "source was ${p.source}")
        assertEquals(PredictionSource.KEYWORD, p.source)
    }

    @Test
    fun `a known merchant at a new location is suggested but never applied silently`() = runTest {
        val p = predict("STARBUCKS STORE PORTLAND OR")
        assertEquals(coffee.id, p.categoryId)
        assertEquals(PredictionSource.LEARNED_MODEL, p.source)
        assertFalse(p.autoApply, "part of the name was never seen, so this must only be a suggestion (${p.confidence})")
    }

    @Test
    fun `an exact repeat of a known merchant can still auto-apply`() = runTest {
        val p = predict("STARBUCKS STORE SEATTLE WA")
        assertEquals(coffee.id, p.categoryId)
        assertTrue(p.autoApply, "confidence was ${p.confidence}")
    }

    @Test
    fun `the user's own category for an exact merchant beats the bundled MCC table`() = runTest {
        val p = predict("COSTCO WHOLESALE", sic = "5300")
        assertEquals(household.id, p.categoryId, "source was ${p.source}")
        assertEquals(PredictionSource.LEARNED_MODEL, p.source)
    }

    @Test
    fun `a word shared only after the merchant's own name is not enough`() = runTest {
        // "KIRKLAND" is known only from Costco Gas; Wendy's in Kirkland is not a gas station.
        val service = CategoryPredictionService(
            CategoryModelStore({ history + s("COSTCO GAS KIRKLAND WA", gas, 5) }),
            ColdStartKnowledge("sicCode,categoryName", "keyword,categoryName")
        )
        val p = service.newBatch(categories).predict(PredictionInput("WENDY'S #123 KIRKLAND WA", null, -900))!!
        assertNotEquals(PredictionSource.LEARNED_MODEL, p.source, "guessed ${p.categoryId} from the town name")
    }
}

package com.financeapp.data.seed

import com.financeapp.data.repository.CategoryRepositoryImpl
import com.financeapp.domain.model.CategoryType
import com.financeapp.test.TestDataFactory
import com.financeapp.test.createTestDatabase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class DatabaseSeederTest {

    private val dispatcher = UnconfinedTestDispatcher()
    private val categories = CategoryRepositoryImpl(createTestDatabase(), dispatcher)
    private val seeder = DatabaseSeeder(categories)

    private suspend fun all() = categories.getAllCategories().first()

    @Test
    fun `an empty database gets the default categories`() = runTest(dispatcher) {
        assertTrue(seeder.seedIfEmpty())
        val names = all().map { it.name }
        assertTrue("Salary & Wages" in names)
        assertEquals(names.size, names.toSet().size, "no category is seeded twice")
    }

    @Test
    fun `subcategories are linked to their parent and share its type`() = runTest(dispatcher) {
        seeder.seedIfEmpty()
        val all = all()
        val byId = all.associateBy { it.id }
        val children = all.filter { it.parentId != null }
        assertTrue(children.isNotEmpty(), "the defaults include subcategories")
        for (child in children) {
            val parent = assertNotNull(byId[child.parentId], "${child.name} points at a missing parent")
            assertNull(parent.parentId, "defaults are only two levels deep")
            assertEquals(parent.type, child.type, "${child.name} must have its parent's type")
        }
    }

    @Test
    fun `a subcategory without its own icon or colour inherits its parent's`() = runTest(dispatcher) {
        seeder.seedDefaultCategories()
        val all = all()
        val byName = all.associateBy { it.name }
        for (def in DefaultCategories.allCategories) {
            for (sub in def.subcategories) {
                val seeded = all.single { it.name == sub.name && byName[def.name]?.id == it.parentId }
                assertEquals(sub.icon ?: def.icon, seeded.icon, sub.name)
                assertEquals(sub.color ?: def.color, seeded.color, sub.name)
            }
        }
    }

    @Test
    fun `income categories are seeded as income`() = runTest(dispatcher) {
        seeder.seedIfEmpty()
        assertEquals(CategoryType.INCOME, all().single { it.name == "Salary & Wages" }.type)
    }

    @Test
    fun `a database that already has categories is left alone`() = runTest(dispatcher) {
        categories.insertCategory(TestDataFactory.createTestCategory(name = "My Only Category"))
        assertFalse(seeder.seedIfEmpty())
        assertEquals(listOf("My Only Category"), all().map { it.name })
    }

    @Test
    fun `seeding twice does not duplicate the defaults`() = runTest(dispatcher) {
        seeder.seedIfEmpty()
        val count = all().size
        assertFalse(seeder.seedIfEmpty())
        assertEquals(count, all().size)
    }

    @Test
    fun `categories the user deleted on purpose do not come back on the next launch`() = runTest(dispatcher) {
        seeder.seedIfEmpty()
        // Delete children first so parents have no dependants.
        all().sortedByDescending { it.parentId ?: 0 }.forEach { categories.deleteCategory(it.id) }
        assertTrue(all().isEmpty())

        seeder.seedIfEmpty()   // next launch
        assertTrue(all().isEmpty(), "the user's choice to have no categories must stick")
    }

    @Test
    fun `paying a credit card is a transfer, not spending`() = runTest(dispatcher) {
        seeder.seedIfEmpty()

        val payment = all().single { it.name == "Credit Card Payment" }
        assertEquals(CategoryType.TRANSFER, payment.type)
        assertEquals(null, payment.parentId)
    }
}

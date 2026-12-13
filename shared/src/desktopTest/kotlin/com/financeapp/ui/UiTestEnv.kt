package com.financeapp.ui

import com.financeapp.test.setTestMain
import com.financeapp.test.resetTestMain
import com.financeapp.data.repository.AccountRepositoryImpl
import com.financeapp.data.repository.AttachmentRepositoryImpl
import com.financeapp.ui.transactions.AttachmentsViewModel
import com.financeapp.data.repository.CategoryRepositoryImpl
import com.financeapp.data.repository.PayeeRepositoryImpl
import com.financeapp.data.repository.TagRepositoryImpl
import com.financeapp.data.repository.TransactionRepositoryImpl
import com.financeapp.domain.repository.AccountRepository
import com.financeapp.domain.repository.CategoryRepository
import com.financeapp.domain.repository.PayeeRepository
import com.financeapp.domain.repository.TagRepository
import com.financeapp.domain.repository.TransactionRepository
import com.financeapp.test.clearAllTables
import com.financeapp.test.createTestDatabase
import com.financeapp.ui.categories.CategoriesViewModel
import com.financeapp.ui.tags.TagsViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module

/**
 * How long a UI test waits (real time) for the screen or database to reach a state. The wait ends
 * as soon as the state is reached, so this only matters on a loaded machine: 5-10 s waits timed out
 * when several Gradle builds ran at once (TODO 0.69).
 */
const val UI_WAIT_MS = 30_000L

/**
 * Real repositories over a fresh in-memory H2 database, registered in Koin for composables that
 * call koinInject(). Repositories run their DB work inline (Dispatchers.Unconfined) so a write
 * triggered by a click has landed by the time the click returns. Close it in @AfterTest.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class UiTestEnv : AutoCloseable {
    init {
        // View models launch on Dispatchers.Main; the JVM test classpath has no Swing Main, so run
        // their work inline.
        Dispatchers.setTestMain(Dispatchers.Unconfined)
    }

    val database = createTestDatabase()
    val transactions = TransactionRepositoryImpl(database, Dispatchers.Unconfined)
    val accounts = AccountRepositoryImpl(database, Dispatchers.Unconfined, transactions::notifyTransactionsChanged)
    val categories = CategoryRepositoryImpl(database, Dispatchers.Unconfined)
    val payees = PayeeRepositoryImpl(database, Dispatchers.Unconfined)
    val tags = TagRepositoryImpl(database, Dispatchers.Unconfined)
    val attachments = AttachmentRepositoryImpl(database, Dispatchers.Unconfined, transactions::notifyTransactionsChanged)

    /** Stand-ins for the attachment file dialogs (never open a real window in tests). */
    var pickAttachment: () -> String? = { null }
    var saveAttachmentTo: (suggestedName: String) -> String? = { null }
    val savedSearches = com.financeapp.data.repository.SavedSearchRepositoryImpl(database, Dispatchers.Unconfined)

    init {
        stopKoin()
        startKoin {
            modules(module {
                single<TransactionRepository> { transactions }
                single<AccountRepository> { accounts }
                single<CategoryRepository> { categories }
                single<PayeeRepository> { payees }
                single<TagRepository> { tags }
                single { CategoriesViewModel(get()) }
                single { TagsViewModel(get()) }
                factory {
                    AttachmentsViewModel(
                        attachments,
                        chooseFile = { pickAttachment() },
                        chooseSavePath = { saveAttachmentTo(it) },
                        ioDispatcher = Dispatchers.Unconfined
                    )
                }
            })
        }
    }

    fun <T> db(block: suspend () -> T): T = runBlocking { block() }

    override fun close() {
        stopKoin()
        database.clearAllTables()
        Dispatchers.resetTestMain()
    }
}

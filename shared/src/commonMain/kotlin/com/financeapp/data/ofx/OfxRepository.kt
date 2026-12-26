package com.financeapp.data.ofx

import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.MutableStateFlow
import com.financeapp.data.fileimport.ImportRepository
import com.financeapp.data.fileimport.OfxParser
import com.financeapp.db.schema.BankConnections
import com.financeapp.db.schema.ConnectedAccounts
import com.financeapp.security.SecureCredentialStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import kotlinx.datetime.LocalDate
import kotlin.time.Instant
import org.jetbrains.exposed.v1.core.*
import org.jetbrains.exposed.v1.jdbc.*
import org.jetbrains.exposed.v1.jdbc.transactions.transaction

class OfxRepository internal constructor(
    private val database: Database,
    private val ofxClient: OfxClient,
    private val importRepository: ImportRepository,
    private val secureCredentialStore: BankCredentialStore,
    private val ofxParser: OfxParser,
    private val ioDispatcher: CoroutineDispatcher
) {
    constructor(
        database: Database,
        ofxClient: OfxClient,
        importRepository: ImportRepository,
        secureCredentialStore: SecureCredentialStore,
        ofxParser: OfxParser = OfxParser()
    ) : this(
        database, ofxClient, importRepository,
        KeystoreBankCredentialStore(secureCredentialStore), ofxParser, Dispatchers.IO
    )

    private val connectionChanges = MutableStateFlow(0L)

    /** The saved connections, sent again whenever one is added, synced or deleted. */
    fun getAllConnections(): Flow<List<BankConnectionInfo>> = connectionChanges.map {
        withContext(ioDispatcher) {
            transaction(database) {
                BankConnections.selectAll().map { conn ->
                    BankConnectionInfo(
                        id = conn[BankConnections.id].value.toLong(),
                        bankName = conn[BankConnections.bankName],
                        userId = conn[BankConnections.userId],
                        lastSynced = conn[BankConnections.lastSynced]?.let { Instant.fromEpochMilliseconds(it) },
                        createdAt = Instant.fromEpochMilliseconds(conn[BankConnections.createdAt])
                    )
                }
            }
        }
    }

    suspend fun addConnection(
        bankName: String,
        userId: String,
        password: String
    ): Result<Long> = withContext(ioDispatcher) {
        try {
            // Validate inputs
            validateBankName(bankName).getOrElse {
                return@withContext Result.failure(Exception("Invalid bank name"))
            }
            validateUserId(userId).getOrElse {
                return@withContext Result.failure(Exception("Invalid user ID format"))
            }
            validatePassword(password).getOrElse {
                return@withContext Result.failure(it)
            }

            val config = BankConfigs.getByName(bankName)
                ?: return@withContext Result.failure(Exception("Bank not supported"))

            // Test connection first
            val testResult = ofxClient.fetchAccounts(
                config,
                BankCredentials(0, userId, password)
            )

            if (testResult.isFailure) {
                val authError = testResult.exceptionOrNull() as? OfxAuthenticationException
                // Return generic error - don't expose internal details
                return@withContext Result.failure(Exception(authError?.let { signOnMessage(it.code) } ?: "Unable to connect to bank"))
            }

            // Check for OFX error in response
            val response = testResult.getOrThrow()
            // Don't expose raw bank error messages - they might contain sensitive info
            val errorCode = OfxStatus.firstErrorCode(response)
            if (errorCode != null) {
                return@withContext Result.failure(Exception(signOnMessage(errorCode)))
            }

            // Save connection (password stored separately in platform-specific secure storage)
            val now = Clock.System.now().toEpochMilliseconds()
            val connectionId = transaction(database) {
                BankConnections.insert {
                    it[BankConnections.bankName] = bankName
                    it[BankConnections.userId] = userId
                    it[BankConnections.lastSynced] = null
                    it[BankConnections.createdAt] = now
                }[BankConnections.id].value.toLong()
            }

            // Store password securely in platform keychain
            val credentialKey = "bank_connection_$connectionId"
            if (!secureCredentialStore.store(credentialKey, password)) {
                // Failed to store securely - delete the connection
                transaction(database) {
                    BankConnections.deleteWhere { BankConnections.id eq connectionId.toInt() }
                }
                return@withContext Result.failure(Exception("Failed to store credentials securely"))
            }

            connectionChanges.update { it + 1 }
            Result.success(connectionId)
        } catch (e: SecurityException) {
            Result.failure(e)
        } catch (e: Exception) {
            // Log the actual error internally but return generic message
            // In production, log to secure logging system
            Result.failure(Exception("Connection failed - please try again"))
        }
    }

    suspend fun syncConnection(
        connectionId: Long,
        startDate: LocalDate,
        endDate: LocalDate
    ): Result<SyncSummary> = withContext(ioDispatcher) {
        try {
            val connection = transaction(database) {
                BankConnections.selectAll().where { BankConnections.id eq connectionId.toInt() }
                    .singleOrNull()
            } ?: return@withContext Result.failure(Exception("Connection not found"))

            val bankName = connection[BankConnections.bankName]
            val userId = connection[BankConnections.userId]

            val config = BankConfigs.getByName(bankName)
                ?: return@withContext Result.failure(Exception("Bank configuration not found"))

            // Retrieve password from secure keychain
            val credentialKey = "bank_connection_$connectionId"
            val password = secureCredentialStore.retrieve(credentialKey)
                ?: return@withContext Result.failure(Exception("Credentials expired - please re-add the connection"))

            val credentials = BankCredentials(
                odataConnectionId = connectionId,
                userId = userId,
                password = password
            )

            // Get connected accounts
            val connectedAccounts = transaction(database) {
                ConnectedAccounts.selectAll().where { ConnectedAccounts.connectionId eq connectionId.toInt() }
                    .toList()
            }

            if (connectedAccounts.isEmpty()) {
                return@withContext Result.failure(Exception("No accounts linked to this connection"))
            }

            var totalImported = 0
            var totalDuplicates = 0
            var syncErrors = 0
            var unreadable = 0
            val notApplied = mutableListOf<String>()

            for (account in connectedAccounts) {
                try {
                    val accountType = OfxAccountType.valueOf(account[ConnectedAccounts.accountType])
                    val remoteAccountId = account[ConnectedAccounts.remoteAccountId]
                    val localAccountId = account[ConnectedAccounts.localAccountId].value.toLong()

                    val result = ofxClient.fetchTransactions(
                        config = config,
                        credentials = credentials,
                        accountId = remoteAccountId,
                        accountType = accountType,
                        startDate = startDate,
                        endDate = endDate
                    )

                    // A bank error status or a failed import counts as a failed account rather
                    // than a silent zero-transaction "success".
                    when (val outcome = syncStatementForAccount(result) { importRepository.importOfxFileUnattended(it, localAccountId) }) {
                        is AccountSyncOutcome.Imported -> {
                            totalImported += outcome.summary.imported
                            totalDuplicates += outcome.summary.duplicates
                            unreadable += outcome.summary.errors
                            notApplied += outcome.summary.notApplied
                        }
                        is AccountSyncOutcome.Failed -> syncErrors++
                    }
                } catch (e: Exception) {
                    // Log error internally but continue with other accounts
                    syncErrors++
                }
            }

            if (syncErrors == connectedAccounts.size) {
                return@withContext Result.failure(Exception("Failed to sync - check your connection"))
            }

            // Only update last synced if at least one account succeeded
            transaction(database) {
                BankConnections.update({ BankConnections.id eq connectionId.toInt() }) {
                    it[lastSynced] = Clock.System.now().toEpochMilliseconds()
                }
            }

            connectionChanges.update { it + 1 }
            Result.success(SyncSummary(
                imported = totalImported,
                duplicates = totalDuplicates,
                failedAccounts = syncErrors,
                unreadableRows = unreadable,
                notApplied = notApplied
            ))
        } catch (e: Exception) {
            // Return generic error - don't expose internal details
            Result.failure(Exception("Sync failed - please try again"))
        }
    }

    suspend fun linkAccount(
        connectionId: Long,
        localAccountId: Long,
        remoteAccountId: String,
        accountType: OfxAccountType
    ) = withContext(ioDispatcher) {
        transaction(database) {
            ConnectedAccounts.insert {
                it[ConnectedAccounts.connectionId] = connectionId.toInt()
                it[ConnectedAccounts.localAccountId] = localAccountId.toInt()
                it[ConnectedAccounts.remoteAccountId] = remoteAccountId
                it[ConnectedAccounts.accountType] = accountType.name
            }
        }
    }

    suspend fun deleteConnection(connectionId: Long) = withContext(ioDispatcher) {
        // Delete password from secure keychain
        val credentialKey = "bank_connection_$connectionId"
        secureCredentialStore.delete(credentialKey)

        transaction(database) {
            ConnectedAccounts.deleteWhere { ConnectedAccounts.connectionId eq connectionId.toInt() }
            BankConnections.deleteWhere { BankConnections.id eq connectionId.toInt() }
        }
        connectionChanges.update { it + 1 }
    }

    private fun signOnMessage(code: String): String = when (code) {
        "2000", "15500", "15000" -> "Invalid credentials"
        "2002" -> "Account locked - contact your bank"
        else -> "Authentication failed (code: $code)"
    }

    suspend fun getConnectionById(connectionId: Long): BankConnectionInfo? = withContext(ioDispatcher) {
        transaction(database) {
            BankConnections.selectAll().where { BankConnections.id eq connectionId.toInt() }
                .singleOrNull()
                ?.let { conn ->
                    BankConnectionInfo(
                        id = conn[BankConnections.id].value.toLong(),
                        bankName = conn[BankConnections.bankName],
                        userId = conn[BankConnections.userId],
                        lastSynced = conn[BankConnections.lastSynced]?.let { Instant.fromEpochMilliseconds(it) },
                        createdAt = Instant.fromEpochMilliseconds(conn[BankConnections.createdAt])
                    )
                }
        }
    }
}

/**
 * Where bank passwords are kept (the OS keystore in production). A seam so the repository can be
 * tested without touching the real keychain.
 */
internal interface BankCredentialStore {
    fun store(key: String, value: String): Boolean
    fun retrieve(key: String): String?
    fun delete(key: String): Boolean
}

private class KeystoreBankCredentialStore(private val store: SecureCredentialStore) : BankCredentialStore {
    override fun store(key: String, value: String): Boolean = store.store(key, value)
    override fun retrieve(key: String): String? = store.retrieve(key)
    override fun delete(key: String): Boolean = store.delete(key)
}

data class BankConnectionInfo(
    val id: Long,
    val bankName: String,
    val userId: String,
    val lastSynced: Instant?,
    val createdAt: Instant
)

data class SyncSummary(
    val imported: Int,
    val duplicates: Int,
    /** Connected accounts that failed (fetch error, bank error status, or import failure). */
    val failedAccounts: Int = 0,
    /** Rows in the statements that couldn't be read. */
    val unreadableRows: Int = 0,
    /** Brokerage rows that couldn't be applied, each with the reason. */
    val notApplied: List<String> = emptyList()
) {
    val hasProblems: Boolean get() = failedAccounts > 0 || unreadableRows > 0 || notApplied.isNotEmpty()

    /** What the sync left out, one line each, for the user to act on. */
    fun problems(): List<String> = buildList {
        if (unreadableRows > 0) add("$unreadableRows ${if (unreadableRows == 1) "row" else "rows"} couldn't be read")
        addAll(notApplied)
    }

    fun message(): String {
        val base = "Synced: $imported imported, $duplicates duplicates"
        if (failedAccounts == 0) return base
        val noun = if (failedAccounts == 1) "account" else "accounts"
        return "$base — $failedAccounts $noun failed to sync"
    }
}
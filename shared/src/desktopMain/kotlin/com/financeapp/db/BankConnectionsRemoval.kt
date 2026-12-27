package com.financeapp.db

import com.financeapp.security.BankLoginCleanup
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction

/**
 * The Connections screen (OFX Direct Connect) was removed because the banks it supported no longer
 * offer it. This deletes the saved bank logins and then the two tables. Runs whenever the tables are
 * there, so a restored older backup is cleaned up too.
 */
internal object BankConnectionsRemoval {
    fun run(database: Database, logins: BankLoginCleanup) {
        try {
            transaction(database) {
                exec("DROP TABLE IF EXISTS ConnectedAccount")
                val exists = exec("SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE UPPER(TABLE_NAME) = 'BANKCONNECTION'") { rs ->
                    rs.next() && rs.getInt(1) > 0
                } ?: false
                if (!exists) return@transaction
                val ids = mutableListOf<Int>()
                exec("SELECT id FROM BankConnection ORDER BY id") { rs -> while (rs.next()) ids += rs.getInt(1) }
                // The rows are the only record of which logins exist, so they stay until those are gone.
                if (logins.removeAll(ids)) exec("DROP TABLE BankConnection")
                else println("Warning: a saved bank login couldn't be deleted; trying again at the next start")
            }
        } catch (e: Exception) {
            println("Warning: could not remove the old bank connections: ${e.message}")
        }
    }
}

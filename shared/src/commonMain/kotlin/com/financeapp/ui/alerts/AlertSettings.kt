package com.financeapp.ui.alerts

import com.financeapp.data.repository.PreferencesStore
import com.financeapp.db.schema.Accounts
import com.financeapp.db.schema.AlertOptions
import com.financeapp.db.schema.AlertThresholds
import com.financeapp.db.schema.HiddenAlerts
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update

/**
 * User tuning for the dashboard alerts (TODO 4.7). Amounts are cents.
 *
 * [lowBalanceThresholds] overrides [LOW_BALANCE_THRESHOLD_CENTS] per account id. [hiddenUntil]
 * maps an [alertKey] to the epoch day it comes back on; [DISMISSED] never comes back.
 * [billWindowDays] is how many days ahead (inclusive) a bill coming due is alerted.
 */
data class AlertSettings(
    val lowBalanceThresholds: Map<Long, Long> = emptyMap(),
    val hiddenUntil: Map<String, Long> = emptyMap(),
    val billWindowDays: Int = BILL_DUE_WINDOW_DAYS
) {
    fun thresholdFor(accountId: Long): Long = lowBalanceThresholds[accountId] ?: LOW_BALANCE_THRESHOLD_CENTS

    fun isHidden(key: String, today: LocalDate): Boolean {
        val until = hiddenUntil[key] ?: return false
        return today.toEpochDays() < until
    }

    companion object {
        const val DISMISSED = Long.MAX_VALUE

        /** The bill window the user may choose, in days. */
        val BILL_WINDOW_RANGE = 1..60
    }
}

/**
 * Persists [AlertSettings] in the encrypted database ([AlertThresholds], [HiddenAlerts]). Alert keys
 * embed payee, subscription and category names and thresholds are per-account balances, so none
 * of it may go to the plaintext preferences file.
 *
 * [legacyStore] is read only to move settings an earlier version kept in the preferences file
 * into the database, after which they are removed from it. Without a [database] the settings
 * live in memory only.
 */
class AlertSettingsRepository(
    private val database: Database? = null,
    private val legacyStore: PreferencesStore? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private val _settings = MutableStateFlow(AlertSettings())
    val settings: StateFlow<AlertSettings> = _settings.asStateFlow()

    suspend fun load() {
        val db = database ?: return
        migrateLegacyPreferences(db)
        _settings.value = withContext(ioDispatcher) {
            transaction(db) {
                AlertSettings(
                    lowBalanceThresholds = AlertThresholds.selectAll()
                        .associate { it[AlertThresholds.accountId].value.toLong() to it[AlertThresholds.thresholdCents] },
                    hiddenUntil = HiddenAlerts.selectAll()
                        .associate { it[HiddenAlerts.alertKey] to it[HiddenAlerts.hiddenUntil] },
                    billWindowDays = AlertOptions.selectAll().where { AlertOptions.id eq OPTIONS_ROW }.singleOrNull()
                        ?.get(AlertOptions.billWindowDays)
                        ?.takeIf { it in AlertSettings.BILL_WINDOW_RANGE }
                        ?: BILL_DUE_WINDOW_DAYS
                )
            }
        }
    }

    /** Sets the account's low-balance threshold; null (or a negative value) restores the default. */
    suspend fun setThreshold(accountId: Long, cents: Long?) {
        val clear = cents == null || cents < 0
        _settings.update { cur ->
            val m = cur.lowBalanceThresholds.toMutableMap()
            if (clear) m.remove(accountId) else m[accountId] = cents!!
            cur.copy(lowBalanceThresholds = m)
        }
        val db = database ?: return
        withContext(ioDispatcher) {
            transaction(db) {
                if (clear) {
                    AlertThresholds.deleteWhere { AlertThresholds.accountId eq accountId.toInt() }
                } else {
                    putThreshold(accountId, cents!!)
                }
            }
        }
    }

    /**
     * Sets how many days ahead bills coming due are alerted. Returns false, changing nothing, when
     * [days] is outside [AlertSettings.BILL_WINDOW_RANGE].
     */
    suspend fun setBillWindowDays(days: Int): Boolean {
        if (days !in AlertSettings.BILL_WINDOW_RANGE) return false
        _settings.update { it.copy(billWindowDays = days) }
        val db = database ?: return true
        withContext(ioDispatcher) {
            transaction(db) {
                val updated = AlertOptions.update({ AlertOptions.id eq OPTIONS_ROW }) { it[billWindowDays] = days }
                if (updated == 0) AlertOptions.insert {
                    it[id] = OPTIONS_ROW
                    it[billWindowDays] = days
                }
            }
        }
        return true
    }

    suspend fun dismiss(key: String) = hide(key, AlertSettings.DISMISSED, null)

    suspend fun snooze(key: String, until: LocalDate, today: LocalDate) = hide(key, until.toEpochDays(), today)

    private suspend fun hide(key: String, until: Long, today: LocalDate?) {
        _settings.update { cur ->
            // Drop snoozes that have already lapsed so the stored list doesn't grow forever.
            val kept = if (today == null) cur.hiddenUntil else cur.hiddenUntil.filterValues { it > today.toEpochDays() }
            cur.copy(hiddenUntil = kept + (key to until))
        }
        val db = database ?: return
        withContext(ioDispatcher) {
            transaction(db) {
                if (today != null) {
                    val day = today.toEpochDays()
                    HiddenAlerts.deleteWhere { HiddenAlerts.hiddenUntil lessEq day }
                }
                putHidden(key, until)
            }
        }
    }

    /** Inserts or replaces; a threshold for an account that no longer exists is dropped (FK). */
    private fun putThreshold(accountId: Long, cents: Long) {
        val id = accountId.toInt()
        if (Accounts.selectAll().where { Accounts.id eq id }.empty()) return
        val updated = AlertThresholds.update({ AlertThresholds.accountId eq id }) { it[thresholdCents] = cents }
        if (updated == 0) AlertThresholds.insert {
            it[AlertThresholds.accountId] = id
            it[thresholdCents] = cents
        }
    }

    private fun putHidden(key: String, until: Long) {
        val updated = HiddenAlerts.update({ HiddenAlerts.alertKey eq key }) { it[hiddenUntil] = until }
        if (updated == 0) HiddenAlerts.insert {
            it[alertKey] = key
            it[hiddenUntil] = until
        }
    }

    /**
     * One-time move of the settings an earlier version kept in the plaintext preferences file
     * (TODO 4.7): copy them into the database (entries already there win), then delete them from
     * the file. Malformed entries are dropped.
     */
    private suspend fun migrateLegacyPreferences(db: Database) {
        val store = legacyStore ?: return
        val rawThresholds = store.getString(LEGACY_KEY_THRESHOLDS)
        val rawHidden = store.getString(LEGACY_KEY_HIDDEN)
        if (rawThresholds == null && rawHidden == null) return
        val thresholds = parseLegacy(rawThresholds, '=').mapNotNull { (k, v) -> k.toLongOrNull()?.let { it to v } }
        val hidden = parseLegacy(rawHidden, '|')
        withContext(ioDispatcher) {
            transaction(db) {
                for ((accountId, cents) in thresholds) {
                    if (cents < 0) continue
                    val present = !AlertThresholds.selectAll().where { AlertThresholds.accountId eq accountId.toInt() }.empty()
                    if (!present) putThreshold(accountId, cents)
                }
                for ((key, until) in hidden) {
                    if (key.length > MAX_KEY_LENGTH) continue
                    if (HiddenAlerts.selectAll().where { HiddenAlerts.alertKey eq key }.empty()) putHidden(key, until)
                }
            }
        }
        // Only after the database commit, so a failure above leaves the old settings in place.
        store.remove(LEGACY_KEY_THRESHOLDS)
        store.remove(LEGACY_KEY_HIDDEN)
    }

    /** The old format: entries "key<sep>number" joined by ';'; malformed entries are skipped. */
    private fun parseLegacy(raw: String?, sep: Char): List<Pair<String, Long>> =
        raw.orEmpty().split(';').mapNotNull { entry ->
            val i = entry.lastIndexOf(sep)
            if (i <= 0) return@mapNotNull null
            val n = entry.substring(i + 1).toLongOrNull() ?: return@mapNotNull null
            entry.substring(0, i) to n
        }

    private companion object {
        const val LEGACY_KEY_THRESHOLDS = "alert_low_balance_thresholds"
        const val LEGACY_KEY_HIDDEN = "alert_hidden_until"
        const val MAX_KEY_LENGTH = 1024 // HiddenAlerts.alertKey
        const val OPTIONS_ROW = 1 // AlertOptions is a single row
    }
}

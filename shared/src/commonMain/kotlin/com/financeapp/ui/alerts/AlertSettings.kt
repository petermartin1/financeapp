package com.financeapp.ui.alerts

import com.financeapp.data.repository.PreferencesStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.datetime.LocalDate

/**
 * User tuning for the dashboard alerts (TODO 4.7). Amounts are cents.
 *
 * [lowBalanceThresholds] overrides [LOW_BALANCE_THRESHOLD_CENTS] per account id. [hiddenUntil]
 * maps an [alertKey] to the epoch day it comes back on; [DISMISSED] never comes back.
 */
data class AlertSettings(
    val lowBalanceThresholds: Map<Long, Long> = emptyMap(),
    val hiddenUntil: Map<String, Long> = emptyMap()
) {
    fun thresholdFor(accountId: Long): Long = lowBalanceThresholds[accountId] ?: LOW_BALANCE_THRESHOLD_CENTS

    fun isHidden(key: String, today: LocalDate): Boolean {
        val until = hiddenUntil[key] ?: return false
        return today.toEpochDays() < until
    }

    companion object {
        const val DISMISSED = Long.MAX_VALUE
    }
}

/** Persists [AlertSettings] in the preferences store (no schema change). */
class AlertSettingsRepository(private val store: PreferencesStore? = null) {
    private val _settings = MutableStateFlow(AlertSettings())
    val settings: StateFlow<AlertSettings> = _settings.asStateFlow()

    suspend fun load() {
        val s = store ?: return
        _settings.value = AlertSettings(
            lowBalanceThresholds = parse(s.getString(KEY_THRESHOLDS), '=').mapNotNull { (k, v) -> k.toLongOrNull()?.let { it to v } }.toMap(),
            hiddenUntil = parse(s.getString(KEY_HIDDEN), '|').toMap()
        )
    }

    /** Sets the account's low-balance threshold; null (or a negative value) restores the default. */
    suspend fun setThreshold(accountId: Long, cents: Long?) {
        _settings.update { cur ->
            val m = cur.lowBalanceThresholds.toMutableMap()
            if (cents == null || cents < 0) m.remove(accountId) else m[accountId] = cents
            cur.copy(lowBalanceThresholds = m)
        }
        persist()
    }

    suspend fun dismiss(key: String) = hide(key, AlertSettings.DISMISSED, null)

    suspend fun snooze(key: String, until: LocalDate, today: LocalDate) = hide(key, until.toEpochDays(), today)

    private suspend fun hide(key: String, until: Long, today: LocalDate?) {
        _settings.update { cur ->
            // Drop snoozes that have already lapsed so the stored list doesn't grow forever.
            val kept = if (today == null) cur.hiddenUntil else cur.hiddenUntil.filterValues { it > today.toEpochDays() }
            cur.copy(hiddenUntil = kept + (key to until))
        }
        persist()
    }

    private suspend fun persist() {
        val s = store ?: return
        val cur = _settings.value
        s.putString(KEY_THRESHOLDS, cur.lowBalanceThresholds.entries.joinToString(";") { "${it.key}=${it.value}" })
        s.putString(KEY_HIDDEN, cur.hiddenUntil.entries.joinToString(";") { "${it.key}|${it.value}" })
    }

    /** Entries are "key<sep>number" joined by ';'; malformed entries are skipped. */
    private fun parse(raw: String?, sep: Char): List<Pair<String, Long>> =
        raw.orEmpty().split(';').mapNotNull { entry ->
            val i = entry.lastIndexOf(sep)
            if (i <= 0) return@mapNotNull null
            val n = entry.substring(i + 1).toLongOrNull() ?: return@mapNotNull null
            entry.substring(0, i) to n
        }

    private companion object {
        const val KEY_THRESHOLDS = "alert_low_balance_thresholds"
        const val KEY_HIDDEN = "alert_hidden_until"
    }
}

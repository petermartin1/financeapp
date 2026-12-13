package com.financeapp.domain.repository

interface PreferencesRepository {
    suspend fun getThemeMode(): String?
    suspend fun setThemeMode(mode: String)
    suspend fun getDashboardConfig(): String?
    suspend fun setDashboardConfig(config: String)
    suspend fun isSubscriptionInitialScanDone(): Boolean
    suspend fun markSubscriptionInitialScanDone()
    /** Whether first-launch onboarding was finished or skipped (TODO 7.3). */
    suspend fun isOnboardingDone(): Boolean
    suspend fun markOnboardingDone()
}

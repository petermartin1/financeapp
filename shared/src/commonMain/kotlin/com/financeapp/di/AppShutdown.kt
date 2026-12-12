package com.financeapp.di

import org.koin.core.Koin

/**
 * Stops the app's background services on quit. Closing Koin runs the `onClose` callbacks of
 * only the instances that were actually created, so quitting before unlock never resolves
 * (and so never tries to open) the database (TODO 0.48).
 */
fun shutdownAppServices(koin: Koin) {
    koin.close()
}

package com.financeapp.desktop

import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.financeapp.App
import com.financeapp.data.backup.PendingRestore
import com.financeapp.db.missingConfigMessage
import com.financeapp.di.appModules
import com.financeapp.di.shutdownAppServices
import com.financeapp.ui.StartupNotice
import com.financeapp.ui.error.ErrorMessages
import org.koin.core.context.startKoin
import kotlin.system.exitProcess

fun main() {
    // Finish a restore staged in the last session before anything opens the vault or database (M15).
    val notice: StartupNotice? = try {
        if (PendingRestore.apply()) println("FinanceApp: restored data from backup")
        missingConfigMessage()?.let { StartupNotice.CannotOpen(it) }
    } catch (e: Exception) {
        // Left staged: the next launch retries, after setting aside a fresh copy of the current files.
        System.err.println("FinanceApp: couldn't finish restoring the backup: ${e.message}")
        StartupNotice.RestoreFailed(
            ErrorMessages.describe(e, "Something went wrong while restoring."),
            onCancelRestore = { PendingRestore.cancel() }
        )
    }

    val koin = startKoin {
        modules(appModules())
    }.koin

    // Shutdown runs after the window has gone, so a failure there can never keep the app open.
    application(exitProcessOnExit = false) {
        val windowState = rememberWindowState(
            width = 1400.dp,
            height = 900.dp
        )
        val quit = { exitApplication() }
        Window(
            onCloseRequest = quit,
            title = "FinanceApp",
            state = windowState
            // Note: Add icon parameter when app-icon.png is placed in resources/icons/
            // icon = painterResource("icons/app-icon.png")
        ) {
            App(onRequestExit = quit, startupNotice = notice)
        }
    }

    // Stop the background services that were started (R33), without creating any: before
    // unlock, resolving them would open the database and throw (TODO 0.48).
    try {
        shutdownAppServices(koin)
    } catch (e: Exception) {
        System.err.println("FinanceApp: error while shutting down: ${e.message}")
    }
    exitProcess(0)
}

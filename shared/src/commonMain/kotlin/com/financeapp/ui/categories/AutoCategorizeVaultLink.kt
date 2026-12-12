package com.financeapp.ui.categories

import com.financeapp.ui.VaultGate
import com.financeapp.ui.VaultViewModel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Ties the auto-categorize review (TODO 5.1) to the vault's idle auto-lock, for as long as the
 * caller's scope lives (App.kt runs it while unlocked):
 *
 * - Only the real work (scanning history, applying the chosen categories) holds the vault busy.
 *   A review that is merely open does not, so a user who walks away from it is still auto-locked.
 * - When the vault locks, the review is dismissed. Nothing is written before Apply, so nothing is
 *   lost, and no suggestions stay in memory to be shown after the next unlock.
 */
suspend fun linkAutoCategorizeToVault(review: AutoCategorizeViewModel, vault: VaultViewModel) {
    var held = false
    try {
        coroutineScope {
            launch {
                vault.gate.collect { if (it != VaultGate.Unlocked) review.dismiss() }
            }
            review.uiState
                .map { it.isScanning || it.isApplying }
                .distinctUntilChanged()
                .collect { working ->
                    if (working && !held) {
                        vault.beginBusy(); held = true
                    } else if (!working && held) {
                        vault.endBusy(); held = false
                    }
                }
        }
    } finally {
        if (held) vault.endBusy()
        // Leaving the unlocked app (the vault locked) also ends the review.
        review.dismiss()
    }
}

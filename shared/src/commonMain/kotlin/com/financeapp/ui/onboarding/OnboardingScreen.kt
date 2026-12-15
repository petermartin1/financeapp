package com.financeapp.ui.onboarding

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.financeapp.ui.accounts.AddAccountDialog

/**
 * First-launch onboarding (TODO 7.3), shown after the master password is created: add a first
 * account, then optionally import a file into it. Every step can be skipped.
 * [onImportFile] opens Import with the new account selected.
 */
@Composable
fun OnboardingScreen(
    viewModel: OnboardingViewModel,
    onImportFile: (accountId: Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsState()
    var showAddAccount by remember { mutableStateOf(false) }

    Box(modifier = modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Card(modifier = Modifier.widthIn(max = 520.dp)) {
            Column(
                modifier = Modifier.padding(32.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                when (state.step) {
                    OnboardingStep.WELCOME -> {
                        Text("Welcome", style = MaterialTheme.typography.headlineSmall)
                        Text(
                            "Your data is encrypted with your master password. Next, add your first " +
                                "account, such as a checking account, with what it holds today as its " +
                                "opening balance.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
                        ) {
                            TextButton(onClick = viewModel::skip) { Text("Skip for now") }
                            Button(onClick = { showAddAccount = true }) { Text("Add your first account") }
                        }
                    }
                    OnboardingStep.IMPORT -> {
                        Text("\"${state.accountName.orEmpty()}\" is ready", style = MaterialTheme.typography.headlineSmall)
                        Text(
                            "Optionally, import its past transactions from a file your bank provides " +
                                "(OFX, QFX, QIF or CSV). You can also do this later from Import.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
                        ) {
                            TextButton(onClick = viewModel::finish) { Text("Not now") }
                            Button(onClick = {
                                val id = state.accountId
                                viewModel.finish()
                                if (id != null) onImportFile(id)
                            }) { Text("Import a file") }
                        }
                    }
                    OnboardingStep.HIDDEN -> Unit
                }
            }
        }
    }

    if (showAddAccount && state.step == OnboardingStep.WELCOME) {
        AddAccountDialog(
            onDismiss = { showAddAccount = false },
            onConfirm = { name, type, institution, accountNumber, openingBalanceCents, taxAdvantaged ->
                showAddAccount = false
                viewModel.addFirstAccount(name, type, institution, accountNumber, openingBalanceCents, taxAdvantaged)
            }
        )
    }
}

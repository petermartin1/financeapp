package com.financeapp.ui.accounts

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.financeapp.domain.model.AccountType
import com.financeapp.ui.components.parseDecimalToCents

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddAccountDialog(
    onDismiss: () -> Unit,
    onConfirm: (name: String, type: AccountType, institution: String?, accountNumber: String?, openingBalanceCents: Long) -> Unit
) {
    var openingBalanceText by remember { mutableStateOf("") }
    // Blank means no opening balance; anything else must parse (never silently become $0).
    val openingBalanceCents: Long? = if (openingBalanceText.isBlank()) 0L else parseDecimalToCents(openingBalanceText)
    var name by remember { mutableStateOf("") }
    var selectedType by remember { mutableStateOf(AccountType.CHECKING) }
    var institution by remember { mutableStateOf("") }
    var accountNumber by remember { mutableStateOf("") }
    var typeExpanded by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add Account") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Account Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                ExposedDropdownMenuBox(
                    expanded = typeExpanded,
                    onExpandedChange = { typeExpanded = it }
                ) {
                    OutlinedTextField(
                        value = selectedType.displayName(),
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("Account Type") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = typeExpanded) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                    )

                    ExposedDropdownMenu(
                        expanded = typeExpanded,
                        onDismissRequest = { typeExpanded = false }
                    ) {
                        AccountType.entries.forEach { type ->
                            DropdownMenuItem(
                                text = { Text(type.displayName()) },
                                onClick = {
                                    selectedType = type
                                    typeExpanded = false
                                }
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = institution,
                    onValueChange = { institution = it },
                    label = { Text("Institution (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = accountNumber,
                    onValueChange = { accountNumber = it },
                    label = { Text("Account Number (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = openingBalanceText,
                    onValueChange = { openingBalanceText = it },
                    label = { Text(if (selectedType == AccountType.LOAN) "Amount Owed (opening balance)" else "Opening Balance (optional)") },
                    prefix = { Text("$") },
                    isError = openingBalanceCents == null,
                    supportingText = {
                        Text(
                            if (selectedType == AccountType.LOAN)
                                "The principal you still owe; add the rate and payment under Loan details"
                            else if (selectedType == AccountType.CREDIT_CARD)
                                "Enter money owed as a negative amount"
                            else
                                "Today's balance; enter an overdraft as a negative amount"
                        )
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onConfirm(
                        name,
                        selectedType,
                        institution.ifBlank { null },
                        accountNumber.ifBlank { null },
                        // A loan's balance is what's owed, kept negative so it counts against net worth.
                        (openingBalanceCents ?: return@TextButton).let {
                            if (selectedType == AccountType.LOAN) -kotlin.math.abs(it) else it
                        }
                    )
                },
                enabled = name.isNotBlank() && openingBalanceCents != null
            ) {
                Text("Add")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

private fun AccountType.displayName(): String = when (this) {
    AccountType.CHECKING -> "Checking"
    AccountType.SAVINGS -> "Savings"
    AccountType.CREDIT_CARD -> "Credit Card"
    AccountType.INVESTMENT -> "Investment"
    AccountType.CASH -> "Cash"
    AccountType.LOAN -> "Loan / Mortgage"
}

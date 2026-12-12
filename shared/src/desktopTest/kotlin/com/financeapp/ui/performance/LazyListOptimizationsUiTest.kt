package com.financeapp.ui.performance

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Rule
import kotlin.test.Test

class LazyListOptimizationsUiTest {
    @get:Rule
    val compose = createComposeRule()

    private data class Row(val id: Long, val name: String)

    @Test
    fun `keyed rows keep their own state when the list is reordered`() {
        var rows by mutableStateOf(listOf(Row(1, "a"), Row(2, "b"), Row(3, "c")))
        compose.setContent {
            LazyColumn {
                optimizedItems(rows, key = { StableKeys.forTransaction(it.id) }) { row ->
                    var clicks by remember { mutableIntStateOf(0) }
                    TextButton(onClick = { clicks++ }) { Text("${row.name}:$clicks") }
                }
            }
        }
        compose.onNodeWithText("b:0").performClick()
        compose.onNodeWithText("b:1").assertExists()

        rows = rows.reversed()
        compose.waitForIdle()

        compose.onNodeWithText("b:1").assertExists()
        compose.onNodeWithText("a:0").assertExists()
        compose.onNodeWithText("c:0").assertExists()
    }

    @Test
    fun `indexed rows receive their position and item`() {
        compose.setContent {
            LazyColumn {
                optimizedItemsIndexed(listOf("rent", "food"), key = { i, item -> "$i-$item" }) { i, item -> Text("#$i $item") }
            }
        }
        compose.onNodeWithText("#0 rent").assertExists()
        compose.onNodeWithText("#1 food").assertExists()
    }

    @Test
    fun `equal items with the default key do not crash the list`() {
        compose.setContent {
            LazyColumn { optimizedItems(listOf("coffee", "coffee")) { Text(it) } }
        }
        compose.waitForIdle()
    }

    @Test
    fun `equal items with the default indexed key do not crash the list`() {
        compose.setContent {
            LazyColumn { optimizedItemsIndexed(listOf("coffee", "coffee")) { i, item -> Text("#$i $item") } }
        }
        compose.onNodeWithText("#1 coffee").assertExists()
    }
}

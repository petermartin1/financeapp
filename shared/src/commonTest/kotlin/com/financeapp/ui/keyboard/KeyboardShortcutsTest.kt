package com.financeapp.ui.keyboard

import androidx.compose.ui.input.key.Key
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class KeyboardShortcutsTest {
    private val noop: () -> Unit = {}

    @AfterTest
    fun cleanRegistry() {
        listOf("a", "b", "c").forEach { KeyboardShortcutsRegistry.unregister(it) }
    }

    @Test
    fun `help shortcut is shown in mac and pc styles`() {
        val help = CommonShortcuts.help(noop)
        assertEquals("⌘⇧/", help.formatForDisplay(useMacStyle = true))
        assertEquals("Ctrl+Shift+/", help.formatForDisplay(useMacStyle = false))
    }

    @Test
    fun `letter and digit keys display as the character`() {
        assertEquals("⌘S", CommonShortcuts.save(noop).formatForDisplay())
        assertEquals("Ctrl+N", CommonShortcuts.newItem(noop).formatForDisplay(useMacStyle = false))
        assertEquals("⌘3", navigationShortcut(3, "Accounts", noop).formatForDisplay())
        assertEquals("⌘0", navigationShortcut(0, "Home", noop).formatForDisplay())
    }

    @Test
    fun `special keys display with their symbols`() {
        assertEquals("Del", CommonShortcuts.delete(noop).formatForDisplay())
        assertEquals("Esc", CommonShortcuts.escape(noop).formatForDisplay())
        val shortcuts = buildShortcuts {
            shortcut(Key.Enter, "Confirm", action = noop)
            shortcut(Key.A, "Alt thing", alt = true, action = noop)
            shortcut(Key.DirectionUp, "Up", action = noop)
            shortcut(Key.F5, "Refresh", action = noop)
        }
        assertEquals(listOf("↵", "⌥A", "↑", "F5"), shortcuts.map { it.formatForDisplay() })
        assertEquals("Alt+A", shortcuts[1].formatForDisplay(useMacStyle = false))
    }

    @Test
    fun `only single digits make navigation shortcuts`() {
        assertFailsWith<IllegalArgumentException> { navigationShortcut(10, "Too far", noop) }
        assertEquals(ShortcutCategory.NAVIGATION, navigationShortcut(9, "Settings", noop).category)
    }

    @Test
    fun `builder helpers set exactly the modifiers they name`() {
        val built = buildShortcuts {
            ctrlShortcut(Key.N, "New", ShortcutCategory.ACTIONS, noop)
            cmdShortcut(Key.F, "Find", ShortcutCategory.SEARCH, noop)
            ctrlShiftShortcut(Key.Z, "Redo", ShortcutCategory.EDITING, noop)
        }
        assertEquals(
            listOf(
                listOf(true, false, false, false),
                listOf(false, false, false, true),
                listOf(true, true, false, false)
            ),
            built.map { listOf(it.ctrl, it.shift, it.alt, it.meta) }
        )
        assertEquals(listOf(ShortcutCategory.ACTIONS, ShortcutCategory.SEARCH, ShortcutCategory.EDITING), built.map { it.category })
    }

    @Test
    fun `registry replaces by id, filters by category and forgets unregistered shortcuts`() {
        KeyboardShortcutsRegistry.register("a", CommonShortcuts.save(noop))
        KeyboardShortcutsRegistry.register("b", CommonShortcuts.search(noop))
        KeyboardShortcutsRegistry.register("a", CommonShortcuts.refresh(noop)) // replaces "Save"

        assertEquals(listOf("Search"), KeyboardShortcutsRegistry.getShortcutsByCategory(ShortcutCategory.SEARCH).map { it.description })
        assertEquals(setOf("Refresh", "Search"), KeyboardShortcutsRegistry.getAllShortcuts().map { it.description }.toSet())

        KeyboardShortcutsRegistry.unregister("b")
        assertTrue(KeyboardShortcutsRegistry.getShortcutsByCategory(ShortcutCategory.SEARCH).isEmpty())
    }
}

package com.financeapp.ui.components.forms

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ValidationRulesTest {

    @Test
    fun `required rejects empty and whitespace-only text`() {
        val rule = ValidationRules.required("Name")
        assertFalse(rule.validate(""))
        assertFalse(rule.validate("   "))
        assertTrue(rule.validate(" a "))
        assertEquals("Name is required", rule.errorMessage)
    }

    @Test
    fun `minLength and maxLength include their limit`() {
        val min = ValidationRules.minLength(3, "Code")
        val max = ValidationRules.maxLength(3, "Code")
        assertFalse(min.validate("ab"))
        assertTrue(min.validate("abc"))
        assertTrue(max.validate("abc"))
        assertFalse(max.validate("abcd"))
        assertEquals("Code must be at least 3 characters", min.errorMessage)
        assertEquals("Code must be at most 3 characters", max.errorMessage)
    }

    @Test
    fun `email needs a user, a domain and a two-letter top-level domain`() {
        val rule = ValidationRules.email()
        assertTrue(rule.validate("first.last+tag@mail.example.co"))
        assertFalse(rule.validate("user@localhost"))
        assertFalse(rule.validate("user@example.c"))
        assertFalse(rule.validate("@example.com"))
        assertFalse(rule.validate("user example@x.com"))
    }

    @Test
    fun `numeric accepts digits only`() {
        val rule = ValidationRules.numeric()
        assertTrue(rule.validate("0042"))
        assertFalse(rule.validate(""))
        assertFalse(rule.validate("12a"))
        assertFalse(rule.validate("-1"))
        assertFalse(rule.validate("1.5"))
    }

    @Test
    fun `decimal accepts a leading dot but not a trailing one`() {
        val rule = ValidationRules.decimal("Price")
        assertTrue(rule.validate("12.34"))
        assertTrue(rule.validate(".5"))
        assertTrue(rule.validate("7"))
        assertFalse(rule.validate("5."))
        assertFalse(rule.validate("1.2.3"))
        assertFalse(rule.validate("-1.00"))
        assertEquals("Price must be a valid number", rule.errorMessage)
    }

    @Test
    fun `positiveNumber rejects zero, negatives and text`() {
        val rule = ValidationRules.positiveNumber()
        assertTrue(rule.validate("0.01"))
        assertFalse(rule.validate("0"))
        assertFalse(rule.validate("0.00"))
        assertFalse(rule.validate("-5"))
        assertFalse(rule.validate("five"))
        assertEquals("Amount must be greater than zero", rule.errorMessage)
    }

    @Test
    fun `custom uses the given predicate and message`() {
        val rule = ValidationRules.custom({ it.startsWith("US") }, "Must be a US code")
        assertTrue(rule.validate("US123"))
        assertFalse(rule.validate("CA123"))
        assertEquals("Must be a US code", rule.errorMessage)
    }

    @Test
    fun `a form is valid while every field is idle or valid and invalid once one field is`() {
        val form = FormState()
        assertTrue(form.isValid())
        form.setFieldState("name", ValidationState.Idle)
        form.setFieldState("amount", ValidationState.Valid)
        assertTrue(form.isValid())
        assertFalse(form.hasErrors())

        form.setFieldState("amount", ValidationState.Invalid("Amount must be greater than zero"))
        assertFalse(form.isValid())
        assertTrue(form.hasErrors())

        form.setFieldState("amount", ValidationState.Valid)
        assertTrue(form.isValid())
    }

    @Test
    fun `reset forgets earlier errors`() {
        val form = FormState()
        form.setFieldState("x", ValidationState.Invalid("bad"))

        form.reset()

        assertTrue(form.isValid())
        assertFalse(form.hasErrors())
    }
}

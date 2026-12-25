package com.hea.cli.mobile.ui

import org.junit.Assert.*
import org.junit.Test

class AccountLoginFormTest {
    @Test fun emptyOrMismatchedInputNeverSubmits() {
        val f = RequiredPasswordInput()
        f.submit(false) { _, _ -> fail() }
        f.current.text = "initial"
        f.replacement.text = "new "
        assertFalse(f.mismatch)
        f.submit(false) { _, _ -> fail() }
        f.confirmation.text = "new"
        assertTrue(f.mismatch)
        assertFalse(f.ready)
        f.submit(false) { _, _ -> fail() }
        f.confirmation.text = "new "
        f.current.text = ""
        f.submit(false) { _, _ -> fail() }
    }

    @Test fun visibilityIsIndependentAndNewFormStartsEmpty() {
        val f = RequiredPasswordInput()
        val entries = listOf(f.current, f.replacement, f.confirmation)
        for (e in entries) {
            e.text = "this entry"
            e.visible = true
            assertEquals(listOf(e), entries.filter { it.visible })
            e.visible = false
        }
        val next = RequiredPasswordInput()
        assertTrue(listOf(next.current, next.replacement, next.confirmation).all { it.text.isEmpty() && !it.visible })
    }

    @Test fun exactMatchSubmitsOnceThenAllowsCorrectionAfterFailure() {
        val f = RequiredPasswordInput()
        f.current.text = "wrong"
        f.replacement.text = " new "
        f.confirmation.text = f.replacement.text
        listOf(f.current, f.replacement, f.confirmation).forEach { it.visible = true }
        val sent = mutableListOf<Pair<String, String>>()
        f.submit(false) { old, new -> sent += old to new }
        assertTrue(listOf(f.current, f.replacement, f.confirmation).none { it.visible })
        f.submit(true) { _, _ -> fail() }
        f.current.text = "initial"
        f.submit(false) { old, new -> sent += old to new }
        assertEquals(listOf("wrong" to " new ", "initial" to " new "), sent)
    }
}

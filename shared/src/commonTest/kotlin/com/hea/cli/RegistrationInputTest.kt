package com.hea.cli

import com.hea.cli.mobile.client.*
import kotlin.test.*

class RegistrationInputTest {
    @Test fun confirmationMustMatchExactly() {
        assertEquals("password_confirmation_mismatch", assertFailsWith<ClientException> {
            RegistrationInput.validate("dev", "example123", "example124")
        }.code)
        assertFailsWith<ClientException> { RegistrationInput.validate("dev", "example123", "") }
        RegistrationInput.validate("dev", "example123", "example123")
    }
    @Test fun emptyCredentialsCannotSubmit() {
        assertFailsWith<ClientException> { RegistrationInput.validate(" ", "a", "a") }
        assertFailsWith<ClientException> { RegistrationInput.validate("dev", "", "") }
    }
}

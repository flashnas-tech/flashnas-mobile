package com.hea.cli.mobile.client

/** Shared Android/iOS registration rules. Confirmation is never sent or persisted. */
object RegistrationInput {
    fun validate(name: String, password: String, confirmation: String) {
        if (name.isBlank() || password.isEmpty()) throw ClientException("missing_credentials")
        if (password != confirmation) throw ClientException("password_confirmation_mismatch")
    }
}

package com.hea.cli.mobile.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.hea.cli.mobile.ui.localization.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.RoundedCornerShape
import com.hea.cli.mobile.client.ClientServerInfo
import com.hea.cli.mobile.testhost.R

@Composable
internal fun RegistrationPage(s: AppModel.State, model: AppModel, server: ClientServerInfo,
    name: String, onName: (String) -> Unit, submit: () -> Unit) {
    var visible by remember { mutableStateOf(false) }
    var confirmationVisible by remember { mutableStateOf(false) }
    val mismatch = model.confirmPassword.isNotEmpty() && model.confirmPassword != model.loginPassword
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
    Column(Modifier.widthIn(max = 520.dp).fillMaxWidth().verticalScroll(rememberScrollState())
        .padding(horizontal = 20.dp, vertical = 20.dp)) {
        Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                DeviceName(server.displayName, server)
                Spacer(Modifier.height(6.dp))
                Text(stringResource(R.string.mobile_registration_intro), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.height(16.dp))
        ConnectionField(name, onName, R.string.mobile_username, R.string.mobile_new_username_hint, enabled = !s.busy)
        ConnectionField(model.loginPassword, model::updateLoginPassword, R.string.mobile_password,
            enabled = !s.busy, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            transformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
            trailing = { VisibilityText(visible, if (visible) R.string.mobile_hide_password else R.string.mobile_show_password) { visible = !visible } })
        ConnectionField(model.confirmPassword, model::updateConfirmPassword, R.string.mobile_confirm_password,
            enabled = !s.busy, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            transformation = if (confirmationVisible) VisualTransformation.None else PasswordVisualTransformation(),
            trailing = { VisibilityText(confirmationVisible, if (confirmationVisible) R.string.mobile_hide_confirmation else R.string.mobile_show_confirmation) { confirmationVisible = !confirmationVisible } })
        if (mismatch) Text(stringResource(R.string.mobile_password_mismatch), color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
        Button(onClick = submit, enabled = !s.busy && name.isNotBlank() && model.loginPassword.isNotEmpty()
            && model.confirmPassword == model.loginPassword,
            modifier = Modifier.padding(top = 24.dp).fillMaxWidth().heightIn(min = 48.dp), shape = RoundedCornerShape(9.dp)) {
            Text(stringResource(R.string.mobile_register_continue))
        }
    }
    }
}

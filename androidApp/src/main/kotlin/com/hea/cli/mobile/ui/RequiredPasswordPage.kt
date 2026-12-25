package com.hea.cli.mobile.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.hea.cli.mobile.testhost.R
import com.hea.cli.mobile.ui.localization.stringResource

/** Local to one displayed grant. Never put these values in saved state or a view model. */
internal class PasswordEntry {
    var text by mutableStateOf("")
    var visible by mutableStateOf(false)
}

internal class RequiredPasswordInput {
    val current = PasswordEntry()
    val replacement = PasswordEntry()
    val confirmation = PasswordEntry()
    val mismatch get() = confirmation.text.isNotEmpty() && confirmation.text != replacement.text
    val ready get() = current.text.isNotEmpty() && replacement.text.isNotEmpty() && confirmation.text == replacement.text

    fun submit(busy: Boolean, send: (String, String) -> Unit) {
        if (busy || !ready) return
        current.visible = false
        replacement.visible = false
        confirmation.visible = false
        send(current.text, replacement.text)
    }
}

@Composable
private fun PasswordInput(entry: PasswordEntry, label: Int, busy: Boolean, dismissError: () -> Unit) {
    val toggle = when (label) {
        R.string.mobile_confirm_password -> if (entry.visible) R.string.mobile_hide_confirmation else R.string.mobile_show_confirmation
        else -> if (entry.visible) R.string.mobile_hide_password else R.string.mobile_show_password
    }
    ConnectionField(entry.text, { entry.text = it; dismissError() }, label, enabled = !busy,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        transformation = if (entry.visible) VisualTransformation.None else PasswordVisualTransformation(),
        trailing = { VisibilityText(entry.visible, toggle) { if (!busy) entry.visible = !entry.visible } })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RequiredPasswordPage(s: AppModel.State, model: AppModel) {
    val generation = s.authenticationNavigation
    val input = remember(generation) { RequiredPasswordInput() }
    val leave = { if (!s.busy) model.leavePasswordChange(generation) }
    BackHandler { leave() }
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        TopAppBar(windowInsets = WindowInsets(0, 0, 0, 0),
            title = { Text(stringResource(R.string.mobile_change_password)) },
            navigationIcon = {
                IconButton(onClick = leave, enabled = !s.busy) {
                    Icon(ImageVector.vectorResource(R.drawable.material_symbol_back), stringResource(R.string.mobile_back))
                }
            })
        Column(Modifier.widthIn(max = 520.dp).fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp)) {
            Text(stringResource(R.string.mobile_password_required), style = MaterialTheme.typography.bodyMedium)
            PasswordInput(input.current, R.string.mobile_old_password, s.busy, model::dismissError)
            PasswordInput(input.replacement, R.string.mobile_new_password, s.busy, model::dismissError)
            PasswordInput(input.confirmation, R.string.mobile_confirm_password, s.busy, model::dismissError)
            val message = if (input.mismatch) stringResource(R.string.mobile_password_mismatch) else s.error?.let { errorText(it) }
            if (message != null) Text(message, color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite })
            Button(onClick = { input.submit(s.busy) { old, replacement -> model.changePassword(old, replacement, generation) } },
                enabled = !s.busy && input.ready, colors = productButtonColors(), shape = RoundedCornerShape(9.dp),
                modifier = Modifier.padding(top = 24.dp).fillMaxWidth().heightIn(min = 48.dp)) {
                Text(stringResource(R.string.mobile_change_password))
            }
            TextButton(onClick = leave, enabled = !s.busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(stringResource(R.string.mobile_logout))
            }
        }
    }
}

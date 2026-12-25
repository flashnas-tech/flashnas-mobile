package com.hea.cli.mobile.ui

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import com.hea.cli.mobile.ui.localization.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Prototype form layout with Material 3 field decoration and native text editing/IME. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ConnectionField(
    value: String, onChange: (String) -> Unit, label: Int, hint: Int = label,
    enabled: Boolean = true, transformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    trailing: (@Composable () -> Unit)? = null,
) {
    val labelText = stringResource(label)
    val interaction = remember { MutableInteractionSource() }
    val border = if (androidx.compose.foundation.isSystemInDarkTheme()) MaterialTheme.colorScheme.outlineVariant else Color(0xFFE8EAEE)
    val colors = OutlinedTextFieldDefaults.colors(
        unfocusedBorderColor = border, disabledBorderColor = border,
        unfocusedContainerColor = MaterialTheme.colorScheme.surface,
        focusedContainerColor = MaterialTheme.colorScheme.surface,
    )
    Column(Modifier.fillMaxWidth()) {
        Text(labelText, Modifier.padding(top = 12.dp, bottom = 5.dp),
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium))
        BasicTextField(value, onChange, enabled = enabled, singleLine = true,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface, lineHeight = 22.sp),
            visualTransformation = transformation, keyboardOptions = keyboardOptions,
            interactionSource = interaction, cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { contentDescription = labelText },
            decorationBox = { inner ->
                OutlinedTextFieldDefaults.DecorationBox(value = value, innerTextField = inner,
                    enabled = enabled, singleLine = true, visualTransformation = transformation,
                    interactionSource = interaction,
                    placeholder = { Text(stringResource(hint), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant) },
                    trailingIcon = trailing, colors = colors, contentPadding = PaddingValues(12.dp),
                    container = { OutlinedTextFieldDefaults.Container(enabled = enabled, isError = false, interactionSource = interaction, colors = colors,
                        shape = RoundedCornerShape(9.dp)) })
            })
    }
}

@Composable
internal fun VisibilityText(visible: Boolean, label: Int, onClick: () -> Unit) {
    val description = stringResource(label)
    TextButton(onClick, modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = description },
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 7.dp),
        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)) {
        Text(stringResource(if (visible) com.hea.cli.mobile.testhost.R.string.mobile_hide else com.hea.cli.mobile.testhost.R.string.mobile_show),
            style = MaterialTheme.typography.bodySmall)
    }
}

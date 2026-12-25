package com.hea.cli.mobile.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContentValues
import android.graphics.BitmapFactory
import android.os.Build
import android.provider.MediaStore
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import com.hea.cli.mobile.ui.localization.stringResource
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.ui.unit.dp
import com.hea.cli.mobile.client.BrandSupport
import com.hea.cli.mobile.client.BrandSupportContact
import com.hea.cli.mobile.testhost.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable internal fun brandSupportTitle(): String {
    val language = appLocale().toLanguageTag()
    return remember(language) { BrandSupport.content(language)?.labels?.get("title") }
        ?: stringResource(R.string.mobile_feedback)
}

@Composable internal fun BrandSupportSection() {
    val language = appLocale().toLanguageTag()
    val content = remember(language) { BrandSupport.content(language) } ?: return
    content.channels.forEach { channel ->
        key(channel.id, language) { SupportContact(channel, content.labels, content.channels.size == 1 && channel.type == "email") }
    }
}

@Composable private fun SupportContact(
    channel: BrandSupportContact, labels: Map<String, String>, initiallyExpanded: Boolean,
) {
    var expanded by remember(initiallyExpanded) { mutableStateOf(initiallyExpanded) }
    var message by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val bytes = remember(channel.qrBase64) { channel.qrBase64?.let { Base64.decode(it, Base64.DEFAULT) } }
    val image = remember(bytes) { bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() } }
    fun save() {
        if (bytes != null && !saving) {
            saving = true
            scope.launch {
            message = try {
                withContext(Dispatchers.IO) {
                    val resolver = context.contentResolver
                    val values = ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, "support-${channel.id}-${System.currentTimeMillis()}." + if (channel.qrMime == "image/png") "png" else "jpg")
                        put(MediaStore.Images.Media.MIME_TYPE, channel.qrMime)
                        if (Build.VERSION.SDK_INT >= 29) {
                            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures")
                            put(MediaStore.Images.Media.IS_PENDING, 1)
                        }
                    }
                    val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
                    try {
                        requireNotNull(resolver.openOutputStream(uri)).use { it.write(bytes) }
                        if (Build.VERSION.SDK_INT >= 29) {
                            require(resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null) == 1)
                        }
                    } catch (error: Exception) {
                        runCatching { resolver.delete(uri, null, null) }
                        throw error
                    }
                }
                labels.getValue("saved")
            } catch (cancelled: CancellationException) { throw cancelled }
              catch (_: Exception) { labels.getValue("saveFailed") }
              finally { saving = false }
            }
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) save() else message = labels.getValue("saveFailed")
    }
    fun copyAccount() {
        message = try {
            (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                .setPrimaryClip(ClipData.newPlainText(channel.title, channel.account))
            labels.getValue("copied")
        } catch (_: RuntimeException) { labels.getValue("copyFailed") }
    }
    if (isFlashNas && initiallyExpanded && image == null) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(channel.title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                SelectionContainer { Text(channel.account, style = MaterialTheme.typography.bodyMedium) }
            }
            IconButton(onClick = ::copyAccount) {
                Icon(Icons.Rounded.ContentCopy,
                    labels.getValue("copyEmail"), tint = MaterialTheme.colorScheme.primary)
            }
        }
        if (message.isNotEmpty()) Text(message, style = MaterialTheme.typography.bodySmall)
        return
    }
    TextButton(onClick = { expanded = !expanded; message = "" }) { Text(channel.title) }
    if (expanded) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (image != null) {
            Image(image, channel.qrLabel, Modifier.size(200.dp))
            Text(channel.qrLabel.orEmpty(), style = MaterialTheme.typography.bodySmall)
        }
        SelectionContainer { Text(channel.account) }
        Text(channel.instructions)
        if (image != null) Text(labels.getValue("mobileHint"), style = MaterialTheme.typography.bodySmall)
        Column {
            TextButton(onClick = ::copyAccount) { Text(labels.getValue(if (channel.type == "email") "copyEmail" else "copyName")) }
            if (image != null) TextButton(enabled = !saving, onClick = {
                message = ""
                if (Build.VERSION.SDK_INT >= 29) save() else permission.launch(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }) { Text(labels.getValue("saveQr")) }
        }
        if (message.isNotEmpty()) Text(message, style = MaterialTheme.typography.bodySmall)
    }
}

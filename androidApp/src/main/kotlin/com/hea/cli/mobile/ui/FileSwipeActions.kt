package com.hea.cli.mobile.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.hea.cli.mobile.ui.localization.stringResource
import androidx.compose.ui.unit.dp
import com.hea.cli.fs.FsNode
import com.hea.cli.mobile.testhost.R

/** Swiping requests a choice; it never deletes a file or optimistically removes its row. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FileSwipeActions(node: FsNode, enabled: Boolean, remove: () -> Unit, content: @Composable () -> Unit) {
    val latest = androidx.compose.runtime.rememberUpdatedState(remove)
    val canRemove = androidx.compose.runtime.rememberUpdatedState(enabled)
    val state = rememberSwipeToDismissBoxState(confirmValueChange = { value ->
        if (canRemove.value && value == SwipeToDismissBoxValue.EndToStart) latest.value()
        false
    })
    SwipeToDismissBox(state = state, enableDismissFromStartToEnd = false, enableDismissFromEndToStart = enabled,
        backgroundContent = {
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.errorContainer).padding(horizontal = 20.dp),
                contentAlignment = Alignment.CenterEnd) {
                Icon(Icons.Rounded.DeleteOutline, stringResource(R.string.mobile_delete_permanently), tint = MaterialTheme.colorScheme.onErrorContainer)
            }
        }) { content() }
}

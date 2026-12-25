package com.hea.cli.mobile.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import com.hea.cli.mobile.ui.localization.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.hea.cli.mobile.client.PhotoGridZoom
import com.hea.cli.mobile.testhost.R

/** A filter changes the contents. Zoom changes how the same contents are laid out. */
@Composable internal fun PhotoWallControls(
    filter: Int, zoom: Int, selecting: Boolean, failed: Boolean,
    openYears: (() -> Unit)?, cancelJump: () -> Unit,
    changeFilter: (Int) -> Unit, changeZoom: (Int) -> Unit, retry: () -> Unit,
) {
    val filters = listOf(R.string.mobile_grid_all_media, R.string.mobile_photos, R.string.mobile_video,
        R.string.mobile_favorites, R.string.mobile_motion_photo).map { stringResource(it) }
    val icons = listOf(R.drawable.material_symbol_grid, R.drawable.material_symbol_photos,
        R.drawable.material_symbol_video, R.drawable.material_symbol_heart, R.drawable.material_symbol_motion_photo)
    val levels = listOf(PhotoGridZoom.month, PhotoGridZoom.day, PhotoGridZoom.photos)
    val labels = listOf(R.string.mobile_grid_month, R.string.mobile_grid_day,
        R.string.mobile_grid_photos).map { stringResource(it) }
    val current = levels.indexOf(if (zoom == PhotoGridZoom.compact) PhotoGridZoom.month else zoom)
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        val room = maxWidth - if (failed) 56.dp else 0.dp
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            WallMenu(filters, filter, changeFilter, Modifier.weight(1f), icons, onOpen = cancelJump)
            if (!selecting) {
                WallMenu(labels, current, { changeZoom(levels[it]) }, Modifier.widthIn(max = maxOf(48.dp, room * .48f)),
                    onOpen = cancelJump, openYears = openYears)
            }
            if (failed) IconButton(onClick = retry) {
                Icon(ImageVector.vectorResource(R.drawable.material_symbol_refresh), stringResource(R.string.mobile_retry))
            }
        }
    }
}

@Composable private fun WallMenu(
    labels: List<String>, current: Int, pick: (Int) -> Unit, modifier: Modifier, icons: List<Int> = emptyList(),
    onOpen: () -> Unit, openYears: (() -> Unit)? = null,
) {
    var show by remember { mutableStateOf(false) }
    Box(modifier) {
        TextButton(onClick = { onOpen(); show = true }, modifier = Modifier.heightIn(min = 48.dp),
            contentPadding = PaddingValues(vertical = 4.dp)) {
            if (icons.isNotEmpty()) {
                Icon(ImageVector.vectorResource(icons[current]), null, Modifier.size(20.dp))
                Spacer(Modifier.width(6.dp))
            }
            Text(labels[current], Modifier.weight(1f, fill = false), fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(4.dp))
            Icon(ImageVector.vectorResource(R.drawable.material_symbol_chevron), null, Modifier.size(16.dp).rotate(90f))
        }
        DropdownMenu(expanded = show, onDismissRequest = { show = false }) {
            if (openYears != null) {
                DropdownMenuItem(text = { Text(stringResource(R.string.mobile_jump_to_year)) },
                    onClick = { show = false; openYears() })
                HorizontalDivider()
            }
            labels.forEachIndexed { i, name ->
                DropdownMenuItem(text = { Text(name) }, modifier = Modifier.semantics { selected = i == current },
                    leadingIcon = if (icons.isEmpty()) null else { { Icon(ImageVector.vectorResource(icons[i]), null) } },
                    trailingIcon = { if (i == current) Icon(ImageVector.vectorResource(R.drawable.material_symbol_check), null) },
                    onClick = { show = false; pick(i) })
            }
        }
    }
}

@Composable internal fun PhotoYearPicker(years: List<String>, current: String?, dismiss: () -> Unit, pick: (String) -> Unit) {
    val list = rememberLazyListState(initialFirstVisibleItemIndex = (years.indexOf(current) - 2).coerceAtLeast(0))
    AlertDialog(onDismissRequest = dismiss, title = { Text(stringResource(R.string.mobile_select_year)) },
        text = {
            if (years.isEmpty()) Text(stringResource(R.string.mobile_empty))
            else LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp), state = list) {
                items(years.size, key = { years[it] }) { row ->
                    val year = years[row]
                    val active = year == current
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .selectable(selected = active, onClick = { pick(year) }).padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(year, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                            color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                        if (active) Icon(ImageVector.vectorResource(R.drawable.material_symbol_check), null)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.mobile_cancel)) } })
}

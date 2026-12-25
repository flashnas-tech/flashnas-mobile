package com.hea.cli.mobile.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import com.hea.cli.mobile.ui.localization.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hea.cli.mobile.testhost.R

/** R21 Android tab geometry; retains 48dp targets and the system font scale. */
@Composable
internal fun ProductBottomNavigation(selected: Int, onSelect: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)) {
        HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)
        Row(Modifier.fillMaxWidth().selectableGroup().padding(start = 10.dp, end = 10.dp, top = 7.dp, bottom = 1.dp)) {
            listOf(R.string.mobile_files to R.drawable.material_symbol_files,
                R.string.mobile_albums to R.drawable.material_symbol_photos,
                R.string.mobile_more to R.drawable.material_symbol_apps,
                R.string.mobile_mine to R.drawable.material_symbol_mine).forEachIndexed { index, (label, icon) ->
                val active = selected == index
                val tint = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                Column(Modifier.weight(1f).heightIn(min = 54.dp)
                    .selectable(active, role = Role.Tab, onClick = { onSelect(index) }).padding(vertical = 3.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    val indicator = if (active) MaterialTheme.colorScheme.primaryContainer else Color.Transparent
                    Box(Modifier.size(if (isFlashNas) 48.dp else 60.dp, if (isFlashNas) 28.dp else 31.dp)
                        .background(indicator, RoundedCornerShape(16.dp)), contentAlignment = Alignment.Center) {
                        Icon(ImageVector.vectorResource(icon), null, Modifier.size(23.dp),
                            tint = tint)
                    }
                    Text(stringResource(label), color = tint, fontSize = if (isFlashNas) 11.sp else 10.2.sp, lineHeight = 14.5.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal)
                }
            }
        }
    }
}

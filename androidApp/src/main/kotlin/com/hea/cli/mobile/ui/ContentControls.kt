package com.hea.cli.mobile.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.graphics.vector.ImageVector
import com.hea.cli.mobile.ui.localization.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hea.cli.fs.FsNode
import com.hea.cli.mobile.testhost.R

@Composable internal fun AlbumTabs(labels: List<Int>, selected: Int, enabled: Boolean, change: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp)) {
        Row {
            labels.forEachIndexed { index, label ->
                Column(Modifier.weight(1f).clickable(enabled = enabled) { change(index) }, horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.heightIn(min = 48.dp).padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
                        Text(stringResource(label), style = MaterialTheme.typography.bodySmall,
                            color = if(index == selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            fontWeight = if(index == selected) FontWeight.SemiBold else FontWeight.Normal)
                    }
                    Box(Modifier.fillMaxWidth().height(3.dp).background(if(index == selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface))
                }
            }
        }
        HorizontalDivider(thickness = 0.5.dp)
    }
}
@Composable internal fun ChoicePills(labels: List<Int>, selected: Int, change: (Int) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        labels.forEachIndexed { index, label ->
            Surface(onClick = { change(index) }, shape = RoundedCornerShape(20.dp),
                border = BorderStroke(1.dp, if(index == selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
                color = if(index == selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                contentColor = if(index == selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant) {
                Box(Modifier.heightIn(min = 48.dp).padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                    Text(stringResource(label), style = MaterialTheme.typography.bodySmall, fontWeight = if(index == selected) FontWeight.SemiBold else FontWeight.Normal)
                }
            }
        }
    }
}

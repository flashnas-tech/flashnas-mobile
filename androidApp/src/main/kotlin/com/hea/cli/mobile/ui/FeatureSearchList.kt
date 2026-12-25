package com.hea.cli.mobile.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.*
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import com.hea.cli.mobile.ui.localization.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.hea.cli.mobile.testhost.R

/** Only unused downward scroll at the start of the list reveals search. */
@Composable internal fun FeatureSearchList(query:String,onQuery:(String)->Unit,content:LazyListScope.()->Unit) {
    var revealed by remember { mutableStateOf(false) }
    val focus=LocalFocusManager.current
    val keyboard=LocalSoftwareKeyboardController.current
    BackHandler(revealed) { onQuery("");focus.clearFocus();keyboard?.hide();revealed=false }
    val list = rememberLazyListState()
    // Inserting a keyed header otherwise keeps the previous first card anchored above it.
    LaunchedEffect(revealed) { if(revealed) list.scrollToItem(0) }
    val threshold = with(LocalDensity.current) { 64.dp.toPx() }
    val connection = remember(list, threshold, revealed, query) {
        object:NestedScrollConnection {
            var distance=0f
            var upward=0f
            var started=false
            var startedAtTop=false
            override fun onPreScroll(available:Offset,source:NestedScrollSource):Offset {
                if(source==NestedScrollSource.UserInput) {
                    if(!started) {started=true;startedAtTop=!list.canScrollBackward}
                    if(available.y<0) {
                        distance=0f
                        if(revealed && query.isEmpty()) {
                            upward-=available.y
                            if(upward>=threshold) {focus.clearFocus();keyboard?.hide();revealed=false;upward=0f}
                        }
                    } else upward=0f
                }
                return Offset.Zero
            }
            override fun onPostScroll(consumed:Offset,available:Offset,source:NestedScrollSource):Offset {
                if(!revealed && startedAtTop && source==NestedScrollSource.UserInput && !list.canScrollBackward && available.y>0) {
                    distance+=available.y
                    return Offset(0f,available.y)
                }
                return Offset.Zero
            }
            override suspend fun onPreFling(available:Velocity):Velocity {
                if(!revealed && distance>=threshold && !list.canScrollBackward) revealed=true
                distance=0f;upward=0f;started=false;startedAtTop=false
                return Velocity.Zero
            }
        }
    }
    val searchLabel=stringResource(R.string.mobile_mini_search)
    LazyColumn(Modifier.widthIn(max=640.dp).fillMaxSize().nestedScroll(connection).semantics {
        customActions=listOf(CustomAccessibilityAction(searchLabel) {revealed=true;true})
    },state=list,contentPadding=PaddingValues(18.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        if(revealed) item(key="feature-search") {
            BasicTextField(query,onQuery,singleLine=true,modifier=Modifier.fillMaxWidth(),
                textStyle=MaterialTheme.typography.bodyLarge.copy(color=MaterialTheme.colorScheme.onSurface),
                cursorBrush=SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search),
                keyboardActions=KeyboardActions(onSearch={focus.clearFocus();keyboard?.hide()}),
                decorationBox={input ->
                    Row(Modifier.fillMaxWidth().heightIn(min=48.dp)
                        .background(MaterialTheme.colorScheme.surfaceContainer,RoundedCornerShape(12.dp)),
                        verticalAlignment=Alignment.CenterVertically) {
                        Icon(ImageVector.vectorResource(R.drawable.material_symbol_search),null,
                            Modifier.padding(horizontal=14.dp).size(20.dp),tint=MaterialTheme.colorScheme.onSurfaceVariant)
                        Box(Modifier.weight(1f).padding(vertical=8.dp)) {
                            if(query.isEmpty()) Text(searchLabel,color=MaterialTheme.colorScheme.onSurfaceVariant)
                            input()
                        }
                        if(query.isNotEmpty()) IconButton(onClick={onQuery("")}) {
                            Icon(ImageVector.vectorResource(R.drawable.material_symbol_close),stringResource(R.string.mobile_search_clear),Modifier.size(20.dp))
                        } else Spacer(Modifier.width(14.dp))
                    }
                })
        }
        content()
    }
}

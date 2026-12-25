package com.hea.cli.mobile.ui

import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import com.hea.cli.mobile.ui.localization.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.hea.cli.mobile.miniapp.MiniAppOrder
import com.hea.cli.mobile.testhost.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun MiniOrderEditor(model:AppModel,session:String,cancel:()->Unit,saved:(List<String>)->Unit) {
    var draft by remember(session) {mutableStateOf(MiniAppOrder.defaults)}
    var ready by remember(session) {mutableStateOf(false)}
    var failed by remember(session) {mutableStateOf(false)}
    var saving by remember(session) {mutableStateOf(false)}
    var retry by remember {mutableIntStateOf(0)}
    val scope=rememberCoroutineScope()
    val list=rememberLazyListState()
    var dragged by remember {mutableStateOf<String?>(null)}
    var target by remember {mutableStateOf<String?>(null)}
    var finger by remember {mutableFloatStateOf(0f)}
    val currentDraft by rememberUpdatedState(draft)
    fun move(id:String,to:Int) {draft=MiniAppOrder.move(draft,id,to)}
    LaunchedEffect(session,retry) {
        failed=false
        try {draft=model.miniAppOrder(session);ready=true}
        catch(e:CancellationException){throw e}catch(_:Exception){failed=true}
    }
    LaunchedEffect(dragged) {
        while(dragged!=null) {
            withFrameMillis { }
            val layout=list.layoutInfo
            val edge=64f
            val delta=when {finger<layout.viewportStartOffset+edge -> -10f;finger>layout.viewportEndOffset-edge -> 10f;else -> 0f}
            if(delta!=0f) list.scrollBy(delta)
            target=layout.visibleItemsInfo.minByOrNull {kotlin.math.abs(it.offset+it.size/2f-finger)}?.key as? String
        }
    }
    val up=stringResource(R.string.mini_order_up);val down=stringResource(R.string.mini_order_down)
    Dialog(onDismissRequest={if(!saving)cancel()},properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Scaffold(modifier=Modifier.fillMaxSize(),topBar={TopAppBar(
            title={Text(stringResource(R.string.mini_order_edit))},
            navigationIcon={TextButton(enabled=!saving,onClick=cancel){Text(stringResource(R.string.mobile_cancel))}},
            actions={TextButton(enabled=ready&&!saving,onClick={
                saving=true;failed=false
                scope.launch {try {val result=model.miniAppOrder(session,draft);saved(result)}
                    catch(e:CancellationException){throw e}catch(_:Exception){failed=true}finally{saving=false}}
            }) {Text(stringResource(R.string.mini_order_done))}}
        )}) {padding->
            Column(Modifier.padding(padding).fillMaxSize()) {
                if(failed) Row(Modifier.padding(16.dp),verticalAlignment=Alignment.CenterVertically) {
                    Text(stringResource(if(ready) R.string.mini_order_save_failed else R.string.mini_order_load_failed),Modifier.weight(1f),color=MaterialTheme.colorScheme.error)
                    if(!ready)TextButton(onClick={retry++}){Text(stringResource(R.string.mobile_retry))}
                }
                if(!ready&&!failed || saving) LinearProgressIndicator(Modifier.fillMaxWidth())
                LazyColumn(state=list,modifier=Modifier.weight(1f),contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                    items(draft,key={it}) {id->
                        val index=draft.indexOf(id)
                        val title=stringResource(miniTitle(id))
                        Surface(shape=MaterialTheme.shapes.large,color=if(target==id&&dragged!=null) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainer) {
                            Row(Modifier.fillMaxWidth().padding(start=16.dp,end=8.dp,top=12.dp,bottom=12.dp),verticalAlignment=Alignment.CenterVertically) {
                                Text(title,Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
                                var menu by remember {mutableStateOf(false)}
                                Box {
                                    TextButton(enabled=ready&&!saving,onClick={menu=true},modifier=Modifier.sizeIn(minWidth=48.dp,minHeight=48.dp)
                                        .semantics {
                                            contentDescription=title
                                            customActions=if(ready&&!saving) buildList {
                                                if(index>0)add(CustomAccessibilityAction(up){move(id,index-1);true})
                                                if(index<draft.lastIndex)add(CustomAccessibilityAction(down){move(id,index+1);true})
                                            } else emptyList()
                                        }.pointerInput(id,ready,saving) {
                                            if(ready&&!saving)detectDragGestures(
                                                onDragStart={offset->dragged=id;target=id;val row=list.layoutInfo.visibleItemsInfo.firstOrNull{it.key==id};finger=(row?.offset?:0)+offset.y},
                                                onDragCancel={dragged=null;target=null},
                                                onDragEnd={val to=currentDraft.indexOf(target);if(to>=0)move(id,to);dragged=null;target=null},
                                                onDrag={change,delta->change.consume();finger+=delta.y})
                                        }) {Text("☰")}
                                    DropdownMenu(menu,{menu=false}) {
                                        DropdownMenuItem(text={Text(up)},enabled=index>0,onClick={move(id,index-1);menu=false})
                                        DropdownMenuItem(text={Text(down)},enabled=index<draft.lastIndex,onClick={move(id,index+1);menu=false})
                                    }
                                }
                            }
                        }
                    }
                    item {TextButton(enabled=ready&&!saving,onClick={draft=MiniAppOrder.visible(emptyList(),draft)}){Text(stringResource(R.string.mini_order_reset))}}
                }
            }
        }
    }
}

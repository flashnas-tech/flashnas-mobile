package com.hea.cli.mobile.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import com.hea.cli.mobile.ui.localization.stringResource
import androidx.compose.ui.unit.dp
import com.hea.cli.common.session.AccountSession
import com.hea.cli.mobile.client.*
import com.hea.cli.mobile.testhost.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ServerUpdateSheet(model:AppModel,session:AccountSession,releaseId:String?=null,onReady:(()->Unit)?=null,dismiss:()->Unit) {
    var controller by remember(session,releaseId) {mutableStateOf<ServerUpdateController?>(null)}
    var check by remember(session,releaseId) {mutableStateOf<NasUpdateCheck?>(null)}
    var busy by remember(session,releaseId) {mutableStateOf(true)}
    var waiting by remember(session,releaseId) {mutableStateOf(false)}
    var failed by remember(session,releaseId) {mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    suspend fun run(apply:Boolean=false) {
        busy=true;failed=false
        try {
            val owner=controller ?: model.openUpdates(session).also {controller=it}
            if(apply) owner.start()
            waiting=owner.waiting
            if(owner.waiting) {
                if(owner.waitForReady()) {waiting=false;check=owner.check(releaseId)}
                else failed=true
            }else check=owner.check(releaseId)
            if(!owner.waiting && releaseId!=null && check?.reason=="ready" && check?.items?.isEmpty()==true) onReady?.invoke()
        }catch(e:CancellationException){throw e}
        catch(_:Exception){failed=true}
        finally {waiting=controller?.waiting==true;busy=false}
    }
    LaunchedEffect(session,releaseId){run()}
    ServerUpdatePane(dismiss) {
            Text(stringResource(R.string.mobile_server_updates),style=MaterialTheme.typography.titleLarge)
            Box(Modifier.fillMaxWidth().height(4.dp)) {
                key(session, releaseId) { PageRefreshLine(busy) }
            }
            check?.items?.forEach {item->
                Row(Modifier.fillMaxWidth()) {
                    Text(item.componentId,Modifier.weight(1f))
                    Text("${item.installedVersion ?: "—"} → ${item.targetVersion}")
                }
            }
            if(waiting) Text(stringResource(R.string.mobile_update_waiting))
            else check?.let {result->
                if(result.items.isEmpty()) Text(stringResource(when(result.reason) {
                    "ready", "noCompatibleRelease" -> R.string.mobile_update_current
                    "serverUpgradeRequired" -> R.string.mobile_update_on_nas
                    else -> R.string.mobile_update_unavailable
                }))
            }
            if(controller?.administrator==false && check?.items?.isNotEmpty()==true) Text(stringResource(R.string.mobile_update_admin))
            if(check?.reason=="moduleUnavailable") Text(stringResource(R.string.mobile_update_disabled))
            if(failed) Text(stringResource(R.string.mobile_update_failed),color=MaterialTheme.colorScheme.error)
            if(!waiting && controller?.administrator==true && check?.reason=="ready" && check?.items?.isNotEmpty()==true)
                Button(enabled=!busy,onClick={scope.launch{run(true)}}) {Text(stringResource(R.string.mobile_update_apply))}
            TextButton(enabled=!busy,onClick={scope.launch{run()}}) {Text(stringResource(if(waiting) R.string.mobile_retry else R.string.mobile_update_check))}
    }
}

@Composable
internal fun ServerUpdatePane(dismiss:()->Unit,content:@Composable ColumnScope.()->Unit) {
    PaneSheet(dismiss,compactHandle=true) {
        Column(Modifier.fillMaxWidth().padding(24.dp),verticalArrangement=Arrangement.spacedBy(12.dp),content=content)
    }
}

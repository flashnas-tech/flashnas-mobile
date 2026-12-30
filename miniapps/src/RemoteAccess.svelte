<script lang="ts">
 import {onMount,tick} from 'svelte';
 import {rpc,host} from './host';
 import {t} from './i18n';
 import missingPackage from './locales/access-package-missing.json';
 import cloudflareText from './locales/access-cloudflare.json';
 const cf=cloudflareText[document.documentElement.lang as keyof typeof cloudflareText]??cloudflareText.en;
 const consoleUrl='https://dash.cloudflare.com/?to=/:account/tunnels';
 import Icon from './Icon.svelte';
 import {preparationStage} from './preparationStage';
 import Sheet from './Sheet.svelte';
 type Provider='zeronews'|'tailcat'|'cloudflare'|'ngrok'|'custom';
 type Capability={provider:Provider;cloudflareOrigin?:string|null;available:boolean;installed:boolean;configured:boolean;componentId:string|null;retryAfterMillis?:number;canConfigure:boolean;canPrepare:boolean;canDisable:boolean};
 type Channel={enabled:boolean;autoStart:boolean;active:{provider:Provider;url:string|null}|null;connectionFailure:string|null;lastFailure:string|null};
 type View={channels:Partial<Record<Provider,Channel>>;customAddress:string|null;selected:Provider|null;enabled:boolean;autoStart:boolean;active:{provider:Provider;url:string|null}|null;pending:Provider|null;canManage:boolean;canDisable:boolean;reachable:boolean;uncertain:boolean;operationFailed:boolean;lastFailure:string|null;lastFailureProvider:Provider|null;connectionFailure:string|null;providers:Capability[]};
 import {reconcileReceipt,type Receipt as Preparation,type PreparationUi} from './downloadPreparation';
 let installAction=$state<'install'|'cancel'|null>(null);
 type Draft={token:string;address:string;auto:boolean;autoEdited:boolean;editing:boolean;retry:boolean};
 const providers:Provider[]=['zeronews','tailcat','ngrok','custom'];
 const label=(id:Provider)=>id==='custom'?t('remote.custom'):({zeronews:'ZeroNews',tailcat:'Tailcat',cloudflare:'Cloudflare Tunnel',ngrok:'ngrok'})[id];
 let {onOpenChange=(_:boolean)=>{},preparationUi}:{onOpenChange?:(open:boolean)=>void;preparationUi?:PreparationUi}=$props();
 let data=$state<View|null>(null),busy=$state(false),loading=$state(false),open=$state(false),screen=$state<'overview'|'edit'|'help'|'stop'>('overview');
 let chosen=$state<Provider>('zeronews'),drafts=$state<Partial<Record<Provider,Draft>>>({});
 let preparations=$state<Partial<Record<Provider,Preparation>>>({}),preparationBusy=$state(false),preparationWriting=$state(false),cancelWaiting=$state(false);
 let manager=$state(false),preparationReadFailed=$state(false);
 const official:Partial<Record<Provider,string>>={zeronews:'https://docs.zeronews.cc/faq/subscription/plan',tailcat:'https://github.com/tailscale/tailcat',cloudflare:'https://developers.cloudflare.com/tunnel/get-started/',ngrok:'https://ngrok.com/docs/pricing-limits/free-plan-limits/'};
 let setupOpen=$state(false),originNotice=$state(''),tokenError=$state('');
 let copyRevision=0;
 let notice=$state(''),pasteNotice=$state(''),pasteBusy=$state(false),unknown=$state(false);
 let preparationRequest=0,generation=0,readGeneration=0,pasteGeneration=0,editRevision=0,alive=true;
 let content=$state<HTMLElement>();
 const row=$derived(data?.providers.find(p=>p.provider===chosen));
 const draft=$derived(drafts[chosen]);
 const preparation=$derived(preparationUi&&data?.reachable&&!data.uncertain&&row?.installed&&!preparationWriting
  ? undefined : preparations[chosen]);
 const preparing=$derived(preparationWriting||preparation?.phase==='preparing');
 const writable=$derived(!!data?.canManage&&data.reachable&&!busy&&!unknown);
 const unsupported=$derived(chosen==='cloudflare'&&!row?.cloudflareOrigin);
 const canConfigure=$derived(writable&&!unsupported&&row?.canConfigure&&!preparing&&preparation?.phase!=='uncertain');
 const progress=$derived(preparation?.progress?.stage==='downloading'&&preparation.progress.totalBytes?preparation.progress.completedBytes/preparation.progress.totalBytes:undefined);
 const channel=$derived(data?.channels[chosen]);
 const connected=$derived(providers.filter(id=>isConnected(id)));
 const currentState=$derived(!data?t('状态未知'):data.pending&&providers.includes(data.pending)?t('正在连接…'):connected.length?t('已连接'):t('未连接'));
 function isConnected(id:Provider){const c=data?.channels[id];return !!(c?.enabled&&c.active&&!c.connectionFailure)}
 function channelState(id:Provider){const c=data?.channels[id];return data?.pending===id?t('正在连接…'):c?.connectionFailure==='stopFailed'?t('remote.stopFailed'):isConnected(id)?t('已连接'):c?.enabled?t('未连接'):t('未启用')}

 function ensureDraft(id:Provider){if(!drafts[id])drafts[id]={token:'',address:id==='custom'?(data?.customAddress??''):'',auto:data?.channels[id]?.autoStart??true,autoEdited:false,editing:false,retry:false}}
 function syncDrafts(value:View,submitted?:Provider){
  if(!value.reachable||value.uncertain){clearCloudflare();return}
  for(const id of providers){
   const item=drafts[id],current=value.channels[id];
   if(!item)continue;
   if(id===submitted)item.autoEdited=false;
   if(current&&!item.autoEdited)item.auto=current.autoStart;
  }
  const cfRow=value.providers.find(p=>p.provider==='cloudflare');
  if(!value.canManage||!cfRow?.cloudflareOrigin||!cfRow.available||!cfRow.installed||
   (cfRow.configured&&!drafts.cloudflare?.editing&&(drafts.cloudflare?.token||(chosen==='cloudflare'&&pasteBusy))))clearCloudflare();
 }
 function setSetup(value:boolean){
  setupOpen=value;copyRevision++;originNotice='';
 }
 function clearCloudflare(){
  if(drafts.cloudflare){drafts.cloudflare.token='';drafts.cloudflare.editing=false}
  if(chosen==='cloudflare'){pasteGeneration++;pasteBusy=false;pasteNotice=''}
  tokenError='';setSetup(false);
 }
 async function copyOrigin(){
  const value=row?.cloudflareOrigin;
  if(!setupOpen||!value||chosen!=='cloudflare'||!data?.reachable||!data.canManage||data.uncertain)return;
  const revision=++copyRevision;
  let result='';
  try{await navigator.clipboard.writeText(value);result=t('已复制')}
  catch{result=t('请长按地址选择并复制')}
  if(alive&&open&&revision===copyRevision&&value===row?.cloudflareOrigin)originNotice=result;
 }
 function failureMessage(code:string|null|undefined){
  switch(code){
   case 'stopFailed':return t('remote.stopFailed');
   case 'componentMissing':return t('组件未安装');
   case 'componentInvalid':return t('remote.componentInvalid');
   case 'configurationRequired':return t('remote.authorizationRequired');
   case 'invalidAddress':
    if(chosen!=='cloudflare')return t('remote.invalidAddress');
    if(data?.uncertain)return t('操作结果待确认，请刷新后重试');
    if(!data?.reachable)return t('remote.offline');
    if(data.pending===chosen)return t('正在连接…');
    // Use the current receipt, including a possible change of role or NAS capability.
    return data.canManage&&data.providers.some(p=>p.provider===chosen&&p.cloudflareOrigin)?cf.routeAdmin:cf.route;
   case 'identityMismatch':return t('remote.identityMismatch');
   case 'rateLimited':return t('remote.rateLimited');
   case 'gatewayRejected':return t('remote.gatewayRejected');
   case 'providerNotReady':
    // A failed start can remain in the channel while a new attempt is pending.
    if(data?.uncertain)return t('操作结果待确认，请刷新后重试');
    return data?.pending===chosen?t('正在连接…'):t('操作未完成，请刷新确认后重试');
   case 'unsupported':return t('暂不可用');
   case 'cancelled':return t('已取消');
   default:return code?t('操作未完成，请刷新确认后重试'):'';
  }
 }
 function statusMessage(){
  if(notice)return notice;
  if(tokenError)return tokenError;
  if(unknown||data?.uncertain||preparation?.phase==='uncertain')return t('操作结果待确认，请刷新后重试');
  if(data&&!data.reachable)return t('remote.offline');
  if(cancelWaiting)return t('正在取消');
  if(preparation?.phase==='failed')return t('组件准备未完成，请重试');
  if(preparation?.phase==='cancelled')return t('已取消');
  if(preparationWriting||preparation?.phase==='preparing')return preparationStage(preparation?.progress?.stage);
  if(busy)return t('处理中…');
  if(!row?.available)return t('暂不可用');
  if(row.retryAfterMillis)return t('remote.rateLimited');
  return failureMessage(channel?.lastFailure||channel?.connectionFailure)||(row?.componentId&&!row.installed?(manager?t('component.required'):t('component.askAdmin')):'');
 }
 export async function refresh(){
  if(loading||busy||!alive)return;
  const request=++readGeneration,id=chosen,scope=generation;loading=true;
  try{
   const value:View=await rpc('remote.view');
   if(!alive||request!==readGeneration)return;
   data=value;syncDrafts(value);
   if(value.reachable)manager=value.canManage;
   unknown=value.uncertain;notice='';
   // A live installed capability resolves a missing installation receipt. It
   // says nothing about configuration or the status of a different provider.
   if(preparationUi&&scope===generation&&id===chosen&&value.reachable&&!value.uncertain&&
    !preparationWriting&&value.providers.some(p=>p.provider===id&&p.installed)){
    delete preparations[id];
    cancelWaiting=false;
   }
  }
  catch{if(alive&&request===readGeneration){clearCloudflare();notice=t('连接信息暂不可用');if(data)data={...data,reachable:false,canManage:false,canDisable:false}}}
  finally{if(request===readGeneration)loading=false}
 }
 function show(){chosen=data?.selected&&providers.includes(data.selected)?data.selected:'zeronews';ensureDraft(chosen);generation++;screen='overview';open=true;onOpenChange(true);notice='';pasteNotice='';if(!preparationUi)preparations={};cancelWaiting=false;}
 function close(){clearCloudflare();generation++;pasteGeneration++;readGeneration++;loading=false;open=false;screen='overview';drafts={};if(!preparationUi)preparations={};installAction=null;preparationBusy=false;preparationWriting=false;pasteBusy=false;pasteNotice='';notice='';cancelWaiting=false;onOpenChange(false)}
 async function navigate(next:typeof screen){
  if(next!=='edit'){clearCloudflare();pasteGeneration++;pasteBusy=false;pasteNotice=''}
  if(next==='overview'&&draft){draft.token='';draft.editing=false;draft.retry=false}
  screen=next;await tick();content?.scrollTo({top:0});content?.querySelector<HTMLElement>('h3,button')?.focus({preventScroll:true})}
 function back(event:Event){
  if(!open||!content||(event.type==='keydown'&&(event as KeyboardEvent).key!=='Escape'))return;
  const sheet=content.closest('.sheet');
  if(!sheet||sheet!==[...document.querySelectorAll('.sheet')].at(-1))return;
  // Android sends a non-cancelable Escape to the window while a sheet is open.
  // Consume it before Sheet's close listener, but leave nested dialogs alone.
  event.preventDefault();event.stopImmediatePropagation();
  if(screen==='overview')close();
  else void navigate(screen==='edit'?'overview':'edit');
 }
 async function choose(id:Provider){
  if(!providers.includes(id)||busy||preparationWriting)return;
  if(chosen==='cloudflare'&&id!==chosen)clearCloudflare();
  generation++;pasteGeneration++;pasteBusy=false;pasteNotice='';notice='';cancelWaiting=false;
  chosen=id;preparationBusy=false;preparationReadFailed=false;ensureDraft(id);await navigate('edit');void observe();
 }
 async function observe(){
  if(!unsupported&&row?.componentId&&row.available&&(!preparationUi||!row.installed))await prepare('remote.preparation');
 }
 async function runPreparation(action:'install'|'cancel'|'refresh'){
  if(action==='refresh'){
   const current=generation;
   await refresh();
   if(alive&&open&&current===generation&&screen==='edit'&&data?.reachable&&!row?.installed)await observe();
  }else await prepare(action==='install'?'remote.prepare':'remote.cancelPreparation');
 }
 async function prepare(method:string){
  if(!providers.includes(chosen)||!open||preparationWriting||!alive||(preparationBusy&&method==='remote.preparation'))return;
  if(method==='remote.prepare'&&(!writable||!row?.canPrepare||preparing))return;
  if(method==='remote.cancelPreparation'&&(!writable||!preparation?.canCancel||cancelWaiting))return;
  const action=method==='remote.prepare'?'install':method==='remote.cancelPreparation'?'cancel':'read';
  if(preparationUi&&action!=='read'){
   if(preparationReadFailed||!preparation||preparation.reason==='otherOperation')return;
   if(action==='install'&&!['idle','failed','cancelled'].includes(preparation.phase))return;
   if(action==='cancel'&&preparation?.cancelState)return;
   installAction=action;
   // The sheet can be closed while the write is in flight. A later open must observe first.
   preparations[chosen]=reconcileReceipt(preparation,{phase:'uncertain',canCancel:false},action);
  }
  const request=++preparationRequest,g=generation,id=chosen;preparationBusy=true;preparationWriting=method!=='remote.preparation';
  try{
   const value:Preparation=await rpc(method,{provider:id});if(!alive||!open||g!==generation||request!==preparationRequest)return;
   preparationReadFailed=false;
   preparations[id]=preparationUi?reconcileReceipt(preparations[id],value,action):value;notice='';
   if(method==='remote.cancelPreparation')cancelWaiting=value.cancelState==='requested';
   if(['ready','failed','cancelled'].includes(value.phase))cancelWaiting=false;
   if(value.phase==='ready')await refresh();
  }catch(error){if(alive&&open&&g===generation&&request===preparationRequest){
   // A failed observation has not submitted anything. Keep any prior unknown
   // write intact, but do not invent one or hide the explicit download action.
   const code=error instanceof Error?error.message:'';
   if(preparationUi&&action==='read'){
    preparationReadFailed=true;
   }else if(action==='install'&&['permission_denied','authentication_required','session_closed','operation_pending'].includes(code)){
    preparations[id]={phase:'failed',canCancel:false};
    notice=code==='permission_denied'?t('没有执行此操作的权限'):code==='operation_pending'?t('操作结果待确认，请刷新后重试'):t('登录已失效，请返回 App 重新登录');
   }else if(preparationUi&&preparations[id]&&['preparing','ready','uncertain'].includes(preparations[id]!.phase)){
    preparations[id]=reconcileReceipt(preparations[id],{phase:'uncertain',canCancel:false},action);
    cancelWaiting=false;
   }else if(method==='remote.preparation')notice=t('连接信息暂不可用');
   else {preparations[id]={phase:'uncertain',canCancel:false};cancelWaiting=false}
  }}
  finally{if(g===generation&&request===preparationRequest){preparationBusy=false;preparationWriting=false;installAction=null}}
 }
 // Treat the dashboard's single install line as data. Never interpret shell syntax
 // or forward the line to the host. The host still independently checks the token.
 function tunnelToken(text:string):string{
  if(text.length>16384+128)return '';
  const token=text.trim().match(/^(?:(?:cloudflared(?:\.exe)?|sudo[ \t]+cloudflared)[ \t]+service[ \t]+install[ \t]+)?([A-Za-z0-9+/]+={0,2})$/)?.[1];
  if(!token||token.length>16384||token.length%4)return '';
  try{
   const json=atob(token);
   if(btoa(json)!==token)return '';
   const value=JSON.parse(json);
   if(!value||typeof value!=='object'||Array.isArray(value))return '';
   const keys=Object.keys(value);
   // The only allowed values are strings without colons. Reject duplicate fields
   // which JSON.parse alone would silently collapse.
   if(keys.length!==json.match(/:/g)?.length||keys.some(k=>!['a','t','s','e'].includes(k)||typeof value[k]!=='string'))return '';
   if(!['a','t','s'].every(k=>keys.includes(k))||!/^[A-Za-z0-9]+$/.test(value.a)||!value.s||(keys.includes('e')&&value.e!==''))return '';
   if(!/^[\da-f]{8}(?:-[\da-f]{4}){3}-[\da-f]{12}$/i.test(value.t)||value.t==='00000000-0000-0000-0000-000000000000')return '';
   return btoa(atob(value.s))===value.s?token:'';
  }catch{return ''}
 }
 function setToken(text:string,partial=false){
  if(!alive||!open||screen!=='edit'||!writable||preparing||!draft||unsupported||(row?.configured&&!draft.editing))return '';
  editRevision++;pasteNotice='';
  if(chosen==='cloudflare'){
   // Allow individual keystrokes while editing. Pasted data must be complete.
   const token=partial&&text.length<=16384&&/^[A-Za-z0-9+/]*={0,2}$/.test(text)?text:tunnelToken(text);
   tokenError=text&&!token?cf.invalid:'';notice='';draft.token=token;
  }else draft.token=text;
  return draft.token;
 }
 function inputToken(event:Event & {currentTarget:HTMLTextAreaElement}){
  const field=event.currentTarget,{inputType,data}=event as InputEvent;
  const partial=inputType?.startsWith('delete')||(inputType==='insertText'&&data?.length===1);
  const text=setToken(field.value,partial);
  if(field.value!==text)field.value=text;
 }
 function pasteToken(event:ClipboardEvent & {currentTarget:HTMLTextAreaElement}){
  if(chosen!=='cloudflare')return;
  const text=event.clipboardData?.getData('text/plain');
  if(!text)return; // WebViews without clipboardData still deliver the input event.
  event.preventDefault();
  event.currentTarget.value=setToken(text);
 }
 async function paste(){
  if(!open||screen!=='edit'||!writable||pasteBusy||preparing||!draft||unsupported||(row?.configured&&!draft.editing))return;
  const g=generation,p=++pasteGeneration,revision=editRevision,id=chosen;pasteBusy=true;pasteNotice='';
  const current=()=>alive&&open&&id===chosen&&g===generation&&p===pasteGeneration&&revision===editRevision;
  try{const text=await host('clipboard.readText');if(!current())return;
   if(typeof text!=='string')throw Error('clipboard_unavailable');
   if(!text.trim()){pasteNotice=t('剪贴板中没有文本');return}
   if(setToken(text))pasteNotice=t('已粘贴');
  }catch{if(current())pasteNotice=t('无法读取剪贴板，请长按输入框粘贴')}
  finally{if(p===pasteGeneration)pasteBusy=false}
 }
 async function control(method:'remote.configure'|'remote.disable'){
  if(!providers.includes(chosen)||!open||busy||!writable||preparing||pasteBusy||!draft||(method==='remote.configure'?!canConfigure:!row?.canDisable))return;
  const g=generation,id=chosen;const params:Record<string,unknown>=method==='remote.disable'?{provider:id}:{provider:id,autoStart:draft.auto};
  if(method==='remote.configure'){
   if(id==='custom')params.address=draft.address.trim();
   if(id==='cloudflare'&&(!row?.configured||draft.editing)){
    if(!draft.token||tunnelToken(draft.token)!==draft.token){draft.token='';tokenError=cf.invalid;return}
    params.token=draft.token;
    draft.token='';tokenError='';pasteNotice='';setSetup(false);
   }
   if(id==='zeronews'||id==='ngrok'){if(!row?.configured||draft.editing)params.token=draft.token.trim();if(id==='zeronews'&&draft.retry)params.retryBinding=true;}
  }
  if(method==='remote.disable')draft.autoEdited=false;
  readGeneration++;loading=false;busy=true;notice='';
  try{const value:View=await rpc(method,params);if(!alive||!open||g!==generation)return;
   data=value;unknown=value.uncertain;
   if(value.reachable)manager=value.canManage;
   syncDrafts(value,value.operationFailed?undefined:id);
   if(screen==='stop')await navigate('edit');
   if(!alive||!open||g!==generation)return;
   if(value.operationFailed||value.uncertain){notice=failureMessage(value.channels[id]?.lastFailure||value.channels[id]?.connectionFailure||(value.lastFailureProvider===id?value.lastFailure:null))||(value.uncertain?t('操作结果待确认，请刷新后重试'):t('操作未完成，请刷新确认后重试'));return}
   const saved=drafts[id];
   if(saved){saved.token='';saved.editing=false;saved.retry=false}
   pasteNotice='';
  }catch(error){if(alive&&open&&g===generation){
   const code=error instanceof Error?error.message:'';
   const messages:Record<string,string>={rate_limited:t('remote.rateLimited'),component_required:t('组件未安装'),permission_denied:t('没有执行此操作的权限'),authentication_required:t('登录已失效，请返回 App 重新登录'),session_closed:t('登录已失效，请返回 App 重新登录'),invalid_request:t('操作未完成，请刷新确认后重试')};
   if(id==='cloudflare'){
    messages.server_upgrade_required=cf.upgrade;
    messages.service_unavailable=t('连接信息暂不可用');
    if(code==='invalid_request'){tokenError=cf.invalid;messages.invalid_request=cf.invalid}
   }
   unknown=!Object.hasOwn(messages,code);notice=messages[code]||t('操作结果待确认，请刷新后重试');
   if(['permission_denied','authentication_required','session_closed'].includes(code)&&data){clearCloudflare();manager=false;data={...data,canManage:false,canDisable:false}}
   if(screen==='stop')await navigate('edit');
  }}
  finally{busy=false;if(alive&&g!==generation)void refresh()}
 }
 onMount(()=>{
  void refresh();let timer:ReturnType<typeof setTimeout>;
  const poll=async()=>{try{
   if(open&&!busy&&alive&&!document.hidden){
    if(screen==='edit'&&data?.reachable&&(preparation?.phase==='preparing'||preparation?.reason==='otherOperation'))await observe();
    else if(!preparationBusy)await refresh();
   }
  }finally{if(alive)timer=setTimeout(poll,3000)}};
  const externalFailed=()=>{notice=t('remote.linkFailed')};window.addEventListener('mini-external-open-failed',externalFailed);
  window.addEventListener('keydown',back,{capture:true});
  window.addEventListener('mini-back',back,{capture:true});
  window.addEventListener('pagehide',clearCloudflare);
  timer=setTimeout(poll,3000);
  return()=>{
   alive=false;generation++;readGeneration++;pasteGeneration++;drafts={};clearTimeout(timer);
   window.removeEventListener('mini-external-open-failed',externalFailed);
   window.removeEventListener('keydown',back,{capture:true});
   window.removeEventListener('mini-back',back,{capture:true});
   window.removeEventListener('pagehide',clearCloudflare);
  };
 });
</script>
<section class="card remote-card" data-testid="remote-access">
 <div class="section-heading"><h2 class="grow">{t('remote.title')}</h2><span class="status" role="status" class:green={connected.length>0&&data?.reachable!==false}>{data?.reachable===false?t('上次状态'):currentState}</span></div>
 <p>{connected.length?connected.map(label).join(' · '):data?t('remote.chooseHint'):''}</p>
 <button class="primary full" onclick={show} disabled={!data}>{data?.canManage?t('remote.manage'):t('remote.view')}</button>
 <div class="remote-card-notice" role="status">{!open?notice:''}</div>
</section>
{#if open}
 <Sheet fullPage title={t('remote.title')} close={close}>
  <div class="remote-content" bind:this={content}>
   {#if screen==='overview'||screen==='help'}
    {#if screen==='help'}<button class="subtle remote-back" onclick={()=>navigate('edit')}>{t('remote.back')}</button>{/if}
    {#if data?.reachable===false||notice}<p role="status">{data?.reachable===false?t('remote.offline'):notice}</p>{/if}
    <div class="remote-options">
     {#each providers as id (id)}
      <section class="remote-option" data-provider={id}>
       <button class="remote-configure" onclick={()=>choose(id)} disabled={busy||preparationWriting}>
        <strong>{label(id)}</strong><span class="remote-description">{t('remote.about.'+id)}</span>
        <small class:green={isConnected(id)}>{channelState(id)}</small>
       </button>
       {#if official[id]}<a class="remote-official" href={official[id]} rel="noreferrer noopener" aria-label={label(id)+' · '+t('remote.official')}>ⓘ</a>{/if}
      </section>
     {/each}
    </div>
   {:else if screen==='stop'}
    <h3 tabindex="-1">{label(chosen)} · {t('remote.stopQuestion')}</h3><p>{t('remote.stopHint')}</p>
    <button class="danger primary full" disabled={!writable||!row?.canDisable} onclick={()=>control('remote.disable')}>{t('remote.stop')}</button>
    <button class="subtle full" onclick={()=>navigate('edit')}>{t('取消')}</button>
   {:else if data&&draft&&providers.includes(chosen)}
    <button class="subtle remote-back" disabled={busy||preparationWriting} onclick={()=>navigate('overview')}>{t('remote.allMethods')}</button>
    <div class="remote-current">
     <h3 tabindex="-1">{label(chosen)}</h3><span>{data.reachable?channelState(chosen):t('上次状态')}</span>
     {#if chosen==='cloudflare'&&row?.cloudflareOrigin&&data.canManage&&data.reachable&&!data.uncertain}
      <button type="button" class="remote-official" aria-label={cf.help} aria-expanded={setupOpen} aria-controls="tunnel-setup" onclick={()=>setSetup(!setupOpen)}>ⓘ</button>
     {:else if official[chosen]}
      <a class="remote-official" href={official[chosen]} rel="noreferrer noopener" aria-label={t('remote.official')}>ⓘ</a>
     {/if}
    </div>
    <p class="remote-description">{t('remote.about.'+chosen)}</p>
    {#if chosen==='cloudflare'&&row?.cloudflareOrigin&&data.canManage&&data.reachable&&!data.uncertain}
     <div id="tunnel-setup" hidden={!setupOpen}>
      {#if setupOpen}
       <a class="remote-dashboard" href={consoleUrl} rel="noreferrer noopener">{cf.open}</a>
       <p class="remote-description">{cf.guide}</p>
       <p class="remote-description">{cf.originOnly}</p>
       <div class="remote-saved"><code class="remote-address" dir="ltr">{row.cloudflareOrigin}</code><button type="button" class="subtle" disabled={!writable} onclick={copyOrigin}>{t('复制')}</button></div>
       {#if originNotice}<div class="remote-paste-notice" role="status">{originNotice}</div>{/if}
       <p class="remote-description">{cf.hint}</p>
       <a class="remote-dashboard" href={official.cloudflare} rel="noreferrer noopener">{t('remote.official')}</a>
      {/if}
     </div>
    {/if}
    {#if unsupported&&data.reachable&&row?.available}
     <div class="remote-status"><span role="status">{cf.upgrade}</span><button class="subtle" disabled={busy||loading} onclick={()=>refresh()}>{t('刷新')}</button></div>
    {:else if row?.available&&!row.installed&&data.reachable&&manager&&preparation?.phase==='failed'&&preparation.reason==='noMatchingComponent'}
     <div class="remote-status">
      <span role="status">{notice||(missingPackage[document.documentElement.lang as keyof typeof missingPackage]??missingPackage.en)}</span>
      <button class="subtle" disabled={loading||busy||preparationBusy} onclick={()=>runPreparation('refresh')}>{t('刷新')}</button>
     </div>
    {:else if preparationUi&&row?.componentId&&row.available&&!row.installed&&chosen!=='custom'}
     {#key chosen}
      {#if notice&&data.reachable}<p role="status">{notice}</p>{/if}
      <preparationUi.Panel presentation={preparationUi.presentation} feature="access" method={label(chosen)}
       tool={chosen==='cloudflare'?'cloudflared':label(chosen)} receipt={preparation} writing={installAction}
       allowed={manager} offline={!data.reachable||unknown||data.uncertain||preparationReadFailed}
       busy={busy||preparationWriting||(preparationBusy&&preparation?.reason!=='otherOperation'&&!preparation?.canCancel)||
        (!row.canPrepare&&!preparation?.canCancel&&data.reachable&&!unknown&&!preparationReadFailed&&
         preparation?.reason!=='otherOperation'&&preparation?.phase!=='uncertain'&&preparation?.phase!=='ready')}
       run={runPreparation}/>
     {/key}
    {:else if statusMessage()}
     <div class="remote-status" data-testid="remote-status">
      <span role="status">{statusMessage()}{#if preparing&&progress!=null} {Math.round(100*progress)}%{/if}</span>
      {#if preparation?.canCancel&&!cancelWaiting&&data.canManage}
       <button class="subtle" disabled={preparationWriting||busy||!data.reachable} onclick={()=>prepare('remote.cancelPreparation')}>{t('取消')}</button>
      {:else if notice||unknown||!data.reachable||preparation?.phase==='uncertain'||
       (row?.installed&&data.pending!==chosen&&(channel?.lastFailure||channel?.connectionFailure)==='providerNotReady')}
       <button class="subtle" data-testid="remote-refresh" disabled={busy||preparationWriting} onclick={async()=>{await refresh();await observe()}}>{t('刷新')}</button>
      {:else if row?.canPrepare&&!row.installed&&!preparing}
       <button class="soft" data-testid="remote-download" disabled={!writable} onclick={()=>prepare('remote.prepare')}>{preparation?.phase==='failed'?t('重试'):t('下载')}</button>
      {/if}
     </div>
    {/if}
    {#if chosen==='cloudflare'&&!unsupported&&data.reachable&&!data.uncertain&&isConnected(chosen)&&channel?.active?.url}
     <p class="remote-address" dir="ltr">{channel.active.url}</p>
    {/if}
    {#if manager&&!unsupported&&(!row?.componentId||row.installed)&&(chosen!=='cloudflare'||row?.available)}
     <form method="post" aria-label={t('remote.title')} class="remote-form" onsubmit={e=>{e.preventDefault();void control('remote.configure')}}>
      {#if chosen==='cloudflare'||chosen==='zeronews'||chosen==='ngrok'}
       {#if row?.configured&&!draft.editing}<div class="remote-saved"><span>{t('remote.authorizationSaved')}</span><button type="button" class="subtle" disabled={!writable||preparing} onclick={()=>draft!.editing=true}>{t('编辑')}</button></div>
       {:else}
        <div class="relay-token-heading">
         <label for="remote-token">{t('授权码')}</label>
         {#if chosen==='cloudflare'&&row?.configured}<button type="button" class="subtle" disabled={busy} onclick={clearCloudflare}>{t('取消')}</button>{/if}
         <button type="button" class="subtle" disabled={!writable||pasteBusy||preparing} onclick={paste}>{t('粘贴')}</button>
        </div>
        <textarea id="remote-token" name={chosen==='cloudflare'?undefined:'token'} dir="ltr" value={draft.token}
         oninput={inputToken} onpaste={pasteToken} rows="4" maxlength={chosen==='cloudflare'?undefined:16384}
         autocomplete="off" autocapitalize="none" autocorrect="off" spellcheck="false"
         required={chosen==='cloudflare'||!row?.configured} disabled={!writable||preparing}
         placeholder={chosen==='cloudflare'?cf.paste:row?.configured?t('已保存，留空使用原授权码'):t('输入授权码')}></textarea>
        <div class="remote-paste-notice" role="status">{pasteNotice}</div>
       {/if}
       {#if chosen==='zeronews'&&channel?.lastFailure&&(!row?.configured||draft.editing)}<label class="check"><input name="retryBinding" type="checkbox" bind:checked={draft.retry} disabled={!writable||preparing}/>{t('已检查授权码并在云端处理旧绑定，重新尝试绑定')}</label>{/if}
      {:else if chosen==='custom'}
       <label for="remote-address">{t('服务器地址')}</label><input id="remote-address" name="address" type="url" inputmode="url" bind:value={draft.address} required maxlength="4096" pattern="https?://.+" autocomplete="off" autocapitalize="none" autocorrect="off" spellcheck="false" disabled={!writable||preparing} placeholder="https://nas.example.com/"/>
      {/if}
      <label class="check"><input name="autoStart" type="checkbox" bind:checked={draft.auto} onchange={()=>draft!.autoEdited=true} disabled={!writable||preparing}/>{t('随电脑自动启动')}</label>
      <button type="submit" class="primary full" data-testid="remote-enable" disabled={!canConfigure||pasteBusy}>{busy?t('处理中…'):t('保存并连接')}</button>
     </form>
    {/if}
    {#if manager&&(channel?.enabled||channel?.connectionFailure==='stopFailed')}<button class="danger subtle full" data-testid="remote-stop" disabled={!writable||!row?.canDisable||preparing} onclick={()=>navigate('stop')}>{t('remote.stop')}</button>
    {/if}
    <button class="row-button remote-help" onclick={()=>navigate('help')}><span class="grow">{t('remote.compare')}</span><Icon name="chevron"/></button>
   {/if}
  </div>
 </Sheet>
{/if}
<style>
 .remote-content{flex:1;min-height:0;overflow:auto;overscroll-behavior:contain;scroll-padding-block:1rem;padding-block-end:max(1rem,env(safe-area-inset-bottom,0px))}
 .remote-content button{min-block-size:48px}.remote-content h3{margin-block:1rem}.remote-content h3:focus-visible{outline:2px solid var(--accent);outline-offset:4px}
 .remote-current{display:flex;align-items:center;gap:.75rem}.remote-current h3{flex:1;margin-block:.5rem}.remote-current>span{font-size:.85rem;color:var(--muted)}
 .remote-status{display:flex;align-items:center;justify-content:space-between;gap:.5rem;min-block-size:56px}.remote-status span{overflow-wrap:anywhere}
 .remote-card-notice{min-block-size:1.5em;font-size:.85rem;color:var(--muted)}
 .remote-dashboard{display:inline-flex;align-items:center;min-block-size:48px;color:var(--accent);overflow-wrap:anywhere}
 button.remote-official{background:transparent;padding:0}
 .relay-token-heading{flex-wrap:wrap}
 .relay-token-heading label{flex:1;overflow-wrap:anywhere}
 .remote-address{min-inline-size:0;overflow-wrap:anywhere;-webkit-user-select:text;user-select:text}
 .remote-form textarea{font-family:ui-monospace,monospace;font-size:max(16px,1rem,1em);line-height:1.6;inline-size:100%;min-block-size:8rem;resize:vertical;overflow-wrap:anywhere}
 .remote-form input:not([type=checkbox]){font-size:max(16px,1rem,1em)}.remote-form .check{min-block-size:48px}.remote-form input[type=checkbox]{flex-shrink:0}
 .remote-paste-notice{min-block-size:1.6em;font-size:.85rem}.remote-saved{display:flex;justify-content:space-between;align-items:center;gap:.75rem;min-block-size:64px}
 .remote-help{margin-block-start:1rem;border-block-start:1px solid var(--line);padding-block:1rem}.remote-back{margin-inline-start:-.5rem}
 .remote-option{display:flex;align-items:center;border-block-end:1px solid var(--line);min-inline-size:0}
 .remote-configure{flex:1;min-inline-size:0;display:grid;gap:.15rem;text-align:start;padding:.5rem;background:transparent;color:inherit}
 .remote-description,.remote-configure small{font-size:.85rem;color:var(--muted);line-height:1.45;overflow-wrap:anywhere}
 .remote-official{display:inline-flex;min-inline-size:48px;min-block-size:48px;align-items:center;justify-content:center;color:var(--accent);text-decoration:none}
 @media(min-width:700px){.remote-content{padding-inline:1.5rem}.remote-options{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));column-gap:1rem}}
</style>

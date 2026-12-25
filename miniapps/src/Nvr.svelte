<script lang="ts">
 import {cameraAddressLabels} from './cameraAddress';
 import RetryNotice from './RetryNotice.svelte';
 import {recordingPoster} from './recordingPoster';
 import {downloadCaption,downloadPercent,openCaption,replayAction,type RecordingResult} from './recordingDownload';
 let tracked=$state(false),detailed=$state(false);
 let states=$state<Record<string,string>>({}),submitting=$state<Record<string,boolean>>({});
 let receipts=$state<Record<string,RecordingResult>>({});
 let downloadGeneration=0,sampling=false,refreshAll=false;
 const retryable=(state:string)=>['FAILED','CANCELLED','ORPHANED','MISSING'].includes(state);
 const settled=(state:string)=>state==='SUCCEEDED'||retryable(state)||state==='UNAVAILABLE';
 function resetDownloads(){
  downloadGeneration++;states={};submitting={};receipts={};refreshAll=true;
 }
 async function sampleDownloads(all=false){
  refreshAll ||= all;
  if(!tracked||disposed||mode!=='replay'||sampling||document.hidden)return;
  sampling=true;
  const full=refreshAll,generation=downloadGeneration,scope=recordsScope;
  refreshAll=false;
  try{
   const ids=records.map(record=>record.recordingId).filter(id=>!submitting[id]&&(full||states[id]&&!settled(states[id])));
   for(let i=0;i<ids.length;i+=100){
    const batch=ids.slice(i,i+100);
    const result=await host('transfer.downloadStates',{recordingIds:batch,details:detailed});
    if(disposed||generation!==downloadGeneration||scope!==recordsScope||mode!=='replay'){refreshAll=true;return}
    for(const id of batch){
     if(submitting[id])continue;
     const value=result[id];
     const receipt:RecordingResult|undefined=typeof value==='object'&&value?value:undefined;
     if(receipt)receipts[id]=receipt;else delete receipts[id];
     const next=receipt?.state||(typeof value==='string'?value:'');
     states[id]=detailed&&next==='SUCCEEDED'&&!receipt?.location&&!receipt?.inApp
       ?'UNAVAILABLE':next||(states[id]==='FAILED'?'FAILED':'');
    }
   }
  }catch{refreshAll=true}finally{sampling=false}
 }
 async function downloadRecording(record:any){
  const id=record.recordingId,scope=recordsScope,active=submitting;
  if(active[id]||states[id]&&!retryable(states[id]))return;
  active[id]=true;error='';
  const current=()=>!disposed&&scope===recordsScope&&active===submitting;
  try{
   const result=await host('transfer.download',{target:record.target,recordingId:id});
   if(current())states[id]=detailed&&result?.state==='SUCCEEDED'?'ACCEPTED':result?.state||'ACCEPTED';
  }catch{if(current())states[id]='FAILED'}finally{
   if(current()){downloadGeneration++;delete active[id];void sampleDownloads(true)}
  }
 }
 async function openRecording(id:string){
  if(playbackOpening||!detailed||states[id]!=='SUCCEEDED')return;
  const generation=++playGeneration,scope=recordsScope;
  const current=()=>!disposed&&generation===playGeneration&&scope===recordsScope;
  playbackOpening=true;playbackHandoff=true;playbackError='';
  try{
   const result=await host('transfer.download',{recordingId:id,open:true});
   if(!current()||result?.opened)return;
   downloadGeneration++;delete receipts[id];
   states[id]=result?.state==='MISSING'?'MISSING':'UNAVAILABLE';
  }catch{if(current()){playbackError=t('无法播放，请重试');void sampleDownloads(true)}}
  finally{if(current()){playbackOpening=false;playbackHandoff=false}}
 }
 let gallery=$state(false),replayView=$state('grid'),savingView=$state(false);
 const timeOfDay=(value:number)=>new Intl.DateTimeFormat(locale,{hour:'2-digit',minute:'2-digit',hourCycle:'h23'}).format(value);
 function duration(seconds:number){
  const total=Math.max(0,Math.floor(seconds)),hours=Math.floor(total/3600),minutes=Math.floor(total/60)%60;
  return (hours?hours+':'+String(minutes).padStart(2,'0'):String(minutes))+':'+String(total%60).padStart(2,'0');
 }
 async function toggleReplayView(){
  if(savingView)return;
  const next=replayView==='grid'?'list':'grid';
  replayView=next;
  if(gallery){savingView=true;try{await host('recording.view',{view:next})}catch{error=t('保存未完成，请刷新状态后重试')}finally{savingView=false}}
 }
 function selectRecording(record:any){if(clip?.recordingId!==record.recordingId)playbackError='';clip=record;exportStart=0;exportEnd=Math.min(10,record.durationSeconds)}
 function playRecording(record:any){
  if(playbackOpening)return;
  selectRecording(record);void play();
 }
 let browseScope=$state(0);
 import PageEnd from "./PageEnd.svelte";
 import {pullRefresh} from "./pullRefresh";
 import {spacePathLabel,type SpaceLabel} from './spaceLabels';
 import {t, number, dateTime, locale} from './i18n';
 import {entries,cameraName,cameraSearch,cameraSetup,extraCameraFields,type CameraEntry} from './cameraCatalog';
 import {onMount} from 'svelte';import Icon from './Icon.svelte';import Sheet from './Sheet.svelte';import DirectoryPicker from './DirectoryPicker.svelte';import {rpc,host} from './host';
 let directoryGeneration=0;
 let directoryLoading=$state(false);
 let queryGeneration=0,recordsGeneration=0,contextLoaded=false,discoveryGeneration=0;
 let discoveryBusy=$state(false);
 let queryLoading=$state(false),queryError=$state(''),camerasLoaded=$state(false);
 let recordsLoading=$state(false),recordsError=$state(''),recordsLoaded=$state(false),recordsScope='';
 let directoryRequest:{target:any;page:number;prepareSaved:boolean}={target:null,page:1,prepareSaved:false};
 let disposed=false,playGeneration=0;
 let playbackOpening=$state(false),playbackHandoff=$state(false),playbackError=$state('');
 async function closeLive(session:string){if(session)await rpc('nvr.live.close',{sessionId:session}).catch(()=>{})}
 function cancelPlayback(){playGeneration++;playbackOpening=false;playbackHandoff=false;const session=live;live='';void closeLive(session)}
 function setMode(value:string){cancelPlayback();mode=value;playbackError='';error='';if(value==='replay')void load()}

 let spaces=$state<SpaceLabel[]>([]);
 const pathLabel=(target:{spaceId:string;path:string})=>spacePathLabel(spaces,target,t('个人空间'),t('空间根目录'));
 let recordNotice=$state<{cameraId:string, message:string}|null>(null);
 let cameras=$state<any[]>([]),selected=$state(''),mode=$state('live'),day=$state(new Date().getFullYear()+'-'+String(new Date().getMonth()+1).padStart(2,'0')+'-'+String(new Date().getDate()).padStart(2,'0')),records=$state<any[]>([]),sheet=$state(''),error=$state(''),operationBusy=$state(false),admin=$state(false);
 const busy=$derived(operationBusy||directoryLoading||queryLoading||recordsLoading||discoveryBusy);
 let source=$state('rtsp'),address=$state(''),username=$state(''),password=$state(''),region=$state('cn'),found=$state<any[]>([]),challenge=$state<any>(null),answer=$state(''),setupId=$state<string|null>(null);
 let showPassword=$state(false),showCaptcha=$state(false);
 let selectedDiscoveries=$state<string[]>([]),addedDiscoveries=$state<string[]>([]),bindingIds:Record<string,string>={};
 let bindFailures=$state<Record<string,string>>({});
 let directoryDevices=$state(false);
 function toggleDiscovery(id:string){selectedDiscoveries=selectedDiscoveries.includes(id)?selectedDiscoveries.filter(x=>x!==id):[...selectedDiscoveries,id]}

 let search=$state(''),chosen=$state<CameraEntry>(entries[0]),options=$state<Record<string,string>>({}),acceptLimited=$state(false);
 let matches=$derived(cameraSearch(search)),setup=$derived(cameraSetup(chosen)),canonical=$derived(setup.canonicalProviderId);
 let addressMode=$derived(['generic-config','source-address','source-combination'].includes(setup.setupMethod));
 let accountMode=$derived(['vendor-account','local-address'].includes(setup.setupMethod));
 const fieldLabels:Record<string,string>={apiId:'API ID',apiKey:'API Key',pin:t('配对码'),code:t('验证码'),clientId:'Client ID',clientSecret:'Client Secret',refreshToken:'Refresh Token',projectId:'Project ID'};
 function clearSetup(){discoveryGeneration++;discoveryBusy=false;selectedDiscoveries=[];addedDiscoveries=[];bindingIds={};bindFailures={};showCaptcha=false;address='';username='';password='';showPassword=false;region='cn';options={};answer='';challenge=null;setupId=null;found=[];acceptLimited=false;error=''}
 function selectCamera(entry:CameraEntry){clearSetup();chosen=entry;source=entry.providerId;sheet='credentials'}
 function reselectModel(){if(operationBusy)return;clearSetup();sheet='add'}
 function addCamera(){if(operationBusy)return;clearSetup();search='';sheet='add'}
 let policy=$state('off'),retention=$state(7),quota=$state(50),start=$state('08:00'),end=$state('18:00'),week=$state<number[]>([0,1,2,3,4]),revision=$state(0);
 let directory=$state<any>(null),directories=$state<any[]>([]),directoryPage=$state(1),moreDirectories=$state(false),directoryLabel=$state(''),clip=$state<any>(null),exportStart=$state(0),exportEnd=$state(1),live=$state('');
 let camera=$derived(cameras.find(c=>c.cameraId===selected)||cameras[0]);
 const stamp=(time:number)=>dateTime(time);
 const size=(bytes:number)=>`${number(bytes/1024/1024)} MB`;
 function syncRecordScope(){
  const scope=JSON.stringify([admin?selected:'',day]);
  if(scope===recordsScope)return;
  if(mode==='replay')cancelPlayback();playbackError='';recordsScope=scope;resetDownloads();recordsGeneration++;records=[];recordsLoaded=false;recordsError='';recordsLoading=false;clip=null;
 }
 async function loadRecordings(){
  syncRecordScope();if(disposed||!admin||!selected)return;
  const generation=++recordsGeneration,cameraId=selected,recordDay=day;
  const current=()=>!disposed&&generation===recordsGeneration&&cameraId===selected&&recordDay===day;
  recordsLoading=true;
  try{const result=await rpc('nvr.recordings.list',{cameraId,day:recordDay||null});
   if(!current())return;
   records=[...result.items].sort((a,b)=>b.startedAt-a.startedAt);recordsLoaded=true;recordsError='';void sampleDownloads(true);
   if(clip){clip=records.find(record=>record.recordingId===clip.recordingId)||null;if(!clip)playbackError=''}
  }catch{if(current())recordsError=t('暂时无法获取')}
  finally{if(current())recordsLoading=false}
 }
 async function load(){
  if(disposed)return;
  const generation=++queryGeneration,current=()=>!disposed&&generation===queryGeneration;
  syncRecordScope();queryLoading=true;
  let failure=t('无法获取账户信息');
  try{
   if(!contextLoaded){const context=await host('context');if(!current())return;admin=context.admin;canEditAddress=context.editCameraHost===true;tracked=context.tracksDownloads===true;detailed=tracked&&context.recordingResults===true;gallery=context.recordingGallery===true;
    if(gallery){const preference=await host('recording.view').catch(()=>null);if(!current())return;replayView=preference==='list'?'list':'grid'}contextLoaded=true;}
   failure=t('无法获取摄像头信息');
   const result=await rpc('nvr.cameras.list');if(!current())return;
   cameras=result.items;camerasLoaded=true;queryError='';
   if(!cameras.some(c=>c.cameraId===selected)){cancelPlayback();playbackError='';selected=cameras[0]?.cameraId||''}
   queryLoading=false;await loadRecordings();
  }catch{if(current())queryError=failure}
  finally{if(current())queryLoading=false}
 }
 onMount(()=>{disposed=false;const mediaClosed=(event:Event)=>{if((event as CustomEvent).detail?.sessionId===live)live=''};window.addEventListener('mini-media-closed',mediaClosed);void load();host('fs.list').then(result=>{if(!disposed)spaces=result.spaces}).catch(()=>{});const downloadsTimer=window.setInterval(()=>void sampleDownloads(),2000);const timer=window.setInterval(()=>{const session=live;if(session)rpc('nvr.live.keep',{sessionId:session}).catch(()=>{if(!disposed&&live===session){live='';playbackError=t('实时连接已断开')}});},10000);return()=>{disposed=true;clearInterval(downloadsTimer);clearSetup();queryGeneration++;recordsGeneration++;playGeneration++;directoryGeneration++;window.removeEventListener('mini-media-closed',mediaClosed);clearInterval(timer);if(live)rpc('nvr.live.close',{sessionId:live}).catch(()=>{})}});
 async function action(method:string,params:Record<string,unknown>={}){
  if(operationBusy)return;
  error='';recordNotice=null;operationBusy=true;
  try{
   const value=await rpc(method,params);
   if(method==='nvr.cameras.record'){
    if(value.recording!==params.recording)error=t("操作未完成，请刷新确认后重试");
    else recordNotice={cameraId:value.cameraId,message:value.recording?t("正在录像"):t("已暂停")};
   }
   sheet='';await load();return value;
  }catch{error=t("操作未完成，请刷新确认后重试")}finally{operationBusy=false}
 }
 async function choose(id:string){cancelPlayback();selected=id;clip=null;playbackError='';await load()}
 async function play(){
  if(playbackOpening||!camera||mode==='replay'&&!clip)return;
  const generation=++playGeneration,cameraId=camera.cameraId,target=clip?.target,playMode=mode;
  playbackOpening=true;playbackHandoff=false;playbackError='';error='';
  const current=()=>!disposed&&generation===playGeneration;
  let openedSession='';
  try{
   const previous=live;live='';await closeLive(previous);if(!current())return;
   if(playMode==='live'){
    const opened=await rpc('nvr.live.open',{cameraId});openedSession=opened.sessionId;
    if(!current()){await closeLive(openedSession);return}
    live=openedSession;playbackHandoff=true;
    await host('media.play',{sessionId:openedSession,target:opened.target});
   }else{playbackHandoff=true;await host('media.play',{target})}
  }catch{
   void closeLive(openedSession);
   if(current()){if(live===openedSession)live='';playbackError=t('视频暂不可用')}
  }finally{if(current()){playbackOpening=false;playbackHandoff=false}}
 }
 function restartChallenge(){if(busy)return;challenge=null;setupId=null;answer='';showCaptcha=false;void discover({preventDefault(){}} as SubmitEvent)}
 async function discover(e:SubmitEvent){
  e.preventDefault();if(disposed||sheet!=='credentials'||busy)return;
  const generation=++discoveryGeneration,modelId=chosen.id;
  const current=()=>!disposed&&generation===discoveryGeneration&&sheet==='credentials'&&chosen.id===modelId;
  const params={source,modelId:modelId.startsWith('provider:')?null:modelId,options:{...options},username,password,region,address:address.trim(),challenge:answer||null,setupId};
  discoveryBusy=true;error='';
  try{const value=await rpc('nvr.cameras.discover',params);if(!current())return;
   found=value.items;selectedDiscoveries=[];addedDiscoveries=[];bindingIds={};bindFailures={};showCaptcha=false;challenge=value.challenge;setupId=value.setupId;answer='';
   if(!challenge){password='';showPassword=false;options={};sheet='found'}
  }catch(e){if(current())error=challenge&&e instanceof Error&&e.message==='not_found'?t('验证已过期，请重新获取验证码'):e instanceof Error && e.message==='provider_authentication_failed'?t('厂商未接受登录，请在厂商App确认账号可登录后重试'):t('连接失败，请检查账号、地址和区域')}
  finally{if(!disposed&&generation===discoveryGeneration)discoveryBusy=false}
 }

 async function bindSelected(){
  if(operationBusy||sheet!=='found')return;
  const generation=discoveryGeneration,items=found.filter(item=>selectedDiscoveries.includes(item.discoveryId)&&!addedDiscoveries.includes(item.discoveryId));
  operationBusy=true;error='';
  try{
   for(const item of items){
    if(disposed||generation!==discoveryGeneration||sheet!=='found')break;
    const id=item.discoveryId;bindingIds[id] ||= crypto.randomUUID().replaceAll('-','');
    try{
     const value=await rpc('nvr.cameras.bindDiscovered',{cameraId:bindingIds[id],discoveryId:id,name:item.name});
     if(disposed||generation!==discoveryGeneration)break;
     addedDiscoveries=[...addedDiscoveries,id];selectedDiscoveries=selectedDiscoveries.filter(x=>x!==id);
     const failures={...bindFailures};delete failures[id];bindFailures=failures;
     selected=value.cameraId;
    }catch{if(!disposed&&generation===discoveryGeneration)bindFailures={...bindFailures,[id]:t('添加未完成，请重试')};}
   }
   if(!disposed&&generation===discoveryGeneration)await load();
  }finally{operationBusy=false}
 }

 function retentionNotice(days:number,limit:number){
  return days>0&&limit>0?t('nvr.rollingRetention',{days:number(days),size:number(limit)}):'';
 }
 let canEditAddress=$state(false),editId=$state(''),newHost=$state(''),addressError=$state('');
 let hostPreview=$state<{ticket:string,jpeg:string}|null>(null);
 const addressLabels=$derived(cameraAddressLabels(locale));
 function editAddress(){
  editId=camera.cameraId;newHost=camera.editableHost;hostPreview=null;addressError='';sheet='address';
 }
 async function previewAddress(){
  if(operationBusy||!newHost.trim())return;
  operationBusy=true;addressError='';hostPreview=null;
  try{
   const result=await rpc('nvr.cameras.previewHost',{cameraId:editId,host:newHost.trim()});
   if(!disposed&&sheet==='address')hostPreview=result;
  }catch{addressError=addressLabels.previewError}
  finally{operationBusy=false}
 }
 async function submitAddress(event:SubmitEvent){
  event.preventDefault();
  if(operationBusy||!newHost.trim())return;
  operationBusy=true;addressError='';
  try{
   await rpc('nvr.cameras.changeHost',{cameraId:editId,host:newHost.trim()});
   sheet='';hostPreview=null;await load();
  }catch{addressError=t('保存未完成，请刷新状态后重试')}
  finally{operationBusy=false}
 }
 function settings(){policy=camera.policy?.mode||'off';revision=camera.policy?.revision||0;retention=camera.keepDays;quota=camera.maxBytes/1073741824;const w=camera.policy?.windows?.[0];if(w){week=w.days;start=w.start;end=w.end}sheet='policy'}
 async function savePolicy(e:SubmitEvent){e.preventDefault();operationBusy=true;try{await rpc('nvr.recordings.retention',{cameraId:camera.cameraId,keepDays:retention,maxBytes:Math.round(quota*1073741824)});await rpc('nvr.policy.set',{policy:{cameraId:camera.cameraId,mode:policy,revision:revision+1,windows:policy==='schedule'?[{days:week,start,end}]:[]},expectedRevision:revision});sheet='';await load()}catch{error=!camera.destination&&policy!=='off'?t("保存未完成，请刷新确认；开启录像前请选择存储目录"):t("保存未完成，请刷新状态后重试")}finally{operationBusy=false}}
 function closeSheet(){if(showCaptcha){showCaptcha=false;return}if(operationBusy)return;directoryGeneration++;if(directoryLoading)directoryLoading=false;if(['add','credentials','found'].includes(sheet))clearSetup();sheet='';password='';options={};answer='';challenge=null;setupId=null}
 let folderName=$state(''),creatingFolder=$state(false),folderError=$state('');
 async function createFolder(){
   if(!directory||busy||!folderName.trim())return;
   const generation=directoryGeneration;
   operationBusy=true;folderError='';
   try{
     const created=await rpc('storage.mkdir',{parent:directory,name:folderName.trim(),conflict:'fail'});
     if(!disposed&&generation===directoryGeneration)await browse(created.location);
   }catch(e){if(!disposed&&generation===directoryGeneration)folderError=e instanceof Error?e.message:t('操作未完成，请刷新确认后重试')}
   finally{operationBusy=false}
 }
 async function openDevices(){
   const generation=++directoryGeneration;directoryDevices=true;directoryLoading=true;error='';directories=[];directory=null;directoryLabel=t('存储设备');moreDirectories=false;
   try{
     const result=await host('fs.list',{includeDevices:true});
     if(generation===directoryGeneration)directories=(result.devices||[]).flatMap((d:any)=>d.entries.filter((e:any)=>e.writable).map((e:any)=>({name:d.name+(d.entries.length>1?' / '+e.name:''),target:e.target})));
   }catch{if(generation===directoryGeneration)error=t('无法读取电脑目录')}
   finally{if(generation===directoryGeneration)directoryLoading=false}
 }
 async function browse(target:any=null,page=1,prepareSaved=false){creatingFolder=false;folderName='';folderError='';directoryDevices=false;const generation=++directoryGeneration;directoryRequest={target,page,prepareSaved};if(page===1)browseScope++;directoryLoading=true;error='';if(page===1&&JSON.stringify(target)!==JSON.stringify(directory)){directories=[];moreDirectories=false;directory=target;directoryPage=1;}sheet='directory';directoryLabel=target?pathLabel(target):t('选择空间');try{
   if(prepareSaved && target){
    await rpc('nvr.cameras.destination',{cameraId:camera.cameraId,destination:target});
    if(generation!==directoryGeneration)return;
   }
   const result=await host('fs.list',target?{target,page}:{});if(generation!==directoryGeneration)return;if(!target){spaces=result.spaces;}directory=target;directoryPage=page;directoryLabel=target?pathLabel(target):t("选择空间");const items=target?result.files.filter((f:any)=>f.kind==='directory').map((f:any)=>({name:f.name,target:f.location})):result.spaces.filter((s:any)=>s.writable&&s.kind!=='direct').flatMap((s:any)=>s.roots.map((path:string)=>({name:(s.kind==='personal'?t('个人空间'):s.name)+(path?' / '+path:''),target:{spaceId:s.spaceId,path}})));const previousCount=directories.length;directories=[...new Map((page===1?items:[...directories,...items]).map((item:{name:string;target:{spaceId:string;path:string}})=>[JSON.stringify(item.target),item])).values()];moreDirectories=!!result.pagination?.hasMore&&!!result.files?.length&&(page===1||directories.length>previousCount);sheet='directory'}catch{if(generation===directoryGeneration)error=t("无法读取电脑目录")}finally{if(generation===directoryGeneration){directoryLoading=false}}}
 async function parent(){if(!directory)return browse();const path=directory.path;if(!path)return browse();return browse({...directory,path:path.split('/').slice(0,-1).join('/')})}
</script>
<svelte:document onvisibilitychange={()=>{if(!document.hidden)void sampleDownloads(true)}}/>
<main use:pullRefresh={{enabled:()=>!busy&&!sheet&&!playbackOpening,refresh:load}}>
<div class="page-heading">
 <div class="camera-summary">
  {#if camerasLoaded}
   {#if cameras.length===1 && camera}
    <strong title={camera.name}>{camera.name}</strong>
    <small><i class:online={camera.online}></i>{camera.recording?t("正在录像"):camera.online?t("在线"):t("未连接")}</small>
   {:else}
    <p>{t('摄像头概况',{total:cameras.length,recording:cameras.filter(c=>c.recording).length})}</p>
   {/if}
  {/if}
 </div>
 <button class="icon-button" aria-label={t("刷新")} disabled={busy} onclick={load}><Icon name="refresh"/></button>
 {#if admin}
  <button class="icon-button" aria-label={t("添加摄像头")} onclick={addCamera}><Icon name="plus"/></button>
  <button class="icon-button" aria-label={t("录像设置")} disabled={!camera} onclick={settings}><Icon name="settings"/></button>
 {/if}
</div>
{#if queryError&&!sheet}<RetryNotice message={queryError} disabled={busy} retry={load}/>{/if}
{#if playbackError&&!sheet}<RetryNotice message={playbackError} retry={play} disabled={busy||playbackOpening}/>{/if}
{#if error&&!sheet}<RetryNotice message={error} disabled={busy} retry={load}/>{/if}
{#if camera}<div class="camera-layout" class:single={cameras.length===1}>
{#if cameras.length>1}
 <div class="camera-list">
  {#each cameras as c (c.cameraId)}
   <button class:active={c.cameraId===selected} aria-pressed={c.cameraId===selected}
     disabled={playbackHandoff} onclick={()=>choose(c.cameraId)}>
    <i class:online={c.online}></i>
    <span><strong title={c.name}>{c.name}</strong><small>{c.recording?t("正在录像"):c.online?t("在线"):t("未连接")}</small></span>
   </button>
  {/each}
 </div>
{/if}
<div class="camera-content">
{#if admin}
 <div class="camera-modes">
  <div class="tabs">
   <button class:active={mode==='live'} aria-pressed={mode==='live'} disabled={playbackHandoff} onclick={()=>setMode('live')}>{t("实时")}</button>
   <button class:active={mode==='replay'} aria-pressed={mode==='replay'} disabled={playbackHandoff} onclick={()=>setMode('replay')}>{t("回放")}</button>
  </div>
  <button class="subtle" onclick={()=>sheet='manage'}>{t("管理")}</button>
 </div>
{/if}
{#if mode==='live'}<div class="camera-screen" aria-busy={playbackOpening}>
{#if playbackOpening}<div class="camera-wait" role="status" aria-live="polite"><span class="loading-spinner" aria-hidden="true"></span><span>{playbackHandoff?t("正在加载画面…"):t("正在连接摄像头…")}</span>{#if !playbackHandoff}<button class="subtle" onclick={cancelPlayback}>{t("取消")}</button>{/if}</div>
{:else}<button class="camera-center-play" aria-label={t("播放")} disabled={busy} onclick={play}><Icon name="play" size={30}/></button>{/if}
{#if live&&!playbackOpening}<div class="camera-toolbar"><span class="grow"></span><button onclick={cancelPlayback}>{t("结束实时")}</button></div>{/if}</div>
{/if}{#if mode==='live'&&admin}{#if recordNotice?.cameraId===camera.cameraId}<p role="status">{recordNotice?.message}</p>{/if}<div class="actions"><button class="soft full" disabled={busy||(!camera.recording&&!camera.destination)} onclick={()=>action('nvr.cameras.record',{cameraId:camera.cameraId,recording:!camera.recording})}><Icon name={camera.recording?'pause':'record'} size={18}/>{camera.recording?t("暂停录像"):t("开始录像")}</button></div><p class="caption">{camera.policy?.mode==='off'?t("自动录像已关闭"):camera.policy?.mode==='schedule'?t("按计划录像"):t("全天录像")}</p><p>{retentionNotice(camera.keepDays,camera.maxBytes/1073741824)}</p>{#if !camera.destination}<button class="soft full" onclick={()=>browse()}>{t("选择录像存储目录")}</button>{/if}
{:else if mode==='replay'}<div class="replay-tools"><input type="date" aria-label={t("录像日期")} bind:value={day} onchange={event=>{day=event.currentTarget.value;clip=null;loadRecordings()}}/><button class="icon-button" disabled={savingView} aria-label={replayAction(replayView==='grid'?0:1)} onclick={toggleReplayView}>{#if replayView==='grid'}<Icon name="list"/>{:else}<span class="grid-glyph" aria-hidden="true"></span>{/if}</button></div>{#if recordsError&&!sheet}<RetryNotice message={recordsError} disabled={busy} retry={loadRecordings}/>{/if}{#if recordsLoading&&!recordsLoaded}<p role="status">{t("正在加载…")}</p>{/if}<div class="replay-collection" class:grid={replayView==='grid'}>
{#each records as record (JSON.stringify([record.recordingId,record.target]))}
 {@const id=record.recordingId}
 {@const state=states[id]}
 {@const local=detailed&&state==='SUCCEEDED'}
 {@const running=state==='RUNNING'}
 {@const percent=downloadPercent(receipts[id])}
 <article class:local>
 <button class="recording-play" disabled={playbackOpening} aria-label={t('播放')+' · '+stamp(record.startedAt)} onclick={()=>playRecording(record)}>
  <span class="frame"><Icon name="video"/>{#if gallery}<span class="poster" use:recordingPoster={record.target}></span>{/if}
   <span class="duration">{duration(record.durationSeconds)}</span></span>
  <span class="meta"><strong>{timeOfDay(record.startedAt)}</strong>
   <small>{record.clip?t("· 已保存片段").replace(/^· /,'')+' · ':''}{submitting[id]?t('正在加载…'):state?downloadCaption(state,receipts[id]):size(record.bytes)}</small>
   {#if running}
    <span class="record-progress" class:unknown={percent===null} role="progressbar" aria-label={t('下载中')} aria-valuenow={percent??undefined}>
     <span style:width={percent===null?'36%':percent+'%'}></span>
    </span>
   {/if}
  </span>
 </button>
 {#if local}
  <button class="icon-button download-action local-open" aria-label={openCaption()+' · '+timeOfDay(record.startedAt)} disabled={playbackOpening} onclick={()=>openRecording(id)}><Icon name="play" size={18}/><span>{openCaption()}</span></button>
 {:else if state==='UNAVAILABLE'}
  <button class="icon-button download-action" aria-label={t('重试')+' · '+timeOfDay(record.startedAt)} onclick={()=>sampleDownloads(true)}><Icon name="refresh"/></button>
 {:else}
  <button class="icon-button download-action" aria-label={t('下载到手机')+' · '+timeOfDay(record.startedAt)} disabled={submitting[id]||!!state&&!retryable(state)} onclick={()=>downloadRecording(record)}><Icon name="download"/></button>
 {/if}
 <button class="icon-button more-action" aria-label={t('管理')+' · '+timeOfDay(record.startedAt)} onclick={()=>{selectRecording(record);sheet='recording'}}><Icon name="more"/></button>
 </article>
{/each}</div>{#if recordsLoaded&&!recordsLoading&&!recordsError&&!records.length}<div class="empty">{t("当天没有录像")}</div>{/if}
{/if}</div></div>
{:else if camerasLoaded&&!queryLoading&&!queryError}<div class="empty"><Icon name="camera" size={42}/><h2>{t("暂无摄像头")}</h2>{#if admin}<button class="primary" onclick={addCamera}>{t("添加摄像头")}</button>{/if}</div>{:else if !camerasLoaded&&!queryError}<div class="empty" role="status">{t("正在加载…")}</div>{/if}</main>
{#if sheet}<Sheet fullPage={sheet==='directory'} scrollKey={`${sheet}:${JSON.stringify(directory)}`} refresh={()=>directoryDevices?openDevices():browse(directory,1,directoryRequest.prepareSaved)} refreshEnabled={()=>sheet==='directory'&&!busy} title={{address:addressLabels.title,recording:clip?stamp(clip.startedAt):'',add:t("添加摄像头"),credentials:t("连接摄像头"),found:t("选择摄像头"),policy:t("录像设置"),manage:t("摄像头管理"),remove:t("移除摄像头？"),export:t("另存录像片段"),delete:t("删除录像？"),directory:t("录像存储目录")}[sheet]||''} close={closeSheet}>
{#if sheet==='add'}<label>{t("搜索品牌、型号或协议")}<input type="search" bind:value={search}/></label><p class="caption">{t("未列出型号可使用通用协议连接")}</p>{#each matches as item}<button class="row-button" onclick={()=>selectCamera(item)}><Icon name="camera"/><span class="grow"><strong>{cameraName(item,locale)}</strong><small>{item.model||item.providerId}{item.supportLevel==='limited'?' · '+t("有限支持"):''}</small></span><Icon name="chevron"/></button>{/each}{#if !matches.length}<p>{t("未找到匹配的摄像头")}</p>{/if}
{:else if sheet==='credentials'}<button class="subtle" disabled={operationBusy} onclick={reselectModel}>{t('更换型号')}</button><form onsubmit={discover}><p>{cameraName(chosen,locale)}</p>
{#if chosen.supportLevel==='limited'}<label class="check"><input type="checkbox" bind:checked={acceptLimited}/>{t("了解有限支持，继续连接")}</label>{/if}
{#if addressMode}<label>{t("视频地址")}<textarea bind:value={address} required rows={setup.setupMethod==='source-combination'?3:2} autocomplete="off"></textarea></label>{#if setup.setupMethod==='source-combination'}<p>{t("分别输入视频地址与附加来源，每行一个")}</p>{/if}
{:else if setup.setupMethod==='local-address'}<label>{t("设备 IP")}<input bind:value={address} required autocomplete="off"/></label>{/if}
{#if accountMode}<label>{t("账号")}<input bind:value={username} autocomplete="off" required={!challenge}/></label><label>{t("密码")}<span class="password-field"><input bind:value={password} type={showPassword?'text':'password'} autocomplete="new-password" required={!challenge}/><button type="button" class="icon-button" aria-label={showPassword?t("隐藏密码"):t("显示密码")} aria-pressed={showPassword} onclick={()=>showPassword=!showPassword}><Icon name={showPassword?'visibilityOff':'visibility'}/></button></span></label>{/if}
{#each extraCameraFields(canonical) as field}<label>{t(fieldLabels[field])}<input bind:value={options[field]} type={['apiKey','clientSecret','refreshToken','pin'].includes(field)?'password':'text'} autocomplete="off" required={!(canonical==='roborock'&&field==='pin'||canonical==='ring'&&field==='code')}/></label>{/each}
{#if ['xiaomi','tuya'].includes(source)}<label>{t("账号区域")}<select bind:value={region}><option value="cn">{t("中国大陆")}</option>{#if source==='tuya'}<option value="us">{t("美国西部")}</option><option value="ue">{t("美国东部")}</option><option value="eu">{t("欧洲中部")}</option><option value="we">{t("欧洲东部")}</option><option value="in">{t("印度")}</option>{:else}<option value="eu">{t("欧洲")}</option><option value="us">{t("美国")}</option><option value="sg">{t("新加坡")}</option>{/if}</select></label>{/if}{#if source==='tuya'}<p>{t("不支持 Smart Life 账号")}</p>{/if}
{#if challenge}{#if challenge.image}<button type="button" class="captcha-preview" aria-label={t("放大验证码")} onclick={()=>showCaptcha=true}><img alt={t("验证码")} src={'data:image/jpeg;base64,'+challenge.image}/><span>{t("点击放大")}</span></button>{/if}<label>{challenge.destination||t("验证码")}<input bind:value={answer} required autocomplete="one-time-code"/></label><button type="button" class="subtle" disabled={busy} onclick={restartChallenge}>{t('重新获取验证码')}</button>{/if}{#if error}<div class="error" role="alert">{error}</div>{/if}<button class="primary full" disabled={busy||chosen.supportLevel==='limited'&&!acceptLimited}>{busy?t("正在连接…"):challenge?t("验证"):t("连接并发现")}</button></form>
{:else if sheet==='found'}{#each found as item}<label class="check discovery-choice"><input type="checkbox" checked={selectedDiscoveries.includes(item.discoveryId)||addedDiscoveries.includes(item.discoveryId)} disabled={operationBusy||addedDiscoveries.includes(item.discoveryId)} onchange={()=>toggleDiscovery(item.discoveryId)}/><span class="grow">{item.name}{#if addedDiscoveries.includes(item.discoveryId)}<small>{t('已添加')}</small>{/if}{#if bindFailures[item.discoveryId]}<small class="error">{bindFailures[item.discoveryId]}</small>{/if}</span></label>{/each}{#if !found.length}<p>{t("未发现摄像头")}</p>{:else}<button class="primary full" disabled={operationBusy||!selectedDiscoveries.length} onclick={bindSelected}>{operationBusy?t('正在添加…'):t('添加所选')}</button><button class="soft full" disabled={operationBusy} onclick={closeSheet}>{t('完成')}</button>{/if}
{:else if sheet==='policy'}<form onsubmit={savePolicy}><p>{camera.name}</p><label>{t("自动录像")}<select bind:value={policy}><option value="off">{t("关闭录像")}</option><option value="continuous">{t("全天录像")}</option><option value="schedule">{t("按计划录像")}</option></select></label>{#if policy==='schedule'}<div class="week">{#each [t("一"),t("二"),t("三"),t("四"),t("五"),t("六"),t("日")] as d,i}<label><input type="checkbox" bind:group={week} value={i}/>{d}</label>{/each}</div><div class="two"><label>{t("开始")}<input type="time" bind:value={start} required/></label><label>{t("结束")}<input type="time" bind:value={end} required/></label></div>{/if}<div class="two"><label>{t("保留天数")}<input type="number" bind:value={retention} min="1" max="3650" required/></label><label>{t("空间上限 GB")}<input type="number" bind:value={quota} min="1" required/></label></div><p>{retentionNotice(retention,quota)}</p><button class="primary full" disabled={busy}>{t("保存")}</button></form>
{:else if sheet==='address'}
 <form onsubmit={submitAddress}>
  <label>{addressLabels.host}<input name="camera-host" bind:value={newHost} required autocapitalize="none" spellcheck="false" autocomplete="off" disabled={operationBusy} oninput={()=>{hostPreview=null;addressError=''}}/></label>
  {#if hostPreview}<img class="address-preview" src={'data:image/jpeg;base64,'+hostPreview.jpeg} alt={addressLabels.preview}/>{/if}
  {#if addressError}<p class="error" role="alert">{addressError}</p>{/if}
  <div class="two">
   <button type="button" onclick={previewAddress} disabled={operationBusy||!newHost.trim()}>{addressLabels.preview}</button>
   <button class="primary" type="submit" disabled={operationBusy||!newHost.trim()}>{t('保存')}</button>
  </div>
 </form>
{:else if sheet==='manage'}{#if canEditAddress&&camera.editableHost}<button class="row-button" onclick={editAddress}><Icon name="camera"/><span class="grow"><strong>{addressLabels.title}</strong><small>{camera.editableHost}</small></span><Icon name="chevron"/></button>{/if}<button class="row-button" onclick={settings}><Icon name="settings"/>{t("录像设置")}</button><button class="row-button" onclick={()=>browse(camera.destination,1,true)}><Icon name="folder"/><span class="grow"><strong>{t("录像存储")}</strong><small>{camera.destination?pathLabel(camera.destination):t("尚未选择")}</small></span><Icon name="chevron"/></button><button class="row-button danger" onclick={()=>sheet='remove'}><Icon name="trash"/>{t("移除摄像头")}</button>
{:else if sheet==='directory'}<DirectoryPicker label={directoryLabel} items={directories} {busy} {error} more={moreDirectories} token={`${browseScope}:${JSON.stringify(directory)}:${directoryPage}`} canSelect={!!directory&&!creatingFolder} hasParent={!!directory||directoryDevices} browse={target=>browse(target)} parent={parent} roots={()=>browse()} select={()=>action('nvr.cameras.destination',{cameraId:camera.cameraId,destination:directory})} next={()=>browse(directory,directoryPage+1)} retry={()=>directoryDevices?openDevices():browse(directoryRequest.target,directoryRequest.page,directoryRequest.prepareSaved)}>
 {#if !directory&&!directoryDevices}<button class="row-button" disabled={busy} onclick={openDevices}><Icon name="computer"/><span>{t('存储设备')}</span></button>{/if}
 {#if directory&&admin&&!error}
   {#if creatingFolder}<form onsubmit={e=>{e.preventDefault();void createFolder()}}>
     <label>{t('新建文件夹')}<input bind:value={folderName} required disabled={busy}/></label>
     {#if folderError}<p role="alert">{folderError}</p>{/if}
     <button type="button" disabled={busy} onclick={()=>creatingFolder=false}>{t('取消')}</button>
     <button class="primary" disabled={busy||!folderName.trim()}>{t('新建文件夹')}</button>
   </form>{:else}<button class="row-button" disabled={busy} onclick={()=>creatingFolder=true}><Icon name="plus"/>{t('新建文件夹')}</button>{/if}
 {/if}
 </DirectoryPicker>
{:else if sheet==='remove'}<p>{t("停止此摄像头的录像，已保存的录像保留。")}</p><button class="primary danger full" onclick={()=>action('nvr.cameras.remove',{cameraId:camera.cameraId})}>{t("移除")}</button>
{:else if sheet==='recording'&&clip}{#if !detailed}<button class="row-button" onclick={()=>sheet='export'}><Icon name="video"/>{t("另存片段")}</button>{/if}<button class="row-button danger" onclick={()=>{error='';sheet='delete'}}><Icon name="trash"/>{t("删除此录像")}</button>
{:else if sheet==='export'&&!detailed&&clip}<form onsubmit={e=>{e.preventDefault();action('nvr.recordings.export',{recordingId:clip.recordingId,startSeconds:exportStart,endSeconds:exportEnd})}}><p>{stamp(clip.startedAt)} · {number(clip.durationSeconds)} {t("秒")}</p><div class="two"><label>{t("开始（秒）")}<input type="number" bind:value={exportStart} min="0" step="0.1" required/></label><label>{t("结束（秒）")}<input type="number" bind:value={exportEnd} max={clip.durationSeconds} step="0.1" required/></label></div><button class="primary full" disabled={busy||exportEnd<=exportStart}>{t("保存到电脑")}</button></form>
{:else if sheet==='delete'&&clip}<p>{stamp(clip.startedAt)} · {t("此录像文件将被删除。")}</p>{#if error}<p class="error" role="alert">{error}</p>{/if}<button class="primary danger full" disabled={operationBusy} onclick={()=>action('nvr.recordings.delete',{recordingId:clip.recordingId})}>{t("删除录像")}</button>{/if}
</Sheet>{/if}

<style>
 main{padding-block-start:6px}
 .page-heading{margin-block-end:6px;gap:2px;min-height:48px}
 .page-heading .icon-button{width:44px;min-height:44px;padding:0}
 .camera-summary strong,.camera-list strong{display:block;overflow:hidden;white-space:nowrap;text-overflow:ellipsis}
 .camera-summary strong{font-size:1.05rem;line-height:1.3}
 .camera-summary small,.camera-list small{display:flex;align-items:center;gap:6px;color:var(--muted);font-size:.77rem}
 .camera-summary i{width:7px;height:7px;border-radius:50%;background:var(--muted)}
 .camera-summary i.online{background:var(--green)}
 .camera-layout.single{display:block}
 .camera-list{gap:6px;margin-block-end:6px}
 .camera-list button{min-height:48px;max-width:min(75%,200px);padding:5px 12px;gap:7px}
 .camera-list span,.camera-content{min-width:0}
 .camera-list i{flex:none}
 .camera-modes{display:flex;gap:8px;align-items:center;margin-block-end:8px}
 .camera-modes .tabs{margin:0;flex:1;min-width:0;padding:2px}
 .camera-modes button{min-height:44px}
 .camera-modes .subtle{padding-inline:10px;flex:none}
 .camera-screen{aspect-ratio:16/9}
 .actions{margin-block-start:10px}
 @media(min-width:700px){.camera-list button{max-width:100%}}

 .address-preview{display:block;width:100%;height:auto;border-radius:8px;margin-block:8px}
 .grid-glyph{width:18px;height:18px;background:conic-gradient(currentColor 25%,transparent 0) 3px 3px/10px 10px}
 .replay-tools{display:flex;align-items:center;justify-content:space-between;gap:8px;margin:6px 0 10px}
 .replay-tools input{width:auto;max-width:75%;margin:0;min-height:44px}
 .replay-collection article{position:relative;display:flex;align-items:center;min-width:0;padding-block:6px;border-bottom:1px solid var(--line)}
 .recording-play{display:flex;align-items:center;flex:1;min-width:0;gap:10px;padding:0;text-align:start;background:transparent;color:var(--text)}
 .frame{position:relative;display:grid;place-items:center;flex:none;width:clamp(62px,24%,104px);aspect-ratio:16/9;overflow:hidden;border-radius:8px;background:var(--surface);color:var(--muted)}
 .poster,.poster :global(img){position:absolute;inset:0;width:100%;height:100%;object-fit:cover}
 .duration{position:absolute;bottom:4px;inset-inline-end:4px;padding:1px 4px;background:#151515cc;color:white;border-radius:4px;font-size:.73rem;font-variant-numeric:tabular-nums}
 .meta{display:grid;min-width:0;gap:2px;font-variant-numeric:tabular-nums}
 .meta small{color:var(--muted);overflow-wrap:anywhere}
 .replay-collection.grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(min(100%,8.125rem),1fr));gap:12px 10px}
 .grid article{display:block;border:0;padding:0}
 .grid .recording-play{display:grid;width:100%;gap:0}
 .grid .frame{width:100%}
 .grid .meta{padding:5px 44px 4px 1px;min-height:44px;align-content:center}
 .grid .icon-button{position:absolute;inset-inline-end:0;width:44px;min-height:44px}
 .download-action.local-open{display:flex;flex-direction:column;align-items:center;justify-content:center;gap:2px;width:clamp(48px,19%,92px);min-height:44px;height:auto;padding:2px;font-size:.78rem;overflow-wrap:anywhere;color:var(--accent)}
 .record-progress{display:block;overflow:hidden;height:3px;border-radius:3px;background:var(--line);margin-block:3px}
 .record-progress>span{display:block;height:100%;background:var(--accent);transition:width .22s}
 .record-progress.unknown>span{animation:record-progress-unknown 1.1s ease-in-out infinite alternate}
 @keyframes record-progress-unknown{to{transform:translateX(177%)}}
 @media(prefers-reduced-motion:reduce){.record-progress>span,.record-progress.unknown>span{animation:none;transition:none}}
 .grid .download-action{bottom:0}
 .grid article.local .meta{padding-inline-end:0}
 .grid .download-action.local-open{position:static;flex-direction:row;gap:5px;width:100%;min-height:44px;font-size:.9rem}
 .grid .more-action{top:0;color:white;background:radial-gradient(circle,#151515a8 0 14px,transparent 15px)}

 .password-field{position:relative;display:block;margin-top:7px}
 .password-field input{padding-right:56px;margin-top:0}
 .password-field .icon-button{position:absolute;right:4px;top:50%;transform:translateY(-50%);width:44px;min-height:44px}
 .captcha-preview{display:flex;flex-direction:column;align-items:center;justify-content:center;width:100%;padding:12px;gap:6px;background:var(--surface)}
 .captcha-preview img{display:block;width:240px;max-width:100%;height:auto;object-fit:contain}
 .captcha-preview span{font-size:13px;color:var(--muted)}
 .captcha-large{display:flex;align-items:center;justify-content:center;min-height:180px;padding:12px 0}
 .captcha-large img{width:100%;max-width:600px;height:auto;object-fit:contain}
 .discovery-choice{padding:12px 0;align-items:center}
</style>

{#if showCaptcha&&challenge?.image}<Sheet title={t('验证码')} close={()=>showCaptcha=false}><div class="captcha-large"><img alt={t('验证码')} src={'data:image/jpeg;base64,'+challenge.image}/></div></Sheet>{/if}

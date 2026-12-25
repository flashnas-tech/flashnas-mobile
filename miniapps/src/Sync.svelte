<script lang="ts">
 import RetryNotice from './RetryNotice.svelte';
 import {onMount} from 'svelte';
 import {rpc,host} from './host';
 import {t} from './i18n';
 import sharedText from './locales/sync-shared.json';
 const sharedCopy=sharedText[document.documentElement.lang as keyof typeof sharedText]??sharedText.en;
 import reuseText from './locales/sync-reuse.json';
 import rootText from './locales/sync-nas-root.json';
 const rootCopy=rootText[document.documentElement.lang as keyof typeof rootText]??rootText.en;
 const reuseCopy=reuseText[document.documentElement.lang as keyof typeof reuseText]??reuseText.en;
 import {pullRefresh} from './pullRefresh';
 import Icon from './Icon.svelte';
 import Sheet from './Sheet.svelte';
 import {preparationStage} from './preparationStage';
 import PreparationRow from './PreparationRow.svelte';
 import DirectoryPicker from './DirectoryPicker.svelte';
 import {spacePathLabel,type SpaceLabel,type SpaceLocation} from './spaceLabels';
 type Status={folderId:string|null;available:boolean;revision:number;location:SpaceLocation|null;state:string;pendingFiles:number|null;pendingBytes:number|null;devices:{enrollmentId:string;name:string;connected:boolean|null}[]};
 type Snapshot={server:Status;local:{available:boolean;joined:boolean;state:string;connectionPath?:string;receiveItems?:number|null;sendItems?:number|null;pendingFiles?:number|null;pendingBytes?:number|null;locationSupported?:boolean;locationPicker?:string;locationBound?:boolean;sharedBinding?:boolean;localPath?:string;localPathLabel?:string;privateLocation?:boolean}};
 function connectionLabel(path?:string){return t('sync.connection.'+(['tailcatIpv4','tailcatIpv6','tailcatRelay','tailcatUnknown','directIpv4','directIpv6','relay','mixed','disconnected'].includes(path||'')?path:'unknown'))}
 type Space=SpaceLabel&{roots:string[]};
 let selected=$state<string|null>(null),adding=$state(false),available=$state(false),loaded=$state(false),view=0;
 type Capability={enabled:boolean;installed:boolean;canPrepare:boolean;rootReview?:boolean;sharedFolder?:boolean;locationPicker?:'native'};
 import {reconcileReceipt,type Receipt as Preparation,type PreparationUi} from './downloadPreparation';
 let {preparationUi}:{preparationUi?:PreparationUi}=$props();
 let preparationReadFailed=$state(false);
 let installAction=$state<'install'|'cancel'|null>(null);
 type OfflineFolder=Snapshot['local']&{folderId:string};
 let offline=$state(false),offlineComputer=$state(''),offlineFolders=$state<OfflineFolder[]>([]),lastLocations=$state<Record<string,SpaceLocation>>({});
 let spacesLoaded=false,spacesRequest=0;
 let capability=$state<Capability|null>(null),preparation=$state<Preparation|null>(null),preparationBusy=$state(false),cancelWaiting=$state(false),preparationGeneration=0;
 const preparing=$derived(preparation?.phase==='preparing');
 const canAdd=$derived(available||!!(capability?.enabled&&!capability.installed&&capability.canPrepare));
 const preparationValue=$derived(preparation?.progress?.stage==='downloading'&&preparation.progress.totalBytes?preparation.progress.completedBytes/preparation.progress.totalBytes:undefined);
 function preparationMessage(){
  if(capability&&!capability.installed&&!capability.canPrepare)return t('component.askAdmin');
  if(cancelWaiting)return t('正在取消');
  if(preparation?.phase==='uncertain')return t('操作结果待确认，请刷新后重试');
  if(preparation?.phase==='failed')return t('组件准备未完成，请重试');
  if(preparation?.phase==='cancelled')return t('已取消');
  if(preparing)return preparationStage(preparation?.progress?.stage);
  return t('component.required');
 }
 async function prepareSync(method:string){
  const action=method==='sync.prepare'?'install':method==='sync.cancelPreparation'?'cancel':'read';
  // Cancellation supersedes a passive read, never another write.
  if(closed||preparationBusy&&(!preparationUi||action!=='cancel'||installAction))return;
  if(preparationUi&&action!=='read'){
   if(!capability?.canPrepare||capability.installed||offline||preparationReadFailed||preparation?.reason==='otherOperation')return;
   if(action==='cancel'?!preparation?.canCancel||!!preparation.cancelState:
    !preparation||!['idle','failed','cancelled'].includes(preparation.phase))return;
   installAction=action;
  }
  const current=++preparationGeneration;preparationBusy=true;
  try{
   const result:Preparation=await rpc(method);
   if(closed||current!==preparationGeneration)return;
   preparationReadFailed=false;
   preparation=preparationUi?reconcileReceipt(preparation,result,action):result;
   if(method==='sync.cancelPreparation')cancelWaiting=result.cancelState==='requested';
   if(['ready','failed','cancelled'].includes(result.phase))cancelWaiting=false;
   if(result.phase==='ready'){
    preparationBusy=false;await load();
   }
  }catch(e){
   if(!closed&&current===preparationGeneration){
    if(lostAccess(e))return;
    cancelWaiting=false;
    if(preparationUi&&action==='read'){
     // A failed observation does not turn a never-submitted install into a lost write.
     preparationReadFailed=true;
     return;
    }
    const missing:Preparation={phase:'uncertain',canCancel:false};
    preparation=preparationUi?reconcileReceipt(preparation,missing,action):missing;
   }
  }finally{if(current===preparationGeneration){preparationBusy=false;installAction=null}}
 }
 async function runPreparation(action:'install'|'cancel'|'refresh'){
  if(action==='refresh'){
   await load();
   if(!closed&&!offline&&capability?.canPrepare&&!capability.installed)await prepareSync('sync.preparation');
  }else await prepareSync(action==='install'?'sync.prepare':'sync.cancelPreparation');
 }
 let folders=$state<Snapshot[]>([]);
 let data=$state<Snapshot|null>(null),busy=$state(false),error=$state(''),notice=$state('');
 let spaces=$state<Space[]>([]),location=$state<SpaceLocation|null>(null),acceptExisting=$state(false);
 let picker=$state(false),directory=$state<SpaceLocation|null>(null),items=$state<{name:string;target:SpaceLocation}[]>([]),page=$state(1),more=$state(false),loading=$state(false),pickerError=$state('');
 let phonePicker=$state(false),phonePath=$state(''),phoneParent=$state(''),phoneSelectable=$state(false),phoneItems=$state<{name:string;target:SpaceLocation}[]>([]),phonePage=$state(1),phoneMore=$state(false),phoneBusy=$state(false),phoneError=$state(''),newName=$state('');
 let creatingPhone=$state(false),namingPhone=$state(false),parentTicket=$state(''),parentLabel=$state('');
 let candidate=$state(''),sharedTicket=$state(''),propagate=$state(false);
 function clearShared(){sharedTicket='';propagate=false;proposedPath='';proposedPathLabel='';clearRootReview()}
 let pickerMarker=$state(''),reviewMarker=$state(''),registeredPhone=$state('');
 type PreviousPhone={path:string;marker:string;label?:string};
 let carry=$state<PreviousPhone|null>(null),reviewPhone=$state(false),verifyPath=$state('');
 // The default NAS label is not an explicit destination for a previous phone folder.
 const needsNas=$derived(adding&&!!carry&&!location);
 const sharedPhoneLabel=$derived(carry||sharedTicket?t('sync.changeFolder'):sharedCopy[0]);
 const phoneSelectLabel=$derived(adding&&!location&&pickerMarker?rootCopy.chooseNas:t('选择此目录'));
 let recoveryTicket=$state(''),recoveryKind=$state(''),unmatched=$state(false);
 let phoneConflict=$state<''|'occupied'|'blocked'|'mismatch'|'unregistered'>('');
 function clearRecovery(){
  recoveryTicket='';recoveryKind='';propagate=false;unmatched=false;
 }
 function resetSelection(){clearRecovery();carry=null;verifyPath='';openingPhonePath=''}
 function clearAddPhone(){carry=null;clearShared()}
 function recoverFromList(id:string|null,create=false){choose(id,create,'',carry)}
 function usableTarget(row:Snapshot){
  return row.server.available&&!!row.server.location&&!row.local.joined&&row.local.available&&row.local.locationSupported&&
   !row.local.locationBound&&!row.local.sharedBinding;
 }
 function phoneAdvice(){
  if(phoneConflict==='occupied')return rootCopy.occupied;
  if(phoneConflict==='unregistered')return rootCopy.unregistered;
  if(adding||phoneConflict==='mismatch')return rootCopy.mismatch;
  return capability?.sharedFolder?rootCopy.checkFolder.replace('{add}',t('添加同步文件夹')).replace('{shared}',sharedCopy[0]):rootCopy.blocked;
 }
 function changePhoneFolder(){
  if(!phonePicker||phoneBusy||closed||busy)return;
  if(adding)clearShared();else if(!creatingPhone)cancelReuse();
  void phoneBrowse();
 }
 let openingPhonePath='';
 const validFolderId=(value:unknown):value is string=>typeof value==='string'&&/^[A-Za-z0-9_-]{1,128}$/.test(value);
 function cancelReuse(){reviewMarker='';proposedPath='';proposedPathLabel='';acceptPhone=false;locationError=''}
 function selectPhone(){
  if(closed||busy||offline||error||!phoneSelectable||phoneBusy||!phonePicker||phoneError||phoneConflict)return;
  if(creatingPhone){
   if(parentTicket&&phonePath&&!adding){parentLabel=phonePath;namingPhone=true}
   return;
  }
  if(registeredPhone){choose(registeredPhone,false,phonePath,null,reviewPhone);return}
  if(adding&&pickerMarker){
   const previous={path:phonePath,marker:pickerMarker};
   if(!location){choose(null,false,'',previous);return}
   clearShared();carry=previous;closePhone();return;
  }
  if(adding){
   if(!candidate)return;
   clearAddPhone();sharedTicket=candidate;proposedPath=phonePath;closePhone();return;
  }
  proposedPath=phonePath;reviewMarker=pickerMarker;proposedPathLabel='';acceptPhone=false;closePhone();
 }
 let proposedPath=$state(''),proposedPathLabel=$state(''),acceptPhone=$state(false),phoneGeneration=$state(0);
 const localError=(e:unknown)=>t(({sync_storage_permission_required:'sync.location.permission',sync_invalid_location:'sync.location.invalid',sync_existing_files_confirmation_required:'请先确认同步手机文件夹中的已有文件',sync_location_overlap:'该手机目录或其父子目录已用于同步',sync_location_already_bound:'此同步已绑定位置，请使用原文件夹',sync_root_changed:'手机文件夹已变化，请检查原位置',sync_root_missing:'手机文件夹不可用，请检查存储设备',sync_location_required:'请先选择手机文件夹',sync_foreign_root:'sync.foreignFolder',sync_storage_unavailable:'无法读写此手机文件夹，请更换位置',sync_file_exists:'sync.file.exists',sync_copy_failed:'sync.file.copyFailed',sync_state_invalid:'sync.state.invalid',sync_location_registry_invalid:'sync.state.invalid'} as Record<string,string>)[e instanceof Error?e.message:'']||'操作未确认，请刷新后核对');
 function startPhoneCreation(){
  if(closed||busy||offline||error||phoneBusy||phonePicker||adding||!selected||!data||data.local.joined||
     data.local.locationBound||data.local.sharedBinding||reviewMarker||recoveryTicket||!data.local.locationSupported)return;
  creatingPhone=true;acceptPhone=false;propagate=false;
  void phoneBrowse('',1,true);
 }
 async function phoneBrowse(path='',next=1,requestPermission=false){
  if(closed||busy||offline||error||(!selected&&!(adding&&capability?.sharedFolder))||phoneBusy)return;
  invalidateStatus();
  const id=selected,current=++phoneGeneration,native=(adding?capability:data?.local)?.locationPicker==='native';
  if(creatingPhone&&(adding||!id||!data||data.local.locationBound||data.local.joined||namingPhone))return;
  parentTicket='';parentLabel='';
  if(adding&&requestPermission&&!path&&next===1)clearAddPhone()
  phonePicker=!native;phoneBusy=true;phoneError='';locationError='';notice='';
  if(next===1){candidate='';phoneItems=[];phoneMore=false;phoneSelectable=false;pickerMarker='';registeredPhone='';reviewPhone=false;phoneConflict='';phonePath=path;phonePage=1;newName=''}
  try{const r=await rpc('sync.localDirectories',{...(id?{folderId:id}:{}),path,page:next,requestPermission,...(creatingPhone?{forCreation:true}:{})});if(closed||current!==phoneGeneration||selected!==id)return;
   if(r.cancelled===true){if(creatingPhone)closePhone();return}
   if(creatingPhone){
    if(r.sharedTicket!=null||r.registeredFolderId!=null||r.previousMarker!=null)throw Error('sync_state_invalid');
    parentTicket=typeof r.parentTicket==='string'&&r.parentTicket.trim()?r.parentTicket:'';
    if(native){
     if(r.native!==true||!parentTicket||typeof r.pathLabel!=='string'||!r.pathLabel.trim()||r.rootConflict)
      throw Error('sync_location_required');
     parentLabel=r.pathLabel;phonePicker=true;namingPhone=true;return;
    }
   }
   if(native){
    if(r.native!==true||typeof r.path!=='string'||!r.path||typeof r.pathLabel!=='string'||!r.pathLabel.trim())
     throw Error('sync_location_required');
    if(!adding)cancelReuse();
    if([r.registeredFolderId,r.sharedTicket,r.previousMarker].filter(v=>v!=null).length>1)
     throw Error('sync_state_invalid');
    if(r.rootConflict||r.canSelect===false){
     locationError=r.rootConflict==='occupied'?rootCopy.occupied:r.rootConflict==='mismatch'?rootCopy.mismatch:rootCopy.blocked;
     return;
    }
    if(r.registeredFolderId!=null){
     if(r.canSelect!==true||!validFolderId(r.registeredFolderId))throw Error('sync_state_invalid');
     choose(r.registeredFolderId,false,r.path,null,r.reviewPhone===true);return;
    }
    if(r.previousMarker!=null){
     if(r.canSelect!==true||typeof r.previousMarker!=='string'||!r.previousMarker.trim())throw Error('sync_state_invalid');
     if(adding){
      const previous={path:r.path,marker:r.previousMarker,label:r.pathLabel};
      if(location)carry=previous;else choose(null,false,'',previous);
      return;
     }
     reviewMarker=r.previousMarker;
    }else if(adding){
     if(r.canSelect===true&&r.sharedTicket==null){locationError=rootCopy.unregistered;return}
     if(r.canSelect!==true||typeof r.sharedTicket!=='string'||!/^([a-f0-9]{32})$/.test(r.sharedTicket))
      throw Error('sync_foreign_root');
     sharedTicket=r.sharedTicket;
    }else if(r.sharedTicket!=null)throw Error('sync_state_invalid');
    proposedPath=r.path;proposedPathLabel=r.pathLabel;acceptPhone=false;return;
   }
   const registered=validFolderId(r.registeredFolderId)?r.registeredFolderId:'';
   const ticket=adding&&typeof r.sharedTicket==='string'&&r.sharedTicket.trim()?r.sharedTicket:'';
   const marker=typeof r.previousMarker==='string'&&r.previousMarker.trim()?r.previousMarker:'';
   // A page may rotate a shared ticket, but cannot change the directory or the kind of consent.
   if(typeof r.path!=='string'||(path&&r.path!==path)||
      [r.registeredFolderId,r.sharedTicket,r.previousMarker].filter(value=>value!=null).length>1||
      (r.sharedTicket!=null&&!ticket)||(r.previousMarker!=null&&!marker)||
      (next>1&&(phonePath!==r.path||registeredPhone!==registered||reviewPhone!==(r.reviewPhone===true)||pickerMarker!==marker||!!candidate!==!!ticket)))
    throw Error('sync_state_invalid');
   const entries=r.directories.map((d:{name:string;path:string})=>({name:d.name,target:{spaceId:'phone',path:d.path}}));
   phoneItems=next===1?entries:[...phoneItems,...entries];phonePath=r.path;phoneParent=r.parent;phonePage=next;phoneMore=r.hasMore;
   registeredPhone=registered;reviewPhone=r.reviewPhone===true;candidate=ticket;
   // A previous marker can select a NAS target, never establish membership by itself.
   phoneConflict=r.rootConflict==='occupied'?'occupied':
    r.rootConflict==='mismatch'?'mismatch':(r.rootConflict||(r.registeredFolderId!=null&&!registeredPhone))?'blocked':
    (adding&&r.canSelect===true&&phonePath&&!candidate&&!registeredPhone&&!marker)?'unregistered':'';
   phoneSelectable=!!phonePath&&!phoneConflict&&(creatingPhone?!!parentTicket:r.canSelect===true&&(!adding||!!candidate||!!registeredPhone||!!marker));pickerMarker=marker;
  }catch(e){if(!closed&&current===phoneGeneration&&!lostAccess(e)){if(native){if(creatingPhone)closePhone();locationError=localError(e)}else phoneError=localError(e)}}finally{if(!closed&&current===phoneGeneration)phoneBusy=false}
 }
 function closePhone(){
  if(parentTicket&&selected&&!closed)void rpc('sync.localCreateDirectory',{folderId:selected,path:parentTicket,cancel:true}).catch(()=>{});
  creatingPhone=false;namingPhone=false;parentTicket='';parentLabel='';newName='';
  phoneGeneration++;phonePicker=false;phoneBusy=false;candidate='';pickerMarker='';registeredPhone='';reviewPhone=false;phoneSelectable=false;
 }
 async function authorizePhone(){
  if(!recoveryTicket||!verifyPath||!selected||!data||closed||offline||busy||refreshing||error||
     data.local.sharedBinding&&!propagate)return;
  const id=selected,current=view,ticket=recoveryTicket,shared=data.local.sharedBinding===true;
  invalidateStatus();busy=true;clearRecovery();data=null;notice='';
  try{
   const verified=await rpc('sync.localJoin',{folderId:id,recoveryTicket:ticket,...(shared?{confirmPropagation:true}:{})});
   if(closed||current!==view)return;
   if(verified?.server?.folderId!==id||!Array.isArray(verified.server.devices)||
      verified.local?.joined!==true||!verified.local.locationBound||verified.local.localPath!==verifyPath)
    throw Error('sync_state_invalid');
   data=verified;verifyPath='';openingPhonePath='';error='';
  }catch(e){
   if(!closed&&current===view&&!lostAccess(e,true))error=t('操作未确认，请刷新后核对');
  }finally{if(!closed&&current===view)busy=false}
 }
 async function createPhone(e:SubmitEvent){
  e.preventDefault();
  if(closed||busy||offline||error||phoneBusy||!phonePicker||!creatingPhone||!namingPhone||!parentTicket||adding||!selected||
     !data||data.local.locationBound||data.local.joined||data.local.sharedBinding||reviewMarker||recoveryTicket)return;
  const name=newName;
  if(!name.trim()||name!==name.trim()||name.startsWith('.')||name.length>128||/[\\\/:\u0000-\u001f\u007f-\u009f]/.test(name)||
     new TextEncoder().encode(name).length>255){phoneError=t('sync.location.invalid');return}
  const id=selected,current=phoneGeneration,path=parentTicket;
  phoneBusy=true;phoneError='';parentTicket='';
  try{
   const r=await rpc('sync.localCreateDirectory',{folderId:id,path,name});
   if(closed||current!==phoneGeneration||id!==selected||!namingPhone)return;
   if(r.canSelect!==true||typeof r.path!=='string'||!r.path||r.path===path||r.pathLabel!==name||r.rootConflict||
      r.registeredFolderId!=null||r.sharedTicket!=null||r.previousMarker!=null)throw Error('sync_state_invalid');
   cancelReuse();proposedPath=r.path;proposedPathLabel=r.pathLabel;closePhone();
  }catch(e){
   if(!closed&&current===phoneGeneration&&selected===id&&!lostAccess(e)){
    closePhone();locationError=e instanceof Error&&e.message==='sync_file_exists'?t('sync.location.taken'):localError(e);
   }
  }finally{if(!closed&&current===phoneGeneration)phoneBusy=false}
 }
 async function joinPhone(){
  if(closed||busy||offline||error||phoneBusy||phonePicker||!selected||!data?.local.locationSupported||!data.local.available||!data.server.available||
     data.local.joined||!data.local.locationBound&&!proposedPath||data.local.sharedBinding&&!propagate)return;
  invalidateStatus();busy=true;notice='';const id=selected,current=view,shared=data.local.sharedBinding===true;
  locationError='';propagate=false;
  try{if(!data.local.locationBound)await rpc('sync.localSetLocation',{folderId:id,path:proposedPath,acceptExistingFiles:acceptPhone,...(reviewMarker?{previousMarker:reviewMarker}:{})});if(closed||current!==view)return;await rpc('sync.localJoin',{folderId:id,...(shared?{confirmPropagation:true}:{})})}
  catch(e){if(!closed&&current===view&&!lostAccess(e))locationError=localError(e)}finally{if(!closed&&current===view){busy=false;await load()}}
 }
 let locationError=$state('');
 let refreshing=$state(false),statusRequest=0;
 function invalidateStatus(){statusRequest++;refreshing=false}
 let filesOpen=$state(false),fileGeneration=0;
 let localFileFolder=$state<OfflineFolder|null>(null);
 function closeFiles(){localFileFolder=null;fileGeneration++;filesOpen=false;fileBusy=false;removeTarget=null}
 function openFiles(){filesOpen=true;filePath='';files=[];loadFiles()}
 let closed=false;let generation=$state(0);let configureIntent=$state.raw<{sentKey?:string;operationId:string}|null>(null);
 let reuseProof=$state(''),reviewingRoot=$state(false);
 let confirm=$state<'leave'|null>(null),revokeTarget=$state<{enrollmentId:string;name:string}|null>(null);
 let filePath=$state(''),filePage=$state(1),fileMore=$state(false),fileBusy=$state(false),fileError=$state('');
 let files=$state<{name:string;path:string;directory:boolean;size:number}[]>([]),removeTarget=$state<string|null>(null);
 const stateNames:Record<string,string>={disabled:'尚未开启',applying:'正在应用设置',scanning:'正在检查文件',syncing:'正在同步',upToDate:'与这台 NAS 已同步',paused:'已暂停',waiting:'等待连接',rootUnavailable:'同步目录不可用',engineUnavailable:'同步组件不可用',error:'同步未完成'};
 const label=(value:SpaceLocation|null)=>value?spacePathLabel(spaces,value,t('个人空间'),t('存储空间')):t('个人空间 / Sync');
 function folderStatus(item:Snapshot){
  if(item.server.state==='rootUnavailable')return t('同步目录不可用');
  if(item.local.state==='unknown')return t('状态未知');
  return item.local.joined?t(stateNames[item.local.state]||'同步未完成'):t('sync.notJoined');
 }
 // Keep the last locations and pause/stop intent. Progress, peer connections and
 // completion belong only to the observation that supplied them.
 function staleLocal<T extends Snapshot['local']>(local:T){
  return {...local,state:local.state==='paused'?'paused':'unknown',connectionPath:undefined,
   receiveItems:null,sendItems:null,pendingFiles:null,pendingBytes:null};
 }
 function staleSnapshot(item:Snapshot):Snapshot{
  return {local:staleLocal(item.local),server:{...item.server,state:'unknown',pendingFiles:null,pendingBytes:null,
   devices:item.server.devices.map(device=>({...device,connected:null}))}};
 }
 function forgetProgress(){
  if(data&&!adding)data=staleSnapshot(data);
  folders=folders.map(staleSnapshot);
  offlineFolders=offlineFolders.map(folder=>staleLocal(folder));
 }
 function lostAccess(e:unknown,readingStatus=false){
  if(!(e instanceof Error)||!(e.message==='session_closed'||e.message==='authentication_required'||
     readingStatus&&e.message==='permission_denied'))return false;
  invalidateStatus();busy=false;reviewingRoot=false;cancelWaiting=false;preparationReadFailed=false;
  view++;generation++;preparationGeneration++;preparationBusy=false;installAction=null;preparation=null;
  closePhone();closeFiles();closePicker();clearShared();cancelReuse();confirm=null;revokeTarget=null;
  resetSelection();selected=null;adding=false;openingPhonePath='';location=null;spaces=[];spacesLoaded=false;spacesRequest++;
  loaded=false;available=false;capability=null;data=null;folders=[];offline=false;offlineFolders=[];offlineComputer='';lastLocations={};
  files=[];filePath='';phoneItems=[];phonePath='';phoneParent='';items=[];directory=null;registeredPhone='';pickerMarker='';candidate='';
  fileError='';pickerError='';phoneError='';phoneConflict='';newName='';notice='';
  error=t('暂时无法获取，请重试');
  return true;
 }
 function choose(id:string|null,create=false,originalPath='',previous:PreviousPhone|null=null,verify=false){
  if(reviewingRoot){reviewingRoot=false;busy=false}
  if(closed||busy||fileBusy)return;
  resetSelection();carry=previous;openingPhonePath=originalPath;verifyPath=verify?originalPath:'';folders=[];loaded=false;
  view++;preparationGeneration++;preparationBusy=false;installAction=null;invalidateStatus();closeFiles();closePhone();reviewMarker='';proposedPath='';proposedPathLabel='';locationError='';acceptPhone=false;selected=id;adding=create;data=null;notice='';error='';files=[];filePath='';fileError='';
  clearShared();
  if(create){location=null;data={server:{folderId:null,available,revision:0,location:null,state:'disabled',pendingFiles:null,pendingBytes:null,devices:[]},local:{available:false,joined:false,state:'disabled'}}}
  else load();
  if(capability&&!capability.installed)void prepareSync('sync.preparation');
 }
 function showOffline(){
  if(!offline){
   preparationGeneration++;preparationBusy=false;installAction=null;
   closeFiles();closePhone();confirm=null;revokeTarget=null;
   clearShared();cancelReuse();carry=null;clearRecovery();
  }
  offline=true;capability=null;available=false;data=null;folders=[];loaded=false;
  if(!preparationUi)preparation=null;
 }
 function load(){return readStatus(true)}
 async function readStatus(recheck:boolean){
  if(busy||refreshing||closed||adding)return;refreshing=true;const request=++statusRequest,current=view,id=selected;
  const valid=()=>!closed&&current===view&&request===statusRequest;
  if(verifyPath||carry&&id){clearRecovery();data=null;error=''}
  try{
   const cap=await rpc('sync.capability');
   if(!valid())return;
   if(cap.offline)showOffline();
   else{
    if(offline){closeFiles();loaded=false}
    offline=false;offlineFolders=[];offlineComputer='';lastLocations={};capability=cap;
    if(preparationUi&&cap.installed){preparation=null;preparationReadFailed=false}
    if(!spacesLoaded){
     spacesLoaded=true;const ticket=++spacesRequest;
     host('fs.list').then(result=>{if(!closed&&ticket===spacesRequest)spaces=result.spaces})
      .catch(e=>{if(!closed&&ticket===spacesRequest&&!lostAccess(e))spacesLoaded=false});
    }
    if(cap.enabled&&!cap.installed){
     error='';loaded=true;data=null;folders=[];available=false;
     if(!preparation&&!preparationReadFailed&&cap.canPrepare)void prepareSync('sync.preparation');
     return;
    }
   }
   const reply=await (cap.offline?rpc('sync.list',{offlineSnapshot:1}):
    id?rpc('sync.status',{folderId:id,...(verifyPath?{reviewPhonePath:verifyPath}:{})}):rpc('sync.list',cap.folderSnapshots?{offlineSnapshot:1}:{}));
   if(!valid())return;
   if(reply.source==='saved'||reply.source==='missing'){
    showOffline();
    if(!Array.isArray(reply.localFolders))throw Error('sync_state_invalid');
    offlineFolders=reply.localFolders.map((row:OfflineFolder)=>row.state==='upToDate'?staleLocal(row):row);
    offlineComputer=reply.computer||'';
    lastLocations=Object.fromEntries((reply.value?.folders||[]).map((row:{folderId:string;location:SpaceLocation})=>[row.folderId,row.location]));
    error='';loaded=true;return;
   }
   if(cap.offline){
    // The route came back between capability and the offline list. Re-read the
    // current view once, without treating a list reply as a detail or a command.
    if(reply.source!=='live'||!recheck)throw Error('sync_state_invalid');
    invalidateStatus();return readStatus(false);
   }
   if(reply.source&&reply.source!=='live')throw Error('sync_state_invalid');
   const result=reply.source==='live'?reply.value:reply;
   const completeRow=(item:Snapshot)=>validFolderId(item?.server?.folderId)&&Array.isArray(item.server.devices)&&
    typeof item.local?.joined==='boolean'&&typeof item.local.state==='string';
   if(id){
    if(verifyPath&&result.recoveryIssue==='mismatch'){unmatched=true;error='';return}
    if(!completeRow(result)||result.server.folderId!==id)throw Error('sync_state_invalid');
    if(verifyPath){
     if(!result.local.locationBound||result.local.localPath!==verifyPath||!result.server.available||
        !result.local.available||!result.server.location)throw Error('sync_state_invalid');
     if(!result.local.joined){
      if(!['start','authorize','receipt'].includes(result.recovery)||typeof result.recoveryTicket!=='string'||!result.recoveryTicket)
       throw Error('sync_state_invalid');
      recoveryKind=result.recovery;recoveryTicket=result.recoveryTicket;data=result;error='';return;
     }
     if(result.recoveryTicket||result.recovery)throw Error('sync_state_invalid');
     verifyPath='';
    }
    // A background update of the NAS target cannot inherit the previous
   // confirmation. Binding/identity proof is checked again by localSetLocation.
   if(proposedPath && data && (result.server.revision!==data.server.revision||
      result.server.location?.spaceId!==data.server.location?.spaceId||
      result.server.location?.path!==data.server.location?.path||!usableTarget(result)))cancelReuse();
   if(carry){
     const previous=carry;
     if(!usableTarget(result)){unmatched=true;error='';return}
     const check=await rpc('sync.localDirectories',{folderId:id,path:previous.path,page:1,requestPermission:false});
     if(!valid()||previous!==carry)return;
     if(check.path!==previous.path||check.previousMarker!==previous.marker||check.canSelect!==true||
        check.rootConflict||check.registeredFolderId||check.sharedTicket){unmatched=true;error='';return}
     if(previous.label&&(check.native!==true||check.pathLabel!==previous.label)){unmatched=true;error='';return}
     proposedPath=previous.path;proposedPathLabel=previous.label||'';reviewMarker=previous.marker;acceptPhone=false;carry=null;
    }
    if(openingPhonePath&&(!result.local.joined||!result.local.locationBound||result.local.localPath!==openingPhonePath))
     throw Error('sync_state_invalid');
    data=result;openingPhonePath='';
   }else{
    if(!Array.isArray(result.folders)||!result.folders.every(completeRow)||
       new Set(result.folders.map((item:Snapshot)=>item.server.folderId)).size!==result.folders.length)throw Error('sync_state_invalid');
    folders=result.folders;available=result.available;loaded=true;
   }
   error='';
  }catch(e){
   if(!valid())return;
   const code=e instanceof Error?e.message:'';
   if(lostAccess(e,true))return;
   forgetProgress();
   if(code==='online_required'&&recheck){showOffline();invalidateStatus();return readStatus(false)}
   error=t('暂时无法获取，请重试');
  }finally{if(request===statusRequest)refreshing=false}
 }
 async function loadFiles(path=filePath,next=1){
  const folderId=localFileFolder?.folderId||selected;
  if(fileBusy||!folderId||!filesOpen)return;fileBusy=true;fileError='';const current=view,request=++fileGeneration;
  try{const result=await rpc('sync.localFiles',{folderId,path,page:next});if(!closed&&filesOpen&&current===view&&request===fileGeneration){files=next===1?result.files:[...files,...result.files];filePath=path;filePage=next;fileMore=result.hasMore}}
  catch(e){if(!closed&&filesOpen&&current===view&&request===fileGeneration&&!lostAccess(e))fileError=t('暂时无法获取，请重试')}finally{if(request===fileGeneration)fileBusy=false}
 }
 async function fileCommand(method:string,params:Record<string,unknown>={}){
  if(closed||fileBusy||offline||localFileFolder||!selected||!filesOpen)return;
  const changes=method==='sync.localImport'||method==='sync.localRemove';
  if(changes&&error)return;
  if(changes){invalidateStatus();forgetProgress()}
  fileBusy=true;fileError='';let failure='';const current=view,folderId=selected,request=++fileGeneration;
  try{await rpc(method,{...params,folderId})}
  catch(e){if(!closed&&current===view&&request===fileGeneration&&!lostAccess(e))failure=localError(e)}
  finally{
   if(!closed&&filesOpen&&current===view&&request===fileGeneration){
    removeTarget=null;fileBusy=false;await loadFiles();
    if(failure&&filesOpen&&current===view&&request+1===fileGeneration)fileError=failure;
   }
   if(changes&&!closed&&current===view)await load();
  }
 }
 // Mutations need an ID that survives a retry in this view; never use insecure-context randomUUID.
 function operationId(){const bytes=crypto.getRandomValues(new Uint8Array(16));return [...bytes].map(b=>b.toString(16).padStart(2,'0')).join('')}
 async function command(method:string,values:Record<string,unknown>={}){
  const localStop=method==='sync.localLeave'||method==='sync.localPause'&&values.paused===true;
  if(closed||busy||offline||!data||error&&!localStop)return;
  const current=view;
  invalidateStatus();forgetProgress();busy=true;notice='';
  try{
   const result=await rpc(method,method==='sync.configure'?values:{...values,folderId:selected});
   if(closed||current!==view)return;
   confirm=null;revokeTarget=null;
   if(method==='sync.localPause')data.local.state=values.paused?'paused':'unknown';
   if(method==='sync.localLeave')data=null;
   if(method==='sync.configure'){
    if(!validFolderId(result.folderId))throw Error('sync_state_invalid');
    clearShared();selected=result.folderId;adding=false;data=null;
    if(result.joinPending)notice=t('操作未确认，请刷新后核对');
   }
  }catch(e){
   if(closed||current!==view||lostAccess(e))return;
   confirm=null;revokeTarget=null;
   if(method==='sync.configure'&&sharedTicket)propagate=false;
   if(method==='sync.configure'&&sharedTicket&&e instanceof Error&&e.message==='sync_location_overlap'){
    clearRootReview();notice=rootCopy.occupied;
   }else if(method==='sync.configure'&&sharedTicket&&e instanceof Error&&e.message==='sync_foreign_root'){
    clearShared();notice=rootCopy.mismatch;
   }else if(method==='sync.configure'&&e instanceof Error&&e.message==='revision_conflict'){
    clearRootReview();notice=t('无法添加，请检查目录权限、已有文件确认及目录是否重叠');
   }else notice=method==='sync.configure'&&!reuseProof?t('无法添加，请检查目录权限、已有文件确认及目录是否重叠'):t('操作未确认，请刷新后核对');
  }
  finally{if(!closed&&current===view){busy=false;if(method==='sync.configure'&&!adding)view++;await load()}}
 }
 function clearRootReview(){
  reuseProof='';propagate=false;acceptExisting=false;configureIntent=null;notice='';
 }
 async function configure(reviewOnly=false){
  if(!adding||!data||closed||busy||phoneBusy||preparing||error||!capability?.installed||preparation?.phase==='uncertain'||needsNas||picker||phonePicker)return;
  if(!reviewOnly&&(reuseProof&&!acceptExisting||sharedTicket&&!propagate))return;
  const current=view;
  const values={expectedRevision:0,location,acceptExistingFiles:acceptExisting,...(sharedTicket?{sharedTicket,confirmPropagation:propagate}:{}),...(reuseProof?{reuseProof}:{})};
  const key=JSON.stringify(values);
  // A lost configure response may already have committed. Retry only the same
  // explicit request, without mistaking its own marker for another registration.
  if(!reviewOnly&&configureIntent?.sentKey!==key&&!reuseProof)configureIntent={operationId:operationId()};
  const intent=configureIntent;
  if(!intent)return;
  if(capability.rootReview&&(reviewOnly||!reuseProof&&!intent.sentKey)){
   busy=true;reviewingRoot=true;notice='';
   try{
    const review=await rpc('sync.reviewRoot',{operationId:intent.operationId,location});
    if(closed||!adding||current!==view||intent!==configureIntent)return;
    if(reviewOnly&&review.kind!=='registered'){
     if(review.kind==='blocked'||review.kind==='occupied'){
      clearRootReview();notice=review.kind==='blocked'?rootCopy.blocked:rootCopy.occupied;
     }else if(reuseProof&&review.proof!==reuseProof){
      clearRootReview();notice=t('无法添加，请检查目录权限、已有文件确认及目录是否重叠');
     }else notice=t('操作未确认，请刷新后核对');
     return;
    }
    switch(review.kind){
     case 'fresh':break;
     case 'registered':
      if(!validFolderId(review.folderId)){notice=rootCopy.blocked;return}
      if(sharedTicket){
       // Only native code can match a prior operation. Never open or merge an unrelated ID.
       if(reviewOnly){notice=t('操作未确认，请刷新后核对');return}
       break;
      }
      recoverFromList(review.folderId);return;
     case 'existingFiles':
      if(!acceptExisting){notice=rootCopy.existing;return}
      break;
     case 'occupied':notice=rootCopy.occupied;return;
     case 'blocked':notice=rootCopy.blocked;return;
     case 'reusable':
      if(typeof review.proof!=='string'||!/^[a-f0-9]{64}$/.test(review.proof)){notice=rootCopy.blocked;return}
      propagate=false;acceptExisting=false;reuseProof=review.proof;return;
     default:notice=t('暂时无法获取，请重试');return;
    }
   }catch(e){if(!closed&&current===view&&!lostAccess(e))notice=t('暂时无法获取，请重试');return}
   finally{if(!closed&&current===view){busy=false;reviewingRoot=false}}
  }
  if(reviewOnly||closed||!adding||current!==view||intent!==configureIntent)return;
  configureIntent={...intent,sentKey:key};
  await command('sync.configure',{operationId:intent.operationId,...values});
 }
 async function browse(target:SpaceLocation|null=null,next=1){
  const current=++generation;picker=true;loading=true;pickerError='';
  if(next===1){items=[];more=false;directory=target;page=1}
  try{const result=await host('fs.list',target?{target,page:next}:{});if(closed||current!==generation)return;
   if(!target)spaces=result.spaces;
   const entries=target?result.files.map((f:{name:string;location:SpaceLocation})=>({name:f.name,target:f.location})):spaces.filter(s=>s.kind==='personal'||s.kind==='direct').flatMap(s=>s.roots.map(path=>({name:label({spaceId:s.spaceId,path}),target:{spaceId:s.spaceId,path}})));
   const before=items.length;items=[...new Map((next===1?entries:[...items,...entries]).map((item:{name:string;target:SpaceLocation})=>[JSON.stringify(item.target),item])).values()];page=next;
   more=!!result.pagination?.hasMore&&!!result.files?.length&&(next===1||items.length>before);
  }catch(e){if(!closed&&current===generation&&!lostAccess(e))pickerError=t('暂时无法获取，请重试')}finally{if(!closed&&current===generation)loading=false}
 }
 function closePicker(){generation++;picker=false;loading=false}
 function selectLocation(){
  if(!adding||!picker||!directory||closed||busy||loading||pickerError)return;
  location=directory;clearRootReview();closePicker();
 }
 function parent(){if(!directory)return null;const roots=spaces.find(s=>s.spaceId===directory!.spaceId)?.roots||[];return roots.includes(directory.path)||!directory.path?null:{...directory,path:directory.path.split('/').slice(0,-1).join('/')}}
 onMount(()=>{
  load();
  const refreshVisible=()=>{
   if(closed||document.visibilityState!=='visible')return;
   if(!offline&&!preparationReadFailed&&(preparation?.phase==='preparing'||preparation?.reason==='otherOperation')){void prepareSync('sync.preparation');return}
   // Resume an interrupted read, but never refresh a displayed consent or retry a write.
   if((!verifyPath||offline||(!data&&!error))&&!unmatched&&!picker&&!phonePicker&&!phoneBusy&&!confirm&&!removeTarget&&!revokeTarget&&!filesOpen)void load();
  };
  const visibility=()=>{if(document.visibilityState==='visible')refreshVisible();else{invalidateStatus();forgetProgress()}};
  const timer=setInterval(refreshVisible,3000);
  document.addEventListener('visibilitychange',visibility);
  const back=(e:Event)=>{if(phonePicker||picker||confirm||removeTarget||revokeTarget||filesOpen||selected||adding||carry){e.preventDefault();e.stopImmediatePropagation();if(phonePicker)closePhone();else if(picker)closePicker();else if(confirm)confirm=null;else if(removeTarget)removeTarget=null;else if(revokeTarget)revokeTarget=null;else if(filesOpen){if(filePath)loadFiles(filePath.split('/').slice(0,-1).join('/'));else closeFiles();}else choose(null)}};
  window.addEventListener('mini-back',back,{capture:true});
  return()=>{closed=true;resetSelection();preparationGeneration++;generation++;phoneGeneration++;clearInterval(timer);document.removeEventListener('visibilitychange',visibility);window.removeEventListener('mini-back',back,{capture:true})};
 });
</script>
<main inert={picker||phonePicker||filesOpen||!!confirm||!!removeTarget||!!revokeTarget} use:pullRefresh={{enabled:()=>!busy&&!picker&&!phonePicker&&!adding,refresh:load}}>
 {#if error}<RetryNotice message={data||folders.length||offlineFolders.length?error+' · '+t('上次状态'):error} retry={load} disabled={busy}/>{/if}
 {#if offline}
  <p role="status">{t('sync.nasOffline')}</p>
  {#if preparationUi&&preparation&&['preparing','uncertain'].includes(preparation.phase)}
   <preparationUi.Panel presentation={preparationUi.presentation} feature="sync" receipt={preparation}
    offline allowed={false} busy={preparationBusy} run={runPreparation}/>
  {/if}
  {#if offlineComputer}<h2>{offlineComputer}</h2>{/if}
  {#each offlineFolders as folder (folder.folderId)}
   <section class="card">
    <div class="section-heading"><h2 class="grow">{t('同步目录')}</h2><span class="status">{t(stateNames[folder.state]||'状态未知')}</span></div>
    <p>{t('此手机位置')}</p><p class="location" dir="auto">{folder.localPathLabel||folder.localPath||(folder.privateLocation?t('App 内 / {name}',{name:t('同步目录')}):'—')}</p>
    {#if lastLocations[folder.folderId]}<p>{t('服务器位置')}</p><p class="location" dir="auto">{label(lastLocations[folder.folderId])}</p>{/if}
    {#if folder.receiveItems!=null}<p>{t('待接收：{count} 项',{count:folder.receiveItems})}</p>{/if}
    {#if folder.sendItems!=null}<p>{t('待发送：{count} 项',{count:folder.sendItems})}</p>{/if}
    <button class="subtle" onclick={()=>{localFileFolder=folder;openFiles()}}>{t('查看文件')}</button>
   </section>
  {:else}{#if loaded&&!error}<p>{t('sync.noLocalFolders')}</p>{/if}{/each}
 {:else if capability?.enabled&&!capability.installed}
  {#if preparationUi}
   <preparationUi.Panel presentation={preparationUi.presentation} feature="sync" receipt={preparation}
    allowed={capability.canPrepare} writing={installAction} busy={!!installAction||preparationBusy&&preparation?.reason!=='otherOperation'&&!preparation?.canCancel}
    offline={!!error||preparationReadFailed} run={runPreparation}/>
  {:else}
  <PreparationRow message={preparationMessage()} progress={preparing?preparationValue:undefined}
   action={!capability.canPrepare?undefined:preparation?.phase==='uncertain'?'刷新':preparing?(preparation?.canCancel&&!cancelWaiting?'取消':undefined):preparation?.phase==='failed'?'重试':'下载'}
   disabled={preparationBusy} run={()=>prepareSync(preparation?.phase==='uncertain'?'sync.preparation':preparing?'sync.cancelPreparation':'sync.prepare')}/>
  {/if}
 {:else if !capability&&!error}<p role="status">{t('正在加载…')}</p>
 {:else if capability}
 {#if unmatched}
  <p role="alert">{rootCopy.mismatch}</p>
  {#if verifyPath||carry}<button class="subtle" disabled={refreshing} onclick={load}>{t('重试')}</button>{/if}
  <button class="subtle" onclick={()=>choose(null)}>{rootCopy.backToList}</button>
  <button class="subtle" onclick={()=>{choose(null,true);void phoneBrowse('',1,true)}}>{t('sync.changeFolder')}</button>
 {:else if !data&&!error&&(selected||!loaded)}<p role="status">{t('正在加载…')}</p>{/if}
 {#if carry&&!unmatched&&!adding&&!selected}
  <p class="location" dir="auto">{t('此手机位置')} · {carry.label||carry.path}</p>
  <p role="status">{rootCopy.chooseNas}</p>
  <button class="subtle" disabled={busy} onclick={()=>choose(null)}>{t('取消')}</button>
 {/if}
 {#if !selected&&!adding}
 <section class="card">
  <div class="section-heading"><h2 class="grow">{t('同步目录')}</h2><button class="subtle" disabled={busy||!!error||!canAdd} onclick={()=>recoverFromList(null,true)}>{t('添加同步文件夹')}</button></div>
  {#if loaded&&!error&&!available&&capability?.installed&&!folders.some(folder=>folder.server.state==='rootUnavailable')}<p role="status">{t('同步组件不可用')}</p>{/if}
  <ul class="folders" role="list">{#each folders as item (item.server.folderId)}<li><button class="row-button full" disabled={busy||fileBusy||!!carry&&!usableTarget(item)} onclick={()=>recoverFromList(item.server.folderId)}><Icon name="folder"/><span class="grow location"><span>{label(item.server.location)}</span><small>{folderStatus(item)}</small></span></button></li>{/each}</ul>
  {#if loaded&&!error&&available&&!folders.length}<p>{t('尚未添加同步文件夹')}</p>{/if}
 </section>
 {/if}
 {#if !unmatched&&(selected||adding)}<button class="subtle" disabled={busy&&!reviewingRoot||fileBusy} onclick={()=>choose(null)}>{t('同步目录')}</button>{/if}
 {#if data}
 <section class="card">
  <div class="section-heading"><strong class="grow" role="status">{adding?t('添加同步文件夹'):folderStatus(data)}</strong>{#if !adding}<button class="icon-button" aria-label={t('刷新')} onclick={load} disabled={busy}><Icon name="refresh"/></button>{/if}</div>
  <p>{t('服务器位置')}</p><p class="location" dir="auto">{needsNas?t('尚未选择'):label(data.server.location||location)}</p>
  {#if !adding}<p>{t('此手机位置')}</p><p class="location">{(data.local.locationPicker==='native'?(data.local.localPathLabel||proposedPathLabel):(data.local.localPath||proposedPath))||(data.local.privateLocation?t('App 内 / {name}',{name:label(data.server.location)}):t('尚未选择'))}</p>{/if}
  {#if locationError}<p class="error" role="alert">{locationError}</p>{/if}
  {#if adding}
   {#if needsNas}<p role="status">{rootCopy.chooseNas}</p>{/if}
   <button class="subtle location-action" disabled={busy||phoneBusy||preparing||!!error} onclick={()=>browse()}>{t('更改位置')}</button>
   {#if carry}
    <p>{t('此手机位置')}</p><p class="location" dir="auto">{carry.label||carry.path}</p>
   {/if}
   {#if capability.sharedFolder}
    <button class="subtle location-action" disabled={busy||phoneBusy||preparing||!!error} onclick={()=>phoneBrowse('',1,true)}>{sharedPhoneLabel}</button>
    {#if sharedTicket}
     <p class="location">{t('此手机位置')} · {proposedPathLabel||proposedPath}</p>
     <label class="existing"><input type="checkbox" disabled={busy} bind:checked={propagate} onchange={e=>{acceptExisting=e.currentTarget.checked}}/><span>{sharedCopy[1]}</span></label>
    {/if}
   {/if}
   {#if carry||sharedTicket}<button class="subtle" disabled={busy} onclick={clearAddPhone}>{t('取消')}</button>{/if}
   {#if reuseProof}<p role="status">{rootCopy.review}</p>{/if}
   {#if !sharedTicket}<p>{t('这里的修改和删除，会同步到已连接的设备。')}</p>
   <label class="existing" for="sync-existing"><input id="sync-existing" type="checkbox" name="acceptExisting" bind:checked={acceptExisting} disabled={preparing||busy}/><span>{t('所选文件夹已有文件时，也同步这些文件')}</span></label>{/if}
   <button class="primary full" disabled={needsNas||!capability?.installed||busy||phoneBusy||preparing||!!error||preparation?.phase==='uncertain'||!canAdd&&preparation?.phase!=='ready'||!!reuseProof&&!acceptExisting||!!sharedTicket&&!propagate} onclick={()=>configure()}>{reuseProof?reuseCopy[1]:t('添加同步文件夹')}</button>
   {#if notice&&capability?.rootReview&&configureIntent?.sentKey}<button class="subtle" disabled={busy} onclick={()=>configure(true)}>{t('刷新')}</button>{/if}
   {#if reuseProof&&!sharedTicket}<button class="subtle" disabled={busy} onclick={clearRootReview}>{t('取消')}</button>{/if}
  {:else if recoveryTicket}
   <p>{t('这里的修改和删除，会同步到已连接的设备。')}</p>
   {#if data.local.sharedBinding}
    <label class="existing"><input type="checkbox" disabled={busy} bind:checked={propagate}/><span>{sharedCopy[1]}</span></label>
   {/if}
   <button class="primary full" disabled={busy||refreshing||!!error||!!data.local.sharedBinding&&!propagate} onclick={authorizePhone}>
    {recoveryKind==='authorize'?rootCopy.authorize:recoveryKind==='receipt'?t('重试'):t('开始同步')}
   </button>
   <button class="subtle" disabled={busy} onclick={()=>choose(null)}>{t('取消')}</button>
  {:else if !data.local.joined}
   {#if !data.local.available}<p>{t('此版本尚不能在这台手机上同步')}</p>{/if}
   {#if !data.local.locationSupported}<p>{t('请升级 App 后选择手机同步位置')}</p>
   {:else}
    {#if reviewMarker&&!data.local.locationBound}<p role="status">{rootCopy.review}</p><p>{reuseCopy[0]}</p>
    {:else if !data.local.locationBound}
    <p id="sync-phone-hint">{t('sync.location.hint')}</p>
    <div class="actions">
     <button class="subtle location-action" aria-describedby="sync-phone-hint" disabled={busy||phoneBusy||!!error} onclick={()=>phoneBrowse('',1,true)}>{t('选择手机文件夹')}</button>
     {#if !data.local.sharedBinding}<button class="subtle location-action" aria-describedby="sync-phone-hint" disabled={busy||phoneBusy||!!error} onclick={startPhoneCreation}>{t('新建文件夹')}</button>{/if}
    </div>
    {#if proposedPath}<label class="existing" for="sync-phone-existing"><input id="sync-phone-existing" type="checkbox" name="acceptPhone" disabled={busy||phoneBusy} bind:checked={acceptPhone}/><span>{t('同步此手机文件夹中的已有文件')}</span></label>{/if}
    {/if}
    {#if data.local.sharedBinding}
     <label class="existing"><input type="checkbox" disabled={busy} bind:checked={propagate}/><span>{sharedCopy[1]}</span></label>
    {:else}<p>{t('这里的修改和删除，会同步到已连接的设备。')}</p>{/if}
    <button class="primary full" disabled={busy||phoneBusy||!!error||!!data.local.sharedBinding&&!propagate||!data.local.available||!data.server.available||!data.local.locationBound&&!proposedPath} onclick={joinPhone}>{reviewMarker&&!data.local.locationBound?reuseCopy[1]:t('开始同步')}</button>
    {#if reviewMarker&&!data.local.locationBound}<button class="subtle" disabled={busy} onclick={cancelReuse}>{t('取消')}</button>{/if}
   {/if}
  {:else}
   <div class="actions"><button class="subtle" disabled={busy||!!error&&data.local.state==='paused'} onclick={()=>command('sync.localPause',{paused:data!.local.state!=='paused'})}>{t(data.local.state==='paused'?'继续同步':'暂停同步')}</button><button class="subtle" disabled={busy||!!error||data.local.state==='paused'} onclick={()=>command('sync.localScan')}>{t('立即检查')}</button></div>
  {/if}
  {#if data.local.joined}<div class="sync-progress">
   <p class="sync-connection" title={connectionLabel(data.local.connectionPath)}>{connectionLabel(data.local.connectionPath)}</p>
   <p>{data.local.receiveItems!=null?t('待接收：{count} 项',{count:data.local.receiveItems}):t('待接收：正在统计')}</p>
   <p>{data.local.sendItems!=null?t('待发送：{count} 项',{count:data.local.sendItems}):t('待发送：正在统计')}</p>
  </div><button class="subtle" disabled={busy} onclick={openFiles}>{t('查看文件')}</button>{/if}
 </section>
 {#if !recoveryTicket&&data.server.devices.length}<section class="card"><h2>{t('已加入设备')}</h2>{#each data.server.devices as device}<div class="device"><span>{device.name}</span><span>{t(device.connected===null?'状态未知':device.connected?'已连接':'等待连接')}</span><button class="icon-button" aria-label={`${t('移除设备')} ${device.name}`} disabled={busy||!!error} onclick={()=>revokeTarget=device}><Icon name="trash"/></button></div>{/each}</section>{/if}
 {#if data.local.joined}<button class="subtle" disabled={busy} onclick={()=>confirm='leave'}>{t('停止这台手机同步')}</button>{/if}
 {/if}
 {#if notice}<p role="status">{notice}</p>{/if}
 {/if}
</main>
{#if picker}<Sheet fullPage title={t('选择同步位置')} close={closePicker} scrollKey={JSON.stringify(directory)}>
 <DirectoryPicker alignActions label={directory?label(directory):t('选择空间')} {items} busy={loading} error={pickerError} {more} token={`${generation}:${page}`} canSelect={!!directory} hasParent={!!directory}
 browse={target=>browse(target)} parent={()=>browse(parent())} roots={()=>browse()} select={selectLocation} next={()=>browse(directory,page+1)} retry={()=>browse(directory,page)}/>
</Sheet>{/if}
{#if filesOpen&&(localFileFolder||data?.local.joined)}<div inert={!!removeTarget}><Sheet fullPage title={t('查看文件')} close={closeFiles} scrollKey={filePath} refresh={()=>loadFiles()} refreshEnabled={()=>!fileBusy}>
 {#if localFileFolder}<p>{localFileFolder.localPathLabel||localFileFolder.localPath||t('此手机同步目录')}</p>{:else if data}<p>{t('此手机同步目录')}</p><p class="location">{(data.local.locationPicker==='native'?data.local.localPathLabel:data.local.localPath)||t('App 内 / {name}',{name:label(data.server.location)})}</p><p>{t('把其他文件复制到此目录后，会自动同步。')}</p>{/if}
  <div class="section-heading"><h2 class="grow">{t('文件')}</h2>{#if !localFileFolder}<button class="subtle" disabled={fileBusy||!!error} onclick={()=>fileCommand('sync.localImport')}>{t('从手机导入')}</button>{/if}<button class="icon-button" disabled={fileBusy} onclick={()=>loadFiles()} aria-label={t('刷新')}><Icon name="refresh"/></button></div>
  {#if filePath}<button class="subtle" disabled={fileBusy} onclick={()=>loadFiles(filePath.split('/').slice(0,-1).join('/'))}>{t('上一级')}</button><p class="location">{filePath}</p>{/if}
  {#if fileError}<p role="alert">{fileError}</p>{/if}
  {#each files as file}<div class="file-row"><button class="row-button grow" disabled={fileBusy||!!localFileFolder&&!file.directory} onclick={()=>file.directory?loadFiles(file.path):fileCommand('sync.localExport',{path:file.path})}><Icon name={file.directory?'folder':'doc'}/><span class="grow">{file.name}</span></button>{#if !file.directory&&!localFileFolder}<button class="icon-button" disabled={fileBusy||!!error} aria-label={`${t('删除')} ${file.name}`} onclick={()=>removeTarget=file.path}><Icon name="trash"/></button>{/if}</div>{/each}
  {#if fileMore}<button class="subtle full" disabled={fileBusy} onclick={()=>loadFiles(filePath,filePage+1)}>{t('加载更多')}</button>{/if}
  {#if !fileBusy&&!fileError&&!files.length}<p>{t('暂无文件')}</p>{/if}
 </Sheet></div>{/if}

{#if phonePicker&&namingPhone}
 <Sheet title={t('新建文件夹')} close={closePhone}>
  <form aria-label={t('新建文件夹')} onsubmit={createPhone} method="post">
   <p class="location">{parentLabel}</p>
   <label for="sync-new-folder">{t('文件夹名称')}</label>
   <input id="sync-new-folder" name="folderName" autocapitalize="none" spellcheck={false} disabled={phoneBusy} required maxlength="128" bind:value={newName}/>
   {#if phoneError}<p role="alert">{phoneError}</p>{/if}
   <button type="submit" class="primary full" disabled={phoneBusy||!newName.trim()}>{t('创建')}</button>
  </form>
 </Sheet>
{:else if phonePicker}<Sheet fullPage title={t(creatingPhone?'新建文件夹':'选择手机文件夹')} close={closePhone} scrollKey={phonePath}>
 <DirectoryPicker alignActions label={phonePath||t('选择存储设备')} items={phoneItems} busy={phoneBusy} error={phoneError} more={phoneMore} token={`${phoneGeneration}:${phonePage}`} canSelect={phoneSelectable} selectLabel={phoneSelectLabel} hasParent={!!phonePath}
 browse={target=>phoneBrowse(target.path)} parent={()=>phoneBrowse(phoneParent)} roots={()=>phoneBrowse()} select={selectPhone} next={()=>phoneBrowse(phonePath,phonePage+1)} retry={()=>phoneBrowse(phonePath,phonePage,true)}>
 {#if phoneConflict&&!phoneError}
  <p class="location" role="status">{phoneAdvice()}</p>
  <div class="actions">
   {#if phoneConflict!=='occupied'}
    <button class="subtle location-action" disabled={phoneBusy} onclick={()=>choose(null)}>{rootCopy.backToList}</button>
   {/if}
   <button class="subtle location-action" disabled={phoneBusy} onclick={changePhoneFolder}>{t('sync.changeFolder')}</button>
  </div>
 {/if}
 </DirectoryPicker>
</Sheet>{/if}
{#if confirm}<Sheet title={t('停止这台手机同步')} close={()=>{if(!busy)confirm=null}}><p>{t('停止后保留现有文件。')}</p><button class="primary full" disabled={busy} onclick={()=>command('sync.localLeave')}>{t('停止同步')}</button></Sheet>{/if}
{#if removeTarget}<Sheet title={t('删除文件')} close={()=>{if(!fileBusy)removeTarget=null}}><p>{t('删除也会同步到 NAS 和其他已连接的设备。')}</p><p class="location">{removeTarget}</p><button class="primary full" disabled={fileBusy} onclick={()=>fileCommand('sync.localRemove',{path:removeTarget})}>{t('删除')}</button></Sheet>{/if}
{#if revokeTarget}<Sheet title={t('移除设备')} close={()=>{if(!busy)revokeTarget=null}}><p>{t('移除此设备的同步权限，保留现有文件。')}</p><p>{revokeTarget.name}</p><button class="primary full" disabled={busy||!!error} onclick={()=>command('sync.revoke',{operationId:operationId(),expectedRevision:data!.server.revision,enrollmentId:revokeTarget!.enrollmentId})}>{t('移除设备')}</button></Sheet>{/if}
<style>
 .sync-progress{min-block-size:6.6em;font-variant-numeric:tabular-nums}.sync-progress p{margin:.45em 0}
 .sync-connection{block-size:1.5em;line-height:1.5;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
 .location-action{display:block;inline-size:fit-content;max-inline-size:100%;padding-inline:0 24px;text-align:start;white-space:normal;overflow-wrap:anywhere}

 .folders{list-style:none;padding:0;margin:0}.folders small{display:block;margin-top:.3rem}.folders .grow{min-width:0;text-align:start}
 .file-row{display:flex;align-items:center;gap:.5rem}.file-row .grow{min-width:0;overflow-wrap:anywhere}
 .existing input{width:20px;height:20px;flex:0 0 20px;margin:0;padding:0}.existing span{flex:1;min-width:0;line-height:1.5}
 .location{overflow-wrap:anywhere}.actions{display:flex;flex-wrap:wrap;gap:.75rem}.existing{display:flex;align-items:center;gap:.5rem;min-height:48px;margin-block:.75rem}.device{display:flex;justify-content:space-between;gap:1rem;min-height:48px;align-items:center;overflow-wrap:anywhere}button{min-height:48px}h2{font-size:1rem}
</style>

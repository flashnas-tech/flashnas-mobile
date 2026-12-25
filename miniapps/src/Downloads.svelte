<script lang="ts">
 import RetryNotice from './RetryNotice.svelte';
 let browseScope=$state(0);
 import PageEnd from "./PageEnd.svelte";
 import {pullRefresh} from "./pullRefresh";
 import {spacePathLabel,type SpaceLabel} from './spaceLabels';
 import {t,number,dateTime} from './i18n';
 import {onMount} from 'svelte';import Icon from './Icon.svelte';import Sheet from './Sheet.svelte';import DirectoryPicker from './DirectoryPicker.svelte';import {rpc,host} from './host';
 type PathRef={spaceId:string;path:string};
 type Task={taskId:string;fileName:string;status:string;destination:PathRef;downloadedBytes:number;totalBytes:number;speedBytesPerSecond:number;createdAt:number;finishedAt:number|null;errorCode:string|null;registered:boolean};
 const PAGE_SIZE=50,POLL_MS=2000;
 let directoryGeneration=0;
 let directoryLoading=$state(false),actionBusy=$state(false),createTicket=$state<number|null>(null);
 let nextCreateTicket=0,sheetGeneration=0;
 const busy=$derived(directoryLoading||actionBusy||createTicket!==null);
 let spaces=$state<SpaceLabel[]>([]);
 const pathLabel=(target:{spaceId:string;path:string})=>spacePathLabel(spaces,target,t('个人空间'),t('空间根目录'));
 let jobs=$state<Task[]>([]),total=$state(0),limit=$state(PAGE_SIZE),filter=$state('all'),sheet=$state(''),selected=$state<Task|null>(null),urls=$state('');
 let queryError=$state(''),createError=$state(''),directoryError=$state('');
 let actionError=$state<{targetId:string|null;message:string}|null>(null);
 let listLoaded=$state(false),directoryLoaded=$state(false);
 let destination=$state<PathRef|null>(null),directory=$state<PathRef|null>(null),directories=$state<{name:string;target:PathRef}[]>([]),directoryPage=$state(1),moreDirectories=$state(false);
 // Keep keys when revisiting a destination: an unknown reply must retry the original parameters/key.
 // This page-local map does not provide recovery after unmount; successful lines are removed individually.
 let submissions=new Map<string,string>();let loading=$state(false),closed=false,loadGeneration=0,pendingLoad=false;
 let listScope=$state(0),canLoadMore=$state(false),silentLoad=$state(false);
 let loadedOffset=0,failedAppend=false;
 let directoryRequest:{target:PathRef|null;page:number}={target:null,page:1};
 function showSheet(value:string){sheetGeneration++;sheet=value}
 async function refresh(){listScope++;return load(true)}
 function nextPage(){if(loading)return;limit+=PAGE_SIZE;return load(false,true)}
 const statuses:Record<string,string[]>={all:[],active:['pending','running','paused'],done:['completed'],failed:['failed']};
 const filters=[['all',t('全部')],['active',t('进行中')],['done',t('已完成')],['failed',t('失败')]];
 let compact=$state(true);
 function fitFilters(box:HTMLElement){
  // Keep the full row measurable while the menu is active, including after a font change.
  const tabs=box.querySelector('.tabs')!;
  const fit=()=>{compact=tabs.getBoundingClientRect().width>box.getBoundingClientRect().width};
  const observer=new ResizeObserver(fit);
  observer.observe(box);
  observer.observe(tabs);
  fit();
  return {destroy:()=>observer.disconnect()};
 }
 function selectFilter(id:string){
  document.scrollingElement?.scrollTo(0,0);
  if(filter===id)return;
  filter=id;listLoaded=false;queryError='';
  limit=PAGE_SIZE;jobs=[];loadedOffset=0;total=0;canLoadMore=false;
  void refresh();
 }
 const statusText=(status:string)=>({pending:t('等待中'),running:t('下载中'),paused:t('已暂停'),completed:t('已完成'),failed:t('失败')}[status]||t('未知状态'));
 const bytes=(value:number)=>value>=1073741824?number(value/1073741824)+' GB':value>=1048576?number(value/1048576)+' MB':number(value/1024)+' KB';
 const percent=(job:Task)=>job.totalBytes?Math.min(100,Math.round(job.downloadedBytes/job.totalBytes*100)):0;
 async function load(reset=false,append=false,silent=false){
  if(closed)return;
  if(reset){loadGeneration++;pendingLoad=true}if(loading)return;
  pendingLoad=false;const generation=loadGeneration,selectedFilter=filter,requestedLimit=limit;loading=true;silentLoad=silent;failedAppend=append;
  try{const result:{items:Task[];total:number}={items:append?[...jobs]:[],total:0};let progressed=true,offset=append?loadedOffset:0;
   do{const page=await rpc('remoteDownloader.query',{statuses:statuses[selectedFilter],offset,limit:PAGE_SIZE});
    if(closed||generation!==loadGeneration)return;
    result.total=page.total;offset+=page.items.length;const previous=result.items.length;result.items=[...new Map([...result.items,...page.items].map((item:Task)=>[item.taskId,item])).values()];
    if(result.items.length===previous){progressed=false;break}
   }while(!append&&offset<Math.min(requestedLimit,result.total));
   if(!closed&&generation===loadGeneration){jobs=result.items;loadedOffset=offset;total=result.total;canLoadMore=progressed&&offset<total;queryError='';listLoaded=true;if(selected)selected=jobs.find(j=>j.taskId===selected?.taskId)||selected}
  }catch{if(!closed&&generation===loadGeneration)queryError=t('无法获取下载任务')}
  finally{loading=false;if(pendingLoad&&!closed)void load()}
 }

 onMount(()=>{closed=false;refresh();host('fs.list').then(result=>{if(!closed)spaces=result.spaces}).catch(()=>{});const timer=window.setInterval(()=>{if(!busy&&!sheet&&!document.hidden){if(!queryError)void load(false,false,true)}},POLL_MS);return()=>{closed=true;createTicket=null;sheetGeneration++;loadGeneration++;directoryGeneration++;clearInterval(timer)}});
 async function action(method:string,params:Record<string,unknown>){
  if(closed||busy)return;
  const owner=sheetGeneration,ids=Array.isArray(params.taskIds)?params.taskIds as string[]:[];
  const targetId=ids.length===1?ids[0]:null;
  actionBusy=true;actionError=null;
  try{
   await rpc(method,params);if(closed)return;
   // Returning to A while remove is pending must not leave A actionable after success.
   // A different detail/form belongs to its own presentation and remains open.
   if(method==='remoteDownloader.remove'){
    jobs=jobs.filter(job=>!ids.includes(job.taskId));
    if(selected&&ids.includes(selected.taskId)){
     selected=null;if(sheet==='detail'||sheet==='remove')showSheet('');
    }
    // Invalidate an older read so it cannot put removed rows back; retain other confirmed rows on read failure.
    await load(true);
   }else{if(owner===sheetGeneration)showSheet('');await load()}
  }catch{if(!closed)actionError={targetId,message:t('操作未完成，请重试')}}
  finally{actionBusy=false}
 }
 function closeSheet(){
  directoryGeneration++;directoryLoading=false;
  showSheet(sheet==='destination'?'new':sheet==='remove'?'detail':'');
 }
 async function browse(target:PathRef|null=null,page=1){
  if(closed||createTicket!==null||actionBusy)return;
  const generation=++directoryGeneration;directoryRequest={target,page};
  if(page===1)browseScope++;
  directoryLoading=true;directoryError='';
  if(page===1&&JSON.stringify(target)!==JSON.stringify(directory)){
   directories=[];moreDirectories=false;directory=target;directoryPage=1;directoryLoaded=false;
  }
  showSheet('destination');
  try{
   const result=await host('fs.list',target?{target,page}:{});
   if(generation!==directoryGeneration||closed)return;
   if(!target)spaces=result.spaces;
   directory=target;directoryPage=page;
   const items=target?result.files.map((f:{name:string;location:PathRef})=>({name:f.name,target:f.location})):result.spaces.filter((s:{writable:boolean})=>s.writable).flatMap((s:{name:string;kind:string;spaceId:string;roots:string[]})=>s.roots.map(path=>({name:(s.kind==='personal'?t('个人空间'):s.name)+(path?' / '+path:''),target:{spaceId:s.spaceId,path}})));
   const previousCount=directories.length;
   directories=[...new Map((page===1?items:[...directories,...items]).map((item:{name:string;target:PathRef})=>[JSON.stringify(item.target),item])).values()];
   moreDirectories=!!result.pagination?.hasMore&&!!result.files?.length&&(page===1||directories.length>previousCount);
   directoryLoaded=true;
  }catch{if(!closed&&generation===directoryGeneration)directoryError=t('无法读取电脑目录')}
  finally{if(generation===directoryGeneration)directoryLoading=false}
 }
 async function create(e:SubmitEvent){
  e.preventDefault();if(closed||busy||sheet!=='new')return;
  const ticket=++nextCreateTicket,owner=sheetGeneration;
  const lines=[...new Set(urls.split(/\r?\n/).map(x=>x.trim()).filter(Boolean))];
  const target=destination?{spaceId:destination.spaceId,path:destination.path}:null;
  const current=()=>!closed&&createTicket===ticket;
  const ownsSheet=()=>current()&&sheetGeneration===owner&&sheet==='new';
  createTicket=ticket;createError='';
  try{
   if(!lines.length||lines.some(x=>!/^https?:\/\/\S+$|^(magnet|ftp|ed2k|thunder):\S+$/i.test(x)))throw Error('invalid_link');
   for(const url of lines){
    if(!current())return;
    const identity=JSON.stringify([url,target]);let key=submissions.get(identity);
    if(!key){key=crypto.randomUUID();submissions.set(identity,key)}
    await rpc('remoteDownloader.add',{url,destination:target,fileName:null,idempotencyKey:key});
    if(!current())return;
    // New submission is disabled while this ticket exists; only remove confirmed lines from its draft.
    urls=urls.split(/\r?\n/).filter(x=>x.trim()!==url).join('\n');
   }
   if(ownsSheet())showSheet('');
   if(current())await load();
  }catch{if(ownsSheet())createError=t('添加未完成，请检查链接并重试')}
  finally{if(createTicket===ticket)createTicket=null}
 }

</script>
<main use:pullRefresh={{enabled:()=>!busy&&!loading&&!sheet,refresh}}>
<div class="download-toolbar">
 <div class="filters" class:compact use:fitFilters>
  <div class="tabs">
   {#each filters as [id,label]}
    <button class:active={filter===id} aria-pressed={filter===id} onclick={()=>selectFilter(id)}>{label}</button>
   {/each}
  </div>
  {#if compact}
   <select aria-label={t('状态')} value={filter} onchange={e=>selectFilter(e.currentTarget.value)}>
    {#each filters as [id,label]}<option value={id}>{label}</option>{/each}
   </select>
  {/if}
 </div>
 <button class="icon-button" aria-label={t('新建')} title={t('新建')} disabled={busy} onclick={()=>showSheet('new')}><Icon name="plus" size={24}/></button>
</div>
{#if jobs.some(j=>['pending','running','paused','failed'].includes(j.status))}<div class="bulk">{#if jobs.some(j=>['pending','running'].includes(j.status))}<button onclick={()=>action('remoteDownloader.control',{operation:'stop',taskIds:[]})} disabled={busy}>{t('全部暂停')}</button>{:else}<button onclick={()=>action('remoteDownloader.control',{operation:'start',taskIds:[]})} disabled={busy||!jobs.some(j=>['paused','failed'].includes(j.status))}>{t('全部启动')}</button>{/if}</div>{/if}
{#if queryError&&!sheet}<RetryNotice message={queryError} disabled={loading} retry={()=>load(false,failedAppend)}/>{/if}
{#if actionError&&!sheet}<div class="error" role="alert">{actionError.message}</div>{/if}
{#each jobs as job (job.taskId)}<article class="task"><span class="task-icon"><Icon name={job.status==='completed'?'check':'remoteDownload'}/></span><button class="task-copy" onclick={()=>{selected=job;showSheet('detail')}}><strong>{job.fileName||t('等待文件信息')}</strong><small class:danger={job.status==='failed'}>{statusText(job.status)} · {bytes(job.downloadedBytes)}{job.totalBytes?' / '+bytes(job.totalBytes):''}{job.status==='running'?' · '+bytes(job.speedBytesPerSecond)+'/s':''}</small>{#if job.status!=='completed'}<progress max="100" value={job.totalBytes?percent(job):undefined}></progress>{/if}<small>{pathLabel(job.destination)}</small></button><div class="task-controls">{#if job.status!=='completed'}<button class="icon-button" disabled={busy} aria-label={['running','pending'].includes(job.status)?t('暂停'):t('继续')} onclick={()=>action('remoteDownloader.control',{taskIds:[job.taskId],operation:['running','pending'].includes(job.status)?'stop':'start'})}><Icon name={['running','pending'].includes(job.status)?'pause':'play'} size={20}/></button>{/if}<button class="icon-button" aria-label={t('任务操作')} onclick={()=>{selected=job;showSheet('detail')}}><Icon name="more"/></button></div></article>{/each}
<PageEnd more={canLoadMore&&!sheet&&!loading} busy={loading&&!silentLoad} failed={!!queryError} token={`${listScope}:${jobs.length}`} next={nextPage}/>
{#if listLoaded&&!jobs.length&&!queryError}<div class="empty"><Icon name="remoteDownload" size={42}/><h2>{t('暂无任务')}</h2></div>{/if}</main>
{#if sheet}<Sheet fullPage={sheet==='destination'} scrollKey={`${sheet}:${JSON.stringify(directory)}`} refresh={()=>browse(directory)} refreshEnabled={()=>sheet==='destination'&&!busy} title={sheet==='new'?t('新建下载'):sheet==='destination'?t('保存位置'):sheet==='remove'?t('仅移除记录'):t('下载详情')} close={closeSheet}>
{#if sheet==='new'&&createError}<div class="error" role="alert">{createError}</div>{/if}
{#if (sheet==='detail'||sheet==='remove')&&selected&&actionError?.targetId===selected.taskId}<div class="error" role="alert">{actionError.message}</div>{/if}
{#if sheet==='new'}<form onsubmit={create}><label>{t('下载链接')}<textarea disabled={busy} bind:value={urls} rows="4" required placeholder={t('粘贴链接，多条链接每行一条')}></textarea></label><p>{t('HTTP、HTTPS、FTP、磁力、ed2k、迅雷链接')}</p><button type="button" class="row-button" disabled={busy} onclick={()=>browse()}><Icon name="folder"/><span class="grow">{destination?pathLabel(destination):t('个人空间的 Downloads 目录')}</span><Icon name="chevron"/></button><button class="primary full" disabled={busy}>{t('添加下载')}</button></form>
{:else if sheet==='destination'}<DirectoryPicker label={directory?pathLabel(directory):t('选择空间')} items={directories} {busy} error={directoryError} more={moreDirectories} token={`${browseScope}:${JSON.stringify(directory)}:${directoryPage}`} canSelect={!!directory&&directoryLoaded} hasParent={!!directory} browse={target=>browse(target)} parent={()=>browse(directory?.path?{...directory,path:directory.path.split('/').slice(0,-1).join('/')}:null)} roots={()=>browse()} select={()=>{destination=directory;showSheet('new')}} next={()=>browse(directory,directoryPage+1)} retry={()=>browse(directoryRequest.target,directoryRequest.page)}/>

{:else if sheet==='detail'&&selected}<h3>{selected.fileName||t('等待文件信息')}</h3><dl><dt>{t('状态')}</dt><dd>{statusText(selected.status)}</dd><dt>{t('进度')}</dt><dd>{percent(selected)}% · {bytes(selected.downloadedBytes)} / {bytes(selected.totalBytes)}</dd><dt>{t('保存到')}</dt><dd>{pathLabel(selected.destination)}</dd><dt>{t('添加时间')}</dt><dd>{dateTime(selected.createdAt)}</dd></dl>{#if selected.errorCode}<p class="error">{t('下载未完成，请重试')}</p>{/if}{#if !['pending','running'].includes(selected.status)}<button class="soft full" disabled={busy||(selected.status==='completed'&&!selected.registered)} onclick={()=>showSheet('remove')}>{t('仅移除记录')}</button>{/if}
{:else if sheet==='remove'&&selected}<h3>{selected.fileName||t('等待文件信息')}</h3><p>{t('已完成文件保留。')}</p><button class="primary full" disabled={busy} onclick={()=>action('remoteDownloader.remove',{taskIds:[selected!.taskId]})}>{t('仅移除记录')}</button><button class="subtle full" onclick={closeSheet}>{t('取消')}</button>{/if}
</Sheet>{/if}
<style>
 .filters { flex:1; min-width:0; position:relative; overflow:hidden }
 .filters .tabs { width:max-content; min-width:100%; margin:0; overflow:visible }
 .filters .tabs button { flex:1 0 auto; min-width:48px; min-height:48px }
 .filters.compact .tabs { position:absolute; visibility:hidden }
 .filters select {
  margin:0; min-height:48px; padding:0 12px; border:0;
  border-radius:12px; color:var(--accent); outline-offset:-2px;
 }
</style>

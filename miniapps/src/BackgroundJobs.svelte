<script lang="ts">
 import RetryNotice from './RetryNotice.svelte';
 import {onMount} from 'svelte';
 import {rpc} from './host';
 import {t,dateTime} from './i18n';
 import Icon from './Icon.svelte';
 import PageEnd from './PageEnd.svelte';
 import {pullRefresh} from './pullRefresh';
 import type {SpaceLocation} from './spaceLabels';
 let {admin=false,target=null,onBack=()=>{}}: {admin?:boolean;target?:SpaceLocation|null;onBack?:()=>void}=$props();
 type Scan={target:SpaceLocation;trigger:string;stage:string;currentPath?:string;discoveredFiles:number;discoveredDirectories:number;processedFiles:number;skippedFiles:number;failedFiles:number;mediaPending:number;thumbnailPending:number;documentPending:number;failures:{path:string;stage:string;code:string}[]};
 type Job={jobId:string;runId?:string;kind:string;state:string;displayState:string;updatedAt:number;scheduledAt:number;scan?:Scan;albumCounts?:{processedFiles:number;skippedFiles:number;failedFiles:number};hasError:boolean};
 let rows=$state<Job[]>([]),view=$state('active'),kind=$state(''),scope=$state('mine');
 let page=$state(1),more=$state(false),busy=$state(false),loaded=$state(false),error=$state(''),failedPage=1;
 let selected=$state<Job|null>(null),detailBusy=$state(false),detailLoaded=$state(false),detailError=$state('');
 let generation=0,detailGeneration=0,closed=false,authFailed=false,listScope=$state(0);
 const kinds:Record<string,string>={'storage.scan':t('目录扫描'),'document.parse':t('文档解析'),'file.analyze':t('文件分析'),'gallery.reconcile':t('相册整理'),'gallery.reanalyze':t('重新解析本相册'),'gateway.upload.finalize':t('上传后处理'),'storage.trashDetails':t('回收项统计'),'storage.trashExpire':t('回收站清理'),'storage.systemTrashExpire':t('回收站清理'),'cache.cleanup':t('缓存清理'),'cache.uploads':t('上传暂存清理'),'maintenance.history':t('历史记录清理')};
 const states:Record<string,string>={pending:t('等待执行'),running:t('进行中'),completed:t('已完成'),failed:t('失败'),cancelled:t('已取消'),interrupted:t('已中断'),partialFailed:t('部分失败')};
 const stages:Record<string,string>={queued:t('等待执行'),scanning:t('扫描目录'),processing:t('正在处理'),mediaAndThumbnails:t('媒体与缩略图'),documents:t('文档解析'),completed:t('已完成'),partialFailed:t('部分失败')};
 const triggers:Record<string,string>={watch:t('添加关注'),manual:t('手动扫描'),background:t('定期扫描')};
 const name=(job:Job)=>job.scan?.target.path.split('/').filter(Boolean).at(-1)||kinds[job.kind]||t('后台任务');
 const status=(job:Job)=>states[job.displayState]||t('状态未知');
 function message(e:unknown){if(e instanceof Error&&['session_closed','authentication_required'].includes(e.message)){authFailed=true;return t('登录已失效，请返回 App 重新登录')}return e instanceof Error&&e.message==='permission_denied'?t('没有执行此操作的权限'):t('暂时无法获取，请重试')}
 async function load(next=1,silent=false){
  if(busy||closed)return;
  const g=++generation;busy=true;if(!silent)error='';failedPage=next;
  try{const result=await rpc('management.jobs',{view,kind,scope,page:next});if(closed||g!==generation)return;
   const incoming:Job[]=result.items;const merged=next===1?incoming:[...rows,...incoming];
   const unique=[...new Map(merged.map(j=>[j.jobId,j])).values()];
   more=!!result.pagination?.hasMore&&incoming.length>0&&(next===1||unique.length>rows.length);
   rows=unique;page=next;loaded=true;error='';
  }catch(e){if(!closed&&g===generation)error=message(e)}finally{if(!closed&&g===generation)busy=false}
 }
 async function detail(silent=false){
  if(detailBusy||closed)return;
  const g=++detailGeneration;detailBusy=true;if(!silent)detailError='';
  try{const result=selected?await rpc('management.job',{jobId:selected.jobId}):await rpc('management.scanTask',{target});
   if(closed||g!==detailGeneration)return;
   selected=result.job===undefined?result:result.job;detailLoaded=true;detailError='';
  }catch(e){if(!closed&&g===detailGeneration)detailError=message(e)}finally{if(!closed&&g===detailGeneration)detailBusy=false}
 }
 function filter(){generation++;busy=false;rows=[];loaded=false;page=1;more=false;listScope++;error='';document.scrollingElement?.scrollTo(0,0);void load()}
 function open(job:Job){document.scrollingElement?.scrollTo(0,0);detailGeneration++;detailBusy=false;selected=job;detailLoaded=true;detailError='';void detail()}
 function closeDetail(){detailGeneration++;detailBusy=false;selected=null;detailError='';detailLoaded=false}
 const refresh=()=>target||selected?detail():load();
 onMount(()=>{
  void refresh();
  const tick=()=>{if(document.hidden||closed||authFailed)return;if(target||selected)void detail(true);else if(page===1)void load(1,true)};
  const timer=window.setInterval(tick,3000);
  const back=(e:Event)=>{e.preventDefault();e.stopImmediatePropagation();if(selected&&!target)closeDetail();else onBack()};
  window.addEventListener('mini-back',back,{capture:true});document.addEventListener('visibilitychange',tick);
  return()=>{closed=true;generation++;detailGeneration++;clearInterval(timer);window.removeEventListener('mini-back',back,{capture:true});document.removeEventListener('visibilitychange',tick)};
 });
</script>
<section class="management-content" use:pullRefresh={{enabled:()=>!busy&&!detailBusy,refresh}}>
 <div class="section-heading"><h2>{target||selected?(selected&&!selected.scan?t('任务详情'):t('扫描详情')):t('后台任务')}</h2></div>
 {#if target||selected}
  {#if detailError}<RetryNotice message={detailError} retry={()=>detail()} disabled={detailBusy}/>{/if}
  {#if selected}{@render details(selected)}{:else if !detailLoaded&&!detailError}<div class="empty" role="status">{t('正在加载…')}</div>{:else if !detailError}<div class="empty">{t('等待扫描任务')}</div>{/if}
 {:else}
  <div class="jobs-filters">
   <div class="jobs-tabs" aria-label={t('状态')}><button class:active={view==='active'} onclick={()=>{view='active';filter()}}>{t('进行中')}</button><button class:active={view==='history'} onclick={()=>{view='history';filter()}}>{t('历史')}</button></div>
   <select aria-label={t('任务类型')} bind:value={kind} onchange={filter}><option value="">{t('全部类型')}</option>{#each ['storage.scan','document.parse','file.analyze','gallery.reconcile','gallery.reanalyze'] as value}<option value={value}>{kinds[value]}</option>{/each}</select>
   {#if admin}<select aria-label={t('任务范围')} bind:value={scope} onchange={filter}><option value="mine">{t('本人')}</option><option value="all">{t('全部')}</option></select>{/if}
  </div>
  {#if error}<RetryNotice message={error} retry={()=>load(failedPage)} disabled={busy}/>{/if}
  {#if !loaded&&busy}<div class="empty" role="status">{t('正在加载…')}</div>{:else if loaded&&!rows.length&&!error}<div class="empty">{t('暂无任务')}</div>{/if}
  <div class="management-list">{#each rows as job (job.jobId)}<button class="job-row" onclick={()=>open(job)}><Icon name={job.scan?'folder':'list'} size={20}/><strong>{name(job)}</strong><span class:job-failed={['failed','partialFailed','interrupted'].includes(job.displayState)}>{status(job)}</span>{#if job.scan||job.albumCounts}<small>{t('已处理 {count}',{count:job.scan?.processedFiles??job.albumCounts?.processedFiles??0})}</small>{/if}<Icon name="chevron" size={16}/></button>{/each}</div>
  <PageEnd more={more&&!selected} {busy} failed={!!error} token={`${listScope}:${page}`} next={()=>load(page+1)}/>
 {/if}
</section>
{#snippet details(job:Job)}
 <dl class="management-detail jobs-detail"><dt>{t('名称')}</dt><dd>{name(job)}</dd><dt>{t('状态')}</dt><dd>{status(job)}</dd><dt>{t('任务类型')}</dt><dd>{kinds[job.kind]||t('后台任务')}</dd>
 {#if job.albumCounts}
  <dt>{t('已处理')}</dt><dd>{job.albumCounts.processedFiles}</dd>
  <dt>{t('已跳过')}</dt><dd>{job.albumCounts.skippedFiles}</dd>
  <dt>{t('失败')}</dt><dd>{job.albumCounts.failedFiles}</dd>
 {/if}
 {#if job.scan}{@const scan=job.scan}
  <dt>{t('目录')}</dt><dd>{scan.target.path||'/'}</dd><dt>{t('触发方式')}</dt><dd>{triggers[scan.trigger]||'—'}</dd><dt>{t('当前阶段')}</dt><dd>{stages[scan.stage]||'—'}</dd>
  {#if scan.currentPath}<dt>{t('当前文件')}</dt><dd>{scan.currentPath}</dd>{/if}
  {#each [[t('发现文件'),scan.discoveredFiles],[t('发现目录'),scan.discoveredDirectories],[t('已处理'),scan.processedFiles],[t('已跳过'),scan.skippedFiles],[t('失败'),scan.failedFiles],[t('待处理媒体'),scan.mediaPending],[t('待处理缩略图'),scan.thumbnailPending],[t('待处理文档'),scan.documentPending]] as [label,value]}<dt>{label}</dt><dd>{value}</dd>{/each}
 {/if}
 <dt>{t('更新时间')}</dt><dd>{dateTime(job.updatedAt)}</dd></dl>
 {#if job.hasError}<p class="error">{t('任务未完成')}</p>{/if}
 {#if job.scan?.failures?.length}<h3>{t('未完成项目')}</h3>{#each job.scan.failures as item}<div class="job-failure"><strong>{item.path}</strong><span>{stages[item.stage]||t('正在处理')} · {t('处理失败')}</span></div>{/each}{/if}
{/snippet}
<style>
 .jobs-filters{display:flex;align-items:center;gap:8px;flex-wrap:wrap;margin-bottom:12px}.jobs-tabs{display:flex;gap:4px}.jobs-tabs button{padding:7px 12px;border:0;border-radius:18px;background:transparent}.jobs-tabs button.active{background:var(--soft);color:var(--accent)}.jobs-filters select{width:auto;max-width:150px;margin:0;padding:6px;font-size:14px}.job-row{display:flex;align-items:center;gap:8px;width:100%;min-height:48px;padding:10px 12px;border:0;border-bottom:1px solid var(--line);background:transparent;text-align:left}.job-row strong{flex:1;min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}.job-row span,.job-row small{flex-shrink:0;font-size:12px}.job-row small{color:var(--muted)}.job-failed{color:var(--error)}.jobs-detail dd{overflow-wrap:anywhere;text-align:right}.job-failure{display:flex;flex-direction:column;gap:4px;padding:8px 0;overflow-wrap:anywhere}.job-failure span{font-size:13px;color:var(--muted)}
</style>

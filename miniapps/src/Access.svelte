<script lang="ts">
 import {pullRefresh} from "./pullRefresh";
 import {t,localServerName} from './i18n';
 import OfflineSummary from './OfflineSummary.svelte';
 import nameConflict from './locales/access-name-conflict.json';
 import {onMount} from 'svelte';
 import Icon from './Icon.svelte';
 import Sheet from './Sheet.svelte';
 import {rpc} from './host';
 import RemoteAccess from './RemoteAccess.svelte';
 import type {PreparationUi} from './downloadPreparation';
 let {preparationUi}:{preparationUi?:PreparationUi}=$props();
 const minimumNameLength=localServerName?3:4;
 type Quick = {name:string;enabled:boolean;revision:number;uncertain:boolean};
 let quick=$state<Quick|null>(null),quickBusy=$state(false),quickError=$state(''),quickSheet=$state(false),accessName=$state(''),accessEnabled=$state(true);
 let offline=$state<'saved'|'missing'|null>(null),supportsSnapshots=false,closed=false;
 let quickStale=$state(false),initialRead=$state(false);
 function accessError(error:unknown, saving:boolean){
  const code=error instanceof Error?error.message:'';
  if(code==='permission_denied')return t('没有执行此操作的权限');
  if(code==='authentication_required'||code==='session_closed')return t('登录已失效，请返回 App 重新登录');
  if(code==='revision_conflict')return nameConflict[document.documentElement.lang as keyof typeof nameConflict]??nameConflict.en;
  return saving?t('保存未完成，请刷新状态后重试'):t('连接信息暂不可用');
 }
 async function loadQuick(){
  if(quickBusy)return;
  quickBusy=true;
  try{
   const reply=await rpc('access.get',{offlineSnapshot:1});
   if(closed)return;
   supportsSnapshots=!!reply.source;
   offline=reply.source==='saved'||reply.source==='missing'?reply.source:null;
   quick=supportsSnapshots?reply.value:reply;
   quickStale=offline!==null;
   if(offline){quickError='';quickSheet=false;remoteOpen=false;return}
   quickError=quick?.uncertain?t('操作结果待确认，请刷新后重试'):'';
  }catch(error){
   quickStale=true;
   if(error instanceof Error && ['permission_denied','authentication_required','session_closed'].includes(error.message)){quick=null;offline=null}
   quickError=accessError(error,false);
  }finally{quickBusy=false;initialRead=true}
 }
 function editQuick(){accessName=quick?.name||'';accessEnabled=quick?.name?quick.enabled:true;quickSheet=true}
 async function saveQuick(){
  if(quickBusy||!quick||quick.uncertain||quickStale)return;
  quickBusy=true;quickError='';
  try{
   quick=await rpc('access.save',{name:accessName.trim(),enabled:localServerName || accessEnabled,revision:quick.revision});
   if(quick?.uncertain)quickError=t('操作结果待确认，请刷新后重试');
   else {quickSheet=false;quickBusy=false;await loadQuick()}
  }catch(error){
   quickStale=true;
   quickError=accessError(error,true);
  }finally{quickBusy=false}
 }
 async function refresh(){await Promise.all([remote?.refresh(),loadQuick()])}
 let remote=$state<{refresh:()=>Promise<void>}>(),remoteOpen=$state(false);
 onMount(()=>{
  void loadQuick();
  let checking=false;
  const timer=setInterval(async()=>{
   if(!supportsSnapshots||quickBusy||checking||document.visibilityState!=='visible')return;
   checking=true;
   try{const state=await rpc('access.get',{connectionOnly:true});if(!closed&&state.offline!==!!offline)await loadQuick()}
   catch{/* The bridge may close during navigation. */}finally{checking=false}
  },3000);
  return()=>{closed=true;clearInterval(timer)}
 });
</script>
<main use:pullRefresh={{enabled:()=>!quickBusy&&!remoteOpen&&!quickSheet,refresh}}>
 <div class="page-heading"><button class="icon-button" onclick={refresh} disabled={quickBusy} aria-label={t("刷新")}><Icon name="refresh"/></button></div>
 {#if offline}<OfflineSummary saved={offline==='saved'}/>{/if}
 <section class="card" data-testid="quick-access">
  <div class="section-heading"><h2 class="grow">{t('服务器名称')}</h2>{#if !localServerName || !quick || quickStale || !quick.name}<span class="status" role="status" class:green={quick?.enabled&&!quickStale}>{!quick?t('状态未知'):!quick.name&&(offline||localServerName)?t('未设置'):quickStale?t('上次状态'):quick.enabled?t('已启用'):quick?.name?t('已停用'):t('未设置')}</span>{/if}</div>
  {#if quickError}<div class="error" role="alert">{quickError}<button class="subtle" onclick={loadQuick} disabled={quickBusy}>{t('刷新')}</button></div>{/if}
  {#if quick?.name}<div class="address">{quick.name}</div>{/if}
  {#if !offline}<button class="primary full" onclick={editQuick} disabled={quickBusy||!quick||quick.uncertain||quickStale}>{quick?.name?t('修改名称'):t('设置名称')}</button>{/if}
 </section>
 {#if initialRead&&!offline}<RemoteAccess {preparationUi} bind:this={remote} onOpenChange={value=>remoteOpen=value}/>{/if}
</main>
{#if quickSheet}<Sheet title={t('服务器名称')} close={()=>{if(!quickBusy)quickSheet=false}}>
 {#if quickError}<div class="error" role="alert">{quickError}<button class="subtle" disabled={quickBusy} onclick={loadQuick}>{t('刷新')}</button></div>{/if}
 <form onsubmit={e=>{e.preventDefault();saveQuick()}}>
  <label>{t('服务器名称')}<input data-testid="access-name" bind:value={accessName} required minlength={minimumNameLength} maxlength="64" pattern={`[a-z0-9\\-]{${minimumNameLength},64}`} autocomplete="off" autocapitalize="none" spellcheck="false" disabled={quickBusy}/></label>
  {#if !localServerName}<label class="check"><input type="checkbox" bind:checked={accessEnabled} disabled={quickBusy}/>{t('允许通过名称查找')}</label>{/if}
  <button class="primary full" disabled={quickBusy||!quick||quick.uncertain||quickStale}>{quickBusy?t('处理中…'):t('保存')}</button>
 </form>
</Sheet>{/if}

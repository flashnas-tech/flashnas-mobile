<script lang="ts">
 import {onMount} from 'svelte';
 import {t,number,locale} from './i18n';
 import occupiedText from './locales/preparation-occupied.json';
 const occupied=occupiedText[locale as keyof typeof occupiedText]??occupiedText.en;
 import {downloadDevice,fraction,toolAction,type ToolView,type Presentation} from './downloadPreparation';
 import DownloadToolTrack from './DownloadToolTrack.svelte';
 import Sheet from './Sheet.svelte';
 import Icon from './Icon.svelte';

 let {presentation,feature,view,visible,run,busy=false,method='',tool='',onInfo=()=>{}}:{
  presentation:Presentation; feature:'download'|'nvr'|'sync'|'access'; view:ToolView;
  visible:boolean; run:(action:'install'|'cancel'|'refresh')=>void|Promise<void>;
  busy?:boolean; method?:string; tool?:string; onInfo?:(open:boolean)=>void
 }=$props();
 let info=$state(false);
 const device=$derived(downloadDevice(presentation));
 const name=$derived(device.name||t('tools.unnamed'));
 const download=$derived(feature==='download');
 const featureName=$derived(feature==='access'?method:feature==='sync'?t('tools.sync'):t('tools.nvr'));
 const sync=$derived(feature==='sync');
 const intro=$derived(download?target('intro'):sync?t('tools.sync.required'):t('tools.required',{feature:featureName}));
 const details=$derived(download?t('tools.contents',{name}):t('tools.needs.'+feature,{name,tool}));
 function setInfo(open:boolean){info=open;onInfo(open)}
 function performAction(){if(visible&&!busy&&action)void run(action)}
 onMount(()=>{
  const back=(event:Event)=>{
   if(!info)return;
   event.preventDefault();
   event.stopImmediatePropagation();
   setInfo(false);
  };
  window.addEventListener('mini-back',back,true);
  return ()=>window.removeEventListener('mini-back',back,true);
 });
 const action=$derived(toolAction(view));
 const progress=$derived(view.progress);
 const moving=$derived(['preparing','downloading','verifying','installing','waiting'].includes(view.step));
 const ratio=$derived(fraction(progress));
 const percent=$derived(ratio==null?undefined:ratio===1?100:Math.min(99,Math.floor(ratio*100+1e-8)));
 const percentText=$derived(percent==null?'':new Intl.NumberFormat(locale,{style:'percent'}).format(percent/100));
 const ordinal=$derived(progress?.index&&progress?.count&&view.step!=='cancelling'?t(progress.stage==='installing'?'tools.item':'tools.package',
  {index:number(progress.index),count:number(progress.count)}):'');

 function target(key:string,args:Record<string,string>={}){
  return t('tools.'+key+(device.computer?'.pc':'.device'),args);
 }
 function bytes(value:number){
  const unit=value>=1e9?3:value>=1e6?2:value>=1e3?1:0;
  return number(value/1000**unit)+' '+['B','KB','MB','GB'][unit];
 }
 const amount=$derived(progress?.stage==='downloading'?
  (progress.totalBytes?bytes(progress.completedBytes)+' / '+bytes(progress.totalBytes):bytes(progress.completedBytes)):'');
 const downloaded=$derived(t('tools.downloaded',{amount}));
 function stageText(stage:'downloading'|'verifying'|'installing'|'waiting'){
  if(sync)return t('tools.sync.'+stage);
  if(stage==='downloading')return target('downloading');
  if(stage==='verifying')return t('component.verifying');
  return t(stage==='installing'?'tools.installing':'tools.installed');
 }
 const heading=$derived.by(()=>{
  switch(view.step){
   case 'loading':return t('正在加载…');
   case 'preparing':return t('tools.preparing');
   case 'downloading':case 'verifying':case 'installing':case 'waiting':return stageText(view.step);
   case 'disabled':return t('暂不可用');
   case 'unavailable':return t('tools.unavailable');
   case 'cancelling':return t('正在取消');
   case 'cancelled':return t('tools.cancelled');
   case 'failed':return t('下载未完成');
   case 'occupied':return occupied[0];
   case 'unknown':return t('tools.unknown');
   default:return '';
  }
 });
 const note=$derived.by(()=>{
  switch(view.step){
   case 'preparing':return target('checking');
   case 'downloading':return downloaded;
   case 'verifying':return t('tools.verifyNote');
   case 'installing':return download?t('tools.installNote'):'';
   case 'waiting':return sync?'':target('waiting');
   case 'unavailable':return target('refresh');
   case 'cancelling':return target('confirm');
   case 'cancelled':return download?t('tools.cancelNote'):'';
   case 'failed':return t('tools.retryNote');
   case 'occupied':return occupied[1];
   case 'unknown':{
    const value=amount?(percentText?amount+' ('+percentText+')':downloaded):
     progress?.stage==='verifying'||progress?.stage==='installing'?stageText(progress.stage):'';
    return value?t('tools.last',{value}):t('tools.reconnect');
   }
   default:return '';
  }
 });
</script>

{#if view.step!=='ready'}
 <div class="download-tools" class:inline={feature==='sync'||feature==='access'}>
  <div class="target">
   <span class="glyph"><Icon name="computer" size={26}/></span>
   <div class="who"><small>{download?t('tools.device'):featureName}</small><strong dir="auto">{name}</strong></div>
   <button class="info" aria-label={download?t('tools.info'):t('tools.about')} aria-haspopup="dialog" aria-expanded={info} onclick={()=>setInfo(true)}>
    <Icon name="info" size={23}/>
   </button>
  </div>
  {#if view.step==='member'}
   <p class="intro" role="status">{download?t('tools.askAdmin'):t('component.askAdmin')}</p>
  {:else}
   <section class:flat={!moving} class:failed={view.step==='failed'}>
    {#if view.step==='idle'}
     <p class="intro">{intro}</p>
    {:else}
     <div class="stage" role="status" aria-atomic="true"><strong>{heading}</strong><small>{ordinal}</small></div>
     <div class="track">
      {#if moving&&visible}
       <DownloadToolTrack delay={presentation.motionDelayMillis??650}
        ratio={view.step==='downloading'?ratio:undefined} percent={view.step==='downloading'?percent:undefined}
        label={[heading,ordinal].filter(Boolean).join(' ')} value={[note,percentText].filter(Boolean).join(' ')}/>
      {/if}
     </div>
     <div class="reading" class:measuring={view.step==='downloading'}><span>{note}</span><strong>{view.step==='downloading'?percentText:''}</strong></div>
    {/if}
    <div class="actions">
     {#key action}
      {#if view.step==='idle'}
       <button class="install" disabled={!visible||busy} onclick={performAction}>{download?target('install'):t('tools.installHere')}</button>
      {:else if action}
       <button class="action" disabled={!visible||busy} onclick={performAction}>
        {busy&&action==='refresh'?t('正在加载…'):action==='cancel'?t('取消'):action==='refresh'?t('刷新'):view.step==='cancelled'?t('tools.again'):t('重试')}
       </button>
      {/if}
     {/key}
    </div>
   </section>
  {/if}
 </div>
{/if}
{#if info}
 <Sheet title={download?t('tools.title'):t('tools.about')} close={()=>setInfo(false)}>
  <div class="details">
   <h3>{t('tools.contentsQ')}</h3><p>{details}</p>
   <h3>{t('tools.locationQ')}</h3><p>{target('location')}</p>
   {#if download}
    <h3>{t('tools.destinationQ')}</h3><p>{target('destination',{place:t('保存位置')})}</p>
   {:else}
    <h3>{t('tools.after')}</h3><p>{t('tools.after.'+feature)}</p>
   {/if}
  </div>
 </Sheet>
{/if}

<style>
 .download-tools{container-type:inline-size;padding:28px 18px 20px;overflow-wrap:anywhere;font-variant-numeric:tabular-nums}
 .target{display:flex;align-items:center;gap:12px;margin-inline-end:-10px}
 .glyph,.info{display:grid;place-items:center;width:44px;height:44px;min-height:44px;color:var(--accent);flex:none}
 .glyph{border-radius:12px;background:var(--soft)}
 .who{min-width:0;flex:1}
 .who small{font-size:.8rem;line-height:1.55}
 .who strong{display:block;margin-top:1px;font-size:1.133rem;font-weight:600;line-height:1.45}
 .intro{margin:20px 0 24px;line-height:1.68;font-size:.933rem}
 .install{min-height:48px;width:100%;padding:11px;border-radius:12px;background:var(--accent);color:var(--bg);font-weight:580}
 /* Empty cells reserve the same rows before the first package report. Long translations can grow. */
 section{margin-top:23px;--heading:3.2rem;--ordinal:1.4rem;--reading:3.2rem;--track:46px}
 section .intro{margin:0;display:flex;align-items:center;min-height:calc(var(--heading) + var(--ordinal) + var(--track) + var(--reading))}
 .stage,.reading{display:grid;grid-template-columns:minmax(0,1fr);line-height:1.6}
 .stage strong{font-weight:600;min-height:var(--heading)}.failed .stage strong{color:var(--error)}
 .stage small{font-size:.867rem;font-weight:450;min-height:var(--ordinal)}
 .track{display:flow-root;min-height:var(--track)}
 .reading{color:var(--muted);font-size:.933rem;min-height:var(--reading)}
 .reading.measuring{grid-template-columns:minmax(0,1fr) 4.5rem}
 .reading strong{text-align:end;color:#095dcc;font-size:1.067rem;font-weight:630}
 .reading:not(.measuring) strong{display:none}
 .actions{min-height:48px;margin-top:12px}
 .action{display:block;min-width:100px;min-height:48px;margin:0 auto;color:var(--accent);font-weight:520}
 .flat .action{background:var(--soft);padding-inline:22px}
 .details h3{margin:12px 0 1px;font-size:.933rem;line-height:1.5}
 .details h3:first-child{margin-top:3px}
 .details p{margin:2px 0 0;font-size:.867rem;overflow-wrap:anywhere}
 @media(prefers-color-scheme:dark){.reading strong{color:#72baff}}
 @media(max-width:360px){.download-tools{padding:24px 14px 14px}.target{gap:9px}.who strong{font-size:1.067rem}}
 @container (max-width:19rem){section{--heading:4.8rem;--reading:4.8rem}}
 @container (min-width:26rem){
  section{--ordinal:0rem}
  .stage{grid-template-columns:minmax(0,1fr) 36%;gap:8px}
  .stage small{text-align:end}
 }
 .download-tools.inline{padding:14px 0 12px}
 .inline>.intro{margin:10px 0 14px}
 .inline section{margin-top:16px}
</style>

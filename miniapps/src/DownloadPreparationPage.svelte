<script lang="ts">
 import {onMount,untrack,type Component} from 'svelte';
 import {rpc} from './host';
 import {t} from './i18n';
 import {DownloadPreparation,pollMillis,type ToolView,type Presentation} from './downloadPreparation';
 import ComponentPreparationPanel from './ComponentPreparationPanel.svelte';
 import Icon from './Icon.svelte';

 let {presentation,page:Page,moduleId}:{presentation:Presentation; page:Component; moduleId:'download'|'nvr'}=$props();
 let view=$state<ToolView>({step:'loading'});
 let info=$state(false),notice=$state(false),visible=$state(false);
 let refreshing=$state(false);
 let timer:number,noticeTimer:number;
 const controller=new DownloadPreparation(rpc,next=>{
  view=next;
  if(moduleId==='download'&&next.step==='ready'&&next.announceReady)notice=true;
  schedule();
 },undefined,untrack(()=>moduleId));
 async function performAction(action:'install'|'cancel'|'refresh'){
  if(!visible||refreshing)return;
  if(action!=='refresh')return controller.act(action);
  refreshing=true;
  try{await controller.refresh()}finally{refreshing=false}
 }
 function schedule(){
  clearTimeout(timer);
  if(visible&&controller.shouldPoll())timer=window.setTimeout(()=>controller.refresh(),pollMillis);
 }
 onMount(()=>{
  let suspended=false,revision=0;
  async function resume(){
   const ticket=++revision;
   visible=false;
   clearTimeout(timer);
   controller.setVisible(!suspended&&!document.hidden);
   if(suspended||document.hidden)return;
   await controller.refresh();
   if(ticket===revision){visible=true;schedule()}
  }
  function hide(){suspended=true;void resume()}
  function show(){suspended=false;void resume()}
  document.addEventListener('visibilitychange',resume);
  window.addEventListener('pagehide',hide);
  window.addEventListener('pageshow',show);
  void resume();
  return ()=>{
   revision++;
   controller.close();
   clearTimeout(timer);
   document.removeEventListener('visibilitychange',resume);
   window.removeEventListener('pagehide',hide);
   window.removeEventListener('pageshow',show);
  };
 });
 $effect(()=>{
  if(notice&&visible&&!info){
   noticeTimer=window.setTimeout(()=>notice=false,3000);
   return ()=>clearTimeout(noticeTimer);
  }
 });
</script>

{#if view.step==='ready'&&!info}
 <Page/>
 {#if notice}<div class="ready-note" role="status"><Icon name="check" size={17}/>{t('tools.ready')}</div>{/if}
{:else}
 <main>
  <ComponentPreparationPanel {presentation} feature={moduleId} {view} {visible}
   run={performAction} busy={refreshing} onInfo={open=>info=open}/>
 </main>
{/if}

<style>
 .ready-note{display:flex;align-items:center;position:fixed;inset-inline-start:50%;transform:translateX(-50%);bottom:calc(16px + env(safe-area-inset-bottom));gap:5px;
  width:max-content;max-width:90%;padding:6px 13px;border-radius:18px;background:var(--soft);color:var(--accent);font-size:.867rem;
  pointer-events:none;overflow-wrap:anywhere}
</style>

<script lang="ts">
 import {onMount} from 'svelte';
 import ComponentPreparationPanel from './ComponentPreparationPanel.svelte';
 import {inlineView,type Receipt,type Presentation} from './downloadPreparation';

 let {presentation,feature,receipt,allowed,offline=false,writing=null,busy,method='',tool='',run}:{
  presentation:Presentation; feature:'sync'|'access'; receipt?:Receipt|null; allowed:boolean;
  offline?:boolean; writing?:'install'|'cancel'|null; busy:boolean; method?:string; tool?:string;
  run:(action:'install'|'cancel'|'refresh')=>Promise<void>
 }=$props();
 let visible=$state(!document.hidden), overdue=$state(false);
 const view=$derived(inlineView(receipt,allowed,offline,writing));
 const waiting=$derived(view.step==='waiting');
 $effect(()=>{
  if(waiting){
   const timer=setTimeout(()=>overdue=true,10000);
   return ()=>clearTimeout(timer);
  }
  overdue=false;
 });
 onMount(()=>{
  let revision=0,paused=false;
  async function visibility(){
   const current=++revision;
   visible=false;
   if(paused||document.hidden)return;
   try{await run('refresh')}finally{if(current===revision)visible=true}
  }
  function hide(){paused=true;void visibility()}
  function show(){if(paused){paused=false;void visibility()}}
  document.addEventListener('visibilitychange',visibility);
  window.addEventListener('pagehide',hide);
  window.addEventListener('pageshow',show);
  return ()=>{
   revision++;
   document.removeEventListener('visibilitychange',visibility);
   window.removeEventListener('pagehide',hide);
   window.removeEventListener('pageshow',show);
  };
 });
</script>

<ComponentPreparationPanel {presentation} {feature} {method} {tool}
 view={waiting&&overdue?{step:'unavailable'}:view} {visible} {busy} {run}/>

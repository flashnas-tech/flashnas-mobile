<script lang="ts">
 import {t} from './i18n';
 let {more,busy,failed=false,token,next}: {more:boolean;busy:boolean;failed?:boolean;token:string;next:()=>unknown}=$props();
 let marker=$state<HTMLDivElement>();
 let attempted:string|undefined;
 // Reconnect after each completed page, including when a short page still fits the viewport.
 // One attempt per cursor also prevents failure/recomposition from starting a retry storm.
 $effect(()=>{
  const key=token;
  const element=marker;
  if(!element||!more||busy||failed)return;
  let active=true;
  const observer=new IntersectionObserver(entries=>{
   if(!active||!element.isConnected||!entries.some(entry=>entry.isIntersecting)||attempted===key)return;
   attempted=key;observer.disconnect();void next();
  },{root:element.closest('.sheet'),rootMargin:'0px 0px 160px 0px'});
  observer.observe(element);
  return ()=>{active=false;observer.disconnect();};
 });
</script>
<div bind:this={marker} class="page-end" aria-busy={busy}>
 {#if busy}<span role="status"><span class="loading-spinner" aria-hidden="true"></span> {t('正在加载…')}</span>{/if}
</div>
<style>.page-end{min-height:1px;text-align:center}.page-end span[role=status]{display:inline-flex;align-items:center;gap:8px;padding:12px}.loading-spinner{width:18px;height:18px;border-width:2px}</style>

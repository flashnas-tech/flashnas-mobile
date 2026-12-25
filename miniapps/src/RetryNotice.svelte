<script lang="ts">
 import type {Snippet} from 'svelte';
 import {t} from './i18n';

 let {message,retry,disabled=false,children}: {
  message:string; retry:()=>unknown; disabled?:boolean; children?:Snippet
 }=$props();
 let pending=$state(false);

 async function run(){
  if(disabled||pending)return;
  pending=true;
  try{await retry()}finally{pending=false}
 }
</script>

<div class="error retry-notice">
 <span role="alert">{message}</span>
 <div class="retry-actions">
  <button type="button" class="soft" disabled={disabled||pending} onclick={run}>{t('重试')}</button>
  {@render children?.()}
 </div>
</div>

<style>
 .retry-notice{display:flex;align-items:center;flex-wrap:wrap;gap:4px 12px;padding:4px 8px 4px 12px;color:var(--text)}
 .retry-notice>span{flex:1 1 8em;min-width:0;overflow-wrap:anywhere}
 .retry-actions{display:flex;align-items:center;flex-wrap:wrap;gap:4px;margin-inline-start:auto;max-width:100%}
 .retry-actions button{min-width:48px;max-width:100%;overflow-wrap:anywhere}
 button:active:enabled{filter:brightness(.92)}
</style>

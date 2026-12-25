<script lang="ts">
 import {t} from './i18n';
 let {message,progress,action,disabled=false,run}:{
  message:string; progress?:number; action?:string; disabled?:boolean; run?:()=>unknown
 }=$props();
</script>
<div class="preparation-row">
 <span role="status">{message}{#if progress!=null} {Math.round(100*Math.max(0,Math.min(1,progress)))}%{/if}</span>
 {#if action}<button class="soft" {disabled} onclick={run}>{t(action)}</button>{/if}
</div>
<style>
 .preparation-row{display:flex;align-items:center;justify-content:space-between;gap:.75rem;min-block-size:56px;padding-block:4px}
 .preparation-row span{min-inline-size:0;overflow-wrap:anywhere;font-variant-numeric:tabular-nums}
 .preparation-row button{min-block-size:48px;flex:none}
</style>

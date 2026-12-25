<script lang="ts">
 import RetryNotice from './RetryNotice.svelte';
 import {t} from './i18n';
 import Icon from './Icon.svelte';
 import PageEnd from './PageEnd.svelte';
 import type {SpaceLocation} from './spaceLabels';
 let {label,items,busy=false,error='',more=false,token='',canSelect=false,hasParent=false,alignActions=false,
  browse,parent,roots,select,next,retry,selectLabel=t('选择此目录'),children}:
  {label:string;items:{name:string;target:SpaceLocation}[];busy?:boolean;error?:string;more?:boolean;token?:string;canSelect?:boolean;hasParent?:boolean;alignActions?:boolean;
   browse:(target:SpaceLocation)=>unknown;parent:()=>unknown;roots:()=>unknown;select:()=>unknown;next:()=>unknown;retry:()=>unknown;selectLabel?:string;children?:import('svelte').Snippet}=$props();
 let entries=$state<HTMLDivElement>();
 $effect(()=>{label;if(entries)entries.scrollTop=0});
</script>
<div class="directory-picker" class:aligned={alignActions}>
 <nav class="directory-navigation">{#if hasParent}<button class="subtle" disabled={busy} onclick={parent}>{t('上一级')}</button><button class="subtle" disabled={busy} onclick={roots}>{t('选择空间')}</button>{/if}</nav>
 <div class="directory-location" dir="auto">{label}</div>
 <div class="directory-entries" bind:this={entries}>
 {#if error}<RetryNotice message={error} disabled={busy} retry={retry}/>{/if}
 {#if children}{@render children()}{/if}
 {#each items as item}<button class="row-button directory-entry" disabled={busy} onclick={()=>browse(item.target)}><Icon name="folder"/><span class="grow">{item.name}</span><Icon name="chevron" size={18}/></button>{/each}
 {#if busy&&!items.length}<p role="status">{t('正在加载…')}</p>{/if}
 {#if !busy&&!error&&!items.length}<p class="directory-empty">{canSelect?t('没有子目录'):t('没有可选目录')}</p>{/if}
 <PageEnd {more} {busy} failed={!!error} {token} {next}/>
 </div>
 <footer class="directory-confirm"><button class="primary full" disabled={!canSelect||busy||!!error} onclick={select}>{selectLabel}</button></footer>
</div>
<style>
 .aligned .directory-navigation{flex-wrap:wrap}
 .aligned .directory-navigation button{max-inline-size:100%;padding-inline:0 24px;text-align:start;white-space:normal;overflow-wrap:anywhere}
 .aligned .directory-location,.aligned .directory-empty{padding-inline:0}
 .aligned .directory-entry{text-align:start}
</style>

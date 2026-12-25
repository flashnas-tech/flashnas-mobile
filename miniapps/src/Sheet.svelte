<script lang="ts">
 import {pullRefresh} from './pullRefresh';
 import {t} from './i18n';
 import {onMount} from 'svelte';
 import Icon from './Icon.svelte';
 let {title,close,children,refresh=()=>{},refreshEnabled=()=>false,scrollKey='',fullPage=false}: {title:string;close:()=>void;refresh?:()=>unknown;refreshEnabled?:()=>boolean;scrollKey?:string;fullPage?:boolean;children:import('svelte').Snippet}=$props();
 let sheet=$state<HTMLElement>();
 $effect(()=>{const key=scrollKey;if(sheet)sheet.scrollTop=0;});
 onMount(()=>{const old=document.activeElement as HTMLElement;sheet?.querySelector<HTMLElement>('button,input')?.focus();return ()=>old?.focus({preventScroll:true})});
 function key(e:KeyboardEvent){if([...document.querySelectorAll('.sheet')].at(-1)!==sheet)return;if(e.key==='Escape'){e.preventDefault();close()}if(e.key==='Tab'){const all=[...(sheet?.querySelectorAll<HTMLElement>('button,input,select,textarea,a')||[])].filter(e=>!e.hasAttribute('disabled'));const first=all[0],last=all[all.length-1];if(e.shiftKey&&document.activeElement===first){e.preventDefault();last?.focus()}else if(!e.shiftKey&&document.activeElement===last){e.preventDefault();first?.focus()}}}
</script>
<svelte:window onkeydown={key}/>
<div class="scrim" class:full-page={fullPage}><button class="scrim-close" aria-label={t("关闭")} onclick={close}></button><div bind:this={sheet} use:pullRefresh={{enabled:refreshEnabled,refresh}} class="sheet" role="dialog" aria-modal="true" aria-label={title} tabindex="-1"><header><h2>{title}</h2><button class="icon-button" onclick={close} aria-label={t("关闭")}><Icon name="close"/></button></header>{@render children()}</div></div>

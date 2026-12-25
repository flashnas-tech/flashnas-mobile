<script lang="ts">
 import {onMount,untrack} from 'svelte';
 import {rpc} from './host';
 import {t} from './i18n';
 import Icon from './Icon.svelte';
 import Sheet from './Sheet.svelte';
 import RetryNotice from './RetryNotice.svelte';

 type Entry={name:string;path:string};
 type Listing={path:string|null;parent:string|null;directories:Entry[];nextOffset:number|null};
 let {userId,userName,close,finished,verify}:{
  userId:string;userName:string;close:()=>void;finished:()=>void;verify:()=>Promise<boolean>
 }=$props();
 let directoryName=$state(untrack(()=>userName)),parentRoot=$state('');
 let picker=$state(false),loading=$state(false),saving=$state(false),checking=$state(false);
 let pathDraft=$state(''),listing=$state<Listing|null>(null),error=$state(''),browseError=$state('');
 let request={path:null as string|null,offset:0},generation=0;
 let entries=$state<HTMLDivElement>();
 function back(){
  if(saving)return;
  generation++;
  if(picker){picker=false;loading=false;listing=null;browseError='';return}
  close();
 }
 onMount(()=>{
  function onBack(event:Event){event.preventDefault();event.stopImmediatePropagation();back()}
  window.addEventListener('mini-back',onBack,{capture:true});
  return ()=>{generation++;window.removeEventListener('mini-back',onBack,{capture:true})}
 });
 async function browse(path:string|null,offset=0){
  if(loading)return;
  const current=++generation;
  request={path,offset};loading=true;browseError='';
  if(!offset){listing=null;pathDraft=path??'';if(entries)entries.scrollTop=0}
  try{
   const page:Listing=await rpc('management.browseDirectories',{path,offset});
   if(current!==generation)return;
   if(offset&&(!listing||page.path!==listing.path))throw new Error('invalid_response');
   const rows=offset&&listing?[...listing.directories,...page.directories]:page.directories;
   const unique=[...new Map(rows.map(row=>[row.path,row])).values()];
   const progress=unique.length>(offset?listing?.directories.length??0:0);
   listing={...page,directories:unique,nextOffset:progress&&page.nextOffset!=null&&page.nextOffset>offset?page.nextOffset:null};
   pathDraft=page.path??'';
  }catch{if(current===generation)browseError=t('无法读取电脑目录')}
  finally{if(current===generation)loading=false}
 }
 async function checkResult(){
  if(saving)return;
  const current=++generation;
  saving=true;
  try{
   const stillUnassigned=await verify();
   if(current!==generation)return;
   if(!stillUnassigned){finished();return}
   checking=false;error='';
  }catch{ /* Keep the read-only retry until the list can be checked. */ }
  finally{if(current===generation)saving=false}
 }
 async function save(e:SubmitEvent){
  e.preventDefault();
  if(saving||checking||!parentRoot||!directoryName.trim())return;
  const current=++generation;
  saving=true;error='';
  try{
   const result=await rpc('management.assignPersonalSpace',{userId,parentRoot,directoryName});
   if(current!==generation)return;
   if(result?.assigned!==true)throw new Error('invalid_response');
   finished();
  }catch{
   if(current!==generation)return;
   error=t('操作未完成，请刷新确认后重试');checking=true;
  }finally{if(current===generation)saving=false}
 }
</script>

<Sheet title={t('设置个人空间')} close={back} fullPage={picker} scrollKey={String(picker)}>
 {#if picker}
  <div class="directory-picker">
   <form class="two" onsubmit={e=>{e.preventDefault();if(pathDraft.trim())void browse(pathDraft)}}>
    <input name="path" aria-label={t('输入路径')} placeholder={t('输入路径')} bind:value={pathDraft} autocomplete="off" autocapitalize="none" spellcheck="false" disabled={loading}/>
    <button type="submit" class="subtle" disabled={loading||!pathDraft.trim()}>{t('前往')}</button>
   </form>
   {#if listing?.path}<nav class="directory-navigation"><button type="button" class="subtle" disabled={loading} onclick={()=>browse(listing?.parent??null)}>{t('上一级')}</button></nav>{/if}
   <div class="directory-entries" bind:this={entries}>
    {#each listing?.directories??[] as entry (entry.path)}
     <button type="button" class="row-button directory-entry" disabled={loading} onclick={()=>browse(entry.path)}><Icon name="folder"/><span class="grow" dir="auto">{entry.name}</span><Icon name="chevron" size={18}/></button>
    {/each}
    {#if browseError}<RetryNotice message={browseError} retry={()=>browse(request.path,request.offset)} disabled={loading}/>
    {:else if loading}<p role="status">{t('正在加载…')}</p>
    {:else if listing?.nextOffset!=null}<button class="subtle full" onclick={()=>browse(listing!.path,listing!.nextOffset!)}>{t('加载更多')}</button>
    {:else if !listing?.directories.length}<p class="directory-empty">{t('没有子目录')}</p>{/if}
   </div>
   <footer class="directory-confirm"><button class="primary full" disabled={loading||!!browseError||!listing?.path||pathDraft!==listing.path} onclick={()=>{parentRoot=listing!.path!;back()}}>{t('选择此目录')}</button></footer>
  </div>
 {:else}
  <form onsubmit={save}>
   <strong dir="auto">{userName}</strong>
   <div>{t('存放位置')}</div>
   <button type="button" class="row-button" disabled={saving||checking} onclick={()=>{picker=true;void browse(parentRoot||null)}}>
    <Icon name="folder"/><span class="grow" dir="auto">{parentRoot||t('选择电脑上的文件夹')}</span><Icon name="chevron" size={18}/>
   </button>
   <label for="member-directory">{t('文件夹名称')}</label>
   <input id="member-directory" name="directoryName" bind:value={directoryName} required disabled={saving||checking} autocomplete="off" autocapitalize="none" spellcheck="false"/>
   {#if error}<p class="error" role="alert">{error}</p>{/if}
   {#if checking}
    <button type="button" class="primary full" disabled={saving} onclick={checkResult}>{t('刷新')}</button>
   {:else}
    <button type="submit" class="primary full" disabled={saving||!parentRoot||!directoryName.trim()}>{t('保存')}</button>
   {/if}
  </form>
 {/if}
</Sheet>

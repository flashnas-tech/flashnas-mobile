<script lang="ts">
 import RetryNotice from './RetryNotice.svelte';
 let {openScan}: {openScan:(target:SpaceLocation)=>void}=$props();
 let browseScope=$state(0);
 import DirectoryPicker from './DirectoryPicker.svelte';
 import {pullRefresh} from "./pullRefresh";
 import {onMount} from 'svelte';
 import {t} from './i18n';
 import {rpc,host} from './host';
 import Icon from './Icon.svelte';
 import Sheet from './Sheet.svelte';
 import {spacePathLabel,type SpaceLabel,type SpaceLocation} from './spaceLabels';
 type Space=SpaceLabel&{roots:string[]};
 let spaces=$state<Space[]>([]),watched=$state<SpaceLocation[]>([]),items=$state<{name:string;target:SpaceLocation}[]>([]);
 let picker=$state(false),directory=$state<SpaceLocation|null>(null),page=$state(1),more=$state(false),loading=$state(false),saving=$state(false),error=$state(''),pickerError=$state('');
 let closed=false,generation=0;
 let request:{target:SpaceLocation|null;next:number}={target:null,next:1};
 const label=(path:SpaceLocation)=>spacePathLabel(spaces,path,t('个人空间'),t('存储空间'));
 const failure=(e:unknown)=>e instanceof Error&&e.message==='permission_denied'?t('没有执行此操作的权限'):t('暂时无法获取，请重试');
 async function load(){loading=true;error='';try{const [locations,all]=await Promise.all([rpc('management.watchedDirectories'),host('fs.list')]);if(!closed){watched=locations.directories;spaces=all.spaces}}catch(e){if(!closed)error=failure(e)}finally{if(!closed)loading=false}}
 onMount(()=>{load();const back=(e:Event)=>{if(picker){e.preventDefault();e.stopImmediatePropagation();close()}};window.addEventListener('mini-back',back,{capture:true});return()=>{closed=true;generation++;window.removeEventListener('mini-back',back,{capture:true})}});
 function close(){if(saving)return;generation++;picker=false;loading=false;pickerError=''}
 async function browse(target:SpaceLocation|null=null,next=1){const current=++generation;request={target,next};if(next===1)browseScope++;picker=true;loading=true;pickerError='';if(next===1&&JSON.stringify(target)!==JSON.stringify(directory)){items=[];more=false;directory=target;page=1;}try{
  const data=await host('fs.list',target?{target,page:next}:{});if(closed||current!==generation)return;
  if(!target)spaces=data.spaces;
  const entries=target?data.files.map((f:{name:string;location:SpaceLocation})=>({name:f.name,target:f.location})):spaces.filter(s=>s.kind==='direct').flatMap(s=>s.roots.map(path=>({name:label({spaceId:s.spaceId,path}),target:{spaceId:s.spaceId,path}})));
  const previousCount=items.length;directory=target;page=next;items=[...new Map((next===1?entries:[...items,...entries]).map((item:{name:string;target:SpaceLocation})=>[JSON.stringify(item.target),item])).values()];more=!!data.pagination?.hasMore&&!!data.files?.length&&(next===1||items.length>previousCount);
 }catch(e){if(!closed&&current===generation)pickerError=failure(e)}finally{if(!closed&&current===generation)loading=false}}
 async function add(){if(!directory||saving)return;saving=true;pickerError='';try{await rpc('management.watchDirectory',{target:directory});if(!closed){picker=false;openScan(directory)}}catch(e){if(!closed)pickerError=t('添加未完成，请刷新关注目录后确认')}finally{if(!closed)saving=false}}
 function parent(){if(!directory)return null;const roots=spaces.find(s=>s.spaceId===directory!.spaceId)?.roots||[];return roots.includes(directory.path)||!directory.path?null:{...directory,path:directory.path.split('/').slice(0,-1).join('/')}}
</script>
<section class="management-content" use:pullRefresh={{enabled:()=>!loading&&!saving&&!picker,refresh:load}}>
 <div class="section-heading"><h2 class="grow">{t('关注目录')}</h2><button class="icon-button" aria-label={t('添加关注目录')} disabled={loading||saving} onclick={()=>browse()}><Icon name="plus" size={22}/></button><button class="icon-button" aria-label={t('刷新')} disabled={loading||saving} onclick={load}><Icon name="refresh" size={18}/></button></div>
 {#if error}<RetryNotice message={error} retry={load} disabled={loading}/>{/if}
 {#if loading&&!picker}<p role="status">{t('正在加载…')}</p>{:else if !watched.length&&!error}<div class="empty">{t('暂无关注目录')}</div>{/if}
 {#each watched as path}<button class="row-button" onclick={()=>openScan(path)}><Icon name="folder"/><span class="grow watched-copy"><strong>{path.path.split('/').filter(Boolean).at(-1)||label(path)}</strong><small>{label(path)}</small></span><Icon name="chevron" size={18}/></button>{/each}
</section>
{#if picker}<Sheet fullPage scrollKey={JSON.stringify(directory)} title={t('添加关注目录')} close={close}>
 <DirectoryPicker label={directory?label(directory):t('选择空间')} {items} busy={loading||saving} error={pickerError} {more}
 token={`${browseScope}:${JSON.stringify(directory)}:${page}`} canSelect={!!directory} hasParent={!!directory}
 browse={target=>browse(target)} parent={()=>browse(parent())} roots={()=>browse()} select={add} next={()=>browse(directory,page+1)}
 retry={()=>browse(request.target,request.next)} selectLabel={t('关注此目录')}/>
</Sheet>{/if}

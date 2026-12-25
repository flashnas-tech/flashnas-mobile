<script lang="ts">
 import RetryNotice from './RetryNotice.svelte';
 import {offlineQuery} from './offlineQuery';
 import OfflineSummary from './OfflineSummary.svelte';
 import ScanSchedule from './ScanSchedule.svelte';
 import MachineInformation from './MachineInformation.svelte';
 import BackgroundJobs from './BackgroundJobs.svelte';
 import type {SpaceLocation} from './spaceLabels';
 let jobsTarget=$state<SpaceLocation|null>(null);
 function showScan(target:SpaceLocation){jobsTarget=target;choose('jobs')}
 import MemberSpace from './MemberSpace.svelte';
 import LoginDevices from './LoginDevices.svelte';
 import PageEnd from "./PageEnd.svelte";
 import {pullRefresh} from "./pullRefresh";
 import WatchedDirectories from './WatchedDirectories.svelte';
 import {t, dateTime} from './i18n';
 import {onMount} from 'svelte';import Icon from './Icon.svelte';import Sheet from './Sheet.svelte';import {rpc} from './host';
 type Row={id?:string;sessionId?:string;current?:boolean;createdAt?:number;expiresAt?:number;deviceInfo?:{deviceName?:string;osType?:string;appVersion?:string};userId?:string;userName?:string;nickname?:string;role?:string;at?:number;success?:boolean;actor?:string;action?:string;original?:{spaceId:string;path:string};itemId?:string;direction?:string;startedAt?:number;completedAt?:number;state?:string;bytes?:number;sizeText?:string;target?:{spaceId?:string;path?:string;albumId?:string;name?:string}};
 type User={userId:string;userName:string;nickname:string;role:string};
 let user=$state<User|null>(null),section=$state('overview'),rows=$state<Row[]>([]),page=$state(1),more=$state(false),busy=$state(false),error=$state(''),sheet=$state(''),selected=$state<Row|null>(null),name=$state(''),nickname=$state(''),password=$state(''),show=$state(false),notice=$state('');
 let offline=$state<'saved'|'missing'|null>(null),saved=$state<{computer:string;userName:string}|null>(null);
 let unassigned=$state<string[]>([]),canAssign=$state<boolean|null>(null);
 let generation=0;
 function readMembers(data:{users:Row[];unassignedUserIds?:string[];canAssignPersonalSpace?:boolean}){
  if(!Array.isArray(data.users))throw new Error('invalid_response');
  canAssign=data.canAssignPersonalSpace===true&&Array.isArray(data.unassignedUserIds);
  unassigned=canAssign?data.unassignedUserIds!:[];
 }
 function pending(item:Row){return item.role==='member'&&!!item.userId&&unassigned.includes(item.userId)}
 function assign(item:Row){selected=item;notice='';sheet='space'}
 function finished(){close();notice=t('已设置个人空间');void load()}
 async function verify(){
  const current=generation,id=selected?.userId;
  const data=await rpc('management.users');
  if(current!==generation||!id||selected?.userId!==id||sheet!=='space')throw new Error('closed');
  readMembers(data);rows=data.users;
  if(!canAssign||!rows.some(row=>row.userId===id&&row.role==='member'))throw new Error('invalid_response');
  return unassigned.includes(id);
 }
 let failedPage=1;
 let listScope=$state(0);
 function refresh(){listScope++;return section==='overview'?start():load()}
 function applyFilter(){document.scrollingElement?.scrollTo(0,0);rows=[];page=1;more=false;listScope++;return load()}
 let term=$state(''),filter=$state(''),accessAvailable=$state(false),configAvailable=$state(false);
 const unsupported=()=>section==='accessHistory'&&!accessAvailable||section==='configHistory'&&!configAvailable;
 const transfers:Record<string,string>={upload:t("上传"),download:t("下载"),running:t("进行中"),completed:t("已完成"),committed:t("已完成"),interrupted:t("已中断"),open:t("上传中"),committing:t("正在保存"),succeeded:t("已完成"),failed:t("失败"),cancelled:t("已取消")};
 const labels:Record<string,string>={scanSchedule:t('后台扫描'),machine:t('服务器信息'),sessions:t("登录设备"),accessHistory:t("访问历史"),operations:t("操作记录"),configHistory:t("配置变更"),users:t("用户管理"),watched:t("关注目录"),jobs:t("后台任务")};
 const actions:Record<string,string>={recycle:t("移入回收站"),delete:t("彻底删除"),trash:t("移入回收站"),restore:t("还原"),rename:t("重命名"),move:t("移动"),copy:t("复制"),mkdir:t("新建文件夹"),upload:t("上传"),remove:t("删除"),permanentDelete:t("彻底删除")};
 const date=(value?:number)=>value?dateTime(value):'—';
 const message=(e:unknown)=>e instanceof Error&&e.message==='permission_denied'?t("没有执行此操作的权限"):e instanceof Error&&['session_closed','authentication_required'].includes(e.message)?t("登录已失效，请返回 App 重新登录"):t("暂不可用");
 async function load(next=1){const current=++generation;if(['overview','watched','sessions','jobs','machine','scanSchedule'].includes(section)||unsupported()){rows=[];more=false;busy=false;error='';return}busy=true;error='';failedPage=next;try{const data=await rpc('management.'+section,{page:next,text:filter});if(current!==generation)return;if(section==='users')readMembers(data);const incoming:Row[]=data.sessions||data.users||data.items||[];
 const identity=(item:Row)=>item.id||item.sessionId||JSON.stringify(item);
 const merged=next===1?incoming:[...rows,...incoming];
 const unique=[...new Map(merged.map(item=>[identity(item),item])).values()];
 more=!!data.pagination?.hasMore&&incoming.length>0&&(next===1||unique.length>rows.length);rows=unique;page=next;
 }catch(e){if(current===generation)error=message(e)}finally{if(current===generation)busy=false}}

 async function start(){const current=++generation;busy=true;error='';try{const result=await offlineQuery('management.overview');if(current!==generation)return;offline=result.source==='live'?null:result.source;saved=offline?result.value:null;if(offline){user=null;close();section='overview';return}const data=result.value;user=data.user;accessAvailable=data.accessHistoryAvailable===true;configAvailable=data.configHistoryAvailable===true;if(user?.role!=='admin'&&['users','scanSchedule'].includes(section))section='overview';await load()}catch(e){if(current===generation){user=null;offline=null;saved=null;error=message(e)}}finally{if(current===generation)busy=false}}
 onMount(()=>{start();const back=(e:Event)=>{if(e.defaultPrevented)return;if(sheet){e.preventDefault();close();return}if(section!=='overview'&&section!=='jobs'&&!sheet){e.preventDefault();if(section==='jobs'&&jobsTarget){jobsTarget=null;choose('watched')}else choose('overview')}};window.addEventListener('mini-back',back);return()=>{generation++;window.removeEventListener('mini-back',back)}});
 function choose(value:string){canAssign=null;unassigned=[];document.scrollingElement?.scrollTo(0,0);listScope++;rows=[];page=1;more=false;section=value;term='';filter='';notice='';generation++;if(['overview','watched','sessions','jobs','machine','scanSchedule'].includes(value)||unsupported()){rows=[];more=false;busy=false;error='';return}load()}
 async function create(e:SubmitEvent){
  e.preventDefault();
  if(busy||!name.trim())return;
  const current=++generation;
  busy=true;error='';notice='';
  try{
   const created=await rpc('management.createUser',{userName:name.trim(),nickname:nickname.trim(),password});
   if(current!==generation)return;
   close();notice=t('用户已创建');
   const result=load(),reading=generation;
   await result;
   if(reading!==generation||error||sheet||section!=='users')return;
   const row=rows.find(item=>item.userId===created.userId);
   if(row&&pending(row))assign(row);
  }catch{
   if(current!==generation)return;
   close();error=t('创建未完成，请刷新用户列表确认后再重试');
  }
 }
 const groups=[{id:'server',title:t('服务器'),items:[['machine','computer']]},{id:'files',title:t("文件"),items:[['watched','folder'],['jobs','list'],['scanSchedule','settings']]},{id:'security',title:t("登录与安全"),items:[['sessions','phone']]},{id:'history',title:t("记录"),items:[['accessHistory','restore'],['operations','list']]},{id:'users',title:t("用户"),items:[['users','mine']]}];
 function close(){if(sheet==='create'&&busy){generation++;busy=false}sheet='';selected=null;password='';show=false}
</script>
<main class="management-page" use:pullRefresh={{enabled:()=>!busy&&!sheet&&!['watched','sessions','jobs','machine','scanSchedule'].includes(section)&&!unsupported(),refresh}}>
 {#if offline}<OfflineSummary saved={offline==='saved'} rows={saved?[[t('电脑名称'),saved.computer],[t('用户名'),saved.userName]]:[]}/>
 {:else if user}
 {#if section==='overview'}
  <div class="management-account"><Icon name="mine" size={30}/><strong>{user.nickname||user.userName}</strong><small>{user.role==='admin'?t("管理员"):t("普通用户")}</small><button class="icon-button" aria-label={t("刷新")} onclick={start} disabled={busy}><Icon name="refresh" size={20}/></button></div>
  <div class="management-groups">{#each groups.filter(group=>group.id!=='users'||user?.role==='admin') as group}<section class="management-group"><h2>{group.title}</h2><div class="management-list">{#each group.items.filter(([id])=>id!=='scanSchedule'||user?.role==='admin') as [id,symbol]}<button class="management-entry" onclick={()=>{jobsTarget=null;choose(id)}}><Icon name={symbol} size={22}/><span>{labels[id]}</span><Icon name="chevron" size={18}/></button>{/each}</div></section>{/each}</div>
  {#if error}<RetryNotice message={error} retry={start} disabled={busy}/>{/if}
 {:else if section==='scanSchedule'&&user.role==='admin'}<ScanSchedule/>{:else if section==='machine'}<MachineInformation/>{:else if section==='sessions'}<LoginDevices/>{:else if section==='watched'}<WatchedDirectories openScan={showScan}/>{:else if section==='jobs'}<BackgroundJobs admin={user.role==='admin'} target={jobsTarget} onBack={()=>{if(jobsTarget){jobsTarget=null;choose('watched')}else choose('overview')}}/>
 {:else}
 <section class="management-content">
 <div class="section-heading management-heading"><h2 class="grow">{labels[section]}</h2>{#if section==='users'}<button type="button" class="subtle" disabled={busy} onclick={()=>{name='';nickname='';password='';error='';sheet='create'}}><Icon name="plus" size={18}/>{t("添加用户")}</button>{:else if !unsupported()}<button class="icon-button" aria-label={t("刷新")} disabled={busy} onclick={refresh}><Icon name="refresh" size={20}/></button>{/if}</div>
 {#if ['operations','accessHistory'].includes(section)}<form class="search-input management-filter" role="search" onsubmit={(e)=>{e.preventDefault();filter=term.trim();applyFilter()}}><Icon name="search" size={18}/><input bind:value={term} aria-label={t('搜索记录',{section:labels[section]})} placeholder={t('搜索记录',{section:labels[section]})} maxlength="512"/><button class="subtle" disabled={busy}>{t("搜索")}</button>{#if filter}<button type="button" class="icon-button" aria-label={t("清除筛选")} onclick={()=>{term='';filter='';applyFilter()}}><Icon name="close" size={18}/></button>{/if}</form>{/if}
 {#if section==='users'&&canAssign===false}<p role="status">{t('请更新应用和 NAS 后再设置个人空间。')}</p>{/if}
 {#if notice}<p role="status">{notice}</p>{/if}
 {#if error}<RetryNotice message={error} retry={()=>load(failedPage)} disabled={busy}/>{/if}
 {#if unsupported()}<div class="empty"><Icon name={section==='configHistory'?'settings':'restore'} size={36}/><h3>{t("此电脑暂不提供")}{labels[section]}</h3></div>
 {:else if busy&&!rows.length}<div class="empty" role="status">{t("正在加载…")}</div>
 {:else if !rows.length&&!error}<div class="empty">{filter?t("没有匹配的记录"):t("暂无")+labels[section]}</div>
 {:else}<div class="management-list">{#each rows as item}
  {#if section==='operations'}<button class="row-button" onclick={()=>{selected=item;sheet='operation'}}><Icon name="folder"/><div class="grow"><strong>{actions[item.action||'']||item.action}</strong><small>{item.original?.path||item.itemId||t("文件操作")}</small><small>{date(item.at)}</small></div><Icon name="chevron" size={18}/></button>
  {:else if section==='accessHistory'}<button class="row-button" onclick={()=>{selected=item;sheet='transfer'}}><Icon name={item.direction==='upload'?'upload':'download'}/><div class="grow"><strong>{item.target?.name||item.target?.path||t("传输任务")}</strong><small>{transfers[item.direction||'']||item.direction} · {transfers[item.state||'']||item.state} · {item.sizeText??'—'}</small><small>{date(item.startedAt)}</small></div><Icon name="chevron" size={18}/></button>
  {:else if section==='users'}
   <div class="row-button member-row">
    <Icon name="mine"/><div class="grow"><strong>{item.nickname||item.userName}</strong><small>{item.nickname&&item.nickname!==item.userName?item.userName+' · ':''}{item.role==='admin'?t('管理员'):t('普通用户')}</small></div>
    {#if pending(item)}<button type="button" class="subtle" disabled={busy} aria-label={t('设置个人空间')+' · '+item.userName} onclick={()=>assign(item)}>{t('设置个人空间')}</button>{/if}
   </div>{/if}
 {/each}</div>{/if}
 <PageEnd more={more&&!sheet} busy={busy&&rows.length>0} failed={!!error} token={`${listScope}:${page}`} next={()=>load(page+1)}/>
 </section>{/if}{:else if error}<RetryNotice message={error} retry={start} disabled={busy}/>{:else}<div class="empty">{t("正在加载…")}</div>{/if}
</main>
{#if sheet==='space'&&selected?.userId&&selected?.userName}
 <MemberSpace userId={selected.userId} userName={selected.userName} {close} {finished} {verify}/>
{:else if sheet}<Sheet title={sheet==='create'?t("添加用户"):sheet==='transfer'?t("传输详情"):t("操作详情")} close={close}>
 {#if sheet==='create'}<form onsubmit={create}><label>{t("用户名")}<input bind:value={name} required maxlength="64" autocomplete="off"/></label><label>{t("昵称")}<input bind:value={nickname} maxlength="100"/></label><label>{t("初始密码")}<div class="two"><input bind:value={password} type={show?'text':'password'} required maxlength="1024" autocomplete="new-password"/><button type="button" class="icon-button" aria-label={show?t("隐藏密码"):t("显示密码")} onclick={()=>show=!show}><Icon name={show?'visibilityOff':'visibility'}/></button></div></label>{#if canAssign}<p>{t("创建后为此用户设置个人空间。")}</p>{/if}{#if error}<p class="error">{error}</p>{/if}<button class="primary full" disabled={busy||!name.trim()}>{t("创建用户")}</button></form>
 {:else if sheet==='transfer'&&selected}<dl class="management-detail"><dt>{t("名称")}</dt><dd>{selected.target?.name||selected.target?.path||t("传输任务")}</dd><dt>{t("方向")}</dt><dd>{transfers[selected.direction||'']||selected.direction}</dd><dt>{t("状态")}</dt><dd>{transfers[selected.state||'']||selected.state}</dd><dt>{t("服务端已传输")}</dt><dd>{selected.sizeText??'—'}</dd><dt>{t("开始时间")}</dt><dd>{date(selected.startedAt)}</dd>{#if selected.completedAt}<dt>{t("服务端完成时间")}</dt><dd>{date(selected.completedAt)}</dd>{/if}</dl>
 {:else if selected}<dl class="management-detail"><dt>{t("操作")}</dt><dd>{actions[selected.action||'']||selected.action}</dd><dt>{t("时间")}</dt><dd>{date(selected.at)}</dd><dt>{t("操作人")}</dt><dd>{selected.actor}</dd>{#if selected.original}<dt>{t("位置")}</dt><dd>{selected.original.spaceId} / {selected.original.path}</dd>{/if}</dl>{/if}
</Sheet>{/if}

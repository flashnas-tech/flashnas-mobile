<script lang="ts">
 import RetryNotice from './RetryNotice.svelte';
 import {onMount,tick} from 'svelte';import {rpc} from './host';import {t,dateTime} from './i18n';
 import Icon from './Icon.svelte';import Sheet from './Sheet.svelte';import PageEnd from './PageEnd.svelte';import {pullRefresh} from './pullRefresh';
 type Device={deviceId?:string;deviceName?:string;osType?:string;osVersion?:string;appVersion?:string};
 type Session={sessionId:string;current:boolean;createdAt:number;deviceInfo?:Device};
 type Event={id:string;at:number;success:boolean;deviceInfo?:Device};
 let sessions=$state<Session[]>([]),events=$state<Event[]>([]),busy=$state(false),sessionsFailed=$state(false),activityFailed=$state(false),error=$state(''),page=$state(1),more=$state(false),revision=$state(0);
 let selected=$state<Session|null>(null),event=$state<Event|null>(null),history=$state<Event[]>([]),detailPage=$state(1),detailMore=$state(false),detailBusy=$state(false),detailError=$state(''),confirm=$state(false);
 let generation=0,detailGeneration=0,failedDetailPage=1;
 let sessionsLoaded=$state(false),activityLoaded=$state(false),revokeMessage=$state('');
 let historyHeading=$state<HTMLHeadingElement>();
 async function closeConfirmation(){const wasConfirm=confirm,dg=detailGeneration,id=selected?.sessionId;confirm=false;await tick();if(wasConfirm&&!event&&!confirm&&dg===detailGeneration&&selected?.sessionId===id)historyHeading?.focus()}
 const info=(d?:Device)=>[d?.osType,d?.osVersion,d?.appVersion].filter(Boolean).join(' · ');
 const name=(d?:Device)=>d?.deviceName||t('未记录设备信息');
 const failure=(e:unknown)=>e instanceof Error&&['authentication_required','session_closed'].includes(e.message)?t('登录已失效，请返回 App 重新登录'):t('暂时无法获取');
 async function refresh(){const g=++generation;busy=true;error='';revision++;try{const r=await rpc('management.loginDevices');if(g!==generation)return;
  sessionsFailed=r.sessionsFailed;activityFailed=r.activityFailed;if(r.sessions){sessions=r.sessions;sessionsLoaded=true;}if(r.activity){activityLoaded=true;events=r.activity.items;page=1;more=!!r.activity.pagination?.hasMore;}
 }catch(e){if(g===generation)error=failure(e)}finally{if(g===generation)busy=false}}
 async function next(){const g=generation;busy=true;activityFailed=false;try{const r=await rpc('management.loginHistory',{page:page+1});if(g!==generation)return;
  const merged=[...new Map([...events,...r.items].map(e=>[e.id,e])).values()];more=!!r.pagination?.hasMore&&merged.length>events.length;events=merged;page++;
 }catch(e){if(g===generation){activityFailed=true;error=failure(e)}}finally{if(g===generation)busy=false}}
 async function detail(next=1){if(!selected)return;const g=++detailGeneration;const id=selected.sessionId;detailBusy=true;detailError='';failedDetailPage=next;try{const r=await rpc('management.loginHistory',{sessionId:id,page:next});if(g!==detailGeneration||selected?.sessionId!==id)return;
  const merged=next===1?r.items:[...new Map([...history,...r.items].map(e=>[e.id,e])).values()];detailMore=!!r.pagination?.hasMore&&r.items.length>0&&(next===1||merged.length>history.length);history=merged;detailPage=next;
 }catch(e){if(g===detailGeneration)detailError=failure(e)}finally{if(g===detailGeneration)detailBusy=false}}
 function open(s:Session){selected=s;history=[];confirm=false;revokeMessage='';detail(1)}
 function close(){detailGeneration++;revokeMessage='';selected=null;event=null;confirm=false;detailBusy=false}
 async function revoke(){
  if(!selected||selected.current||detailBusy)return;
  const g=generation,dg=detailGeneration,id=selected.sessionId;
  const current=()=>g===generation&&dg===detailGeneration&&selected?.sessionId===id;
  detailBusy=true;revokeMessage='';
  try{await rpc('management.revokeSession',{sessionId:id});if(!current())return;close();await refresh()}
  catch(e){if(current()){revokeMessage=e instanceof Error&&e.message==='permission_denied'?t('没有执行此操作的权限'):e instanceof Error&&['authentication_required','session_closed'].includes(e.message)?t('登录已失效，请返回 App 重新登录'):t('退出结果未确认');if(confirm)closeConfirmation()}}
  finally{if(current())detailBusy=false}
 }
 onMount(()=>{refresh();const back=(e:globalThis.Event)=>{if(event||selected){e.preventDefault();e.stopImmediatePropagation();if(event)event=null;else if(confirm)closeConfirmation();else close()}};window.addEventListener('mini-back',back,true);return()=>{generation++;detailGeneration++;window.removeEventListener('mini-back',back,true)}});
</script>
<section class="login-devices" use:pullRefresh={{enabled:()=>!busy&&!selected&&!event,refresh}}>
 {#if error}<RetryNotice message={error} retry={refresh} disabled={busy}/>{/if}
 <h3>{t('已登录设备')}</h3>
 {#if sessionsFailed}<RetryNotice message={t('暂时无法获取')} retry={refresh} disabled={busy}/>{/if}
 {#each sessions as s}<button class="row-button" onclick={()=>open(s)}><Icon name="phone"/><span class="grow"><strong>{name(s.deviceInfo)}</strong>{#if info(s.deviceInfo)}<small>{info(s.deviceInfo)}</small>{/if}</span>{#if s.current}<span class="management-badge">{t('本机')}</span>{/if}<Icon name="chevron" size={18}/></button>{/each}
 {#if sessionsLoaded&&!busy&&!error&&!sessionsFailed&&!sessions.length}<p>{t('暂无登录设备')}</p>{/if}
 <h3>{t('近期登录活动')}</h3>
 {#each events as e}<button class="row-button" onclick={()=>event=e}><Icon name={e.success?'check':'close'}/><span class="grow"><strong>{name(e.deviceInfo)}</strong>{#if info(e.deviceInfo)}<small>{info(e.deviceInfo)}</small>{/if}<small>{e.success?t('登录成功'):t('登录失败')} · {dateTime(e.at)}</small></span><Icon name="chevron" size={18}/></button>{/each}
 {#if activityFailed}<RetryNotice message={t('暂时无法获取')} retry={refresh} disabled={busy}/>{/if}
 {#if activityLoaded&&!busy&&!error&&!activityFailed&&!events.length}<p>{t('暂无登录活动')}</p>{/if}
 <PageEnd more={more&&!selected&&!event} {busy} failed={activityFailed||!!error} token={`${revision}:${page}`} {next}/>
</section>
{#if selected}<Sheet title={name(selected.deviceInfo)} {close} refresh={()=>detail(1)} refreshEnabled={()=>!detailBusy&&!confirm}>
 <p>{info(selected.deviceInfo)}</p><h3 bind:this={historyHeading} tabindex="-1">{t('登录活动')}</h3>
 {#each history as e}<button class="row-button" onclick={()=>event=e}><span class="grow"><strong>{dateTime(e.at)}</strong><small>{info(e.deviceInfo)}</small></span></button>{/each}
 {#if detailError}<RetryNotice message={detailError} retry={()=>detail(failedDetailPage)} disabled={detailBusy}/>{/if}
 {#if revokeMessage}<p class="error" role="alert">{revokeMessage}</p>{/if}
 <PageEnd more={detailMore&&!event&&!confirm} busy={detailBusy} failed={!!detailError} token={`${selected.sessionId}:${detailPage}`} next={()=>detail(detailPage+1)}/>
 {#if !selected.current}<button class="subtle danger full" disabled={detailBusy} onclick={()=>confirm=true}>{t('退出登录')}</button>{/if}
</Sheet>{/if}
{#if event}<Sheet title={t('登录活动')} close={()=>event=null}><dl class="management-detail"><dt>{t('设备')}</dt><dd>{name(event.deviceInfo)}</dd><dt>{t('系统与版本')}</dt><dd>{info(event.deviceInfo)||'—'}</dd><dt>{t('时间')}</dt><dd>{dateTime(event.at)}</dd><dt>{t('结果')}</dt><dd>{event.success?t('登录成功'):t('登录失败')}</dd></dl></Sheet>{/if}

{#if selected&&confirm&&!selected.current}<Sheet title={t('退出登录')} close={closeConfirmation}>
 <p>{t('需要重新登录才能访问。')}</p>
 <button class="primary danger full" disabled={detailBusy} onclick={revoke}>{t('退出登录')}</button>
 <button class="subtle full" onclick={closeConfirmation}>{t('取消')}</button>
</Sheet>{/if}

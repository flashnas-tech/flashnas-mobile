<script lang="ts">
 import {onMount} from 'svelte';
 import {rpc} from './host';
 import {t,dateTime,locale} from './i18n';
 import Icon from './Icon.svelte';
 type Gpu={model:string;memoryKind:string;dedicatedMemoryBytes:number|null};
 type Hardware={computerName:string|null;manufacturer:string|null;model:string|null;platform:{os:string;architecture:string};osVersion:string|null;cpuModel:string|null;cpuCores:number|null;memoryTotalBytes:number|null;gpus:Gpu[]|null};
 type Information={hardware:Hardware;serverVersion:string;components:{componentId:string;version:string}[]|null};
 type Runtime={sampledAt:number;uptimeSeconds:number|null;cpuUsagePercent:number|null;memoryTotalBytes:number|null;memoryUsedBytes:number|null;memoryAvailableBytes:number|null};
 let info=$state<Information|null>(null),runtime=$state<Runtime|null>(null),busy=$state(false),infoError=$state(''),runtimeError=$state('');
 let generation=0;
 const value=(v:string|number|null|undefined)=>v==null||v===''?t('无法获取'):String(v);
 const bytes=(v:number|null|undefined)=>v==null?t('无法获取'):`${(v/1073741824).toLocaleString(locale,{maximumFractionDigits:1})} GiB`;
 const uptime=(v:number|null)=>v==null?t('无法获取'):t('运行时长',{days:Math.floor(v/86400),hours:Math.floor(v%86400/3600),minutes:Math.floor(v%3600/60)});
 const failure=(e:unknown)=>e instanceof Error&&['session_closed','authentication_required'].includes(e.message)?t('登录已失效，请返回 App 重新登录'):t('暂时无法获取，请重试');
 async function refresh(){
  const request=++generation;busy=true;infoError='';runtimeError='';
  // Independent sections: a failed runtime sample does not hide machine facts.
  await Promise.all([
   rpc('management.machineInfo').then(data=>{if(request===generation)info=data}).catch(e=>{if(request===generation){info=null;infoError=failure(e)}}),
   rpc('management.machineRuntime').then(data=>{if(request===generation)runtime=data}).catch(e=>{if(request===generation){runtime=null;runtimeError=failure(e)}})
  ]);
  if(request===generation)busy=false;
 }
 onMount(()=>{void refresh();return()=>{generation++}});
</script>
<section class="machine-information" aria-busy={busy}>
 <div class="section-heading"><h2 class="grow">{t('服务器信息')}</h2><button class="icon-button" aria-label={t('刷新')} disabled={busy} onclick={refresh}><Icon name="refresh" size={20}/></button></div>
 {#if busy}<p role="status">{t('正在加载…')}</p>{/if}
 {#if infoError}<p class="error" role="alert">{infoError}</p>{/if}
 {#if info}
  {@const h=info.hardware}
  <section><h3>{t('设备')}</h3><dl>
   <dt>{t('电脑名称')}</dt><dd>{value(h.computerName)}</dd><dt>{t('厂商')}</dt><dd>{value(h.manufacturer)}</dd><dt>{t('型号')}</dt><dd>{value(h.model)}</dd>
  </dl></section>
  <section><h3>{t('系统')}</h3><dl><dt>{t('操作系统')}</dt><dd>{value(h.osVersion||h.platform.os)}</dd><dt>{t('架构')}</dt><dd>{value(h.platform.architecture)}</dd></dl></section>
  <section><h3>CPU</h3><dl><dt>{t('型号')}</dt><dd>{value(h.cpuModel)}</dd><dt>{t('核心数')}</dt><dd>{value(h.cpuCores)}</dd></dl></section>
  <section><h3>{t('内存')}</h3><dl><dt>{t('总内存')}</dt><dd>{bytes(runtime?.memoryTotalBytes??h.memoryTotalBytes)}</dd><dt>{t('已用')}</dt><dd>{bytes(runtime?.memoryUsedBytes)}</dd><dt>{t('可用')}</dt><dd>{bytes(runtime?.memoryAvailableBytes)}</dd></dl></section>
  <section><h3>GPU</h3>
   {#if h.gpus===null}<p>{t('无法获取')}</p>{:else if h.gpus.length===0}<p>{t('未检测到 GPU')}</p>{:else}{#each h.gpus as gpu}<dl><dt>{t('型号')}</dt><dd>{gpu.model}</dd><dt>{t('内存类型')}</dt><dd>{gpu.memoryKind==='unified'?t('统一内存'):gpu.memoryKind==='dedicated'?t('独立显存'):t('无法获取')}</dd>{#if gpu.memoryKind!=='unified'}<dt>{t('显存')}</dt><dd>{bytes(gpu.dedicatedMemoryBytes)}</dd>{/if}</dl>{/each}{/if}
  </section>
 {/if}
 <section><h3>{t('运行状态')}</h3>
  {#if runtimeError}<p class="error" role="alert">{runtimeError}</p>{/if}
  {#if runtime}<dl><dt>{t('CPU 使用率')}</dt><dd>{runtime.cpuUsagePercent===null?t('无法获取'):`${runtime.cpuUsagePercent.toFixed(1)}%`}</dd><dt>{t('运行时间')}</dt><dd>{uptime(runtime.uptimeSeconds)}</dd><dt>{t('采样时间')}</dt><dd>{dateTime(runtime.sampledAt)}</dd></dl>{/if}
 </section>
 {#if info}<section><h3>{t('软件')}</h3><dl><dt>NAS</dt><dd>{info.serverVersion}</dd>{#each info.components??[] as component}<dt>{component.componentId}</dt><dd>{component.version}</dd>{/each}</dl>{#if info.components===null}<p>{t('无法读取组件版本')}</p>{/if}</section>{/if}
 {#if infoError||runtimeError}<button class="soft" disabled={busy} onclick={refresh}>{t('重试')}</button>{/if}
</section>
<style>
 .machine-information>section{padding:12px 0;border-bottom:1px solid var(--line)}
 h3{font-size:14px;margin:0 0 10px}
 dl{display:grid;grid-template-columns:minmax(0,1fr) minmax(0,2fr);gap:8px 16px;margin:0 0 8px}
 dt{color:var(--muted)}dd{margin:0;text-align:end;overflow-wrap:anywhere;min-width:0}
</style>

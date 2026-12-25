<script lang="ts">
 import RetryNotice from './RetryNotice.svelte';
 import {onMount} from 'svelte';
 import {offlineQuery} from './offlineQuery';
 import OfflineSummary from './OfflineSummary.svelte';
 import {t} from './i18n';
 import {pullRefresh} from './pullRefresh';
 import Icon from './Icon.svelte';
 type Service={enabled:boolean;ready:boolean;error:string|null;addresses:string[];shareName:string|null};
 type Sharing={serverName:string;userName:string;platform:{os:string};smb:Service;webdav:Service};
 let data=$state<Sharing|null>(null),busy=$state(false),error=$state(''),notice=$state('');
 let offline=$state<'saved'|'missing'|null>(null);
 type SavedService={addresses:string[];shareName?:string};
 let saved=$state<{serverName:string;smb:SavedService;webdav:SavedService}|null>(null);
 let alive=true;
 function serviceReady(service:Service){return service.enabled&&service.ready}
 function serviceStatus(service:Service){return error?t('上次状态'):!service.enabled?t('未启用'):serviceReady(service)?t('已启用'):t('暂不可用')}
 function serviceAddresses(service:Service){return serviceReady(service)?service.addresses:[]}
 async function load(){
  if(busy)return;
  busy=true;notice='';
  try {
   const result=await offlineQuery('network.sharing');
   if(!alive)return;
   offline=result.source==='live'?null:result.source;
   saved=offline?result.value:null;data=offline?null:result.value;error='';
  }catch(e){
   if(!alive)return;
   const code=e instanceof Error?e.message:'';
   error=t('共享信息暂不可用');
   if(['permission_denied','authentication_required','session_closed'].includes(code)){
    data=null;saved=null;offline=null;
    error=code==='permission_denied'?t('没有执行此操作的权限'):t('登录已失效，请返回 App 重新登录');
   }
  }finally{if(alive)busy=false}
 }
 let copyAttempt=0;
 let noticeTimer: ReturnType<typeof setTimeout>;
 async function copy(value:string){
  const attempt=++copyAttempt;
  clearTimeout(noticeTimer);
  notice='';
  let message;
  try {await navigator.clipboard.writeText(value);message=t('已复制')}
  catch {message=t('请长按地址选择并复制')}
  if(!alive||attempt!==copyAttempt)return;
  notice=message;
  noticeTimer=setTimeout(()=>{notice=''},3500);
 }
 onMount(()=>{load();return()=>{alive=false;clearTimeout(noticeTimer)}});
 const disks=$derived(data?.platform.os==='macos'?['Macintosh HD']:data?.platform.os==='windows'?['C:', 'D:']:data?.platform.os==='linux'?['/']:[]);
</script>
<main use:pullRefresh={{enabled:()=>!busy,refresh:load}} aria-busy={busy}>
 <div class="page-heading"><h1 class="grow">{data?.serverName||saved?.serverName||t('网络共享')}</h1><button class="icon-button" onclick={load} disabled={busy} aria-label={t('刷新')}><Icon name="refresh"/></button></div>
 {#if offline}<OfflineSummary saved={offline==='saved'}/>
  {#if saved}{#each [{label:'SMB',service:saved.smb},{label:'WebDAV',service:saved.webdav}] as {label,service}}
   {#if service.addresses.length}<h2>{label}</h2>{#if service.shareName}<p>{service.shareName}</p>{/if}{/if}
   {#each service.addresses as address}<div class="address-row"><input readonly value={address} aria-label={label}/><button class="subtle" onclick={()=>copy(address)}>{t('复制')}</button></div>{/each}
  {/each}{/if}
 {/if}
 {#if error}<RetryNotice message={error} retry={load} disabled={busy}/>{/if}
 {#if !data && busy}<div class="empty">{t('正在加载…')}</div>{/if}
 {#if data}
 {#each [{name:'SMB',service:data.smb},{name:'WebDAV',service:data.webdav}] as entry}
  <section class="card">
   <div class="section-heading"><h2 class="grow">{entry.name}</h2><span class="status" class:green={serviceReady(entry.service)&&!error}>{serviceStatus(entry.service)}</span></div>
   {#if serviceReady(entry.service)}
    {#if entry.service.addresses.length}<div>{t('服务器地址')}</div>{/if}
    {#each serviceAddresses(entry.service) as address}
     <div class="address-row"><input aria-label={`${entry.name} ${t('服务器地址')} ${address}`} readonly value={address}/><button class="subtle" onclick={()=>copy(address)} aria-label={`${t('复制')} ${entry.name} ${address}`}>{t('复制')}</button></div>
    {/each}
    {#if !entry.service.addresses.length}<p>{t('暂无可用的局域网地址')}</p>{/if}
    {#if entry.service.shareName}<div class="sharing-field"><span>{t('共享名称')}</span><strong>{entry.service.shareName}</strong></div>{/if}
    <div class="sharing-field"><span>{t('用户名')}</span><strong>{data.userName}</strong></div>
    <p>{t('登录这台 NAS 的密码')}</p><small>{t('与 App 登录这台 NAS 的账号一致')}</small>
   {/if}
  </section>
 {/each}
 <section class="card"><h2>{t('目录示例')}</h2><ul><li>{t('个人空间')}</li><li>{t('公共空间')}</li>{#each disks as disk}<li>{disk}</li>{/each}</ul><small>{t('实际目录以连接后显示为准')}</small></section>
 <p class="sharing-hint">{t('请在同一局域网内连接。App 的家外访问不代表 SMB 或 WebDAV 已开放到公网。')}</p>
 {/if}
 <p class="copy-notice" role="status">{notice}</p>
</main>
<style>
 h1{font-size:1.05rem;overflow-wrap:anywhere}h2{font-size:1rem}
 .address-row{display:flex;gap:8px;align-items:center;margin-bottom:12px}.address-row input{min-width:0;flex:1;user-select:text}.address-row button{flex-shrink:0;min-height:44px}
 .sharing-field{display:flex;gap:16px;justify-content:space-between;margin:12px 0}.sharing-field strong{overflow-wrap:anywhere;text-align:end}
 .copy-notice{position:fixed;inset-inline:12px;inset-block-end:max(8px,env(safe-area-inset-bottom));z-index:2;margin:0;padding:10px 14px;border-radius:10px;background:var(--text);color:var(--bg);pointer-events:none}
 .copy-notice:empty{opacity:0}
 li{margin-block:8px}.sharing-hint{font-size:.85rem;line-height:1.5}
</style>

<script lang="ts">
 import { onMount } from 'svelte';
 import { rpc } from './host';
 import { t } from './i18n';
 import RetryNotice from './RetryNotice.svelte';

 type Schedule = {intervalSeconds:number; defaultSeconds:number};
 let schedule = $state<Schedule|null>(null);
 let seconds = $state<number|undefined>();
 let busy = $state(false), error = $state(''), saved = $state(false);
 let closed = false;
 const valid = $derived(seconds !== undefined && Number.isSafeInteger(seconds) && seconds >= 1 && seconds <= 31536000);
 async function request(save:boolean) {
   if (busy || (save && (!valid || !schedule || seconds===schedule.intervalSeconds))) return;
   busy=true; error=''; saved=false;
   try {
     const current:Schedule = save ? await rpc('management.setScanSchedule',{intervalSeconds:seconds}) : await rpc('management.scanSchedule');
     if(closed)return;
     schedule=current; seconds=current.intervalSeconds; saved=save;
   } catch {
     if(!closed) error=t(save?'操作未完成，请刷新确认后重试':'暂时无法获取，请重试');
   } finally {if(!closed)busy=false}
 }
 onMount(()=>{void request(false);return()=>{closed=true}});
</script>

<section class="management-content">
 {#if schedule}
  <form class="card" onsubmit={event=>{event.preventDefault();void request(true)}}>
   <label>{t('后台扫描间隔（秒）')}
    <input type="number" inputmode="numeric" min="1" max="31536000" step="1" required bind:value={seconds}
     disabled={busy} oninput={()=>{saved=false;error=''}}/>
   </label>
   <div class="two actions">
    <button class="soft" type="button" disabled={busy||seconds===schedule.defaultSeconds} onclick={()=>{seconds=schedule?.defaultSeconds;saved=false;error=''}}>{t('恢复默认')}</button>
    <button class="primary" type="submit" disabled={busy||!valid||seconds===schedule.intervalSeconds}>{t(busy?'正在保存':'保存')}</button>
   </div>
   {#if error}<p role="alert">{error}</p>{:else if saved}<p role="status">{t('已保存')}</p>{/if}
  </form>
 {:else if error}<RetryNotice message={error} retry={()=>request(false)} disabled={busy}/>
 {:else}<p role="status">{t('正在加载…')}</p>{/if}
</section>

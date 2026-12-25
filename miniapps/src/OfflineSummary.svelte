<script lang="ts">
 import {t} from './i18n';
 let {saved, rows = []}: {saved:boolean; rows?:[string,string][]} = $props();
</script>
<section class="offline-summary">
 <p role="status">{t(saved?'offline.saved':'offline.missing')}</p>
 {#each rows as [label,value]}<div><strong>{label}</strong><span dir="auto">{value}</span></div>{/each}
</section>
<style>
 .offline-summary p{color:var(--muted);margin:0 0 12px}
 .offline-summary div{display:flex;gap:12px;justify-content:space-between;padding:8px 0}
 .offline-summary span{overflow-wrap:anywhere;min-width:0;user-select:text}
</style>

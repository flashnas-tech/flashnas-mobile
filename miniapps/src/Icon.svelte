<script lang="ts">let {name, size = 22}: {name: string; size?: number} = $props();</script>
<span class="symbol" style={`width:${size}px;height:${size}px;mask-image:url('/shared/icons/${name}.svg')`} aria-hidden="true"></span>

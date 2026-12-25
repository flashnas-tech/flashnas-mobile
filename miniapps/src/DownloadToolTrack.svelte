<script lang="ts">
 import {onMount} from 'svelte';
 import glide from '../../resources/assets/runtime/motion/clips/pip-glide.json';

 let {ratio,delay,label,value,percent}:{
  ratio?:number; delay:number; label:string; value:string; percent?:number
 }=$props();
 let sprite:SVGSVGElement, facing:SVGGElement, body:SVGGElement, rear:SVGGElement, front:SVGGElement, eyes:SVGGElement;
 let flying=$state(false), reverse=$state(false), travel=$state(0);
 const point=$derived(ratio??(flying?travel:0));
 function sample(track:number[],u:number){
  if(u<=track[0])return track[1];
  for(let j=2;j<track.length;j+=2){
   if(u<track[j]){
    const a=(u-track[j-2])/(track[j]-track[j-2]);
    return track[j-1]+(track[j+1]-track[j-1])*a*a*(3-2*a);
   }
  }
  return track[track.length-1];
 }

 onMount(()=>{
  const reduce=window.matchMedia('(prefers-reduced-motion: reduce)');
  let timer:number,frame:number,started=0;
  function draw(now:number){
   const elapsed=now-started, u=1000*(elapsed%glide.ms)/glide.ms;
   const tracks=glide.tracks;
   if(ratio==null){
    const step=elapsed/2200;
    reverse=Math.floor(step)%2===1;
    const fraction=(1-Math.cos(Math.PI*(step%1)))/2;
    travel=reverse?1-fraction:fraction;
   }else reverse=false;
   facing.setAttribute('transform',reverse?'scale(-1 1)':'scale(1 1)');
   body.setAttribute('transform','translate(0 '+(sample(tracks.p.y,u)*.78+4)+') rotate('+sample(tracks.p.r,u)+')');
   front.setAttribute('transform','rotate('+sample(tracks['p.front'].r,u)+')');
   rear.setAttribute('transform','scale(1 '+sample(tracks['p.rear'].sy,u)+')');
   eyes.setAttribute('transform','scale(1 '+sample(tracks['p.eyes'].sy,u)+')');
   frame=requestAnimationFrame(draw);
  }
  function stop(){
   clearTimeout(timer);
   cancelAnimationFrame(frame);
   flying=false;
  }
  function schedule(){
   stop();
   if(reduce.matches||typeof sprite?.createSVGPoint!=='function'||!glide.tracks)return;
   timer=window.setTimeout(()=>{
    started=performance.now();
    flying=true;
    draw(started);
   },delay);
  }
  schedule();
  reduce.addEventListener('change',schedule);
  return ()=>{stop();reduce.removeEventListener('change',schedule)};
 });
</script>

<!-- The approved compact Pip vector uses the original pip-glide fold tracks.
     Flex reserves the width of the plane, so neither side of the rail crosses it. -->
<div class="rail" class:flying class:reverse class:known={ratio!=null} style:--point={point}
 role="progressbar" aria-label={label} aria-valuemin="0" aria-valuemax="100" aria-valuenow={percent} aria-valuetext={value}>
 <span class="before"></span>
 <svg viewBox="-94 -78 188 156" width="44" height="37" bind:this={sprite} aria-hidden="true" focusable="false" overflow="visible">
  <defs>
  <linearGradient id="tool-air1" gradientUnits="userSpaceOnUse" x1="-44" y1="45" x2="50" y2="-14"><stop offset="0" style="stop-color:#D28832"/><stop offset="0.5" style="stop-color:#FFDE8D"/><stop offset="1" style="stop-color:#FFFBDA"/></linearGradient>
  <linearGradient id="tool-air2" gradientUnits="userSpaceOnUse" x1="-18" y1="-42" x2="-15" y2="4"><stop offset="0" style="stop-color:var(--back)"/><stop offset="0.5" style="stop-color:var(--back)"/><stop offset="1" style="stop-color:var(--edge)"/></linearGradient>
  <linearGradient id="tool-air3" gradientUnits="userSpaceOnUse" x1="-60" y1="-42" x2="5" y2="-12"><stop offset="0" style="stop-color:var(--back)"/><stop offset="0.5" style="stop-color:var(--back)"/><stop offset="1" style="stop-color:var(--edge)"/></linearGradient>
  <linearGradient id="tool-air4" gradientUnits="userSpaceOnUse" x1="-27" y1="1" x2="5" y2="-24"><stop offset="0" style="stop-color:#AC5E24"/><stop offset="0.5" style="stop-color:#FEB84D"/><stop offset="1" style="stop-color:#FFDD81"/></linearGradient>
  <linearGradient id="tool-air5" gradientUnits="userSpaceOnUse" x1="-21" y1="-6" x2="7" y2="41"><stop offset="0" style="stop-color:var(--wing)"/><stop offset="0.5" style="stop-color:var(--wing)"/><stop offset="1" style="stop-color:var(--fold)"/></linearGradient>
  </defs>
  <g bind:this={facing}><g>
  <g bind:this={body}>
  <path d="M-56 38L-7 4L82 -22L-19 52Z" style="fill:#A95F2D"/>
  <path d="M-56 38L-2 7L81 -22L-25 43Z" style="fill:url(#tool-air1)"/>
  <g transform="translate(82 -22)">
  <g bind:this={rear}>
  <g transform="translate(-82 22)"><g>
  <path d="M-80 -40L82 -22L-10 9L-37 16Z" style="fill:url(#tool-air2)"/>
  <path d="M-80 -40L-25 -12L82 -22Z" style="fill:url(#tool-air3)"/>
  <path d="M-62 -32L24 -24M-49 -25L-8 -22" style="stroke:#AECFDC;stroke-width:1;fill:none" stroke-linecap="round" stroke-linejoin="round" opacity="0.84"/>
  <path d="M-80 -40L82 -22" style="stroke:var(--edge);stroke-width:1.6;fill:none" stroke-linecap="round" stroke-linejoin="round"/></g></g></g></g>
  <path d="M-42 17L-24 -12L82 -22L-9 11Z" style="fill:url(#tool-air4)"/>
  <path d="M-29 9L-24 -12L81 -22Z" style="fill:#FFF6C4"/>
  <g transform="translate(82 -22)">
  <g bind:this={front}>
  <g transform="translate(-82 22)"><g>
  <path d="M-65 29L-32 -5L82 -22L-5 42Z" style="fill:url(#tool-air5)"/>
  <path d="M-65 29L-32 -5L82 -22L-5 42Z" style="stroke:var(--edge);stroke-width:1.45;fill:none" stroke-linecap="round" stroke-linejoin="round"/>
  <path d="M-65 29L-32 -5L82 -22" style="stroke:var(--edge);stroke-width:2.1;fill:none" stroke-linecap="round" stroke-linejoin="round"/>
  <path d="M-49 18L-20 23M-55 24L-22 30M-32 2L-13 5M-40 10L-18 14" style="stroke:#9FC5D5;stroke-width:1.2;fill:none" stroke-linecap="round" stroke-linejoin="round" opacity="0.81"/>
  <path d="M-36 0L-49 30" style="stroke:#E8907C;stroke-width:1;fill:none" stroke-linecap="round" stroke-linejoin="round" opacity="0.77"/>
  <path d="M-65 29L-5 42L82 -22L-6 38Z" style="fill:#E1A953" opacity="0.64"/><g>
  <g>
  <g transform="translate(7 8) rotate(-7) scale(1 1)">
  <g bind:this={eyes}>
  <path d="M-6.4 2.2C-6.4 5.79 -8.46 8.7 -11 8.7C-13.54 8.7 -15.6 5.79 -15.6 2.2C-15.6 -1.39 -13.54 -4.3 -11 -4.3C-8.46 -4.3 -6.4 -1.39 -6.4 2.2Z" style="fill:#292739"/>
  <path d="M15.45 -2.8C15.45 0.68 13.46 3.5 11 3.5C8.54 3.5 6.55 0.68 6.55 -2.8C6.55 -6.28 8.54 -9.1 11 -9.1C13.46 -9.1 15.45 -6.28 15.45 -2.8Z" style="fill:#28283A"/>
  <path d="M-10.55 0C-10.55 1.08 -11.2 1.95 -12 1.95C-12.8 1.95 -13.45 1.08 -13.45 0C-13.45 -1.08 -12.8 -1.95 -12 -1.95C-11.2 -1.95 -10.55 -1.08 -10.55 0Z" style="fill:#fff"/>
  <path d="M11.45 -5C11.45 -3.92 10.8 -3.05 10 -3.05C9.2 -3.05 8.55 -3.92 8.55 -5C8.55 -6.08 9.2 -6.95 10 -6.95C10.8 -6.95 11.45 -6.08 11.45 -5Z" style="fill:#fff"/></g></g>
  <path d="M-5.7 16C-5.7 17.24 -7.63 18.25 -10 18.25C-12.37 18.25 -14.3 17.24 -14.3 16C-14.3 14.76 -12.37 13.75 -10 13.75C-7.63 13.75 -5.7 14.76 -5.7 16Z" style="fill:#F8A577" opacity="0.78"/>
  <path d="M28.8 8C28.8 9.13 27.1 10.05 25 10.05C22.9 10.05 21.2 9.13 21.2 8C21.2 6.87 22.9 5.95 25 5.95C27.1 5.95 28.8 6.87 28.8 8Z" style="fill:#F7A67B" opacity="0.69"/></g></g></g></g></g></g></g></g></g></svg>
 <span class="after"></span>
</div>
<style>
 .rail{--rail:#095dcc;--edge:#073b92;--back:#145bca;--wing:#8be2ff;--fold:#1383df;
  display:flex;align-items:center;height:43px;overflow:hidden;margin-top:3px;pointer-events:none}
 @media(prefers-color-scheme:dark){.rail{--rail:#72baff;--edge:#effaff;--back:#52aaff;--wing:#effaff;--fold:#72d4ff}}
 @media(prefers-contrast:more){.rail{--rail:var(--text);--edge:var(--text);--wing:var(--bg);--fold:var(--text);--back:var(--bg)}}
 .rail span{height:3.5px;position:relative;overflow:hidden;border-radius:4px}
 .rail span::before,.rail span::after{position:absolute;inset:0;content:"";background:var(--rail);opacity:.26}
 .rail span::after{opacity:0}
 .before{width:calc(100% * var(--point))}
 .after{flex:1}
 .rail svg{display:none;flex:none}
 .flying svg{display:block;animation:appear .15s ease-out}
 .flying .before{width:calc((100% - 44px) * var(--point))}
 .known .before::after{opacity:1}
 .flying:not(.known):not(.reverse) .before::after{opacity:1;left:auto;width:min(72px,23vw)}
 .flying:not(.known).reverse .after::after{opacity:1;right:auto;width:min(72px,23vw)}
 @keyframes appear{from{opacity:0}to{opacity:1}}
</style>

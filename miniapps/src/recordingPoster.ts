import {host} from './host';

// Queue only nearby frames. Scrolling away releases the WebView copy; the host owns the file cache.
const queue=new Set<()=>Promise<void>>();
let active=0;
function drain(){
 while(active<3&&queue.size){
  const next=queue.values().next().value!;
  queue.delete(next);active++;void next().finally(()=>{active--;drain()});
 }
}
type Target={spaceId:string;path:string};
export function recordingPoster(frame:HTMLElement,target:Target){
 const image=new Image();image.alt='';image.hidden=true;frame.append(image);
 let near=false,closed=false,loading=false,attempts=0;
 let timer:ReturnType<typeof setTimeout>|undefined;
 async function load(){
  if(!near||closed||loading)return;
  loading=true;
  try{
   const data=await host('media.thumbnail',{target});
   if(!closed&&near&&typeof data==='string'&&data.startsWith('data:image/jpeg;base64,')){
    image.src=data;image.hidden=false;
   }
  }catch{/* The recording remains playable while its poster is unavailable. */}
  finally{
   loading=false;
   if(!closed&&near&&image.hidden&&++attempts<3)timer=setTimeout(schedule,3000*attempts);
  }
 }
 function schedule(){if(!closed&&near&&image.hidden&&!loading){queue.add(load);drain()}}
 const observer=new IntersectionObserver(entries=>{
  near=entries[entries.length-1].isIntersecting;
  clearTimeout(timer);
  if(near)schedule();
  else{queue.delete(load);image.hidden=true;image.removeAttribute('src');attempts=0}
 },{rootMargin:'120px'});
 // Observe the fixed-size frame, including when the image itself is hidden.
 observer.observe(frame);
 return {destroy(){closed=true;clearTimeout(timer);queue.delete(load);observer.disconnect()}};
}

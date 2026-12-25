import {t} from './i18n';
/** One gesture owner per scroll surface. Sheets never refresh the page beneath them. */
export function pullRefresh(node: HTMLElement, options: {enabled: () => boolean; refresh: () => unknown}) {
 let origin: {x:number;y:number} | null = null;
 let refreshing=false,disposed=false;
 const status=document.createElement('div');
 status.setAttribute('role','status');status.className='pull-refresh-status';status.hidden=true;
 node.prepend(status);
 const surface = () => node.closest<HTMLElement>('.sheet') || document.scrollingElement!;
 const start = (event: TouchEvent) => {
  origin = null;distance=0;
  if(refreshing || event.touches.length !== 1 || !options.enabled() || surface().scrollTop > 0) return;
  if((event.target as Element).closest('input,textarea,select,video,[role="slider"]')) return;
  origin = {x:event.touches[0].clientX,y:event.touches[0].clientY};
 };
 let distance = 0;
 const move = (event: TouchEvent) => {
  if(!origin) return;
  if(event.touches.length !== 1){cancel();return;}
  const touch = event.touches[0];
  distance = touch.clientY-origin.y;
  if(event.touches.length !== 1 || distance < 0 || Math.abs(touch.clientX-origin.x) > 40) { cancel();return; }
  if(distance > 8) {event.preventDefault();status.textContent=t('刷新');status.hidden=false;}
 };
 const end = () => {
  const ready = origin && distance >= 65 && options.enabled();
  origin=null;distance=0;
  if(ready){
   refreshing=true;status.textContent=t('正在加载…');status.hidden=false;
   Promise.resolve().then(()=>disposed?undefined:options.refresh()).catch(()=>{}).finally(()=>{refreshing=false;status.hidden=true;});
  }else status.hidden=true;
 };
 const cancel = () => { origin=null;distance=0;if(!refreshing)status.hidden=true; };
 node.addEventListener('touchstart',start,{passive:true});
 node.addEventListener('touchmove',move,{passive:false});
 node.addEventListener('touchend',end);
 node.addEventListener('touchcancel',cancel);
 return {update(value: typeof options){options=value;},destroy(){
  disposed=true;status.remove();
  node.removeEventListener('touchstart',start);node.removeEventListener('touchmove',move);
  node.removeEventListener('touchend',end);node.removeEventListener('touchcancel',cancel);
 }};
}

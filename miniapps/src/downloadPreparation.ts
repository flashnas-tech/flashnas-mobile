type Stage = 'downloading' | 'verifying' | 'installing';
export type Progress = {
 index:number; count:number; stage:Stage; completedBytes:number; totalBytes?:number;
};
type Capability = {installed:boolean; available:boolean; canPrepare:boolean; state:string};
export type Receipt = {
 phase:'idle'|'preparing'|'ready'|'failed'|'cancelled'|'uncertain';
 reason?:'noMatchingComponent'|'otherOperation';
 progress?:Progress|null; canCancel:boolean; cancelState?:'requested'|'alreadyFinished'|'tooLate'|'unknown'|null;
};
type Step = Stage | 'loading' | 'idle' | 'member' | 'preparing' | 'cancelling' |
 'cancelled' | 'failed' | 'occupied' | 'unknown' | 'waiting' | 'disabled' | 'unavailable' | 'ready';
export type ToolView = {step:Step; progress?:Progress; canCancel?:boolean; announceReady?:boolean};
export const pollMillis = 2000;
// Refreshes never reset the deadline. Elapsed time also counts while the page is hidden.
const readinessGrace = 5 * pollMillis;

export type Presentation = {preparationDeviceName?:string; serverPlatform?:{os?:string}|null; motionDelayMillis?:number};
export function downloadDevice(context:Presentation){
 const os=context.serverPlatform?.os;
 return {name:context.preparationDeviceName?.trim(),computer:os==='macos'||os==='windows'};
}

export function fraction(progress?:Progress){
 if(progress?.stage!=='downloading'||!progress.totalBytes)return undefined;
 return progress.completedBytes/progress.totalBytes;
}

export function toolAction(view:ToolView){
 if(view.canCancel)return 'cancel';
 switch(view.step){
  case 'idle': case 'failed': case 'cancelled':return 'install';
  case 'occupied': case 'unknown': case 'waiting': case 'disabled': case 'unavailable':return 'refresh';
 }
}

// One instance per account-scoped WebView. KMP owns operation identity and validates
// progress. No package name, target, operation ID or task parameters come from the UI.
export class DownloadPreparation {
 private view:ToolView={step:'loading'};
 private active=false;
 private cancel:'sent'|'requested'|'finished'|null=null;
 private installedAt?:number;
 private writing=false;
 private reading=false;
 private closed=false;
 private visible=true;
 private version=0;
 constructor(private rpc:(method:string)=>Promise<any>,private changed:(view:ToolView)=>void,
  private now:()=>number=()=>performance.now(),private moduleId:'download'|'nvr'='download'){}

 private show(next:ToolView){
  this.view=next;
  this.changed(next);
 }
 private interrupted(){
  this.show({step:'unknown',progress:this.view.progress});
 }
 private installed(disabled=false){
  // Only wait briefly after observing an installation. No synthetic "starting" state.
  const now=this.now();
  this.installedAt??=now;
  const waiting=this.active&&!disabled&&now-this.installedAt<readinessGrace;
  this.show({step:waiting?'waiting':'unavailable'});
 }
 private accept(result:Receipt){
  // Only the host can confirm that this component has no outstanding request.
  if(result.reason==='otherOperation'){
   this.active=false;
   this.cancel=null;
   this.installedAt=undefined;
   return this.show({step:'occupied'});
  }
  switch(result.phase){
   case 'preparing': {
    this.active=true;
    if(this.cancel==='requested')return this.show({step:'cancelling',progress:result.progress??this.view.progress});
    // A refreshed live task resolves a lost read. A lost cancel receipt is never resubmitted.
    const progress=result.progress??undefined;
    return this.show({step:progress?.stage??'preparing',progress,canCancel:result.canCancel&&!this.cancel});
   }
   case 'ready':
    this.active=true;
    return this.installed();
   case 'failed': case 'cancelled':
    this.active=false;
    this.cancel=null;
    return this.show({step:result.phase,progress:result.phase==='failed'?result.progress??this.view.progress:undefined});
   case 'idle':
    if(!this.active)return this.show({step:'idle'});
    break;
  }
  // Idle after a lost write does not prove that the request was never accepted.
  this.interrupted();
 }

 async refresh(){
  if(this.closed||!this.visible||this.reading||this.writing||this.view.step==='ready')return;
  const current=++this.version;
  this.reading=true;
  try{
   const cap:Capability=await this.rpc(this.moduleId+'.capability');
   if(current!==this.version)return;
   if(cap.available)return this.show({step:'ready',announceReady:this.active});
   if(cap.installed)return this.installed(cap.state==='disabled');
   if(!cap.canPrepare)return this.show({step:cap.state==='disabled'?'disabled':'member'});
   const result:Receipt=await this.rpc(this.moduleId+'.preparation');
   if(current===this.version)this.accept(result);
  }catch{
   if(current===this.version)this.interrupted();
  }finally{
   if(current===this.version)this.reading=false;
  }
 }

 async act(intent=toolAction(this.view)){
  const action=toolAction(this.view);
  if(this.closed||!this.visible||!action||action!==intent||this.writing)return;
  if(action==='refresh')return this.refresh();
  // Supersede a background observation. Late replies cannot re-enable the button.
  const current=++this.version;
  this.reading=false;
  this.writing=true;
  const cancelling=action==='cancel';
  this.active=true;
  this.cancel=cancelling?'sent':null;
  this.installedAt=undefined;
  this.show(cancelling?{step:'cancelling',progress:this.view.progress}:{step:'preparing'});
  try{
   const result:Receipt=await this.rpc(this.moduleId+(cancelling?'.cancelPreparation':'.prepare'));
   if(current!==this.version)return;
   if(cancelling)this.cancel=result.cancelState==='requested'?'requested':result.cancelState?'finished':'sent';
   this.accept(result);
  }catch{
   if(current===this.version)this.interrupted();
   return;
  }finally{
   this.writing=false;
  }
  if(current===this.version&&this.shouldPoll())await this.refresh();
 }
 shouldPoll(){
  return !this.closed&&this.visible&&!['ready','failed','cancelled','unknown'].includes(this.view.step);
 }
 setVisible(visible:boolean){
  this.visible=visible;
  // Keep a submitted write and its eventual receipt, but discard stale observations.
  if(!visible&&this.reading){
   this.version++;
   this.reading=false;
  }
 }
 close(){
  this.closed=true;
  this.version++;
 }
}

// Inline screens continue to own their capability, RPC and navigation. Retain only
// the current scope's readout after an interrupted write or read of a live task.
export function reconcileReceipt(previous:Receipt|undefined|null,next:Receipt,action:'read'|'install'|'cancel'):Receipt {
 if(next.reason==='otherOperation')return {phase:next.phase,reason:next.reason,canCancel:false};
 const unresolved=previous?.reason!=='otherOperation'&&
  (previous?.phase==='preparing'||previous?.phase==='uncertain'||previous?.phase==='ready');
 if(next.phase==='uncertain'||(next.phase==='idle'&&(action!=='read'||unresolved))){
  return {phase:'uncertain',canCancel:false,progress:next.progress??previous?.progress,
   cancelState:next.cancelState??(action==='cancel'?'unknown':previous?.cancelState)};
 }
 if(next.phase!=='preparing')return next;
 const cancelState=next.cancelState??(action==='install'?null:previous?.cancelState);
 return {...next,cancelState,canCancel:next.canCancel&&!cancelState};
}

export function inlineView(receipt:Receipt|undefined|null,allowed:boolean,offline:boolean,
 writing:'install'|'cancel'|null):ToolView {
 const progress=receipt?.progress??undefined;
 if(offline)return {step:'unknown',progress};
 if(!allowed)return {step:'member'};
 if(writing)return {step:writing==='cancel'?'cancelling':'preparing',progress:writing==='cancel'?progress:undefined};
 if(receipt?.reason==='otherOperation')return {step:'occupied'};
 if(!receipt)return {step:'loading'};
 switch(receipt?.phase){
  case 'preparing':
   if(receipt.cancelState==='requested')return {step:'cancelling',progress};
   return {step:progress?.stage??'preparing',progress,canCancel:receipt.canCancel&&!receipt.cancelState};
  case 'ready':return {step:'waiting'};
  case 'failed':case 'cancelled':return {step:receipt.phase};
  case 'uncertain':return {step:'unknown',progress};
  default:return {step:'idle'};
 }
}

export type PreparationUi={Panel:typeof import('./InlinePreparation.svelte').default; presentation:Presentation};

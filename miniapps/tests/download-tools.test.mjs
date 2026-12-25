import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import ts from 'typescript';

const source=readFileSync('src/downloadPreparation.ts','utf8');
const js=ts.transpileModule(source,{compilerOptions:{target:ts.ScriptTarget.ES2022,module:ts.ModuleKind.ESNext}}).outputText;
const {DownloadPreparation,inlineView,reconcileReceipt,toolAction,fraction,downloadDevice}=await import('data:text/javascript;base64,'+Buffer.from(js).toString('base64'));
const missing={installed:false,available:false,canPrepare:true,state:'missing'};
const installed={...missing,installed:true,state:'stopped'};
const idle={phase:'idle',canCancel:false};
const progress={stage:'downloading',index:2,count:3,completedBytes:3,totalBytes:8};
const active={phase:'preparing',canCancel:true,progress};
const occupied={phase:'uncertain',reason:'otherOperation',canCancel:false};
const lost=new Error('transport');
function session(...responses){
 const calls=[],views=[];
 let time=0;
 const rpc=async name=>{
  calls.push(name);
  const next=responses.shift();
  if(next instanceof Error)throw next;
  return next;
 };
 const gate=new DownloadPreparation(rpc,v=>views.push(v),()=>time);
 return {gate,calls,views,now:value=>time=value,view:()=>views.at(-1)};
}
test('missing tools do not start automatically, members have no write action',async()=>{
 const h=session(missing,idle,{...missing,canPrepare:false});
 await h.gate.refresh();assert.equal(h.view().step,'idle');
 await h.gate.refresh();await h.gate.act();assert.equal(h.view().step,'member');
 assert.deepEqual(h.calls,['download.capability','download.preparation','download.capability']);
 assert.equal(downloadDevice({preparationDeviceName:' NAS ',serverPlatform:{os:'macos'}}).name,'NAS');
 assert.equal(downloadDevice({}).computer,false);
});
test('one install, current-package progress, bounded readiness, then actual availability',async()=>{
 const h=session(missing,idle,active,missing,active,installed,installed,{...installed,available:true});
 await h.gate.refresh();await Promise.all([h.gate.act(),h.gate.act()]);
 assert.equal(h.calls.filter(c=>c==='download.prepare').length,1);
 assert.equal(fraction(h.view().progress),3/8);
 assert.equal(fraction({...progress,totalBytes:0}),undefined);
 assert.equal(fraction({...progress,stage:'verifying'}),undefined);
 await h.gate.refresh();assert.equal(h.view().step,'waiting');
 h.now(11000);await h.gate.refresh();assert.equal(h.view().step,'unavailable');
 await h.gate.refresh();assert.deepEqual(h.view(),{step:'ready',announceReady:true});
 assert.equal(h.gate.shouldPoll(),false);
});
test('unavailable on entry never installs again, NVR uses only its own RPCs',async()=>{
 const h=session(installed,installed);
 await h.gate.refresh();await h.gate.act();assert.equal(h.view().step,'unavailable');
 assert.deepEqual(h.calls,['download.capability','download.capability']);
 const calls=[];
 const gate=new DownloadPreparation(async name=>{calls.push(name);return name.endsWith('.capability')?missing:idle},()=>{},()=>0,'nvr');
 await gate.refresh();assert.deepEqual(calls,['nvr.capability','nvr.preparation']);
});
test('disabled inventory without a local install never claims installation or starts a write',async()=>{
 const h=session({...missing,state:'disabled',canPrepare:false});
 await h.gate.refresh();
 assert.equal(h.view().step,'disabled');
 assert.equal(toolAction(h.view()),'refresh');
 assert.deepEqual(h.calls,['download.capability']);
});
test('other installations block only this start, both gates keep reads read-only and recover on release',async()=>{
 for(const moduleId of ['download','nvr']){
  const calls=[],views=[],responses=[missing,occupied,missing,occupied,missing,idle,missing,active];
  const gate=new DownloadPreparation(async method=>{calls.push(method);return responses.shift()},v=>views.push(v),()=>0,moduleId);
  await gate.refresh();assert.deepEqual(views.at(-1),{step:'occupied'});assert.equal(gate.shouldPoll(),true);
  await gate.act('cancel');await gate.act('install');assert.equal(calls.length,2);
  await gate.act('refresh');assert.equal(toolAction(views.at(-1)),'refresh');
  await gate.refresh();assert.equal(views.at(-1).step,'idle');
  await gate.act('refresh');assert.equal(calls.length,6,'stale refresh must not start a download');
  await gate.refresh();assert.equal(toolAction(views.at(-1)),'cancel');
  assert.deepEqual(calls,Array(4).fill([moduleId+'.capability',moduleId+'.preparation']).flat());
 }
});
test('occupied preflight, interrupted read and actual availability never claim this download ran',async()=>{
 const h=session(missing,idle,occupied,missing,occupied,lost,missing,idle,{...installed,available:true});
 await h.gate.refresh();await h.gate.act('install');
 assert.equal(h.view().step,'occupied');await h.gate.refresh();
 assert.equal(h.view().step,'unknown');await h.gate.act('refresh');
 assert.equal(h.view().step,'idle');await h.gate.refresh();
 assert.deepEqual(h.view(),{step:'ready',announceReady:false});
 assert.equal(h.calls.filter(c=>c==='download.prepare').length,1);
});
test('inline occupancy clears optimistic installation but never shows foreign progress, IDs or cancellation',()=>{
 for(const phase of ['uncertain','failed']){
  const write=reconcileReceipt(idle,{phase:'uncertain',canCancel:false},'install');
  const blocked=reconcileReceipt(write,{...occupied,phase,progress,canCancel:true},'install');
  assert.deepEqual(inlineView(blocked,true,false,null),{step:'occupied'});
  assert.equal(toolAction(inlineView(blocked,true,false,null)),'refresh');
  assert.equal(inlineView(blocked,true,true,null).step,'unknown');
  assert.equal(inlineView(blocked,false,false,null).step,'member');
  assert.equal(reconcileReceipt(blocked,idle,'read').phase,'idle');
  assert.equal(reconcileReceipt(write,idle,'read').phase,'uncertain');
 }
});
test('cancel supersedes passive progress reads and cannot be repeated or confused with refresh',async()=>{
 let resolve;
 const h=session(missing,active,new Promise(r=>resolve=r),{...active,cancelState:'requested'},missing,{phase:'cancelled'});
 await h.gate.refresh();const pending=h.gate.refresh();
 assert.equal(toolAction(h.view()),'cancel');
 await Promise.all([h.gate.act('cancel'),h.gate.act('cancel')]);
 resolve(missing);await pending;
 assert.equal(h.view().step,'cancelled');assert.equal(h.calls.filter(c=>c==='download.cancelPreparation').length,1);
 assert.equal(h.calls.filter(c=>c==='download.prepare').length,0);
});
test('unconfirmed write followed by idle cannot be replayed',async()=>{
 const h=session(missing,idle,lost,missing,idle,missing,{phase:'failed'});
 await h.gate.refresh();await h.gate.act();await h.gate.act();
 assert.equal(h.view().step,'unknown');assert.equal(toolAction(h.view()),'refresh');
 await h.gate.act();assert.equal(toolAction(h.view()),'install');
 assert.equal(h.calls.filter(c=>c==='download.prepare').length,1);
});
test('cancel requested, too late and lost receipts do not permit a second cancel',async()=>{
 for(const result of [{...active,cancelState:'requested'},{...active,cancelState:'tooLate'},{...active,cancelState:'alreadyFinished'},lost]){
  const h=session(missing,active,result,missing,active,missing,{phase:'cancelled'});
  await h.gate.refresh();await h.gate.act();
  if(result===lost){assert.equal(h.view().step,'unknown');assert.equal(h.view().progress,progress);await h.gate.act()}
  assert.equal(h.view().step,result.cancelState==='requested'?'cancelling':'downloading');
  assert.equal(toolAction(h.view()),undefined);
  await h.gate.refresh();assert.equal(h.view().step,'cancelled');
  assert.equal(h.calls.filter(c=>c==='download.cancelPreparation').length,1);
 }
});
test('page exit discards late reads and leaves the replacement session alone',async()=>{
 let resolve;
 const h=session(new Promise(r=>resolve=r));
 const pending=h.gate.refresh();h.gate.setVisible(false);h.gate.close();resolve(missing);
 await pending;assert.equal(h.views.length,0);assert.equal(h.calls.length,1);
});
test('inline receipts remain isolated by owner and provider and do not unlock writes after a lost cancellation',()=>{
 const rows={cloudflare:active,ngrok:idle};
 rows.cloudflare=reconcileReceipt(rows.cloudflare,{phase:'uncertain',canCancel:false},'cancel');
 assert.equal(inlineView(rows.cloudflare,true,false,null).progress,progress);
 assert.equal(inlineView(rows.ngrok,true,false,null).step,'idle');
 assert.equal(inlineView(rows.ngrok,false,false,null).step,'member');
 assert.equal(reconcileReceipt(rows.cloudflare,idle,'read').phase,'uncertain');
 const fresh=reconcileReceipt(rows.cloudflare,active,'read');
 assert.equal(toolAction(inlineView(fresh,true,false,null)),undefined);
 assert.equal(inlineView(fresh,true,true,null).step,'unknown');
 assert.equal(toolAction(inlineView({phase:'ready'},true,false,null)),'refresh');
});

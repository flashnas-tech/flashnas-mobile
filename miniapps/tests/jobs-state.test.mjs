import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import vm from 'node:vm';
import ts from 'typescript';
import {parse} from 'svelte/compiler';

// Async ownership tests execute the actual component functions; native rendering is tested separately.
const source=readFileSync('src/BackgroundJobs.svelte','utf8');
const ast=parse(source,{modern:true});
const script=source.slice(ast.instance.content.start,ast.instance.content.end).replace(/^\s*import .*$/gm,'');
const executable=ts.transpileModule(script,{compilerOptions:{target:ts.ScriptTarget.ES2022,module:ts.ModuleKind.None}}).outputText;
function harness(props={}){
 const requests=[];let mount,dispose,tick,back;
 const document={hidden:false,scrollingElement:{scrollTo(){}},addEventListener(){},removeEventListener(){}};
 const context=vm.createContext({$state:x=>x,$props:()=>props,t:x=>x,dateTime:String,Error,
  onMount:fn=>mount=fn,clearInterval(){},document,
  window:{setInterval:fn=>{tick=fn;return 1},addEventListener:(name,fn)=>{if(name==='mini-back')back=fn},removeEventListener(){}},
  rpc:(method,params)=>new Promise((resolve,reject)=>requests.push({method,params,resolve,reject}))});
 vm.runInContext(executable,context);
 return {run:code=>vm.runInContext(code,context),requests,mount(){dispose=mount()},tick(){tick()},destroy(){dispose()},back(){back({preventDefault(){},stopImmediatePropagation(){}})},document};
}
const settle=()=>new Promise(resolve=>setImmediate(resolve));
const job=(run,state='running')=>({jobId:'stable',runId:run,state,displayState:state,scan:{trigger:run==='watch'?'watch':'background',processedFiles:run==='watch'?3:4}});
test('directory detail polls stable job and displays the next background round; hidden/unmounted stops polling',async()=>{
 const h=harness({target:{spaceId:'disk',path:'photos'}});h.mount();
 assert.equal(h.requests[0].method,'management.scanTask');h.requests[0].resolve({job:job('watch','completed')});await settle();
 h.tick();assert.equal(h.requests[1].method,'management.job');assert.equal(h.requests[1].params.jobId,'stable');
 h.requests[1].resolve(job('periodic'));await settle();assert.equal(h.run('selected.runId'),'periodic');assert.equal(h.run('selected.scan.processedFiles'),4);
 h.document.hidden=true;h.tick();assert.equal(h.requests.length,2);
 h.document.hidden=false;h.tick();assert.equal(h.requests.length,3);h.destroy();h.requests[2].resolve(job('stale'));await settle();assert.equal(h.run('selected.runId'),'periodic');h.tick();assert.equal(h.requests.length,3);
});
test('late list replies cannot overwrite a changed filter and failed refresh keeps existing records',async()=>{
 const h=harness();h.mount();h.run("view='history';filter()");
 h.requests[1].resolve({items:[job('history','completed')],pagination:{hasMore:false}});await settle();
 h.requests[0].resolve({items:[job('old')],pagination:{hasMore:true}});await settle();assert.equal(h.run('rows[0].runId'),'history');
 h.tick();h.requests[2].reject(new Error('offline'));await settle();assert.equal(h.run('rows[0].runId'),'history');assert.ok(h.run('error'));
 h.destroy();
});
test('closing a task detail discards a pending get response',async()=>{
 const h=harness();h.mount();h.requests[0].resolve({items:[],pagination:{hasMore:false}});await settle();
 h.run(`open(${JSON.stringify(job('first'))})`);h.run('closeDetail()');h.requests[1].resolve(job('late'));await settle();assert.equal(h.run('selected'),null);h.destroy();
});

test('task detail back returns to the retained list before leaving the jobs page',async()=>{
 let exits=0;const h=harness({onBack:()=>exits++});h.mount();
 h.requests[0].resolve({items:[job('history','completed')],pagination:{hasMore:false}});await settle();
 h.run(`open(${JSON.stringify(job('history','completed'))})`);h.requests[1].resolve(job('history','completed'));await settle();
 h.back();assert.equal(h.run('selected'),null);assert.equal(h.run('rows.length'),1);assert.equal(exits,0);
 h.back();assert.equal(exits,1);h.destroy();
});

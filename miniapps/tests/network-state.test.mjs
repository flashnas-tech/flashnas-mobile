import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import vm from 'node:vm';
import ts from 'typescript';
import {parse} from 'svelte/compiler';
// Actual component functions; controlled bridge/clipboard, not DOM or visual acceptance.
const source=readFileSync('src/Network.svelte','utf8');
const component=parse(source,{modern:true});
let script=source.slice(component.instance.content.start,component.instance.content.end);
const ast=ts.createSourceFile('Network.ts',script,ts.ScriptTarget.Latest,true,ts.ScriptKind.TS);
const replacements=[];
for(const node of ast.statements){
 if(ts.isImportDeclaration(node))replacements.push([node.getStart(ast),node.end,'']);
 if(ts.isVariableStatement(node)&&node.declarationList.declarations.every(d=>d.initializer&&ts.isCallExpression(d.initializer)&&d.initializer.expression.getText(ast)==='$derived'))
  replacements.push([node.getStart(ast),node.end,node.declarationList.declarations.map(d=>`Object.defineProperty(globalThis,${JSON.stringify(d.name.getText(ast))},{get:()=>(${d.initializer.arguments[0].getText(ast)})});`).join('\n')]);
}
for(const [start,end,text] of replacements.sort((a,b)=>b[0]-a[0]))script=script.slice(0,start)+text+script.slice(end);
const executable=ts.transpileModule(script,{compilerOptions:{target:ts.ScriptTarget.ES2022,module:ts.ModuleKind.None}}).outputText;
function harness(){
 const requests=[];let mount,cleanup;
 const timers=new Map();let nextTimer=0;
 const navigator={clipboard:{writeText:async()=>{}}};
 const context=vm.createContext({setTimeout:fn=>{timers.set(++nextTimer,fn);return nextTimer},clearTimeout:id=>timers.delete(id),$state:v=>v,t:k=>k,navigator,onMount:fn=>{mount=fn},offlineQuery:method=>new Promise((resolve,reject)=>requests.push({method,resolve:value=>resolve({source:"live",value}),reject}))});
 vm.runInContext(executable,context);
 return {requests,navigator,expireNotices(){for(const fn of timers.values())fn();timers.clear()},run:s=>vm.runInContext(s,context),read:s=>JSON.parse(JSON.stringify(vm.runInContext(s,context))),mount(){cleanup=mount()},destroy(){cleanup()}};
}
const info=os=>({serverName:'NAS',userName:'alice',platform:{os},smb:{enabled:false,ready:false,error:null,addresses:[],shareName:null},webdav:{enabled:true,ready:true,error:null,addresses:['http://192.168.2.10:39090/dav'],shareName:null}});
test('initial failure remains unknown, retry loads real facts, concurrent refresh is coalesced',async()=>{
 const h=harness(),first=h.run('load()');await h.run('load()');assert.equal(h.requests.length,1);
 assert.equal(h.requests[0].method,'network.sharing');h.requests.shift().reject(Error('offline'));await first;
 assert.equal(h.read('data'),null);assert.equal(h.read('error'),'共享信息暂不可用');assert.equal(h.read('busy'),false);
 const next=h.run('load()');h.requests.shift().resolve(info('macos'));await next;
 assert.equal(h.read('error'),'');assert.equal(h.read('data.userName'),'alice');assert.deepEqual(h.read('disks'),['Macintosh HD']);
 const failed=h.run('load()');h.requests.shift().reject(Error('offline'));await failed;
 assert.equal(h.read('error'),'共享信息暂不可用');assert.equal(h.read('data.userName'),'alice');
});
test('directory examples follow NAS OS rather than phone, unknown OS invents no disks',async()=>{
 const h=harness();for(const [os,disks] of [['windows',['C:','D:']],['linux',['/']],['unknown',[]]]){
  const pending=h.run('load()');h.requests.shift().resolve(info(os));await pending;assert.deepEqual(h.read('disks'),disks);
 }
});
test('clipboard confirms only success, rejected or absent API offers manual copy',async()=>{
 const h=harness();let copied;h.navigator.clipboard.writeText=async value=>{copied=value};
 await h.run("copy('smb://192.168.2.10')");assert.equal(copied,'smb://192.168.2.10');assert.equal(h.read('notice'),'已复制');
 h.navigator.clipboard.writeText=async()=>{throw Error('denied')};await h.run("copy('x')");assert.equal(h.read('notice'),'请长按地址选择并复制');
 delete h.navigator.clipboard;await h.run("copy('x')");assert.equal(h.read('notice'),'请长按地址选择并复制');
 h.expireNotices();assert.equal(h.read('notice'),'');
});
test('unmounted component ignores delayed account facts and clipboard completion',async()=>{
 const h=harness();h.mount();const request=h.requests.shift();h.destroy();request.resolve(info('macos'));await new Promise(r=>setImmediate(r));assert.equal(h.read('data'),null);
 await h.run("copy('x')");assert.equal(h.read('notice'),'');
});

test('SMB unavailable hides even stale addresses while WebDAV remains usable, recovery refreshes readiness',async()=>{
 const h=harness(),failed=info('windows');
 failed.smb={enabled:true,ready:false,error:'bind failed',addresses:['smb://stale'],shareName:'Files'};
 let pending=h.run('load()');h.requests.shift().resolve(failed);await pending;
 assert.equal(h.read('serviceStatus(data.smb)'),'暂不可用');
 assert.equal(h.read('serviceReady(data.smb)'),false);
 assert.deepEqual(h.read('serviceAddresses(data.smb)'),[]);
 assert.equal(h.read('serviceStatus(data.webdav)'),'已启用');
 assert.deepEqual(h.read('serviceAddresses(data.webdav)'),failed.webdav.addresses);
 pending=h.run('load()');h.requests.shift().reject(Error('offline'));await pending;
 assert.equal(h.read('serviceStatus(data.smb)'),'上次状态');
 assert.equal(h.read('serviceStatus(data.webdav)'),'上次状态');
 const recovered=info('windows');
 recovered.smb={enabled:true,ready:true,error:null,addresses:['smb://192.168.2.10'],shareName:'Files'};
 pending=h.run('load()');h.requests.shift().resolve(recovered);await pending;
 assert.equal(h.read('serviceStatus(data.smb)'),'已启用');
 assert.deepEqual(h.read('serviceAddresses(data.smb)'),recovered.smb.addresses);
 pending=h.run('load()');h.requests.shift().resolve(info('windows'));await pending;
 assert.equal(h.read('serviceStatus(data.smb)'),'未启用');
 assert.deepEqual(h.read('serviceAddresses(data.smb)'),[]);
});

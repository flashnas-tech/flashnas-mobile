import test from 'node:test';
import assert from 'node:assert/strict';
import vm from 'node:vm';
import {readFileSync} from 'node:fs';
import {transformSync} from 'esbuild';
test('system selection uses bounded interaction deadline, network calls keep their deadline',()=>{
 const delays=[],sent=[];
 const window={MiniNative:{postMessage:raw=>sent.push(JSON.parse(raw))},setTimeout:(_fn,delay)=>{delays.push(delay);return delays.length},addEventListener:()=>{}};
 const context={window,Map,Promise,Error,JSON,clearTimeout:()=>{},exports:{},module:{exports:{}}};
 vm.runInNewContext(transformSync(readFileSync('src/host.ts','utf8'),{loader:'ts',format:'cjs'}).code,context);
 const calls=['sync.localDirectories','sync.localImport','sync.localExport','sync.status','sync.localJoin'].map(method=>context.module.exports.rpc(method));
 assert.deepEqual(delays,[600000,600000,600000,45000,45000]);
 for(const request of sent)window.MiniNative.onmessage({data:JSON.stringify({id:request.id,result:{cancelled:true}})});
 return Promise.all(calls);
});

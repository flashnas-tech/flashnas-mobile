import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import vm from 'node:vm';
import ts from 'typescript';
import {parse} from 'svelte/compiler';

// Run the component's actual functions with controlled bridge replies. Runes are
// synchronous state/getters here: this tests async ownership and template branch
// predicates, not Svelte scheduling, DOM rendering, layout or native playback.
const source=readFileSync('src/Nvr.svelte','utf8');
const component=parse(source,{modern:true});
const script=source.slice(component.instance.content.start,component.instance.content.end);
const ast=ts.createSourceFile('Nvr.ts',script,ts.ScriptTarget.Latest,true,ts.ScriptKind.TS);
const replacements=[];
for(const node of ast.statements){
 if(ts.isImportDeclaration(node))replacements.push([node.getStart(ast),node.end,'']);
 if(ts.isVariableStatement(node)){
  const declarations=node.declarationList.declarations;
  if(declarations.every(d=>d.initializer&&ts.isCallExpression(d.initializer)&&d.initializer.expression.getText(ast)==='$derived')){
   replacements.push([node.getStart(ast),node.end,declarations.map(d=>
    `Object.defineProperty(globalThis,${JSON.stringify(d.name.getText(ast))},{get:()=>(${d.initializer.arguments[0].getText(ast)})});`).join('\n')]);
  }
 }
}
let executable=script;
for(const [start,end,text] of replacements.sort((a,b)=>b[0]-a[0]))executable=executable.slice(0,start)+text+executable.slice(end);
executable=ts.transpileModule(executable,{compilerOptions:{target:ts.ScriptTarget.ES2022,module:ts.ModuleKind.None}}).outputText;

// Collect actual branch conditions leading to the three affected presentation
// messages. This fails if a later edit renders an empty/zero state unconditionally.
const keys=new Set(['摄像头概况','暂无摄像头','当天没有录像']);
const branches=new Map([...keys].map(key=>[key,[]]));
function collect(node,conditions=[]){
 if(!node||typeof node!=='object')return;
 if(node.type==='IfBlock'){
  const expression=source.slice(node.test.start,node.test.end);
  collect(node.consequent,[...conditions,expression]);
  collect(node.alternate,[...conditions,`!(${expression})`]);return;
 }
 if(node.type==='ExpressionTag'&&node.expression?.type==='CallExpression'&&node.expression.callee.name==='t'){
  const key=node.expression.arguments[0]?.value;
  if(keys.has(key))branches.get(key).push(conditions);
 }
 for(const [key,value] of Object.entries(node)){
  if(['loc','test','expression'].includes(key))continue;
  if(Array.isArray(value))value.forEach(item=>collect(item,conditions));
  else if(value&&typeof value==='object')collect(value,conditions);
 }
}
collect(component.fragment);
for(const key of keys)assert.ok(branches.get(key).length,`Template message not found: ${key}`);
const settle=()=>new Promise(resolve=>setImmediate(resolve));
function harness(media, listDirectory){
 const requests=[];let mount,cleanup;
 const context=vm.createContext({
  $state:value=>value,crypto:{randomUUID:()=>String(Math.random())},t:key=>key,number:String,dateTime:String,locale:'zh',
  spacePathLabel:(_spaces,target)=>target.path,
  entries:[{id:'model-a',providerId:'xiaomi'}],
  cameraName:entry=>entry.id,cameraSearch:()=>[],cameraSetup:()=>({canonicalProviderId:'xiaomi',setupMethod:'vendor-account'}),extraCameraFields:()=>[],
  onMount:fn=>{mount=fn;},clearInterval(){},
  window:{addEventListener(){},removeEventListener(){},setInterval(){return 1;},clearInterval(){}},
  document:{hidden:false},host:async (method,params)=>method==='context'?{admin:true,tracksDownloads:!!media}:method==='fs.list'?(listDirectory?listDirectory(params):{spaces:[]}):media(method,params),
  rpc:(method,params)=>new Promise((resolve,reject)=>requests.push({method,params,resolve,reject})),
 });
 vm.runInContext(executable,context);
 return {
  run:expression=>vm.runInContext(expression,context),
  read:expression=>JSON.parse(JSON.stringify(vm.runInContext(expression,context))),
  request(method){const index=requests.findIndex(request=>request.method===method);assert.notEqual(index,-1,`Missing ${method}`);return requests.splice(index,1)[0];},
  visible(key){return branches.get(key).some(conditions=>conditions.every(expression=>!!vm.runInContext(expression,context)));},
  mount(){cleanup=mount();},destroy(){cleanup();},requests,
 };
}
const camera=id=>({cameraId:id,name:id,recording:false});
test('creating a recording folder opens the returned location without changing the camera',async()=>{
 const h=harness(undefined,()=>({files:[]}));
 h.run("directory={spaceId:'personal',path:'video'};folderName='camera';creatingFolder=true");
 const operation=h.run('createFolder()');
 const request=h.request('storage.mkdir');
 assert.equal(request.params.name,'camera');
 assert.equal(request.params.parent.path,'video');
 request.resolve({location:{spaceId:'personal',path:'video/camera'}});
 await operation;
 assert.equal(h.read('directory.path'),'video/camera');
 assert.equal(h.requests.length,0);
});
test('failed folder creation preserves the parent and entered name',async()=>{
 const h=harness();
 h.run("directory={spaceId:'personal',path:'video'};folderName='existing';creatingFolder=true");
 const operation=h.run('createFolder()');
 h.request('storage.mkdir').reject(Error('already exists'));
 await operation;
 assert.equal(h.read('folderName'),'existing');
 assert.equal(h.read('directory.path'),'video');
 assert.ok(h.read('folderError'));
});
test('device enumeration failure does not hide spaces on returning to roots',async()=>{
 const h=harness(undefined,p=>{
   if(p.includeDevices)throw Error('unavailable');
   return {spaces:[{spaceId:'personal',kind:'personal',roots:[''],writable:true}]};
 });
 await h.run('browse()');assert.equal(h.read('directories.length'),1);
 await h.run('openDevices()');assert.ok(h.read('error'));
 await h.run('browse()');assert.equal(h.read('directories[0].target.spaceId'),'personal');
});
async function seeded(){
 const h=harness(),loading=h.run('load()');await settle();
 h.request('nvr.cameras.list').resolve({items:[camera('a'),camera('b')]});await settle();
 h.request('nvr.recordings.list').resolve({items:[{recordingId:'a-clip'}]});await loading;
 return h;
}

test('single camera has one identity and a compact, admin-only mode row',async()=>{
 const h=harness();
 h.run("camerasLoaded=true;cameras=[{cameraId:'one',name:'Study',online:true}];selected='one'");
 assert.equal(h.visible('摄像头概况'),false);
 assert.match(source, /\{#if cameras.length===1 && camera\}[\s\S]*?\{camera.name\}/);
 assert.match(source, /\{#if cameras.length>1\}\s*<div class="camera-list">/);
 assert.match(source, /\{#if admin\}\s*<div class="camera-modes">[\s\S]*?setMode\('replay'\)[\s\S]*?sheet='manage'/);
 assert.ok(!source.includes('t("查看录像")'));
 h.run("cameras.push({cameraId:'two',name:'Studio'})");
 assert.equal(h.visible('摄像头概况'),true);
});

test('NVR query-state: pending/failure are unknown; only confirmed zero renders empty/count',async()=>{
 const h=harness(),loading=h.run('load()');await settle();
 assert.equal(h.visible('摄像头概况'),false);assert.equal(h.visible('暂无摄像头'),false);
 h.request('nvr.cameras.list').reject(new Error('offline'));await loading;
 assert.equal(h.read('queryError'),'无法获取摄像头信息');
 assert.equal(h.visible('摄像头概况'),false);assert.equal(h.visible('暂无摄像头'),false);
 const retry=h.run('load()');await settle();
 assert.equal(h.visible('暂无摄像头'),false);
 h.request('nvr.cameras.list').resolve({items:[]});await retry;
 assert.equal(h.read('queryError'),'');assert.equal(h.visible('摄像头概况'),true);
 assert.equal(h.visible('暂无摄像头'),true);assert.equal(h.read('cameras.length'),0);
});

test('NVR query-state: failed refresh preserves cameras and does not clear operation error',async()=>{
 const h=await seeded();h.run("error='control rejected'");
 const refresh=h.run('load()');await settle();h.request('nvr.cameras.list').reject(new Error('offline'));await refresh;
 assert.deepEqual(h.read('cameras.map(c=>c.cameraId)'),['a','b']);
 assert.equal(h.visible('摄像头概况'),true);assert.equal(h.visible('暂无摄像头'),false);
 assert.equal(h.read('error'),'control rejected');
 h.run('addCamera();reselectModel();closeSheet()');
 assert.equal(h.read('queryError'),'无法获取摄像头信息');
});

test('NVR recordings: old camera/day replies and finally cannot replace or unlock the new scope',async()=>{
 const h=await seeded();h.run("mode='replay'");
 const failedRefresh=h.run('loadRecordings()');h.request('nvr.recordings.list').reject(new Error('record refresh failed'));await failedRefresh;
 assert.deepEqual(h.read('records'),[{recordingId:'a-clip'}]);assert.equal(h.visible('当天没有录像'),false);
 const old=h.run('loadRecordings()'),a=h.request('nvr.recordings.list');
 const change=h.run("choose('b')");await settle();
 assert.equal(h.read('records.length'),0);assert.equal(h.visible('当天没有录像'),false);
 h.request('nvr.cameras.list').resolve({items:[camera('a'),camera('b')]});await settle();
 const b=h.request('nvr.recordings.list');assert.equal(b.params.cameraId,'b');
 a.resolve({items:[{recordingId:'stale-a'}]});await old;
 assert.equal(h.read('recordsLoading'),true);assert.equal(h.read('records.length'),0);
 b.resolve({items:[{recordingId:'b-current'}]});await change;
 const previousDay=h.run('loadRecordings()'),d1=h.request('nvr.recordings.list');
 const newDay=h.run("day='2030-01-02';loadRecordings()"),d2=h.request('nvr.recordings.list');
 d1.reject(new Error('old date failed'));await previousDay;
 assert.equal(h.read('recordsLoading'),true);assert.equal(h.read('recordsError'),'');
 assert.equal(h.read('records.length'),0);assert.equal(h.visible('当天没有录像'),false);
 d2.resolve({items:[]});await newDay;assert.equal(h.visible('当天没有录像'),true);
 const failed=h.run('loadRecordings()');h.request('nvr.recordings.list').reject(new Error('failed'));await failed;
 assert.equal(h.visible('当天没有录像'),false);
});

for(const outcome of ['success','challenge','failure'])test(`NVR model-reselect: old ${outcome} cannot replace B or release its discovery`,async()=>{
 const h=harness();h.run("search='小米';selectCamera({id:'a',providerId:'xiaomi'});address='secret';username='user';password='secret';region='eu';options={apiKey:'secret'};answer='code';setupId='old';acceptLimited=true");
 const first=h.run('discover({preventDefault(){}})'),a=h.request('nvr.cameras.discover');
 h.run("reselectModel();selectCamera({id:'b',providerId:'xiaomi'})");
 assert.equal(h.read('search'),'小米');
 assert.deepEqual(h.read('[address,username,password,region,options,answer,challenge,setupId,found,acceptLimited]'),['','','','cn',{},'',null,null,[],false]);
 h.run("username='B';password='B-password'");
 const second=h.run('discover({preventDefault(){}})'),b=h.request('nvr.cameras.discover');
 if(outcome==='failure')a.reject(new Error('old failure'));
 else a.resolve({items:[{discoveryId:'old'}],challenge:outcome==='challenge'?{image:'old'}:null,setupId:'old'});
 await first;
 assert.equal(h.read('sheet'),'credentials');assert.equal(h.read('chosen.id'),'b');
 assert.equal(h.read('discoveryBusy'),true);assert.equal(h.read('error'),'');
 assert.equal(h.read('challenge'),null);assert.deepEqual(h.read('found'),[]);
 b.resolve({items:[{discoveryId:'B'}],challenge:null,setupId:'B'});await second;
 assert.equal(h.read('sheet'),'found');assert.equal(h.read('discoveryBusy'),false);
 assert.deepEqual(h.read('found'),[{discoveryId:'B'}]);
 assert.equal(h.read('password'),'');assert.deepEqual(h.read('options'),{});
});

test('NVR model-reselect: reselecting same model invalidates old reply; closing and unmount ignore late discovery',async()=>{
 const h=harness();h.mount();await settle();h.request('nvr.cameras.list').resolve({items:[]});await settle();
 h.run("search='021';selectCamera({id:'a',providerId:'xiaomi'})");
 const old=h.run('discover({preventDefault(){}})'),a=h.request('nvr.cameras.discover');
 h.run("reselectModel();selectCamera({id:'a',providerId:'xiaomi'})");
 const current=h.run('discover({preventDefault(){}})'),same=h.request('nvr.cameras.discover');
 a.resolve({items:[{discoveryId:'stale'}],challenge:null});await old;
 assert.equal(h.read('discoveryBusy'),true);assert.equal(h.read('sheet'),'credentials');
 h.run('closeSheet()');same.resolve({items:[],challenge:{image:'late'},setupId:'late'});await current;
 assert.equal(h.read('sheet'),'');assert.equal(h.read('challenge'),null);
 h.run("addCamera();selectCamera({id:'b',providerId:'xiaomi'})");
 const leaving=h.run('discover({preventDefault(){}})'),late=h.request('nvr.cameras.discover');h.destroy();
 late.reject(new Error('after unmount'));await leaving;
 assert.equal(h.read('error'),'');assert.equal(h.read('discoveryBusy'),false);
 assert.equal(h.requests.length,0,'reselect/close must not issue discover or bind');
});

test('expired challenge offers renewal without losing account input',async()=>{
 const h=harness();h.run("selectCamera({id:'a',providerId:'xiaomi'});username='account';password='secret';challenge={image:'sample'};setupId='expired';answer='user-input'");
 const submission=h.run('discover({preventDefault(){}})');h.request('nvr.cameras.discover').reject(h.run("new Error('not_found')"));await submission;assert.equal(h.read('error'),'验证已过期，请重新获取验证码');
 h.run('restartChallenge()');const renewed=h.request('nvr.cameras.discover');
 assert.equal(renewed.params.username,'account');assert.equal(renewed.params.password,'secret');assert.equal(renewed.params.challenge,null);assert.equal(renewed.params.setupId,null);
 renewed.resolve({items:[],setupId:'new',challenge:{image:'new-image'}});await settle();
 assert.equal(h.read('setupId'),'new');assert.equal(h.read('answer'),'');assert.equal(h.read('sheet'),'credentials');
});

 test('batch binding preserves successful items and retries only failed item with the same ID',async()=>{
 const h=harness();h.run("sheet='found';found=[{discoveryId:'one',name:'One'},{discoveryId:'two',name:'Two'}];selectedDiscoveries=['one','two'];contextLoaded=true;admin=true");
 const first=h.run('bindSelected()');const a=h.request('nvr.cameras.bindDiscovered');a.resolve(camera('one'));await settle();
 const b=h.request('nvr.cameras.bindDiscovered');b.reject(new Error('lost response'));await settle();
 h.request('nvr.cameras.list').resolve({items:[camera('one')]});await settle();h.request('nvr.recordings.list').resolve({items:[]});await first;
 assert.equal(h.read('sheet'),'found');assert.deepEqual(h.read('addedDiscoveries'),['one']);assert.deepEqual(h.read('selectedDiscoveries'),['two']);
 const retry=h.run('bindSelected()'),same=h.request('nvr.cameras.bindDiscovered');assert.equal(same.params.cameraId,b.params.cameraId);same.resolve(camera('two'));await settle();
 h.request('nvr.cameras.list').resolve({items:[camera('one'),camera('two')]});await settle();h.request('nvr.recordings.list').resolve({items:[]});await retry;
 assert.deepEqual(h.read('addedDiscoveries'),['one','two']);assert.deepEqual(h.read('bindFailures'),{});assert.equal(h.read('sheet'),'found');
 });

test('recording tap hands the selected target to the native player once',async()=>{
 const calls=[],h=harness((op,args)=>{calls.push([op,args]);return {}});
 h.run("cameras=[{cameraId:'a'}];selected='a';mode='replay';playRecording({recordingId:'second',target:{path:'second.mp4'},durationSeconds:30})");
 await settle();assert.equal(calls.length,1);assert.equal(calls[0][0],'media.play');assert.equal(calls[0][1].target.path,'second.mp4');
});

test('download is separate from playback, debounced while submitting, and saved only after task success',async()=>{
 const calls=[];let finish,state='QUEUED';
 const h=harness((op,args)=>{
  calls.push(op);
  if(op==='transfer.download')return new Promise(resolve=>{finish=resolve});
  if(op==='transfer.downloadStates')return {second:state};
  throw Error(op);
 });
 h.run("tracked=true;mode='replay';records=[{recordingId:'second',target:{path:'two.mp4'}}]");
 const pending=h.run('downloadRecording(records[0])');await h.run('downloadRecording(records[0])');
 assert.deepEqual(calls,['transfer.download']);finish({state});await pending;await settle();
 assert.equal(h.read('states.second'),'QUEUED');state='SUCCEEDED';await h.run('sampleDownloads()');
 assert.equal(h.read('states.second'),'SUCCEEDED');await h.run('downloadRecording(records[0])');
 assert.equal(calls.filter(op=>op==='transfer.download').length,1);
});

test('recording receipts require a readable copy and open by id without submitting another task',async()=>{
 const opens=[];
 let receipt={state:'RUNNING',received:3,total:8};
 const h=harness((op,params)=>{
  if(op==='transfer.downloadStates'){
   assert.equal(params.details,true);
   return {second:receipt};
  }
  assert.equal(op,'transfer.download');
  opens.push({...params});
  return {state:'MISSING'};
 });
 h.run("tracked=true;detailed=true;mode='replay';records=[{recordingId:'second'}]");
 await h.run('sampleDownloads(true)');
 assert.deepEqual(h.read('receipts.second'),receipt);
 receipt={state:'SUCCEEDED'};
 await h.run('sampleDownloads()');
 assert.equal(h.read('states.second'),'UNAVAILABLE');
 await h.run("openRecording('second')");
 assert.equal(opens.length,0);
 receipt={state:'SUCCEEDED',location:'Download/FlashNAS'};
 await h.run('sampleDownloads(true)');
 assert.equal(h.read('states.second'),'SUCCEEDED');
 await h.run('downloadRecording(records[0])');
 await h.run("openRecording('second')");
 assert.deepEqual(opens,[{recordingId:'second',open:true}]);
 assert.equal(h.read('states.second'),'MISSING');
 assert.deepEqual(h.read('receipts'),{});
 assert.equal(h.read('playbackOpening'),false);
});

test('a delayed local receipt cannot repopulate another camera or date',async()=>{
 let finish;
 const h=harness(()=>new Promise(resolve=>{finish=resolve}));
 h.run("tracked=true;detailed=true;mode='replay';recordsScope='first';records=[{recordingId:'a'}]");
 const pending=h.run('sampleDownloads(true)');
 h.run("recordsScope='second';resetDownloads();records=[{recordingId:'b'}]");
 finish({a:{state:'SUCCEEDED',location:'Download/FlashNAS'}});
 await pending;
 assert.deepEqual(h.read('receipts'),{});
 assert.deepEqual(h.read('states'),{});
 assert.equal(h.read('refreshAll'),true);
});

test('a playback retry opens the same recording once and clears the error after success',async()=>{
 const calls=[];let finish;
 const h=harness((op,args)=>{
  assert.equal(op,'media.play');calls.push(args.target.path);
  if(calls.length===1)throw Error('unavailable');
  return new Promise(resolve=>{finish=resolve});
 });
 h.run("cameras=[{cameraId:'a'}];selected='a';mode='replay';selectRecording({recordingId:'r',target:{path:'clip.mp4'}})");
 await h.run('play()');assert.equal(h.read('playbackError'),'视频暂不可用');
 const retry=h.run('play()');await h.run('play()');await settle();
 assert.deepEqual(calls,['clip.mp4','clip.mp4']);finish();await retry;
 assert.equal(h.read('playbackError'),'');
 h.run("playbackError='视频暂不可用';selectRecording({recordingId:'other',target:{path:'other.mp4'}})");
 assert.equal(h.read('playbackError'),'');
});

test('preview is read-only and saving submits the current host independently',async()=>{
 const h=await seeded();
 h.run("cameras[0].editableHost='192.168.1.16';editAddress();newHost='192.168.1.23'");
 const preview=h.run('previewAddress()');await settle();
 const request=h.request('nvr.cameras.previewHost');
 assert.deepEqual({...request.params},{cameraId:'a',host:'192.168.1.23'});
 assert.equal(h.requests.length,0);
 request.resolve({ticket:'qa-ticket',jpeg:'qa-image'});await preview;
 h.run("newHost='192.168.1.24';hostPreview=null");
 const save=h.run('submitAddress({preventDefault(){}})');await settle();
 const change=h.request('nvr.cameras.changeHost');assert.deepEqual({...change.params},{cameraId:'a',host:'192.168.1.24'});
 change.resolve({});await settle();h.request('nvr.cameras.list').resolve({items:[]});await save;
 assert.equal(h.read('sheet'),'');
});

test('opening remembered recording folder prepares it before listing, ordinary browsing only lists', async()=>{
 const listed=[];
 const h=harness(undefined,params=>{listed.push(params.target.path);return {files:[],pagination:{hasMore:false}}});
 h.run("selected='cam'; cameras=[{cameraId:'cam',destination:{spaceId:'personal',path:'house/NVR'}}]");
 const opened=h.run('browse(camera.destination,1,true)');
 await settle();
 const prepare=h.request('nvr.cameras.destination');
 assert.equal(prepare.params.destination.path,'house/NVR');
 assert.deepEqual(listed,[]);
 prepare.resolve({});await opened;
 assert.deepEqual(listed,['house/NVR']);
 await h.run("browse({spaceId:'personal',path:'other'})");
 assert.deepEqual(listed,['house/NVR','other']);
 assert.equal(h.requests.length,0);
});

test('failed folder preparation is retryable and closing the picker discards a late success',async()=>{
 const listed=[];
 const h=harness(undefined,params=>{listed.push(params.target.path);return {files:[]}});
 h.run("selected='cam'; cameras=[{cameraId:'cam',destination:{spaceId:'personal',path:'house/NVR'}}]");
 const opening=h.run('browse(camera.destination,1,true)');
 h.request('nvr.cameras.destination').reject(Error('offline'));
 await opening;
 assert.ok(h.read('error'));
 const retry=h.run('browse(directoryRequest.target,directoryRequest.page,directoryRequest.prepareSaved)');
 const pending=h.request('nvr.cameras.destination');
 h.run('closeSheet()');
 pending.resolve({});await retry;
 assert.deepEqual(listed,[]);
 assert.equal(h.read('sheet'),'');
});

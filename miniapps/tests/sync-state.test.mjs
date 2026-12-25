import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import vm from 'node:vm';
import ts from 'typescript';
import {parse} from 'svelte/compiler';

// Run the component's own event handlers against deferred bridge responses.
// This covers request ordering and state, not DOM scheduling or native I/O.
const source=readFileSync('src/Sync.svelte','utf8');
const rootText=JSON.parse(readFileSync('src/locales/sync-nas-root.json','utf8'));
const sharedText=JSON.parse(readFileSync('src/locales/sync-shared.json','utf8'));
const {instance}=parse(source,{modern:true});
const script=source.slice(instance.content.start,instance.content.end);
const ast=ts.createSourceFile('Sync.ts',script,ts.ScriptTarget.Latest,true,ts.ScriptKind.TS);
let body=script;
for(const node of [...ast.statements].reverse()){
 let replacement='';
 if(ts.isVariableStatement(node)){
  const declarations=node.declarationList.declarations;
  if(!declarations.every(d=>d.initializer&&ts.isCallExpression(d.initializer)&&d.initializer.expression.getText(ast)==='$derived'))continue;
  replacement=declarations.map(d=>'Object.defineProperty(globalThis,'+JSON.stringify(d.name.getText(ast))+
    ',{get:()=>('+d.initializer.arguments[0].getText(ast)+')});').join('\n');
 }else if(!ts.isImportDeclaration(node))continue;
 body=body.slice(0,node.getStart(ast))+replacement+body.slice(node.end);
}
const executable=ts.transpileModule(body,{compilerOptions:{target:ts.ScriptTarget.ES2022,module:ts.ModuleKind.None}}).outputText;
const settle=()=>new Promise(resolve=>setImmediate(resolve));
const cap={enabled:true,installed:true,folderSnapshots:true,sharedFolder:true,rootReview:true};
function snapshot(id='a',state='upToDate',overrides={}){
 return {
  server:{folderId:id,available:true,revision:8,state:'waiting',location:{spaceId:'p',path:'nas/'+id},
   pendingFiles:0,pendingBytes:0,devices:[{enrollmentId:'me',name:'phone',connected:true},{enrollmentId:'other',name:'other',connected:false}]},
  local:{joined:true,available:true,locationSupported:true,locationBound:true,localPath:'/phone/'+id,state,
   connectionPath:'directIpv4',receiveItems:0,sendItems:0,pendingFiles:0,pendingBytes:0,...overrides}
 };
}
const unjoined=()=>snapshot('b','disabled',{joined:false,locationBound:false,localPath:undefined});
const listing=(...folders)=>({source:'live',value:{available:true,folders}});
const dirs=(extra={})=>({path:'/phone/a',parent:'/phone',canSelect:true,directories:[],hasMore:false,...extra});
const prepJs=ts.transpileModule(readFileSync('src/downloadPreparation.ts','utf8'),{compilerOptions:{target:ts.ScriptTarget.ES2022,module:ts.ModuleKind.ESNext}}).outputText;
const {reconcileReceipt}=await import('data:text/javascript;base64,'+Buffer.from(prepJs).toString('base64'));
function page(inline=false){
 const requests=[],calls=[];
 let mount,cleanup,visibility,tick;
 const document={documentElement:{lang:'en'},visibilityState:'visible',
  addEventListener(name,fn){if(name==='visibilitychange')visibility=fn},
  removeEventListener(){visibility=null}};
 const context=vm.createContext({
  TextEncoder,$state:Object.assign(x=>x,{raw:x=>x}),$props:()=>inline?{preparationUi:{}}:{},reconcileReceipt,onMount:fn=>{mount=fn},
  setInterval(fn,ms){assert.equal(ms,3000);tick=fn;return 1},clearInterval(){tick=null},
  window:{addEventListener(){},removeEventListener(){}},document,Error,
  crypto:{getRandomValues:bytes=>bytes.fill(7)},t:key=>key,
  sharedText,reuseText:{en:[]},rootText,
  host:async method=>{assert.equal(method,'fs.list');return {spaces:[{spaceId:'p',name:'private'}],files:[]}},
  rpc:(method,params={})=>new Promise((resolve,reject)=>{
   calls.push(method);requests.push({method,params,resolve,reject});
  }),
 });
 vm.runInContext(executable,context);
 const run=expression=>vm.runInContext(expression,context);
 const read=expression=>JSON.parse(JSON.stringify(run(expression)));
 function take(method){
  const req=requests.shift();
  assert.equal(req?.method,method,'expected '+method+', saw '+req?.method);
  return req;
 }
 async function reply(method,value){const req=take(method);req.resolve(value);await settle();return req.params}
 async function fail(method,code='timeout'){take(method).reject(Error(code));await settle()}
 async function open(row){
  run('choose('+JSON.stringify(row.server.folderId)+')');
  await reply('sync.capability',cap);
  const params=await reply('sync.status',row);
  assert.equal(params.folderId,row.server.folderId);
 }
 return {run,read,requests,calls,take,reply,fail,open,
  mount(){cleanup=mount()},destroy(){cleanup()},tick(){tick()},
  visible(show){document.visibilityState=show?'visible':'hidden';visibility()},
 };
}

test('sync installation observes occupation without writing, then offers an explicit install',async()=>{
 const p=page(true);p.mount();
 await p.reply('sync.capability',{...cap,installed:false,canPrepare:true});
 await p.reply('sync.preparation',{phase:'uncertain',reason:'otherOperation',canCancel:false});
 await p.run("runPreparation('install')");await p.run("runPreparation('cancel')");
 p.tick();await p.reply('sync.preparation',{phase:'idle',canCancel:false});
 assert.equal(p.run('preparation.phase'),'idle');assert.equal(p.calls.includes('sync.prepare'),false);
 p.run("runPreparation('install')");await p.reply('sync.prepare',{phase:'preparing',canCancel:false});
 assert.equal(p.calls.filter(x=>x==='sync.prepare').length,1);p.destroy();
});
test('sync cancel supersedes polling and ignores a late cancellable read',async()=>{
 const p=page(true);p.mount();const live={phase:'preparing',canCancel:true};
 await p.reply('sync.capability',{...cap,installed:false,canPrepare:true});
 await p.reply('sync.preparation',live);p.tick();
 const stale=p.take('sync.preparation');
 p.run("runPreparation('cancel')");await p.run("runPreparation('cancel')");
 await p.reply('sync.cancelPreparation',{...live,canCancel:false,cancelState:'requested'});
 stale.resolve(live);await settle();assert.equal(p.run('preparation.canCancel'),false);
 assert.equal(p.run('preparation.cancelState'),'requested');
 assert.equal(p.calls.filter(x=>x==='sync.cancelPreparation').length,1);p.destroy();
});
test('a failed list drops completed rows, directions and peer connection evidence until fresh results',async()=>{
 const p=page();p.mount();
 await p.reply('sync.capability',cap);
 assert.equal((await p.reply('sync.list',listing(snapshot()))).offlineSnapshot,1);
 assert.equal(p.run('folderStatus(folders[0])'),'与这台 NAS 已同步');
 p.tick();p.tick();
 await p.reply('sync.capability',cap);await p.fail('sync.list');
 assert.ok(p.run('error'));
 assert.deepEqual(p.read('[folderStatus(folders[0]),folders[0].local.receiveItems,folders[0].local.sendItems,folders[0].server.pendingBytes,folders[0].server.devices[0].connected]'),
  ['状态未知',null,null,null,null]);
 assert.equal(p.requests.length,0);
 p.tick();await p.reply('sync.capability',cap);await p.reply('sync.list',listing(snapshot('a','syncing')));
 assert.equal(p.run('folderStatus(folders[0])'),'正在同步');
 assert.equal(p.run('error'),'');
 p.tick();await p.reply('sync.capability',cap);await p.reply('sync.list',listing(snapshot(),snapshot()));
 assert.ok(p.run('error'));assert.equal(p.run('folders.length'),1);
 p.destroy();
});

test('detail drops completion on capability failure, permits local pause and never repeats a missing write receipt',async()=>{
 const p=page();await p.open(snapshot());
 p.run('load()');await p.fail('sync.capability');
 assert.deepEqual(p.read('[data.local.state,data.local.sendItems,data.local.pendingBytes,data.local.connectionPath,data.server.devices[1].connected]'),
  ['unknown',null,null,null,null]);
 await p.run("command('sync.localScan')");assert.equal(p.requests.length,0);
 p.run("command('sync.localPause',{paused:true})");
 await p.reply('sync.localPause',{});await p.reply('sync.capability',cap);await p.fail('sync.status');
 assert.equal(p.run('data.local.state'),'paused');
 await p.run("command('sync.localPause',{paused:false})");assert.equal(p.requests.length,0);
 p.run("confirm='leave';command('sync.localLeave')");
 await p.fail('sync.localLeave');await p.reply('sync.capability',cap);await p.fail('sync.status');
 assert.ok(p.run('notice'));assert.equal(p.run('confirm'),null);
 assert.equal(p.calls.filter(x=>x==='sync.localLeave').length,1);
});

test('old detail, invalidated polling and post-unmount replies cannot restore a previous completion',async()=>{
 const p=page();p.mount();const old=p.take('sync.capability');
 await p.open(snapshot('b','scanning'));
 old.resolve(cap);await settle();assert.equal(p.requests.length,0);
 p.tick();await p.reply('sync.capability',cap);const late=p.take('sync.status');
 p.visible(false);assert.equal(p.run('data.local.state'),'unknown');
 p.visible(true);await p.reply('sync.capability',cap);await p.reply('sync.status',snapshot('b','syncing'));
 late.resolve(snapshot('b'));await settle();assert.equal(p.run('data.local.state'),'syncing');
 p.tick();await p.reply('sync.capability',cap);const pending=p.take('sync.status');
 p.destroy();pending.resolve(snapshot('b'));await settle();assert.equal(p.run('data.local.state'),'syncing');
});

test('session loss from a read, picker or write clears account data and rejects late observations',async()=>{
 for(const kind of ['read','picker','write']){
  const p=page();await p.open(kind==='picker'?unjoined():snapshot());
  p.run('load()');await p.reply('sync.capability',cap);const late=p.take('sync.status');
  if(kind==='read')late.reject(Error('permission_denied'));
  if(kind==='picker'){p.run("phoneBrowse('/phone')");await p.fail('sync.localDirectories','session_closed')}
  if(kind==='write'){p.run("command('sync.localPause',{paused:true})");await p.fail('sync.localPause','authentication_required')}
  if(kind!=='read')late.resolve(snapshot());
  await settle();
  assert.deepEqual(p.read('[selected,data,folders,offlineFolders,spaces,phonePicker,filesOpen,busy,refreshing,notice]'),
   [null,null,[],[],[],false,false,false,false,'']);
  assert.ok(p.run('error'));assert.equal(p.requests.length,0);
 }
});

test('offline transition uses only local folders and a route change between reads retries the detail once',async()=>{
 const p=page();await p.open(snapshot());
 p.run('load()');await p.reply('sync.capability',cap);await p.fail('sync.status','online_required');
 await p.reply('sync.capability',{offline:true});
 await p.reply('sync.list',{source:'saved',computer:'NAS',value:{folders:[snapshot().server]},localFolders:[{folderId:'a',...snapshot().local}]});
 assert.deepEqual(p.read('[offline,data,folders,offlineFolders[0].state,offlineFolders[0].receiveItems,lastLocations.a.path]'),
  [true,null,[],'unknown',null,'nas/a']);
 await p.run("command('sync.localPause',{paused:true})");assert.equal(p.requests.length,0);
 p.run('load()');await p.reply('sync.capability',{offline:true});await p.reply('sync.list',listing(snapshot()));
 await p.reply('sync.capability',cap);await p.reply('sync.status',snapshot('a','waiting'));
 assert.deepEqual(p.read('[offline,data.local.state,offlineFolders,lastLocations]'),[false,'waiting',[],{}]);
 p.run('load()');for(let n=0;n<2;n++){await p.reply('sync.capability',{offline:true});await p.reply('sync.list',listing(snapshot()))}
 assert.ok(p.run('error'));assert.equal(p.requests.length,0);assert.equal(p.run('data'),null);
});

test('an original phone directory opens a verified paused detail only on selection, without writing',async()=>{
 const p=page();await p.open(unjoined());
 p.run("phoneBrowse('/phone/a')");await p.reply('sync.localDirectories',dirs({registeredFolderId:'a'}));
 assert.equal(p.run('selected'),'b');assert.equal(p.requests.length,0);
 await p.run('createPhone({preventDefault(){}})');assert.equal(p.requests.length,0);
 p.run('selectPhone()');await p.reply('sync.capability',cap);
 assert.equal((await p.reply('sync.status',snapshot('a','paused'))).folderId,'a');
 assert.deepEqual(p.read('[selected,data.local.state,phonePicker,openingPhonePath]'),['a','paused',false,'']);
 assert.deepEqual(p.calls,['sync.capability','sync.status','sync.localDirectories','sync.capability','sync.status']);
});

test('original detail missing, unjoined or pointing elsewhere leaves only refresh or back',async()=>{
 for(const row of [null,unjoined(),snapshot('a','waiting',{localPath:'/phone/other'}),snapshot('a','disabled',{joined:false}),snapshot('a','paused',{locationBound:false})]){
  const p=page();await p.open(unjoined());
  p.run("phoneBrowse('/phone/a')");await p.reply('sync.localDirectories',dirs({registeredFolderId:'a'}));
  p.run('selectPhone()');await p.reply('sync.capability',cap);
  if(row)await p.reply('sync.status',row);else await p.fail('sync.status');
  assert.ok(p.run('error'));assert.equal(p.run('data'),null);
  await p.run('joinPhone()');assert.equal(p.requests.length,0);
  p.run('load()');await p.reply('sync.capability',cap);await p.reply('sync.status',snapshot('a','paused'));
  assert.equal(p.run('data.local.state'),'paused');
 }
});

test('conflicting phone selections never yield consent, reusable markers need explicit use and cancel forgets them',async()=>{
 const p=page();await p.open(unjoined());
 for(const extra of [{rootConflict:'occupied'},{rootConflict:'blocked'},{registeredFolderId:'../bad'}]){
  p.run("phoneBrowse('/phone/a')");await p.reply('sync.localDirectories',dirs(extra));
  p.run('selectPhone()');assert.equal(p.run('proposedPath'),'');assert.equal(p.requests.length,0);
 }
 p.run("phoneBrowse('/phone/a')");await p.reply('sync.localDirectories',dirs({previousMarker:'previous'}));
 p.run('selectPhone()');assert.equal(p.requests.length,0);assert.equal(p.run('reviewMarker'),'previous');
 p.run('cancelReuse()');await p.run('joinPhone()');assert.equal(p.requests.length,0);
 p.run("phoneBrowse('/phone/a')");await p.reply('sync.localDirectories',dirs({previousMarker:'previous'}));p.run('selectPhone();joinPhone()');
 const request=await p.reply('sync.localSetLocation',{});
 assert.equal(request.previousMarker,'previous');assert.equal(request.folderId,'b');
 await p.fail('sync.localJoin');await p.reply('sync.capability',cap);await p.reply('sync.status',unjoined());
 assert.equal(p.calls.filter(x=>x==='sync.localJoin').length,1);assert.ok(p.run('locationError'));
});

test('phone directory consent follows the chosen path, joins once and reopens paused without resubmitting',async()=>{
 for(const previousMarker of [undefined,'old-marker']){
  const p=page();await p.open(unjoined());
  p.run("phoneBrowse('/phone/a')");
  await p.reply('sync.localDirectories',dirs(previousMarker?{previousMarker}:{}));
  p.run('selectPhone()');
  assert.deepEqual(p.read('[proposedPath,acceptPhone,reviewMarker]'),['/phone/a',false,previousMarker||'']);
  assert.equal(p.requests.length,0);
  if(!previousMarker)p.run('acceptPhone=true');
  p.run('joinPhone();joinPhone()');
  const bind=await p.reply('sync.localSetLocation',{localPath:'/phone/a',locationBound:true});
  assert.deepEqual({...bind},{folderId:'b',path:'/phone/a',acceptExistingFiles:!previousMarker,...(previousMarker?{previousMarker}:{})});
  assert.deepEqual({...await p.reply('sync.localJoin',{})},{folderId:'b'});
  await p.reply('sync.capability',cap);
  await p.reply('sync.status',snapshot('b','waiting',{localPath:'/phone/a'}));
  assert.deepEqual(p.read('[data.local.joined,data.local.localPath,locationError]'),[true,'/phone/a','']);
  await p.open(snapshot('b','paused',{localPath:'/phone/a'}));
  await p.run('joinPhone()');
  assert.equal(p.run('data.local.state'),'paused');
  assert.equal(p.calls.filter(m=>m==='sync.localSetLocation'||m==='sync.localJoin').length,2);
  assert.equal(p.requests.length,0);
 }
});

test('phone directory replies cannot mix paths, registrations or markers across pages',async()=>{
 for(const extra of [{path:'/phone/b'},{registeredFolderId:'a',previousMarker:'old'},
  {registeredFolderId:'a',sharedTicket:'ticket'},{previousMarker:42},{sharedTicket:'ticket'}]){
  const p=page();await p.open(unjoined());
  p.run("phoneBrowse('/phone/a')");await p.reply('sync.localDirectories',dirs(extra));
  assert.ok(p.run('phoneError'));p.run('selectPhone()');
  assert.equal(p.requests.length,0);assert.equal(p.run('proposedPath'),'');
 }
 const p=page();await p.open(unjoined());
 p.run("phoneBrowse('/phone/a')");await p.reply('sync.localDirectories',dirs({hasMore:true,previousMarker:'old'}));
 p.run('phoneBrowse(phonePath,2)');await p.reply('sync.localDirectories',dirs({registeredFolderId:'a'}));
 assert.ok(p.run('phoneError'));p.run('selectPhone();createPhone({preventDefault(){}})');
 assert.equal(p.requests.length,0);assert.equal(p.run('selected'),'b');
});

test('phone directory advice distinguishes permission, overlap, ordinary and shared entry without adopting a folder',async()=>{
 const p=page();await p.open(unjoined());
 p.run("phoneBrowse('',1,true)");await p.fail('sync.localDirectories','sync_storage_permission_required');
 assert.equal(p.run('phoneError'),'sync.location.permission');
 p.run("phoneBrowse('/phone/a',1,true)");
 const query=await p.reply('sync.localDirectories',dirs({rootConflict:'blocked',canSelect:false}));
 assert.equal(query.folderId,'b');assert.equal(query.requestPermission,true);
 assert.ok(p.run('phoneAdvice()').includes(sharedText.en[0]));
 p.run('selectPhone()');assert.equal(p.requests.length,0);
 p.run('changePhoneFolder()');
 assert.equal((await p.reply('sync.localDirectories',dirs({path:'',canSelect:false}))).path,'');
 assert.equal(p.run('phoneConflict'),'');
 p.run("phoneBrowse('/phone/a')");await p.reply('sync.localDirectories',dirs({rootConflict:'occupied'}));
 assert.equal(p.run('phoneAdvice()'),rootText.en.occupied);
 p.run("choose(null,true);phoneBrowse('/phone/a')");
 assert.equal((await p.reply('sync.localDirectories',dirs())).folderId,undefined);
 assert.equal(p.run('phoneAdvice()'),rootText.en.unregistered);
 p.run('selectPhone()');assert.equal(p.requests.length,0);
 p.run('phoneBrowse(phonePath)');await p.reply('sync.localDirectories',dirs({canSelect:false,rootConflict:'blocked'}));
 assert.equal(p.run('phoneAdvice()'),rootText.en.mismatch);
 p.run('selectPhone()');assert.equal(p.requests.length,0);
 p.run('phoneBrowse(phonePath)');await p.reply('sync.localDirectories',dirs({sharedTicket:'verified'}));
 p.run('selectPhone()');assert.deepEqual(p.read('[sharedTicket,propagate,acceptExisting]'),['verified',false,false]);
 assert.equal(p.requests.length,0);
 for(const lang of Object.keys(sharedText)){
  const copy=rootText[lang];assert.match(copy.checkFolder,/\{add\}.*\{shared\}/);
  for(const key of ['backToList','mismatch','chooseNas','authorize','unregistered'])assert.ok(copy[key]?.trim());
 }
});

test('phone directory retry after leaving the picker cannot restore a stale ticket',async()=>{
 const p=page();await p.open(unjoined());
 p.run("choose(null,true);phoneBrowse('/phone/a')");
 await p.reply('sync.localDirectories',dirs({rootConflict:'blocked',canSelect:false}));
 p.run('phoneBrowse(phonePath);closePhone()');
 await p.reply('sync.localDirectories',dirs({sharedTicket:'late'}));
 p.run('selectPhone()');assert.deepEqual(p.read('[phonePicker,candidate,sharedTicket]'),[false,'','']);
 assert.equal(p.requests.length,0);
});

test('ordinary nonempty directories require consent, a changed selection never inherits it and a lost binding is not replayed',async()=>{
 const p=page();await p.open(unjoined());
 p.run("phoneBrowse('/phone/a')");await p.reply('sync.localDirectories',dirs());p.run('selectPhone();joinPhone()');
 const first=p.take('sync.localSetLocation');assert.equal(first.params.acceptExistingFiles,false);
 first.reject(Error('sync_existing_files_confirmation_required'));await settle();
 await p.reply('sync.capability',cap);await p.reply('sync.status',unjoined());
 assert.ok(p.run('locationError'));assert.ok(!p.calls.includes('sync.localJoin'));
 p.run("acceptPhone=true;phoneBrowse('/phone/c')");await p.reply('sync.localDirectories',dirs({path:'/phone/c'}));p.run('selectPhone()');
 assert.equal(p.run('acceptPhone'),false);
 p.run('acceptPhone=true;joinPhone()');const second=p.take('sync.localSetLocation');
 assert.equal(second.params.acceptExistingFiles,true);assert.equal(second.params.path,'/phone/c');
 second.reject(Error('timeout'));await settle();await p.reply('sync.capability',cap);await p.reply('sync.status',unjoined());
 assert.equal(p.requests.length,0);assert.ok(!p.calls.includes('sync.localJoin'));
});

test('shared selection requires confirmation; review and refresh do not resubmit a lost configure reply',async()=>{
 const p=page();await p.open(unjoined());p.run("choose(null,true);phoneBrowse('/phone/a')");
 await p.reply('sync.localDirectories',dirs({sharedTicket:'one-ticket'}));p.run('selectPhone()');
 await p.run('configure()');assert.equal(p.requests.length,0);
 p.run('propagate=true;acceptExisting=true;configure()');await p.reply('sync.reviewRoot',{kind:'fresh'});
 const request=p.take('sync.configure');assert.equal(request.params.sharedTicket,'one-ticket');assert.equal(request.params.confirmPropagation,true);
 request.reject(Error('timeout'));await settle();assert.equal(p.run('propagate'),false);
 p.run('configure(true)');await p.reply('sync.reviewRoot',{kind:'registered',folderId:'other'});
 assert.equal(p.run('selected'),null);assert.equal(p.calls.filter(x=>x==='sync.configure').length,1);
});

test('import and remove clear progress immediately and re-read files and status even on uncertain receipt',async()=>{
 for(const method of ['sync.localImport','sync.localRemove']){
  const p=page();await p.open(snapshot());p.run('openFiles()');await p.reply('sync.localFiles',{files:[],hasMore:false});
  p.run("fileCommand('"+method+"')");assert.equal(p.run('data.local.state'),'unknown');
  await p.fail(method);await p.reply('sync.localFiles',{files:[],hasMore:false});await p.reply('sync.capability',cap);await p.reply('sync.status',snapshot('a','scanning'));
  assert.ok(p.run('fileError'));assert.equal(p.run('data.local.state'),'scanning');
  assert.equal(p.calls.filter(x=>x===method).length,1);assert.equal(p.requests.length,0);
 }
});

async function openPhoneRecovery(p,fromAdd=true){
 await p.open(unjoined());
 if(fromAdd)p.run('choose(null,true)');
 p.run("phoneBrowse('/phone/a')");
 const listing=await p.reply('sync.localDirectories',dirs({registeredFolderId:'a',reviewPhone:true}));
 assert.equal(listing.folderId,fromAdd?undefined:'b');
 assert.equal(p.requests.length,0);
 p.run('selectPhone()');
 await p.reply('sync.capability',cap);
 const read=p.take('sync.status');
 assert.deepEqual({...read.params},{folderId:'a',reviewPhonePath:'/phone/a'});
 return read;
}
function recovery(kind='authorize',shared=false){
 return {...snapshot('a','disabled',{joined:false,sharedBinding:shared}),recovery:kind,recoveryTicket:'ticket'};
}

test('add and detail pickers preserve an original pause after authenticated verification',async()=>{
 for(const add of [true,false]){
  const p=page(),read=await openPhoneRecovery(p,add);
  read.resolve(snapshot('a','paused'));await settle();
  assert.deepEqual(p.read('[selected,data.local.state,verifyPath,recoveryTicket,proposedPath]'),['a','paused','','','']);
  assert.equal(p.requests.length,0);
 }
});

test('an interrupted original phone selection resumes only its read and ignores the previous reply',async()=>{
 const p=page();p.mount();
 await p.reply('sync.capability',cap);await p.reply('sync.list',listing(snapshot()));
 const stale=await openPhoneRecovery(p);
 p.visible(false);p.visible(true);
 await p.reply('sync.capability',cap);
 const params=await p.reply('sync.status',recovery('authorize'));
 assert.equal(params.reviewPhonePath,'/phone/a');
 stale.resolve(snapshot('a','paused'));await settle();
 p.tick();p.visible(false);p.visible(true);
 assert.deepEqual(p.read('[recoveryKind,verifyPath,recoveryTicket]'),['authorize','/phone/a','ticket']);
 assert.equal(p.requests.length,0);p.destroy();
});

test('renewing a phone grant needs an explicit single consent in this view; a retry only reads',async()=>{
 for(const kind of ['start','authorize','receipt']){
  const p=page(),read=await openPhoneRecovery(p);
  read.resolve(recovery(kind,true));await settle();
  assert.equal(p.run('recoveryKind'),kind);
  p.run('authorizePhone()');assert.equal(p.requests.length,0);
  p.run('propagate=true;authorizePhone();authorizePhone()');
  const send=p.take('sync.localJoin');
  assert.deepEqual({...send.params},{folderId:'a',recoveryTicket:'ticket',confirmPropagation:true});
  send.reject(Error('timeout'));await settle();
  assert.deepEqual(p.read('[data,verifyPath,recoveryTicket,propagate]'),[null,'/phone/a','',false]);
  p.run('authorizePhone();load()');await p.reply('sync.capability',cap);
  const retry=await p.reply('sync.status',snapshot('a','paused'));
  assert.equal(retry.reviewPhonePath,'/phone/a');
  assert.equal(p.run('data.local.state'),'paused');assert.equal(p.requests.length,0);
 }
});

test('an unreachable, changed or no longer accessible account never turns into an enrollment',async()=>{
 for(const value of [{recoveryIssue:'mismatch'},{recoveryIssue:'temporary'},snapshot('other'),unjoined(),'session_closed']){
  const p=page(),read=await openPhoneRecovery(p);
  if(typeof value==='string')read.reject(Error(value));else read.resolve(value);
  await settle();p.run('authorizePhone();joinPhone()');
  assert.equal(p.run('data'),null);assert.equal(p.requests.length,0);
  if(value==='session_closed')assert.deepEqual(p.read('[selected,verifyPath,recoveryTicket]'),[null,'','']);
  if(value.recoveryIssue==='mismatch')assert.equal(p.run('unmatched'),true);
 }
 const p=page(),read=await openPhoneRecovery(p);
 p.run("choose('b')");read.resolve(recovery());await settle();
 await p.reply('sync.capability',cap);await p.reply('sync.status',unjoined());
 assert.deepEqual(p.read('[selected,recoveryTicket,verifyPath]'),['b','','']);
});

test('marker only keeps the phone path while choosing a NAS directory and rechecks before consent',async()=>{
 for(const changed of [false,true]){
  const p=page();await p.open(unjoined());
  p.run("choose(null,true);phoneBrowse('/phone/a')");
  await p.reply('sync.localDirectories',dirs({previousMarker:'old'}));p.run('selectPhone()');
  await p.reply('sync.capability',cap);await p.reply('sync.list',listing(unjoined()));
  assert.deepEqual(p.read('[selected,carry.path,sharedTicket]'),[null,'/phone/a','']);
  p.run("recoverFromList('b')");await p.reply('sync.capability',cap);await p.reply('sync.status',unjoined());
  const check=await p.reply('sync.localDirectories',dirs({previousMarker:changed?'different':'old'}));
  assert.equal(check.folderId,'b');assert.equal(p.requests.length,0);
  if(changed){
   assert.deepEqual(p.read('[unmatched,data,proposedPath]'),[true,null,'']);
  }else{
   assert.deepEqual(p.read('[proposedPath,reviewMarker,acceptPhone,carry]'),['/phone/a','old',false,null]);
   p.run('joinPhone()');const bind=p.take('sync.localSetLocation');
   assert.deepEqual({...bind.params},{folderId:'b',path:'/phone/a',previousMarker:'old',acceptExistingFiles:false});
   assert.equal(p.requests.length,0);
  }
 }
});

async function selectNas(p,path='nas/b'){
 await p.run("browse({spaceId:'p',path:"+JSON.stringify(path)+"})");
 p.run('selectLocation()');
 assert.deepEqual(p.read('[picker,location]'),[false,{spaceId:'p',path}]);
}

test('NAS first keeps both locations on add and only the user can configure or adopt the phone marker',async()=>{
 for(const registered of [true,false]){
  const p=page();p.mount();
  await p.reply('sync.capability',cap);await p.reply('sync.list',registered?listing(unjoined()):listing());
  p.run('recoverFromList(null,true)');await selectNas(p);
  p.run("acceptExisting=true;phoneBrowse('/phone/a')");
  await p.reply('sync.localDirectories',dirs({previousMarker:'old'}));
  assert.equal(p.run('phoneSelectLabel'),'选择此目录');
  p.run('selectPhone()');p.tick();
  assert.deepEqual(p.read('[adding,selected,phonePicker,location.path,carry,needsNas,acceptExisting,sharedTicket]'),
   [true,null,false,'nas/b',{path:'/phone/a',marker:'old'},false,false,'']);
  assert.equal(p.requests.length,0);
  p.run('configure()');
  const review=await p.reply('sync.reviewRoot',registered?{kind:'registered',folderId:'b'}:{kind:'fresh'});
  assert.deepEqual({...review.location},{spaceId:'p',path:'nas/b'});
  if(!registered){
   const create=await p.reply('sync.configure',{folderId:'b'});
   assert.equal(create.operationId,review.operationId);
   assert.deepEqual({...create.location},{spaceId:'p',path:'nas/b'});
   assert.equal(create.previousMarker,undefined);assert.equal(create.sharedTicket,undefined);
  }
  await p.reply('sync.capability',cap);await p.reply('sync.status',unjoined());
  const check=await p.reply('sync.localDirectories',dirs({previousMarker:'old'}));
  assert.deepEqual({...check},{folderId:'b',path:'/phone/a',page:1,requestPermission:false});
  assert.deepEqual(p.read('[selected,reviewMarker,proposedPath,carry,acceptPhone]'),['b','old','/phone/a',null,false]);
  assert.equal(p.calls.filter(m=>m==='sync.configure').length,registered?0:1);
  assert.equal(p.requests.length,0);
  p.run('joinPhone();joinPhone()');
  const bind=await p.reply('sync.localSetLocation',{localPath:'/phone/a',locationBound:true});
  assert.deepEqual({...bind},{folderId:'b',path:'/phone/a',previousMarker:'old',acceptExistingFiles:false});
  assert.deepEqual({...await p.reply('sync.localJoin',{})},{folderId:'b'});
  await p.reply('sync.capability',cap);await p.reply('sync.status',snapshot('b','paused',{localPath:'/phone/a'}));
  assert.deepEqual(p.read('[data.local.state,data.local.localPath,locationError]'),['paused','/phone/a','']);
  assert.equal(p.requests.length,0);
  p.destroy();
 }
});

test('NAS first cannot offer a marker for a registration with no verifiable server location',async()=>{
 const p=page();await p.open(unjoined());
 p.run('choose(null,true)');await selectNas(p);
 p.run("phoneBrowse('/phone/a')");await p.reply('sync.localDirectories',dirs({previousMarker:'old'}));
 p.run('selectPhone();configure()');await p.reply('sync.reviewRoot',{kind:'registered',folderId:'b'});
 const missing=unjoined();missing.server.location=null;
 await p.reply('sync.capability',cap);await p.reply('sync.status',missing);
 p.run('joinPhone()');
 assert.deepEqual(p.read('[unmatched,data,proposedPath,reviewMarker]'),[true,null,'','']);
 assert.equal(p.requests.length,0);
});

test('editing or cancelling a marker draft preserves the other location but never transfers consent or tickets',async()=>{
 const p=page();await p.open(unjoined());
 p.run('choose(null,true)');await selectNas(p);
 p.run("phoneBrowse('/phone/a')");await p.reply('sync.localDirectories',dirs({sharedTicket:'other'}));
 p.run("selectPhone();propagate=true;acceptExisting=true;phoneBrowse('/phone/a')");
 await p.reply('sync.localDirectories',dirs({previousMarker:'old'}));p.run('selectPhone()');
 assert.deepEqual(p.read('[sharedTicket,proposedPath,propagate,acceptExisting,carry.path]'),['','',false,false,'/phone/a']);
 await p.run("browse({spaceId:'p',path:'nas/ignored'})");p.run('closePicker();selectLocation()');
 p.run("phoneBrowse('/phone/c');closePhone()");
 await p.reply('sync.localDirectories',dirs({path:'/phone/c',sharedTicket:'late'}));
 assert.deepEqual(p.read('[location.path,carry.path,sharedTicket,candidate]'),['nas/b','/phone/a','','']);
 p.run('configure()');await p.reply('sync.reviewRoot',{kind:'reusable',proof:'a'.repeat(64)});
 p.run('acceptExisting=true');await selectNas(p,'nas/c');
 assert.deepEqual(p.read('[carry.path,reuseProof,configureIntent,acceptExisting]'),['/phone/a','',null,false]);
 p.run("acceptExisting=true;phoneBrowse('/phone/d')");
 await p.reply('sync.localDirectories',dirs({path:'/phone/d',previousMarker:'new'}));p.run('selectPhone()');
 assert.deepEqual(p.read('[location.path,carry,acceptExisting]'),['nas/c',{path:'/phone/d',marker:'new'},false]);
 p.run('clearAddPhone()');
 assert.deepEqual(p.read('[adding,location.path,carry,needsNas]'),[true,'nas/c',null,false]);
 assert.equal(p.requests.length,0);
});

test('marker path survives adding a NAS folder, but does not authorize a changed target',async()=>{
 const p=page();await p.open(unjoined());
 p.run("choose(null,true);phoneBrowse('/phone/a')");
 await p.reply('sync.localDirectories',dirs({previousMarker:'old'}));
 assert.equal(p.run('phoneSelectLabel'),rootText.en.chooseNas);p.run('selectPhone()');
 await p.reply('sync.capability',cap);await p.reply('sync.list',listing());
 p.run('recoverFromList(null,true);configure()');
 assert.deepEqual(p.read('[location,needsNas,carry.path]'),[null,true,'/phone/a']);
 assert.equal(p.requests.length,0);
 await selectNas(p);p.run('configure()');
 await p.reply('sync.reviewRoot',{kind:'fresh'});
 const create=await p.reply('sync.configure',{folderId:'b'});
 assert.equal(create.sharedTicket,undefined);assert.equal(create.previousMarker,undefined);
 await p.reply('sync.capability',cap);await p.reply('sync.status',unjoined());
 await p.reply('sync.localDirectories',dirs({previousMarker:'old'}));
 assert.deepEqual(p.read('[selected,proposedPath,reviewMarker,sharedTicket]'),['b','/phone/a','old','']);
 p.run('load()');await p.reply('sync.capability',cap);
 const changed=unjoined();changed.server.revision++;
 await p.reply('sync.status',changed);
 p.run('joinPhone()');assert.equal(p.requests.length,0);
 assert.deepEqual(p.read('[proposedPath,reviewMarker,acceptPhone]'),['','',false]);
});

test('native add consumes a reviewed root, never a bare path, and resets consent on either change',async()=>{
 const p=page();await p.open(unjoined());
 p.run("capability={...capability,locationPicker:'native'};choose(null,true);location={spaceId:'p',path:'nas/new'}");
 const pick=async reply=>{
  p.run("phoneBrowse('',1,true)");
  assert.equal(p.run('phonePicker'),false);
  const query=await p.reply('sync.localDirectories',reply);
  assert.equal(query.folderId,undefined);assert.equal(query.requestPermission,true);
 };
 const root={native:true,path:'/private/local',pathLabel:'Trips',sharedTicket:'a'.repeat(32),canSelect:true};
 for(const response of [{cancelled:true},{...root,sharedTicket:null},{...root,previousMarker:'old'},
    {...root,rootConflict:'blocked'},{...root,canSelect:false},{...root,registeredFolderId:'other'}]){
  await pick(response);
  assert.deepEqual(p.read('[sharedTicket,proposedPath,propagate,acceptExisting]'),['','',false,false]);
  assert.equal(p.requests.length,0);
 }
 await pick(root);
 assert.deepEqual(p.read('[sharedTicket,proposedPathLabel,location.path,propagate]'),[root.sharedTicket,'Trips','nas/new',false]);
 await p.run('configure()');assert.equal(p.requests.length,0);
 p.run("propagate=true;acceptExisting=true;clearRootReview();location={spaceId:'p',path:'nas/other'}");
 await p.run('configure()');assert.equal(p.requests.length,0);
 p.run('propagate=true;acceptExisting=true');
 await pick({cancelled:true});
 assert.deepEqual(p.read('[sharedTicket,proposedPathLabel,propagate,acceptExisting]'),['','',false,false]);
 await pick(root);
 p.run('propagate=true;acceptExisting=true;configure()');
 await p.reply('sync.reviewRoot',{kind:'fresh'});
 const values=p.take('sync.configure').params;
 assert.equal(values.confirmPropagation,true);assert.equal(values.sharedTicket,root.sharedTicket);
 assert.equal(values.location.path,'nas/other');assert.equal(values.path,undefined);
});

test('a dismissed native chooser cannot inject a ticket into a different view',async()=>{
 const p=page();await p.open(unjoined());
 p.run("capability={...capability,locationPicker:'native'};choose(null,true);phoneBrowse('',1,true);choose(null,true)");
 await p.reply('sync.localDirectories',{native:true,path:'/root',pathLabel:'Trips',canSelect:true,sharedTicket:'b'.repeat(32)});
 assert.deepEqual(p.read('[sharedTicket,proposedPathLabel,propagate,phonePicker]'),['','',false,false]);
});

test('native registration opens its own verified paused detail without a join',async()=>{
 const p=page();await p.open(unjoined());
 p.run("capability={...capability,locationPicker:'native'};choose(null,true);phoneBrowse('',1,true)");
 const root={native:true,path:'/phone/a',pathLabel:'Trips',canSelect:true};
 await p.reply('sync.localDirectories',{...root,registeredFolderId:'a'});
 await p.reply('sync.capability',cap);
 assert.equal((await p.reply('sync.status',snapshot('a','paused',{locationPicker:'native',localPathLabel:'Trips'}))).folderId,'a');
 assert.deepEqual(p.read('[selected,data.local.state,openingPhonePath,sharedTicket,propagate]'),['a','paused','','',false]);
 assert.equal(p.requests.length,0);
});

test('native marker is rechecked before existing-folder consent, never a shared ticket',async()=>{
 for(const changed of [false,true]){
  const p=page();await p.open(unjoined());
  p.run("capability={...capability,locationPicker:'native'};choose(null,true);phoneBrowse('',1,true)");
  const root={native:true,path:'/phone/a',pathLabel:'Trips',canSelect:true,previousMarker:'old'};
  await p.reply('sync.localDirectories',root);
  await p.reply('sync.capability',cap);await p.reply('sync.list',listing(unjoined()));
  assert.deepEqual(p.read('[carry.label,sharedTicket,propagate]'),['Trips','',false]);
  p.run("recoverFromList('b')");await p.reply('sync.capability',cap);await p.reply('sync.status',unjoined());
  const check=await p.reply('sync.localDirectories',{...root,pathLabel:changed?'Other':'Trips'});
  assert.equal(check.folderId,'b');assert.equal(check.requestPermission,false);
  assert.deepEqual(p.read('[unmatched,proposedPathLabel,reviewMarker,propagate]'),[changed,changed?'':'Trips',changed?'':'old',false]);
  assert.equal(p.requests.length,0);
 }
});

test('ordinary native detail keeps its original candidate when the system picker cancels',async()=>{
 const p=page();await p.open(unjoined());
 p.run("data.local.locationPicker='native';phoneBrowse('',1,true)");
 await p.reply('sync.localDirectories',{native:true,path:'/phone/a',pathLabel:'Trips'});
 p.run("acceptPhone=true;phoneBrowse('',1,true)");
 await p.reply('sync.localDirectories',{cancelled:true});
 assert.deepEqual(p.read('[proposedPath,proposedPathLabel,acceptPhone,sharedTicket,propagate]'),['/phone/a','Trips',true,'',false]);
 assert.equal(p.requests.length,0);
});

async function pickParent(p,native){
 p.run((native?"data.local.locationPicker='native';":"")+"startPhoneCreation()");
 const request=await p.reply('sync.localDirectories',native?
  {native:true,parentTicket:'token',pathLabel:'Parent'}:dirs({path:'',canSelect:false}));
 assert.equal(request.forCreation,true);assert.equal(request.requestPermission,true);
 assert.equal(request.folderId,'b');
 if(!native){
  p.run("phoneBrowse('/phone/Parent')");
  const browse=await p.reply('sync.localDirectories',dirs({path:'/phone/Parent',canSelect:false,parentTicket:'token'}));
  assert.equal(browse.forCreation,true);
  p.run('selectPhone()');
 }
 assert.deepEqual(p.read('[namingPhone,phonePicker,parentTicket]'),[true,true,'token']);
}
for(const native of [false,true]){
 test('create one child then review both locations before joining '+(native?'iOS':'Android'),async()=>{
  const p=page();await p.open(unjoined());await pickParent(p,native);
  for(const name of ['','.hidden','..','x/y','x\\y',' a','a:','\u0000','文'.repeat(90)]){
   p.run('newName='+JSON.stringify(name)+';createPhone({preventDefault(){}})');
   assert.equal(p.run('phoneError'),'sync.location.invalid');assert.equal(p.requests.length,0);
  }
  p.run("newName='Trips';createPhone({preventDefault(){}});createPhone({preventDefault(){}});joinPhone()");
  const command=await p.reply('sync.localCreateDirectory',{canSelect:true,path:'/phone/Parent/Trips',pathLabel:'Trips'});
  assert.deepEqual({...command},{folderId:'b',path:'token',name:'Trips'});
  assert.deepEqual(p.read('[proposedPath,proposedPathLabel,data.server.location.path,acceptPhone,phonePicker]'),
   ['/phone/Parent/Trips','Trips','nas/b',false,false]);
  assert.equal(p.requests.length,0);
  p.run('joinPhone()');
  const confirm=await p.reply('sync.localSetLocation',{});
  assert.equal(confirm.path,'/phone/Parent/Trips');assert.equal(confirm.acceptExistingFiles,false);
  assert.equal(p.take('sync.localJoin').params.folderId,'b');
 });
}
test('dismiss, picker cancellation and name conflict preserve the earlier candidate without reusing consent',async()=>{
 for(const action of ['cancelled','dismiss','conflict']){
  const p=page();await p.open(unjoined());
  p.run("data.local.locationPicker='native';proposedPath='/old';proposedPathLabel='Old';acceptPhone=true");
  if(action==='cancelled'){
   p.run('startPhoneCreation()');await p.reply('sync.localDirectories',{cancelled:true});
  }else{
   await pickParent(p,true);
   if(action==='dismiss'){
    p.run('closePhone()');
    const cancel=await p.reply('sync.localCreateDirectory',{cancelled:true});
    assert.equal(cancel.cancel,true);assert.equal(cancel.path,'token');
   }else{
    p.run("newName='Already exists';createPhone({preventDefault(){}})");
    await p.fail('sync.localCreateDirectory','sync_file_exists');
    assert.equal(p.run('locationError'),'sync.location.taken');
   }
  }
  assert.deepEqual(p.read('[proposedPath,proposedPathLabel,acceptPhone,phonePicker,namingPhone,parentTicket]'),['/old','Old',false,false,false,'']);
  assert.equal(p.requests.length,0);
 }
});
test('late creation, changing account and malformed replies cannot install a parent or start a join',async()=>{
 for(const action of ['cancel','late','changed','bad']){
  const p=page();await p.open(unjoined());await pickParent(p,true);
  p.run("newName='Trips';createPhone({preventDefault(){}})");
  const request=p.take('sync.localCreateDirectory');
  if(action==='late')p.run("choose('other')");
  if(action==='cancel')p.run("closePhone()");
  if(action==='changed')request.reject(Error('session_closed'));
  else request.resolve({canSelect:true,path:action==='bad'?'token':'/phone/Trips',pathLabel:'Trips'});
  await settle();
  assert.equal(p.run('proposedPath'),'');
  assert.ok(!p.calls.includes('sync.localJoin')&&!p.calls.includes('sync.localSetLocation'));
 }
});
test('a bound or shared detail cannot request a parent',async()=>{
 for(const patch of [{locationBound:true},{sharedBinding:true},{joined:true}]){
  const p=page();const row=unjoined();Object.assign(row.local,patch);await p.open(row);
  p.run('startPhoneCreation()');assert.equal(p.requests.length,0);
 }
});

test('both pickers offer the same shared action and forget consent on change or cancellation',async()=>{
 for(const native of [false,true]){
  const p=page();await p.open(unjoined());
  if(native)p.run("capability={...capability,locationPicker:'native'}");
  p.run("choose(null,true);location={spaceId:'p',path:'nas/new'}");
  const pick=async ch=>{
   p.run("phoneBrowse('',1,true)");
   const row={path:'/dir/'+ch,pathLabel:ch,sharedTicket:ch.repeat(32),canSelect:true};
   await p.reply('sync.localDirectories',native?{native:true,...row}:dirs(row));
   if(!native)p.run('selectPhone()');
  };
  assert.equal(p.run('sharedPhoneLabel'),sharedText.en[0]);
  await pick('a');
  assert.equal(p.run('sharedPhoneLabel'),'sync.changeFolder');
  p.run("propagate=true;acceptExisting=true");
  await pick('b');
  assert.deepEqual(p.read('[proposedPath,propagate,acceptExisting,sharedPhoneLabel]'),['/dir/b',false,false,'sync.changeFolder']);
  p.run("propagate=true;acceptExisting=true;phoneBrowse('',1,true)");
  await p.reply('sync.localDirectories',native?{cancelled:true}:dirs({path:'',canSelect:false}));
  if(!native)p.run('closePhone()');
  assert.deepEqual(p.read('[sharedTicket,propagate,acceptExisting,sharedPhoneLabel]'),['',false,false,sharedText.en[0]]);
  assert.equal(p.requests.length,0);
 }
});

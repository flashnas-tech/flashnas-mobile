import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import vm from 'node:vm';
import ts from 'typescript';
import {parse,compile} from 'svelte/compiler';
const source=readFileSync('src/RemoteAccess.svelte','utf8');
const ast=parse(source,{modern:true});
let script=source.slice(ast.instance.content.start,ast.instance.content.end).replace(/^\s*import .*$/gm,'').replace('export async function refresh','async function refresh');
const derived=[];
script=script.replace(/const (\w+)=\$derived\(([\s\S]*?)\);/g,(_,name,expression)=>{derived.push(`${name}=${expression};`);return `let ${name};`});
script+='\nfunction derive(){'+derived.join('')+'}';
const executable=ts.transpileModule(script,{compilerOptions:{target:ts.ScriptTarget.ES2022,module:ts.ModuleKind.None}}).outputText;
const cloudflareText=JSON.parse(readFileSync('src/locales/access-cloudflare.json','utf8'));
const webView=readFileSync('../platform-sdk/android-sdk/src/main/kotlin/com/hea/cli/mobile/sdk/miniapp/MiniWebView.kt','utf8');
const androidBack=webView.match(/fun back\(exit:[\s\S]*?evaluateJavascript\("""([\s\S]*?)"""/)[1];
const sheetSource=readFileSync('src/Sheet.svelte','utf8');
const sheetKey=ts.transpileModule(sheetSource.match(/function key\([\s\S]*?(?=<\/script>)/)[0],{compilerOptions:{target:ts.ScriptTarget.ES2022}}).outputText;
class KeyboardEvent extends Event{
 constructor(type,init){super(type,init);this.key=init.key}
}
const prepJs=ts.transpileModule(readFileSync('src/downloadPreparation.ts','utf8'),{compilerOptions:{target:ts.ScriptTarget.ES2022,module:ts.ModuleKind.ESNext}}).outputText;
const {reconcileReceipt}=await import('data:text/javascript;base64,'+Buffer.from(prepJs).toString('base64'));
function harness(inline=false){
 const requests=[];let mount,dispose,timer;
 const context=vm.createContext({$state:x=>x,$props:()=>inline?{preparationUi:{}}:{},reconcileReceipt,t:x=>x,Error,Object,document:{hidden:false,documentElement:{lang:'en'}},cloudflareText,navigator:{clipboard:{}},tick:async()=>{},
  onMount:fn=>mount=fn,clearTimeout(){},setTimeout:fn=>{timer=fn;return 1},host:async()=>'',
  window:new EventTarget(),Event,KeyboardEvent,atob,btoa,
  rpc:(method,params)=>new Promise((resolve,reject)=>requests.push({method,params,resolve,reject}))});
 vm.runInContext(executable,context);
 return {requests,run:code=>{vm.runInContext('derive()',context);return vm.runInContext(code,context)},mount(){dispose=mount()},poll(){return timer()},destroy(){dispose()}};
}
const settle=()=>new Promise(resolve=>setImmediate(resolve));
function view(){return {channels:{cloudflare:{enabled:true,autoStart:true,active:{provider:'cloudflare',url:'https://example.invalid'},connectionFailure:null},tailcat:{enabled:true,autoStart:false,active:{provider:'tailcat',url:null},connectionFailure:null}},selected:'cloudflare',reachable:true,canManage:true,uncertain:false,canDisable:true,pending:null,providers:['zeronews','cloudflare','tailcat','ngrok','custom'].map(provider=>({provider,cloudflareOrigin:provider==='cloudflare'?'http://127.0.0.1:54321':null,available:true,installed:true,configured:true,componentId:provider==='custom'?null:provider,canConfigure:true,canPrepare:false,canDisable:['cloudflare','tailcat'].includes(provider)}))}}
async function opened(){const h=harness();h.mount();h.requests[0].resolve(view());await settle();h.run('show()');return h}
// Exercise the host's actual back script and the real Sheet key handler together.
// The DOM double provides only the currently visible sheet stack and focus targets.
function attachSheets(h){
 h.run(`
  const outer={},inner={};
  let nested=false;
  document.querySelectorAll=selector=>selector==='.sheet'&&open?(nested?[outer,inner]:[outer]):[];
  document.querySelector=selector=>document.querySelectorAll(selector)[0];
  content={closest:()=>outer,scrollTo(){},querySelector(){return null}};
  function listen(sheet,close){${sheetKey}
   window.addEventListener('keydown',key);
  }
  listen(outer,close);
  listen(inner,()=>nested=false);
 `);
}
async function uninstalled(){
 const h=harness(true),data=view();
 for(const row of data.providers)Object.assign(row,{installed:false,canPrepare:true,configured:false});
 h.mount();h.requests[0].resolve(data);await settle();h.run('show()');
 return {h,data};
}
test('switching methods during an observation isolates occupation and idle never installs',async()=>{
 const {h,data}=await uninstalled();
 await h.run("choose('zeronews')");const late=h.requests.at(-1);
 await h.run("choose('ngrok')");const read=h.requests.at(-1);
 assert.equal(read.params.provider,'ngrok');read.resolve({phase:'uncertain',reason:'otherOperation',canCancel:false});await settle();
 late.resolve({phase:'preparing',canCancel:true});await settle();
 assert.equal(h.run('preparation.reason'),'otherOperation');
 await h.run("runPreparation('install')");await h.run("runPreparation('cancel')");
 assert.equal(h.requests.length,3);
 h.run("runPreparation('refresh')");h.requests.at(-1).resolve(data);await settle();
 assert.equal(h.requests.at(-1).method,'remote.preparation');h.requests.at(-1).reject(Error('unavailable'));await settle();
 assert.equal(h.run('preparationReadFailed'),true);
 const poll=h.poll();assert.equal(h.requests.at(-1).method,'remote.preparation');
 h.requests.at(-1).resolve({phase:'idle',canCancel:false});await poll;
 assert.equal(h.run('preparationReadFailed'),false);assert.equal(h.run('preparation.phase'),'idle');
 assert.ok(h.requests.every(r=>['remote.view','remote.preparation'].includes(r.method)));h.destroy();
});
test('a remote progress poll never invalidates a cancellation, a late result cannot undo it',async()=>{
 const {h}=await uninstalled();
 await h.run("choose('ngrok')");
 const live={phase:'preparing',canCancel:true};
 h.requests.at(-1).resolve(live);await settle();h.run('derive()');
 const poll=h.poll(),read=h.requests.at(-1);assert.equal(read.method,'remote.preparation');
 assert.equal(h.run('preparation.canCancel&&!preparationWriting'),true);
 const cancel=h.run("runPreparation('cancel')");await h.run("runPreparation('cancel')");
 const sent=h.requests.at(-1);assert.equal(sent.method,'remote.cancelPreparation');
 sent.resolve({...live,canCancel:false,cancelState:'requested'});await cancel;
 read.resolve(live);await poll;
 assert.equal(h.run('preparation.cancelState'),'requested');assert.equal(h.run('preparation.canCancel'),false);
 assert.equal(h.requests.filter(r=>r.method==='remote.cancelPreparation').length,1);h.destroy();
});
test('real Svelte component compiles without accessibility or layout warnings',()=>{
 assert.deepEqual(compile(source,{filename:'RemoteAccess.svelte',generate:'client'}).warnings,[]);
});
test('a confirmed missing Tailcat package offers a read-only refresh, never another install',async()=>{
 const h=await opened();
 h.run("Object.assign(data.providers.find(p=>p.provider==='tailcat'),{installed:false,canPrepare:true});");
 await h.run("choose('tailcat')");
 h.requests.at(-1).resolve({phase:'idle',canCancel:false});await settle();
 h.run("runPreparation('install')");assert.equal(h.requests.at(-1).method,'remote.prepare');
 h.requests.at(-1).resolve({phase:'failed',reason:'noMatchingComponent',canCancel:false});await settle();
 assert.equal(h.run('preparation.reason'),'noMatchingComponent');
 const response=view();Object.assign(response.providers.find(p=>p.provider==='tailcat'),{installed:false,canPrepare:true});
 h.run("runPreparation('refresh')");h.requests.at(-1).resolve(response);await settle();
 assert.equal(h.requests.at(-1).method,'remote.preparation');
 h.requests.at(-1).resolve({phase:'idle',canCancel:false});await settle();
 assert.equal(h.run('preparation.phase'),'idle');
 assert.equal(h.requests.filter(r=>r.method==='remote.prepare').length,1);
 assert.equal(h.requests.filter(r=>r.method==='remote.configure').length,0);
 const messages=JSON.parse(readFileSync('src/locales/access-package-missing.json','utf8'));
 assert.equal(Object.keys(messages).length,16);
 for(const text of Object.values(messages))assert.match(text,/Tailcat/);
 h.destroy();
});
test('opening lists all channels, observes only, and disable addresses the chosen provider',async()=>{
 const h=await opened();assert.equal(h.run('screen'),'overview');assert.equal(h.requests.length,1);
 await h.run("choose('tailcat')");assert.equal(h.requests[1].method,'remote.preparation');
 assert.equal(h.run('draft.auto'),false);assert.equal(h.run('preparing'),false);
 h.requests[1].resolve({phase:'ready',canCancel:false});await settle();h.requests[2].resolve(view());await settle();
 h.run("control('remote.disable')");assert.equal(h.requests[3].method,'remote.disable');assert.equal(h.requests[3].params.provider,'tailcat');
 const result=view();result.channels.tailcat={enabled:false,active:null};h.requests[3].resolve(result);await settle();
 assert.equal(h.run("isConnected('cloudflare')"),true);assert.equal(h.run("isConnected('tailcat')"),false);h.destroy();
});
test('passive observations keep token draft and do not mark components as downloading',async()=>{
 const h=await opened();await h.run("choose('ngrok')");h.run("drafts.ngrok.token='draft-token';drafts.ngrok.editing=true");
 assert.equal(h.run('preparationBusy'),true);assert.equal(h.run('preparing'),false);assert.equal(h.run('writable'),true);
 h.requests[1].reject(Error('offline'));await settle();assert.equal(h.run('preparing'),false);
 h.run('refresh()');h.requests[2].reject(Error('offline'));await settle();
 assert.equal(h.run('manager'),true);assert.equal(h.run('drafts.ngrok.token'),'draft-token');assert.equal(h.run('writable'),false);
 h.run('refresh()');h.requests[3].resolve(view());await settle();assert.equal(h.run('drafts.ngrok.token'),'draft-token');assert.equal(h.run('writable'),true);h.destroy();
});
test('hidden page does not poll and closed page ignores delayed response',async()=>{
 const h=await opened();h.run('document.hidden=true');await h.poll();assert.equal(h.requests.length,1);
 h.run('document.hidden=false');const poll=h.poll();assert.equal(h.requests.length,2);h.destroy();h.requests[1].resolve({...view(),selected:'ngrok'});await poll;
 assert.equal(h.run('data.selected'),'cloudflare');
});
test('failed stop remains actionable while a different channel stays connected',async()=>{
 const h=await opened();h.run("data.channels.tailcat={enabled:false,active:null,connectionFailure:'stopFailed'}");
 assert.equal(h.run("channelState('tailcat')"),'remote.stopFailed');assert.equal(h.run("channelState('cloudflare')"),'已连接');h.destroy();
});

test('an unavailable first read leaves remote access unknown',async()=>{
 const h=harness();h.mount();h.requests[0].reject(Error('offline'));await settle();
 assert.equal(h.run('currentState'),'状态未知');assert.equal(h.run('notice'),'连接信息暂不可用');h.destroy();
});

test('server name survives a failed refresh and edits require a fresh read',async()=>{
 const src=readFileSync('src/Access.svelte','utf8');
 assert.deepEqual(compile(src,{filename:'Access.svelte',generate:'client'}).warnings,[]);
 const {instance}=parse(src,{modern:true});
 const logic=src.slice(instance.content.start,instance.content.end).replace(/^\s*import .*$/gm,'');
 const requests=[];
 const nameConflict=JSON.parse(readFileSync('src/locales/access-name-conflict.json','utf8'));
 const context=vm.createContext({$state:x=>x,$props:()=>({}),t:x=>x,Error,nameConflict,localServerName:true,document:{documentElement:{lang:'zh'}},onMount(){},
  rpc:(method,params)=>new Promise((resolve,reject)=>requests.push({method,params,resolve,reject}))});
 vm.runInContext(ts.transpileModule(logic,{compilerOptions:{target:ts.ScriptTarget.ES2022}}).outputText,context);
 const run=code=>vm.runInContext(code,context);
 assert.equal(run('minimumNameLength'),3);
 assert.match(src,/minlength=\{minimumNameLength\}/);
 const pattern=run(src.match(/pattern=\{(`[^`]+`)\}/)[1]);
 const matches=new RegExp('^(?:'+pattern+')$','v');
 for(const name of ['r3s','my-nas','a'.repeat(64)])assert.ok(matches.test(name));
 for(const name of ['rs','R3S','a/b','a'.repeat(65)])assert.ok(!matches.test(name));
 async function respond(code,value){
  const wait=run(code),call=requests.at(-1);
  if(value instanceof Error)call.reject(value);else call.resolve(value);
  await wait;
 }
 await respond('loadQuick()',Error('offline'));assert.equal(run('quick'),null);
 assert.equal(run('quickError'),'连接信息暂不可用');
 const saved={name:'macm3',enabled:true,revision:1,uncertain:false};
 await respond('loadQuick()',saved);
 await respond('loadQuick()',Error('offline'));assert.equal(run('quick.name'),'macm3');assert.equal(run('quickStale'),true);
 await run('saveQuick()');assert.equal(requests.length,3);
 await respond('loadQuick()',saved);assert.equal(run('quickStale'),false);
 run("editQuick();accessName='new-name';accessEnabled=false");
 await respond('saveQuick()',Error('revision_conflict'));
 assert.equal(run('quick.name'),'macm3');assert.equal(run('quickError'),nameConflict.zh);
 await respond('loadQuick()',Error('permission_denied'));assert.equal(run('quickError'),'没有执行此操作的权限');
 await respond('loadQuick()',Error('authentication_required'));assert.equal(run('quickError'),'登录已失效，请返回 App 重新登录');
 assert.equal(requests.filter(r=>r.method==='access.save').length,1);
 assert.equal(requests.find(r=>r.method==='access.save').params.enabled,true);
 assert.match(src,/\{#if !localServerName\}<label class="check">/);
});

test('mobile hides Cloudflare even for an active, pending or missing installation and ignores direct actions',async()=>{
 for(const installed of [true,false]){
  const h=harness(),data=view();
  data.providers.find(p=>p.provider==='cloudflare').installed=installed;
  data.pending='cloudflare';
  h.mount();h.requests[0].resolve(data);await settle();h.run('show()');
  assert.deepEqual([...h.run('providers')],['zeronews','tailcat','ngrok','custom']);
  assert.deepEqual([...h.run('connected')],['tailcat']);
  assert.equal(h.run('chosen'),'zeronews');
  assert.equal(h.run('currentState'),'已连接');
  await h.run("choose('cloudflare')");
  assert.equal(h.run('screen'),'overview');
  h.run("chosen='cloudflare';ensureDraft(chosen)");
  for(const op of ['prepare','preparation','cancelPreparation'])await h.run(`prepare('remote.${op}')`);
  for(const op of ['configure','disable'])await h.run(`control('remote.${op}')`);
  assert.deepEqual(h.requests.map(r=>r.method),['remote.view']);
  assert.equal(data.channels.cloudflare.enabled,true);
  h.destroy();
 }
});
// Keep the dormant managed editor's protocol tests separate from the shipped provider list.
async function legacyEditor(){
 const h=await opened();h.run("providers.push('cloudflare');show()");return h;
}
async function edit(h,id){
 await h.run(`choose('${id}')`);
 const read=h.requests.at(-1);
 if(read.method==='remote.preparation'){read.resolve({phase:'idle',canCancel:false});await settle()}
}
test('Cloudflare address failures point to the dashboard route, never to a local address field',async()=>{
 const h=await legacyEditor();await edit(h,'cloudflare');
 const failed=view();
 Object.assign(failed.channels.cloudflare,{active:null,connectionFailure:'invalidAddress'});
 async function read(value){
  const poll=h.poll(),request=h.requests.at(-1);
  assert.equal(request.method,'remote.view');request.resolve(value);await poll;
 }
 await read(failed);
 assert.match(h.run('statusMessage()'),/Cloudflare.*Published application.*ⓘ/);
 assert.equal(h.run('statusMessage()'),cloudflareText.en.routeAdmin);
 assert.equal(h.run('setupOpen'),false);
 await read({...failed,canManage:false});
 assert.equal(h.run('statusMessage()'),cloudflareText.en.route);
 assert.doesNotMatch(h.run('statusMessage()'),/ⓘ|https?:|127\.0\.0\.1/i);
 await read({...failed,pending:'cloudflare'});
 assert.equal(h.run('statusMessage()'),'正在连接…');
 await read({...failed,uncertain:true});
 assert.equal(h.run('statusMessage()'),'操作结果待确认，请刷新后重试');
 await read({...failed,reachable:false});
 assert.equal(h.run('statusMessage()'),'remote.offline');
 await read(view());assert.equal(h.run('statusMessage()'),'');
 for(const id of ['custom','ngrok','tailcat','zeronews']){
  await edit(h,id);
  assert.equal(h.run("failureMessage('invalidAddress')"),'remote.invalidAddress');
 }
 assert.ok(h.requests.every(r=>['remote.view','remote.preparation'].includes(r.method)));h.destroy();
});
test('a rejected Cloudflare start uses route help only when available, leaving the token editor intact',async()=>{
 for(const variant of ['channel','receipt','member','legacy','uncertain']){
  const h=await legacyEditor();await edit(h,'cloudflare');
  const submit=h.run("control('remote.configure')"),write=h.requests.at(-1);
  assert.deepEqual({...write.params},{provider:'cloudflare',autoStart:true});
  const failed=view();failed.operationFailed=true;failed.channels.cloudflare.active=null;
  if(variant==='receipt')Object.assign(failed,{lastFailureProvider:'cloudflare',lastFailure:'invalidAddress'});
  else failed.channels.cloudflare.lastFailure='invalidAddress';
  if(variant==='legacy')failed.providers.find(p=>p.provider==='cloudflare').cloudflareOrigin=null;
  if(variant==='member')failed.canManage=false;
  if(variant==='uncertain')failed.uncertain=true;
  write.resolve(failed);await submit;
  const message=h.run('statusMessage()');
  if(variant==='uncertain')assert.equal(message,'操作结果待确认，请刷新后重试');
  else if(variant==='member'||variant==='legacy')assert.equal(message,cloudflareText.en.route);
  else assert.equal(message,cloudflareText.en.routeAdmin);
  assert.equal(h.run('draft.token'),'');assert.equal(h.run('setupOpen'),false);
  assert.equal(h.requests.filter(r=>r.method==='remote.configure').length,1);h.destroy();
 }
 for(const row of Object.values(cloudflareText)){
  for(const text of [row.route,row.routeAdmin]){
   assert.match(text,/Cloudflare/);assert.match(text,/Published application/);
   assert.doesNotMatch(text,/https?|127\.0\.0\.1|remote\.invalidAddress/i);
  }
  assert.match(row.routeAdmin,/ⓘ/);assert.doesNotMatch(row.route,/ⓘ/);
 }
});
test('ready timeout is terminal after pending clears, without hiding a live provider or replaying a write',async()=>{
 const h=await legacyEditor();await edit(h,'cloudflare');
 const failed=view();
 Object.assign(failed.channels.cloudflare,{active:null,connectionFailure:'providerNotReady',lastFailure:'providerNotReady'});
 async function read(value){
  const poll=h.poll(),request=h.requests.at(-1);
  assert.equal(request.method,'remote.view');request.resolve(value);await poll;
 }
 await read({...failed,pending:'cloudflare'});
 assert.equal(h.run("channelState('cloudflare')"),'正在连接…');
 assert.equal(h.run('statusMessage()'),'正在连接…');
 await read(failed);
 assert.equal(h.run('statusMessage()'),'操作未完成，请刷新确认后重试');
 assert.equal(h.run("channelState('cloudflare')"),'未连接');
 assert.equal(h.run("channelState('tailcat')"),'已连接');
 await read({...failed,pending:'ngrok'});
 assert.equal(h.run('statusMessage()'),'操作未完成，请刷新确认后重试');
 assert.equal(h.run("channelState('ngrok')"),'正在连接…');
 await read({...failed,uncertain:true});
 assert.equal(h.run('statusMessage()'),'操作结果待确认，请刷新后重试');
 assert.equal(h.run('writable'),false);
 await read(view());assert.equal(h.run('statusMessage()'),'');
 assert.ok(h.requests.every(r=>['remote.view','remote.preparation'].includes(r.method)));h.destroy();
});
test('the same terminal result is shown for a rejected start, an uncertain receipt stays locked',async()=>{
 for(const uncertain of [false,true]){
  const h=await legacyEditor();await edit(h,'cloudflare');
  const submit=h.run("control('remote.configure')"),write=h.requests.at(-1);
  assert.equal(write.method,'remote.configure');
  const failed=view();Object.assign(failed.channels.cloudflare,{active:null,lastFailure:'providerNotReady'});
  write.resolve({...failed,uncertain,operationFailed:true});await submit;
  assert.equal(h.run('statusMessage()'),uncertain?'操作结果待确认，请刷新后重试':'操作未完成，请刷新确认后重试');
  if(uncertain)await h.run("control('remote.configure')");
  assert.equal(h.requests.filter(r=>r.method==='remote.configure').length,1);h.destroy();
 }
});
const sample={a:'example01',t:'12345678-1234-4234-8234-123456789abc',s:btoa('offline-fixture')};
const tunnel=btoa(JSON.stringify(sample));
const installLines=['','cloudflared.exe service install ','cloudflared service install ','sudo cloudflared service install '];
test('the official help copies only the NAS origin and the shared editor submits the extracted token once',async()=>{
 assert.match(source,/https:\/\/dash\.cloudflare\.com\/\?to=\/:account\/tunnels/);
 assert.match(source,/https:\/\/developers\.cloudflare\.com\/tunnel\/get-started\//);
 assert.doesNotMatch(source,/trycloudflare/);
 assert.equal(source.match(/<textarea id="remote-token"/g)?.length,1);
 assert.doesNotMatch(source,/type="password"|cf\.setup/);
 assert.match(source,/aria-label=\{cf.help\}/);
 const locales=JSON.parse(readFileSync('../resources/locales.json')).languages.map(x=>x.miniApp);
 assert.deepEqual(Object.keys(cloudflareText).sort(),locales.sort());
 for(const row of Object.values(cloudflareText)){
  assert.deepEqual(Object.keys(row),Object.keys(cloudflareText.en));
  assert.ok(Object.values(row).every(x=>x.trim()));
  assert.match(row.guide,/Published application/);assert.match(row.guide,/HTTP/);
  assert.ok(row.help&&row.paste&&row.originOnly.includes('Cloudflare'));
 }
 const h=await legacyEditor();await edit(h,'cloudflare');
 h.run("row.configured=false;navigator.clipboard.writeText=async text=>globalThis.copied=text");
 h.run(`setToken(${JSON.stringify(installLines[1]+tunnel)})`);
 assert.equal(h.run('setupOpen'),false);
 await h.run('copyOrigin()');assert.equal(h.run('typeof copied'),'undefined');
 h.run('setSetup(true)');
 await h.run('copyOrigin()');
 assert.equal(h.run('copied'),'http://127.0.0.1:54321');
 assert.equal(h.run('originNotice'),'已复制');
 h.run("control('remote.configure')");h.run("control('remote.configure')");
 const req=h.requests.at(-1);
 assert.equal(req.method,'remote.configure');
 assert.deepEqual({...req.params},{provider:'cloudflare',autoStart:true,token:tunnel});
 assert.equal(h.requests.filter(x=>x.method==='remote.configure').length,1);
 assert.equal(h.run('draft.token'),'');
 assert.equal(h.run('setupOpen'),false);
 req.resolve(view());await settle();
 assert.equal(h.run('draft.editing'),false);
 h.run("control('remote.configure')");
 assert.deepEqual({...h.requests.at(-1).params},{provider:'cloudflare',autoStart:true});
 h.requests.at(-1).resolve(view());await settle();h.destroy();
});
test('setup disclosure never reads the clipboard or restores a stale copy result',async()=>{
 const h=await legacyEditor();await edit(h,'cloudflare');
 h.run("draft.editing=true;draft.token='sample';setSetup(true);let finish; navigator.clipboard.writeText=()=>new Promise(resolve=>finish=resolve);let reads=0;host=()=>reads++");
 const copy=h.run('copyOrigin()');
 assert.equal(h.run('reads'),0);
 h.run('setSetup(false);setSetup(true);finish()');await copy;
 assert.equal(h.run('originNotice'),'');assert.equal(h.run('draft.token'),'sample');
 h.run('clearCloudflare()');
 assert.equal(h.run('setupOpen'),false);assert.equal(h.run('draft.token'),'');
 assert.equal(h.requests.some(x=>x.method==='remote.configure'),false);
 h.destroy();
});
test('button, native paste and input-only WebViews all retain only one complete tunnel token',async()=>{
 const h=await legacyEditor();await edit(h,'cloudflare');h.run('draft.editing=true');
 for(const prefix of installLines){
  const text=JSON.stringify('  '+prefix+tunnel+'\r\n');
  h.run(`host=async method=>method==='clipboard.readText'?${text}:null;draft.token=''`);
  await h.run('paste()');assert.equal(h.run('draft.token'),tunnel);
  h.run(`draft.token='';globalThis.field={value:''};globalThis.stopped=false;
   pasteToken({currentTarget:field,clipboardData:{getData:()=>${text}},preventDefault(){stopped=true}})`);
  assert.equal(h.run('stopped&&field.value===draft.token&&!!draft.token'),true);
  h.run(`draft.token='';field.value=${text};inputToken({currentTarget:field})`);
  assert.equal(h.run('field.value===draft.token&&draft.token'),tunnel);
 }
 assert.equal(h.requests.some(x=>x.method==='remote.configure'),false);h.destroy();
});
test('invalid, joined, extra, masked, partial or non-tunnel clipboard text is rejected locally',async()=>{
 const h=await legacyEditor();await edit(h,'cloudflare');h.run('draft.editing=true');
 const line=installLines[1]+tunnel;
 const invalid=[line+' --extra',line+'\n'+line,line+' && echo',line+';','other '+line,'sudo '+line,
  line.slice(0,-5)+'*****',tunnel+tunnel,tunnel.slice(0,-4),'api-token','A'.repeat(16388),
  btoa('{"a":"extra",'+JSON.stringify(sample).slice(1)),
  ...[{a:''},{t:'00000000-0000-0000-0000-000000000000'},{s:'bad'},{s:1},{e:'other'},{x:true}]
   .map(overrides=>btoa(JSON.stringify({...sample,...overrides})))];
 const initial=h.requests.length;
 for(const value of invalid){
  h.run(`draft.token='previous';host=async()=>${JSON.stringify(value)}`);await h.run('paste()');
  assert.equal(h.run('draft.token'),'');assert.equal(h.run('tokenError'),cloudflareText.en.invalid);
  h.run(`globalThis.field={value:${JSON.stringify(value)}};inputToken({currentTarget:field,inputType:'insertFromPaste'})`);
  assert.equal(h.run('field.value'),'');
 }
 h.run(`draft.token=${JSON.stringify(line)}`);await h.run("control('remote.configure')");
 assert.equal(h.requests.length,initial);assert.equal(h.run('draft.token'),'');h.destroy();
});
test('clipboard denial and empty text do not replace an edit, and late returns respect edit and session boundaries',async()=>{
 for(const transition of ['clearCloudflare()', "navigate('overview')", "choose('ngrok')", 'close()',
  "syncDrafts({...data,canManage:false})","window.dispatchEvent(new Event('pagehide'))", "setToken('A',true)",'unmount']){
  const h=await legacyEditor();await edit(h,'cloudflare');
  h.run("draft.editing=true;draft.token='A';host=async()=>''");await h.run('paste()');
  assert.equal(h.run('pasteNotice'),'剪贴板中没有文本');
  h.run("host=async()=>{throw Error()}");await h.run('paste()');
  assert.equal(h.run('pasteNotice'),'无法读取剪贴板，请长按输入框粘贴');
  assert.equal(h.run('draft.token'),'A');
  h.run('let finishPaste;host=()=>new Promise(resolve=>finishPaste=resolve)');
  const pending=h.run('paste()');
  if(transition==='unmount')h.destroy();else await h.run(transition);
  h.run(`finishPaste(${JSON.stringify(tunnel)})`);await pending;
  assert.equal(h.run("drafts.cloudflare?.token||''"),transition.startsWith('setToken')?'A':'');
  if(transition!=='unmount')h.destroy();
 }
});
for(const id of ['ngrok','zeronews'])test(id+' retains its original multi-line paste without command parsing',async()=>{
 const h=await opened();await edit(h,id);
 h.run("draft.editing=true;host=async()=> 'first\\nsecond'");await h.run('paste()');
 assert.equal(h.run('draft.token'),'first\nsecond');
 h.run("control('remote.configure')");const req=h.requests.at(-1);
 assert.equal(req.params.token,'first\nsecond');req.resolve(view());await settle();
 assert.equal(h.run('draft.token'),'');assert.equal(h.run('draft.editing'),false);h.destroy();
});
for(const provider of ['ngrok','zeronews','tailcat','custom'])test(provider+' Android back goes from details to methods, then access, then host',async()=>{
 const h=await opened();attachSheets(h);await edit(h,provider);
 if(['cloudflare','ngrok','zeronews'].includes(provider))h.run("draft.editing=true;draft.token='sample'");
 if(provider==='cloudflare')h.run("setSetup(true)");
 if(provider==='zeronews')h.run('draft.retry=true');
 h.run("window.dispatchEvent(new KeyboardEvent('keydown',{key:'Enter'}))");
 assert.equal(h.run('screen'),'edit');
 assert.equal(h.run(androidBack),true);await settle();
 assert.equal(h.run('open'),true);assert.equal(h.run('screen'),'overview');
 assert.equal(h.run('setupOpen'),false);
 assert.equal(h.run('draft.token'),'');assert.equal(h.run('draft.editing||draft.retry'),false);
 assert.equal(h.run(androidBack),true);assert.equal(h.run('open'),false);
 assert.equal(h.run('Object.keys(drafts).length'),0);
 assert.equal(h.run(androidBack),false);
 assert.equal(h.requests.some(r=>['remote.configure','remote.disable'].includes(r.method)),false);
 h.destroy();
});
test('top dialog, stop confirmation and comparison return one level at a time, close still dismisses everything',async()=>{
 const h=await legacyEditor();attachSheets(h);await edit(h,'cloudflare');
 h.run('nested=true');assert.equal(h.run(androidBack),true);
 assert.equal(h.run('nested'),false);assert.equal(h.run('screen'),'edit');
 for(const page of ['stop','help']){
  await h.run(`navigate('${page}')`);assert.equal(h.run(androidBack),true);await settle();
  assert.equal(h.run('open'),true);assert.equal(h.run('screen'),'edit');
 }
 assert.equal(h.run("window.dispatchEvent(new Event('mini-back',{cancelable:true}))"),false);
 assert.equal(h.run('screen'),'overview');
 await edit(h,'cloudflare');h.run("draft.token='sample';close()");
 assert.equal(h.run('open'),false);assert.equal(h.run('Object.keys(drafts).length'),0);
 assert.equal(h.run(androidBack),false);h.destroy();
});
for(const failed of [true,false])test('late control result cannot undo back, failed='+failed,async()=>{
 const h=await legacyEditor();attachSheets(h);await edit(h,'cloudflare');
 await h.run("navigate('stop')");const done=h.run("control('remote.disable')");
 assert.equal(h.requests.at(-1).method,'remote.disable');
 h.run(androidBack);await settle();h.run(androidBack);await settle();
 if(failed)h.requests.at(-1).reject(Error('service_unavailable'));
 else h.requests.at(-1).resolve(view());
 await done;assert.equal(h.run('open'),true);assert.equal(h.run('screen'),'overview');
 assert.equal(h.requests.filter(x=>x.method==='remote.disable').length,1);h.destroy();
});
test('unmount releases the back listener and clears drafts before another session',async()=>{
 const h=await legacyEditor();attachSheets(h);await edit(h,'cloudflare');
 h.run("draft.editing=true;draft.token='sample';setSetup(true)");h.destroy();
 assert.equal(h.run('Object.keys(drafts).length'),0);
 assert.equal(h.run("window.dispatchEvent(new Event('mini-back',{cancelable:true}))"),true);
 const next=await legacyEditor();await edit(next,'cloudflare');
 assert.equal(next.run('draft.token'),'');assert.equal(next.run('setupOpen'),false);
 next.destroy();
});
test('legacy NAS cannot accept credentials or trigger a download and an existing connection can stop',async()=>{
 const h=await legacyEditor();
 h.run("data.providers.find(p=>p.provider==='cloudflare').cloudflareOrigin=null");
 await edit(h,'cloudflare');
 assert.equal(h.requests.length,1);assert.equal(h.run('unsupported'),true);
 h.run("draft.editing=true;draft.token='sample'");
 await h.run("control('remote.configure')");assert.equal(h.requests.length,1);
 await h.run("navigate('stop')");assert.equal(h.run("draft.token"),'');
 h.run("control('remote.disable')");assert.deepEqual({...h.requests.at(-1).params},{provider:'cloudflare'});
 h.destroy();
});
test('failed editing, permission loss, switching methods and closing do not retain the Cloudflare token',async()=>{
 const h=await legacyEditor();await edit(h,'cloudflare');
 const initial=h.requests.length;
 await h.run("draft.editing=true;draft.token='invalid';control('remote.configure')");
 assert.equal(h.requests.length,initial);
 h.run(`setToken(${JSON.stringify(tunnel)});control('remote.configure')`);
 assert.equal(h.requests.at(-1).method,'remote.configure');
 h.requests.at(-1).reject(Error('invalid_request'));await settle();
 assert.equal(h.run('draft.token'),'');assert.equal(h.run('statusMessage()'),cloudflareText.en.invalid);
 h.run('refresh()');h.requests.at(-1).resolve(view());await settle();
 assert.equal(h.run('statusMessage()'),cloudflareText.en.invalid);
 h.run("draft.token='leaving'");await h.run("navigate('overview')");
 assert.equal(h.run('drafts.cloudflare.token'),'');
 h.run("draft.editing=true;draft.token='drop';refresh()");h.requests.at(-1).resolve({...view(),canManage:false});await settle();
 assert.equal(h.run('draft.token'),'');assert.equal(h.run('manager'),false);
 h.run('close()');assert.equal(h.run('Object.keys(drafts).length'),0);h.destroy();
});
for(const id of ['ngrok','zeronews'])test(id+' stop takes the confirmed auto-start value without changing another draft',async()=>{
 const h=await opened(),initial=view();
 initial.channels[id]={enabled:true,autoStart:true,active:{provider:id,url:'https://nas.invalid'}};
 initial.providers.find(p=>p.provider===id).canDisable=true;
 h.run('refresh()');h.requests.at(-1).resolve(initial);await settle();
 await edit(h,'tailcat');h.run("draft.auto=true;draft.autoEdited=true");
 await edit(h,id);assert.equal(h.run('draft.auto'),true);
 h.run("draft.autoEdited=true;control('remote.disable')");
 assert.deepEqual({...h.requests.at(-1).params},{provider:id});
 const result=structuredClone(initial);result.channels[id]={enabled:false,autoStart:false,active:null};
 h.requests.at(-1).resolve(result);await settle();
 assert.equal(h.run('draft.auto'),false);assert.equal(h.run("drafts.tailcat.auto"),true);
 assert.equal(h.run("isConnected('tailcat')"),true);
 h.run('close();show()');await edit(h,id);
 assert.equal(h.run('draft.auto'),false);h.run("control('remote.configure')");
 assert.deepEqual({...h.requests.at(-1).params},{provider:id,autoStart:false});
 h.requests.at(-1).resolve(result);await settle();h.destroy();
});
test('after an uncertain stop only a confirmed read can update the box, stale replies do not escape',async()=>{
 const h=await legacyEditor();await edit(h,'cloudflare');
 h.run("draft.autoEdited=true;control('remote.disable')");
 h.requests.at(-1).resolve({...view(),uncertain:true});await settle();
 assert.equal(h.run('writable'),false);assert.equal(h.run('draft.auto'),true);
 const final=view();final.channels.cloudflare={enabled:false,autoStart:false,active:null};
 h.run("refresh()");h.requests.at(-1).resolve(final);await settle();
 assert.equal(h.run('draft.auto'),false);
 h.run("control('remote.configure')");const last=h.requests.at(-1);
 h.destroy();last.resolve(view());await settle();
 assert.equal(h.run('data.channels.cloudflare.autoStart'),false);
});
